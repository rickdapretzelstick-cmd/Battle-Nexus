package com.battlenexus.fabric.client;

import com.battlenexus.core.crawler.Crawler;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.receipt.MatchReceipt;
import com.battlenexus.core.receipt.RatingReplay;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.p2p.Matchmaker;
import com.battlenexus.fabric.p2p.MinecraftIdentity;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The client half of "Find Match": gets this account's Mojang certificate, hands it to the matchmaker
 * in the player's own world (the private key never leaves this computer), and fetches the public ladder.
 *
 * <p>Matches start from single-player (your own world, possibly opened to LAN): the battle runs in your
 * world and the other player's runs in theirs.
 */
public final class P2PClient {
    private P2PClient() {}

    private static volatile String notice = "";
    private static volatile boolean noticeError;
    private static volatile boolean starting;

    public static String notice() { return notice; }
    public static boolean noticeError() { return noticeError; }
    public static boolean starting() { return starting; }

    private static void say(String text, boolean error) {
        notice = text;
        noticeError = error;
    }

    public static Matchmaker matchmaker() {
        Matchmaker m = Matchmaker.current();
        Minecraft mc = Minecraft.getInstance();
        if (m == null || mc.player == null || !m.account().equals(mc.player.getUUID())) return null;
        return m;
    }

    /** Can this game search at all (single-player world, signed in)? Null when yes, else why not. */
    public static String unavailable() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSingleplayerServer() == null) return "Find Match starts from your own single-player world.";
        return null;
    }

    public static void findMatch(MatchRules.GameType type, MatchRules.LevelRule levels) {
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) {
            say("Find Match starts from your own single-player world.", true);
            return;
        }
        if (starting) return;
        starting = true;
        say("Getting your account's Mojang certificate…", false);
        java.util.UUID account = mc.player.getUUID();
        MinecraftIdentity.fetchLocal().whenComplete((identity, error) -> mc.execute(() -> {
            starting = false;
            if (error != null || identity == null || identity.isEmpty()) {
                say("Your account has no Mojang certificate (offline or not signed in with a Microsoft account), so it can't play ranked online.", true);
                return;
            }
            if (!identity.get().uuid().equals(account)) {
                say("The certificate is for a different account than the one playing.", true);
                return;
            }
            server.execute(() -> {
                try {
                    Matchmaker m = Matchmaker.forThisGame(server, identity.get());
                    var player = server.getPlayerList().getPlayer(account);
                    String why = player == null ? "You're not in the world yet." : m.search(player, type, levels);
                    say(why == null ? "" : why, why != null);
                } catch (Exception e) {
                    BattleNexusMod.LOG.warn("[Battle Nexus] Find Match could not start", e);
                    say("Couldn't open the network connection: " + e.getMessage(), true);
                }
            });
        }));
    }

    public static void stop() {
        Minecraft mc = Minecraft.getInstance();
        Matchmaker m = matchmaker();
        IntegratedServer server = mc.getSingleplayerServer();
        if (m != null && server != null) server.execute(m::stop);
    }

    // ---- your own results ----

    /** Your record from the results on this computer: W/L and a rating estimate (opponents' other games unknown). */
    public static RatingReplay.Standing ownStanding(String format) {
        Matchmaker m = matchmaker();
        if (m == null) return null;
        List<MatchReceipt> mine = m.book().all();
        if (mine.isEmpty()) return null;
        String key = m.account() + "|" + format + "|" + mine.size();
        if (!key.equals(standingKey)) {
            // Checked when they were signed; replaying here only does the maths (the screen asks every frame).
            RatingReplay.Result r = RatingReplay.replay(mine, format, (payload, sig) -> true);
            standing = r.standings().containsKey(m.account()) ? r.of(m.account()) : null;
            standingKey = key;
        }
        return standing;
    }

    private static volatile String standingKey = "";
    private static volatile RatingReplay.Standing standing;

    // ---- the public ladder ----

    private record Cached(JsonObject board, long at) {}
    private static final Map<String, Cached> LADDERS = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> FETCHING = new ConcurrentHashMap<>();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NORMAL).build();

    /** Where the crawler publishes, from config ({@code leaderboardUrl}) or built into the jar. "" when none. */
    public static String ladderBase() {
        String url = "";
        try {
            Path cfg = FabricLoader.getInstance().getConfigDir().resolve("battle_nexus.json");
            if (Files.exists(cfg)) {
                JsonObject o = JsonParser.parseString(Files.readString(cfg, StandardCharsets.UTF_8)).getAsJsonObject();
                if (o.has("leaderboardUrl")) url = o.get("leaderboardUrl").getAsString().trim();
            }
            if (url.isEmpty()) {
                try (var in = P2PClient.class.getResourceAsStream("/battle_nexus_build.properties")) {
                    if (in != null) {
                        var p = new java.util.Properties();
                        p.load(in);
                        url = p.getProperty("defaultLeaderboardUrl", "").trim();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (url.startsWith("$")) url = "";
        return url.isEmpty() || url.endsWith("/") ? url : url + "/";
    }

    /** The cached ladder for a format (null until fetched); starts a refresh when older than 5 minutes. */
    public static JsonObject ladder(String format) {
        Cached c = LADDERS.get(format);
        String base = ladderBase();
        if (!base.isEmpty() && (c == null || System.currentTimeMillis() - c.at() > 300_000) && FETCHING.putIfAbsent(format, true) == null) {
            HttpRequest req = HttpRequest.newBuilder(URI.create(base + "leaderboard/" + Crawler.fileName(format)))
                    .timeout(Duration.ofSeconds(10)).GET().build();
            HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((res, err) -> {
                FETCHING.remove(format);
                JsonObject board = null;
                if (err == null && res.statusCode() == 200) {
                    try {
                        board = JsonParser.parseString(res.body()).getAsJsonObject();
                    } catch (RuntimeException ignored) {
                    }
                } else if (err == null && res.statusCode() == 404) {
                    board = new JsonObject(); // the crawler writes a format's file only once it has a game: nobody ranked yet
                }
                LADDERS.put(format, new Cached(board, System.currentTimeMillis()));
            });
        }
        return c == null ? null : c.board();
    }
}

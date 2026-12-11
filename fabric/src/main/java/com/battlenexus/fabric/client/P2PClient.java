package com.battlenexus.fabric.client;

import com.battlenexus.core.crawler.Crawler;
import com.battlenexus.core.identity.LocalIdentity;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.receipt.MatchReceipt;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.net.NexusPayloads;
import com.battlenexus.fabric.p2p.MinecraftIdentity;
import com.battlenexus.fabric.p2p.ReceiptBook;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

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
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The client half of online play (Find Match and friends), on any world or server with Battle Nexus.
 *
 * <p>The matchmaker runs on the logical server the player is on (see P2PSessions). This side sends it the
 * account's Mojang certificate and the friends list kept on this computer, signs what it asks for (only
 * Battle Nexus texts: the account key never leaves this computer), keeps a copy of every result, and holds
 * the latest state for the screen. It also fetches the public ladder.
 */
public final class P2PClient {
    private P2PClient() {}

    private static volatile String notice = "";
    private static volatile boolean noticeError;
    private static volatile boolean starting;
    private static volatile JsonObject state;
    private static volatile Optional<LocalIdentity> identity = Optional.empty();
    private static volatile CompletableFuture<Boolean> hello;
    private static volatile String savedFriends = "";

    public static boolean starting() { return starting; }

    private static void say(String text, boolean error) {
        notice = text;
        noticeError = error;
    }

    /** A message for the status bar: ours, or the server's answer to the last button. */
    public static String notice() {
        JsonObject s = state;
        if (!notice.isEmpty()) return notice;
        if (s != null && s.has("error")) return s.get("error").getAsString();
        if (s != null && s.has("notice")) return s.get("notice").getAsString();
        return "";
    }

    public static boolean noticeError() {
        JsonObject s = state;
        return notice.isEmpty() ? s != null && (s.has("error") || s.has("notice")) : noticeError;
    }

    /** Null when online play can be used here, else why not. */
    public static String unavailable() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return "Join a world first.";
        if (!ClientPlayNetworking.canSend(NexusPayloads.P2PHello.TYPE)) return "This server doesn't have Battle Nexus installed.";
        JsonObject s = state;
        if (s != null && s.has("error")) return s.get("error").getAsString();
        return null;
    }

    // ---- connecting ----

    /** Sends this account's certificate to the server once per world (again after it changes). */
    public static synchronized CompletableFuture<Boolean> connect() {
        if (hello != null && !hello.isCompletedExceptionally() && !(hello.isDone() && !hello.join())) return hello;
        Minecraft mc = Minecraft.getInstance();
        CompletableFuture<Boolean> h = new CompletableFuture<>();
        hello = h;
        if (mc.player == null || !ClientPlayNetworking.canSend(NexusPayloads.P2PHello.TYPE)) {
            h.complete(false);
            return h;
        }
        starting = true;
        say("Getting your account's Mojang certificate…", false);
        MinecraftIdentity.fetchLocal().whenComplete((id, error) -> mc.execute(() -> {
            starting = false;
            if (error != null || id == null || id.isEmpty()) {
                say("Your account has no Mojang certificate (offline, or not signed in with a Microsoft account), so it can't play online.", true);
                h.complete(false);
                return;
            }
            identity = id;
            LocalIdentity me = id.get();
            JsonObject o = new JsonObject();
            o.add("cert", me.certificate().toJson());
            o.addProperty("name", me.name());
            JsonArray friends = loadFriends(me.uuid());
            savedFriends = friends.toString();
            o.add("friends", friends);
            if (!ClientPlayNetworking.canSend(NexusPayloads.P2PHello.TYPE)) {
                h.complete(false);
                return;
            }
            ClientPlayNetworking.send(new NexusPayloads.P2PHello(o.toString()));
            // On someone else's world or server, hand over the results kept here (they check the signatures).
            if (mc.getSingleplayerServer() == null) {
                for (MatchReceipt r : ownBook(me.uuid()).recent(30)) {
                    JsonObject a = new JsonObject();
                    a.addProperty("a", "receipt");
                    a.add("r", r.toJson());
                    String json = a.toString();
                    if (json.getBytes(StandardCharsets.UTF_8).length <= NexusPayloads.MAX_C2S_JSON) {
                        ClientPlayNetworking.send(new NexusPayloads.P2PAction(json));
                    }
                }
            }
            say("", false);
            h.complete(true);
        }));
        return h;
    }

    /** Left the world or server. */
    public static synchronized void reset() {
        hello = null;
        state = null;
        say("", false);
        starting = false;
    }

    /** Joined a world: start right away when there are friends to show as online. */
    public static void joined() {
        Minecraft mc = Minecraft.getInstance();
        UUID account = mc.getUser().getProfileId();
        if (account != null && !loadFriends(account).isEmpty()) connect();
    }

    private static void send(JsonObject action) {
        say("", false);
        connect().thenAccept(ok -> {
            if (ok) Minecraft.getInstance().execute(() -> {
                if (ClientPlayNetworking.canSend(NexusPayloads.P2PAction.TYPE)) {
                    ClientPlayNetworking.send(new NexusPayloads.P2PAction(action.toString()));
                }
            });
        });
    }

    private static JsonObject action(String a) {
        JsonObject o = new JsonObject();
        o.addProperty("a", a);
        return o;
    }

    // ---- packets from the server (client thread) ----

    public static void onState(String json) {
        try {
            JsonObject s = JsonParser.parseString(json).getAsJsonObject();
            state = s;
            if (s.has("friends") && s.has("account")) {
                JsonArray keep = new JsonArray();
                for (JsonElement e : s.getAsJsonArray("friends")) {
                    JsonObject f = new JsonObject();
                    f.addProperty("uuid", e.getAsJsonObject().get("uuid").getAsString());
                    f.addProperty("name", e.getAsJsonObject().get("name").getAsString());
                    keep.add(f);
                }
                if (!keep.toString().equals(savedFriends)) {
                    savedFriends = keep.toString();
                    saveFriends(UUID.fromString(s.get("account").getAsString()), keep);
                }
            }
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] unreadable online state: {}", e.toString());
        }
    }

    public static void onSignRequest(int id, byte[] data) {
        Optional<LocalIdentity> me = identity;
        if (me.isEmpty() || !LocalIdentity.signable(data)) {
            // Only Battle Nexus account proofs and results are ever signed: nothing else, for anyone.
            ClientPlayNetworking.send(new NexusPayloads.P2PSignature(id, new byte[0], me.isEmpty() ? "no account key" : "refused: not a Battle Nexus text"));
            return;
        }
        me.get().signAsync(data).whenComplete((sig, err) -> Minecraft.getInstance().execute(() -> {
            if (!ClientPlayNetworking.canSend(NexusPayloads.P2PSignature.TYPE)) return;
            ClientPlayNetworking.send(err != null || sig == null
                    ? new NexusPayloads.P2PSignature(id, new byte[0], "could not sign: " + (err == null ? "?" : err.getMessage()))
                    : new NexusPayloads.P2PSignature(id, sig, ""));
        }));
    }

    public static void onReceipt(String json) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSingleplayerServer() != null) return; // the same computer: already in this account's book
        try {
            MatchReceipt r = MatchReceipt.fromJson(JsonParser.parseString(json).getAsJsonObject());
            Optional<LocalIdentity> me = identity;
            if (me.isPresent()) ownBook(me.get().uuid()).add(r);
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] unreadable receipt from the server: {}", e.toString());
        }
    }

    // ---- what the screen shows ----

    private static JsonObject find() {
        JsonObject s = state;
        return s != null && s.has("find") ? s.getAsJsonObject("find") : new JsonObject();
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) ? o.get(key).getAsString() : "";
    }

    public static String findState() {
        String s = str(find(), "state");
        return s.isEmpty() ? "IDLE" : s;
    }

    public static String findStatus() { return str(find(), "status"); }
    /** NetMatch stage name, or "". */
    public static String findStage() { return str(find(), "stage"); }

    /** The step a failed match was on (CONNECTING, ACCOUNTS, BATTLE, SIGNING), or empty. */
    public static String findFailedDuring() { return str(find(), "failedDuring"); }
    public static String findPeer() { return str(find(), "peer"); }
    public static boolean published() { return find().has("published") && find().get("published").getAsBoolean(); }

    public static UUID account() {
        JsonObject s = state;
        try {
            return s != null && s.has("account") ? UUID.fromString(s.get("account").getAsString()) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** {rating, deviation, wins, losses} in a format, or null. */
    public static JsonObject standing(String format) {
        JsonObject s = state;
        if (s == null || !s.has("standings")) return null;
        JsonObject st = s.getAsJsonObject("standings");
        return st.has(format) ? st.getAsJsonObject(format) : null;
    }

    public static JsonArray history() {
        JsonObject s = state;
        return s != null && s.has("history") ? s.getAsJsonArray("history") : new JsonArray();
    }

    /** Friend requests first (marked "request": they added you), then the friends list. */
    public static JsonArray friends() {
        JsonObject s = state;
        JsonArray out = new JsonArray();
        if (s == null) return out;
        if (s.has("requests")) for (var e : s.getAsJsonArray("requests")) {
            JsonObject r = e.getAsJsonObject().deepCopy();
            r.addProperty("online", false);
            r.addProperty("request", true);
            out.add(r);
        }
        if (s.has("friends")) out.addAll(s.getAsJsonArray("friends"));
        return out;
    }

    public static boolean friendsReady() { return state != null && state.has("friends"); }
    public static boolean friendsChecked() { JsonObject s = state; return s != null && s.has("friendsChecked") && s.get("friendsChecked").getAsBoolean(); }
    public static String friendStatus() { JsonObject s = state; return s == null ? "" : str(s, "friendStatus"); }
    public static boolean friendStatusError() { JsonObject s = state; return s != null && s.has("friendStatusError") && s.get("friendStatusError").getAsBoolean(); }

    /** The friend battle under way or last played: {stage, peer, failure}, or null. */
    public static JsonObject friendMatch() {
        JsonObject s = state;
        return s != null && s.has("friendMatch") ? s.getAsJsonObject("friendMatch") : null;
    }

    // ---- buttons ----

    public static void findMatch(MatchRules.GameType type, MatchRules.LevelRule levels) {
        JsonObject a = action("find");
        a.addProperty("type", type.name());
        a.addProperty("levels", levels.name());
        send(a);
    }

    public static void stop() { send(action("stop")); }

    public static void addFriend(String name) {
        JsonObject a = action("add");
        a.addProperty("name", name);
        send(a);
    }

    public static void friendAction(String what, UUID friend) {
        JsonObject a = action(what);
        a.addProperty("uuid", friend.toString());
        send(a);
    }

    public static void invite(UUID friend, MatchRules.GameType type, MatchRules.LevelRule levels) {
        JsonObject a = action("invite");
        a.addProperty("uuid", friend.toString());
        a.addProperty("type", type.name());
        a.addProperty("levels", levels.name());
        send(a);
    }

    // ---- kept on this computer ----

    private static Path friendsFile(UUID account) {
        return FabricLoader.getInstance().getConfigDir().resolve("battle_nexus").resolve("friends_" + account + ".json");
    }

    static JsonArray loadFriends(UUID account) {
        try {
            Path p = friendsFile(account);
            if (Files.exists(p)) return JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonArray();
        } catch (Exception e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] could not read the friends list: {}", e.toString());
        }
        return new JsonArray();
    }

    private static void saveFriends(UUID account, JsonArray list) {
        try {
            Path p = friendsFile(account);
            Files.createDirectories(p.getParent());
            Files.writeString(p, list.toString(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] could not save the friends list: {}", e.toString());
        }
    }

    private static ReceiptBook ownBook(UUID account) {
        return ReceiptBook.forAccount(FabricLoader.getInstance().getConfigDir(), account);
    }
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

package com.battlenexus.fabric.p2p;

import com.battlenexus.core.identity.LocalIdentity;
import com.battlenexus.core.identity.MojangTrust;
import com.battlenexus.core.identity.PlayerCertificate;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.receipt.MatchReceipt;
import com.battlenexus.core.receipt.RatingReplay;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.net.NexusPayloads;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Find Match and friends for each player, on whatever logical server they're on: their own
 * single-player world, a LAN host, or a dedicated server. The same code serves all three.
 *
 * <p>The player's client sends its Mojang certificate and friends list ({@link NexusPayloads.P2PHello});
 * the account's private key stays on the client, which signs on request ({@link RemoteSigner}) and only
 * Battle Nexus texts. Each player gets their own network node, so two players on one server can search
 * at once (and even meet each other, over loopback). The screen is driven by {@link NexusPayloads.P2PState}.
 */
public final class P2PSessions {
    private P2PSessions() {}

    private static final Map<UUID, Session> SESSIONS = new ConcurrentHashMap<>();
    private static volatile Session sharedOwner;
    private static int tick;

    /** One player's online play on this server. */
    public static final class Session {
        final MinecraftServer server;
        final UUID playerId;
        final LocalIdentity me;
        final RemoteSigner signer;
        final NexusNode node;
        final boolean ownNode;
        final Matchmaker matchmaker;
        final Friends friends;
        final ReceiptBook book;
        String lastSent = "";
        String lastReceiptId;
        String standingsKey = "";
        JsonObject standings = new JsonObject();
        volatile boolean adding;

        Session(MinecraftServer server, UUID playerId, LocalIdentity me, RemoteSigner signer, NexusNode node, boolean ownNode,
                List<Friends.Friend> saved) {
            this.server = server;
            this.playerId = playerId;
            this.me = me;
            this.signer = signer;
            this.node = node;
            this.ownNode = ownNode;
            Path config = FabricLoader.getInstance().getConfigDir();
            MojangTrust trust = MinecraftIdentity.trust(server);
            var install = MinecraftIdentity.installKey(me.uuid());
            this.book = ReceiptBook.forAccount(config, me.uuid());
            this.matchmaker = new Matchmaker(server, node, me, playerId, install, trust, book, Matchmaker.Settings.DEFAULT);
            this.friends = new Friends(server, node, me, playerId, install, trust, saved, list -> { }, Friends.Settings.DEFAULT);
            this.lastReceiptId = book.all().isEmpty() ? null : book.all().get(0).id();
        }

        public Matchmaker matchmaker() { return matchmaker; }
        public Friends friends() { return friends; }

        void close() {
            matchmaker.close();
            friends.stop();
            signer.failAll("the player left");
            if (ownNode) node.close();
        }
    }

    public static Session of(UUID playerId) { return SESSIONS.get(playerId); }

    /** {@code findMatchOnServer} in config/battle_nexus.json (true when absent). Own worlds always allow it. */
    static boolean allowedOn(MinecraftServer server) {
        if (!server.isDedicatedServer()) return true;
        Path cfg = FabricLoader.getInstance().getConfigDir().resolve("battle_nexus.json");
        try {
            if (!Files.exists(cfg)) return true;
            JsonObject o = JsonParser.parseString(Files.readString(cfg, StandardCharsets.UTF_8)).getAsJsonObject();
            return !o.has("findMatchOnServer") || o.get("findMatchOnServer").getAsBoolean();
        } catch (Exception e) {
            return true;
        }
    }

    // ---- packets (server thread) ----

    public static void hello(MinecraftServer server, ServerPlayer player, String json) {
        if (!allowedOn(server)) {
            state(player, error("This server has turned off Find Match and friends (findMatchOnServer)."));
            return;
        }
        PlayerCertificate cert;
        String name;
        List<Friends.Friend> saved;
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            cert = PlayerCertificate.fromJson(o.getAsJsonObject("cert"));
            name = o.get("name").getAsString();
            saved = o.has("friends") ? Friends.fromJson(o.getAsJsonArray("friends")) : List.of();
        } catch (RuntimeException e) {
            state(player, error("Your game sent an unreadable account certificate."));
            return;
        }
        // On an online-mode server the player's id is their account's: the certificate must be theirs.
        if (server.usesAuthentication() && !cert.uuid().equals(player.getUUID())) {
            state(player, error("That certificate is for a different account than the one playing."));
            return;
        }
        Session old = SESSIONS.get(player.getUUID());
        if (old != null && old.me.certificate().equals(cert)) {
            old.lastSent = ""; // just send the state again
            return;
        }
        if (old != null) close(old);
        try {
            NexusNode node;
            boolean own;
            if (sharedOwner == null) {
                node = NexusNode.shared();
                own = false;
            } else {
                node = NexusNode.open();
                own = true;
            }
            RemoteSigner signer = new RemoteSigner(server, player.getUUID());
            LocalIdentity me = new LocalIdentity(cert.uuid(), name.length() > 16 ? name.substring(0, 16) : name, cert, signer);
            Session s = new Session(server, player.getUUID(), me, signer, node, own, saved);
            if (!own) sharedOwner = s;
            SESSIONS.put(player.getUUID(), s);
            s.matchmaker.startRepublishing();
            s.friends.start();
            BattleNexusMod.LOG.info("[Battle Nexus] online play ready for {} (account {}{})", player.getGameProfile().getName(), cert.uuid(),
                    own ? ", own network node" : "");
        } catch (Exception e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] could not open the network for {}", player.getGameProfile().getName(), e);
            state(player, error("Couldn't open the network connection: " + e.getMessage()));
        }
    }

    public static void signature(ServerPlayer player, int id, byte[] signature, String error) {
        Session s = SESSIONS.get(player.getUUID());
        if (s != null) s.signer.answer(id, signature, error);
    }

    public static void action(MinecraftServer server, ServerPlayer player, String json) {
        Session s = SESSIONS.get(player.getUUID());
        if (s == null) return;
        JsonObject o;
        try {
            o = JsonParser.parseString(json).getAsJsonObject();
        } catch (RuntimeException e) {
            return;
        }
        String a = o.has("a") ? o.get("a").getAsString() : "";
        try {
            switch (a) {
                case "find" -> notice(s, s.matchmaker.search(player, MatchRules.GameType.valueOf(o.get("type").getAsString()),
                        MatchRules.LevelRule.valueOf(o.get("levels").getAsString())));
                case "stop" -> s.matchmaker.stop();
                case "invite" -> notice(s, s.friends.invite(UUID.fromString(o.get("uuid").getAsString()),
                        MatchRules.GameType.valueOf(o.get("type").getAsString()), MatchRules.LevelRule.valueOf(o.get("levels").getAsString())));
                case "cancel" -> s.friends.cancel(UUID.fromString(o.get("uuid").getAsString()));
                case "decline" -> s.friends.decline(UUID.fromString(o.get("uuid").getAsString()));
                case "remove" -> s.friends.remove(UUID.fromString(o.get("uuid").getAsString()));
                case "addback" -> notice(s, s.friends.acceptRequest(UUID.fromString(o.get("uuid").getAsString())));
                case "ignore" -> s.friends.ignoreRequest(UUID.fromString(o.get("uuid").getAsString()));
                case "accept" -> {
                    UUID f = UUID.fromString(o.get("uuid").getAsString());
                    // accept() asks the server thread whether a battle can start: answer off it.
                    s.node.work.execute(() -> notice(s, s.friends.accept(f)));
                }
                case "add" -> {
                    if (s.adding) return;
                    s.adding = true;
                    s.friends.addByName(o.get("name").getAsString()).whenComplete((why, err) -> {
                        s.adding = false;
                        notice(s, err != null ? "Couldn't add them: " + err.getMessage() : why);
                    });
                }
                case "receipt" -> {
                    // A result from the player's own computer (played elsewhere): kept if both signatures hold.
                    MatchReceipt r = MatchReceipt.fromJson(o.getAsJsonObject("r"));
                    boolean mine = r.p1().uuid().equals(s.me.uuid()) || r.p2().uuid().equals(s.me.uuid());
                    if (mine && r.problem(MinecraftIdentity.trust(server)) == null) s.book.add(r);
                }
                default -> { }
            }
        } catch (RuntimeException e) {
            notice(s, "That didn't work: " + e.getMessage());
        }
    }

    private static final Map<UUID, String> NOTICES = new ConcurrentHashMap<>();

    private static void notice(Session s, String why) {
        if (why != null) NOTICES.put(s.playerId, why);
        else NOTICES.remove(s.playerId);
    }

    public static void leave(UUID playerId) {
        Session s = SESSIONS.remove(playerId);
        if (s != null) close(s);
        NOTICES.remove(playerId);
    }

    private static void close(Session s) {
        SESSIONS.remove(s.playerId, s);
        if (sharedOwner == s) sharedOwner = null;
        s.close();
    }

    public static void shutdown(MinecraftServer server) {
        for (Session s : List.copyOf(SESSIONS.values())) close(s);
        SESSIONS.clear();
        NOTICES.clear();
        sharedOwner = null;
        NexusNode.shutdown();
    }

    // ---- state for the screen, every half second when it changed ----

    public static void tick(MinecraftServer server) {
        if (++tick % 10 != 0) return;
        for (Session s : SESSIONS.values()) {
            ServerPlayer p = server.getPlayerList().getPlayer(s.playerId);
            if (p == null) continue;
            MatchReceipt last = s.matchmaker.lastReceipt();
            if (last != null && !last.id().equals(s.lastReceiptId)) {
                s.lastReceiptId = last.id();
                if (ServerPlayNetworking.canSend(p, NexusPayloads.P2PReceipt.TYPE)) {
                    ServerPlayNetworking.send(p, new NexusPayloads.P2PReceipt(last.toJson().toString()));
                }
            }
            String json = stateOf(s).toString();
            if (!json.equals(s.lastSent)) {
                s.lastSent = json;
                state(p, json);
            }
        }
    }

    private static void state(ServerPlayer p, String json) {
        if (ServerPlayNetworking.canSend(p, NexusPayloads.P2PState.TYPE)) ServerPlayNetworking.send(p, new NexusPayloads.P2PState(json));
    }

    private static String error(String text) {
        JsonObject o = new JsonObject();
        o.addProperty("error", text);
        return o.toString();
    }

    static JsonObject stateOf(Session s) {
        JsonObject o = new JsonObject();
        o.addProperty("account", s.me.uuid().toString());
        o.addProperty("name", s.me.name());
        String n = NOTICES.get(s.playerId);
        if (n != null) o.addProperty("notice", n);

        Matchmaker m = s.matchmaker;
        JsonObject find = new JsonObject();
        find.addProperty("state", m.state().name());
        find.addProperty("status", m.status());
        find.addProperty("format", m.format());
        find.addProperty("published", m.published());
        NetMatch match = m.match();
        if (match != null) {
            find.addProperty("stage", match.stage().name());
            if (match.failedDuring() != null) find.addProperty("failedDuring", match.failedDuring().name());
            if (match.peer() != null) find.addProperty("peer", match.peer().name());
        }
        o.add("find", find);

        List<MatchReceipt> mine = s.book.all();
        String key = mine.size() + "|" + (mine.isEmpty() ? "" : mine.get(0).id());
        if (!key.equals(s.standingsKey)) {
            JsonObject st = new JsonObject();
            java.util.Set<String> formats = new java.util.TreeSet<>();
            for (MatchReceipt r : mine) formats.add(r.format());
            for (String f : formats) {
                // Both signatures were checked when stored; this only does the maths.
                RatingReplay.Result rr = RatingReplay.replay(mine, f, (payload, sig) -> true);
                if (!rr.standings().containsKey(s.me.uuid())) continue;
                RatingReplay.Standing x = rr.of(s.me.uuid());
                JsonObject e = new JsonObject();
                e.addProperty("rating", x.rating().rating());
                e.addProperty("deviation", x.rating().deviation());
                e.addProperty("wins", x.wins());
                e.addProperty("losses", x.losses());
                st.add(f, e);
            }
            s.standings = st;
            s.standingsKey = key;
        }
        o.add("standings", s.standings);

        JsonArray history = new JsonArray();
        for (MatchReceipt r : mine.subList(0, Math.min(100, mine.size()))) {
            MatchReceipt.Side other = r.p1().uuid().equals(s.me.uuid()) ? r.p2() : r.p1();
            JsonObject h = new JsonObject();
            h.addProperty("opponent", other.name());
            h.addProperty("result", r.winner() == null ? "D" : r.winner().equals(s.me.uuid()) ? "W" : "L");
            h.addProperty("at", r.endedAt());
            h.addProperty("format", r.format());
            h.addProperty("turns", r.turns());
            history.add(h);
        }
        o.add("history", history);

        Friends f = s.friends;
        JsonArray list = new JsonArray();
        for (Friends.Friend fr : f.friends()) {
            JsonObject e = new JsonObject();
            e.addProperty("uuid", fr.uuid().toString());
            e.addProperty("name", fr.name());
            e.addProperty("online", f.online(fr.uuid()));
            Friends.Invite i = f.invite(fr.uuid());
            if (i != null) {
                JsonObject inv = new JsonObject();
                inv.addProperty("incoming", i.incoming);
                inv.addProperty("ready", i.ready());
                inv.addProperty("format", i.format());
                e.add("invite", inv);
            }
            list.add(e);
        }
        o.add("friends", list);
        JsonArray reqs = new JsonArray();
        f.requests().forEach((uuid, name) -> {
            JsonObject e = new JsonObject();
            e.addProperty("uuid", uuid.toString());
            e.addProperty("name", name);
            reqs.add(e);
        });
        o.add("requests", reqs);
        o.addProperty("friendsChecked", f.checked());
        o.addProperty("friendStatus", f.status());
        o.addProperty("friendStatusError", f.statusError());
        NetMatch fm = f.match();
        if (fm != null) {
            JsonObject e = new JsonObject();
            e.addProperty("stage", fm.stage().name());
            if (fm.peer() != null) e.addProperty("peer", fm.peer().name());
            if (fm.failure() != null) e.addProperty("failure", fm.failure());
            o.add("friendMatch", e);
        }
        return o;
    }

    /**
     * Signs with the account key on the player's computer: sends the bytes to the client and waits (up to
     * 30 seconds) for the signature. Only Battle Nexus texts are sent, and the client checks that again.
     */
    public static final class RemoteSigner implements LocalIdentity.Signer {
        private final MinecraftServer server;
        private final UUID playerId;
        private final AtomicInteger next = new AtomicInteger();
        private final Map<Integer, CompletableFuture<byte[]>> waiting = new ConcurrentHashMap<>();

        public RemoteSigner(MinecraftServer server, UUID playerId) {
            this.server = server;
            this.playerId = playerId;
        }

        @Override
        public CompletableFuture<byte[]> sign(byte[] data) {
            if (!LocalIdentity.signable(data)) return CompletableFuture.failedFuture(new IllegalArgumentException("not a Battle Nexus text"));
            int id = next.incrementAndGet();
            CompletableFuture<byte[]> f = new CompletableFuture<>();
            waiting.put(id, f);
            f.orTimeout(30, TimeUnit.SECONDS).whenComplete((v, e) -> waiting.remove(id));
            server.execute(() -> {
                ServerPlayer p = server.getPlayerList().getPlayer(playerId);
                if (p == null || !ServerPlayNetworking.canSend(p, NexusPayloads.P2PSignRequest.TYPE)) {
                    f.completeExceptionally(new IllegalStateException("the player's game isn't there to sign"));
                } else {
                    ServerPlayNetworking.send(p, new NexusPayloads.P2PSignRequest(id, data));
                }
            });
            return f;
        }

        /** Server thread: so whatever waits on the signature carries on there, as the match code expects. */
        void answer(int id, byte[] signature, String error) {
            CompletableFuture<byte[]> f = waiting.remove(id);
            if (f == null) return;
            if (signature.length == 0) f.completeExceptionally(new IllegalStateException(error.isEmpty() ? "refused" : error));
            else f.complete(signature);
        }

        void failAll(String reason) {
            for (CompletableFuture<byte[]> f : List.copyOf(waiting.values())) f.completeExceptionally(new IllegalStateException(reason));
            waiting.clear();
        }

        static String b64(byte[] b) { return Base64.getEncoder().encodeToString(b); }
    }

    /** For tests: the sessions' list as a mutable copy. */
    static List<Session> all() { return new ArrayList<>(SESSIONS.values()); }
}

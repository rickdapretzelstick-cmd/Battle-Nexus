package com.battlenexus.fabric.p2p;

import com.battlenexus.core.crypto.Ed25519;
import com.battlenexus.core.dht.DhtClient;
import com.battlenexus.core.dht.FriendKeys;
import com.battlenexus.core.dht.Relays;
import com.battlenexus.core.dht.Rendezvous;
import com.battlenexus.core.identity.AccountBinding;
import com.battlenexus.core.identity.LocalIdentity;
import com.battlenexus.core.identity.MojangTrust;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.net.PeerConnection;
import com.battlenexus.core.net.PeerMux;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.lockstep.LockstepService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Friends with nothing hosted: who's online, and invites, over the DHT ({@link FriendKeys}).
 *
 * <p>Every few seconds this game announces itself under its account's presence key and looks up each
 * friend's. To invite a friend it announces itself under the friend's inbox key and connects to the
 * address the friend's presence gave; the friend's game sees the inbox entry and connects back (both use
 * the same id, so the hole punch meets). Both prove their Minecraft accounts on that connection before
 * the invite is shown, and only invites from accounts on the list are shown at all. On Accept both games
 * start the same {@link NetMatch}. Friend battles are casual: their result is not published.
 */
public final class Friends {
    public record Friend(UUID uuid, String name) {}

    /** Timing. {@link #DEFAULT} for real use; tests shorten it. */
    public record Settings(Duration lookup, long cycleMs, PeerConnection.Options inviteOptions, long answerMs,
                           PeerConnection.Options matchOptions) {
        public static final Settings DEFAULT = new Settings(Duration.ofSeconds(5), 4000,
                new PeerConnection.Options(3000, 60_000, 1000, 4000, 20_000), 120_000, PeerConnection.Options.DEFAULT);
    }

    /** An invite, either way, from the first connection attempt until it's answered. */
    public static final class Invite {
        public final boolean incoming;
        final String inviteId;
        final InetSocketAddress address;
        final long started = System.currentTimeMillis();
        final List<JsonObject> held = new ArrayList<>();
        volatile UUID friend;
        volatile String name;
        volatile String format = "";
        volatile String nonce;
        volatile boolean bound, answered;
        InetSocketAddress relay;
        PeerConnection conn;
        AccountBinding binding;

        Invite(boolean incoming, UUID friend, String name, InetSocketAddress address, InetSocketAddress self) {
            this.incoming = incoming;
            this.friend = friend;
            this.name = name;
            this.address = address;
            this.inviteId = FriendKeys.inviteId(self, address);
        }

        public UUID friend() { return friend; }
        public String name() { return name; }
        /** "SINGLES/LEVEL_50" once known. */
        public String format() { return format; }
        /** Shown to the player: accounts proven and the format known. */
        public boolean ready() { return bound && !format.isEmpty(); }
    }

    private final MinecraftServer server;
    private final NexusNode node;
    private final LocalIdentity me;
    private final UUID playerId;
    private final String installB64;
    private final MojangTrust trust;
    private final java.util.function.Consumer<List<Friend>> onChange;
    private final Settings settings;

    private final List<Friend> friends = new CopyOnWriteArrayList<>();
    private final Map<UUID, InetSocketAddress> online = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastSeen = new ConcurrentHashMap<>();
    /** By friend: ready incoming invites and every outgoing one. */
    private final Map<UUID, Invite> invites = new ConcurrentHashMap<>();
    /** Incoming connections whose account isn't proven yet. */
    private final List<Invite> pending = new CopyOnWriteArrayList<>();
    private final Map<InetSocketAddress, Long> handled = new ConcurrentHashMap<>();
    private volatile NetMatch match;
    private volatile UUID matchFriend;
    private volatile String status = "";
    private volatile boolean statusError;
    private volatile boolean checkedOnce;
    private ScheduledFuture<?> loop;

    /**
     * @param playerId the player's id on this server (the account's, except on offline-mode servers)
     * @param saved    the list kept on the player's computer
     * @param onChange gets the list after every change, to keep there
     */
    public Friends(MinecraftServer server, NexusNode node, LocalIdentity me, UUID playerId, java.security.KeyPair install,
                   MojangTrust trust, List<Friend> saved, java.util.function.Consumer<List<Friend>> onChange, Settings settings) {
        this.server = server;
        this.node = node;
        this.me = me;
        this.playerId = playerId;
        this.installB64 = Ed25519.encodePublic(install.getPublic());
        this.trust = trust;
        this.onChange = onChange;
        this.settings = settings;
        friends.addAll(saved);
    }

    /** The list as JSON ([{uuid, name}]). */
    public static JsonArray toJson(List<Friend> list) {
        JsonArray a = new JsonArray();
        for (Friend f : list) {
            JsonObject o = new JsonObject();
            o.addProperty("uuid", f.uuid().toString());
            o.addProperty("name", f.name());
            a.add(o);
        }
        return a;
    }

    public static List<Friend> fromJson(JsonArray a) {
        List<Friend> out = new ArrayList<>();
        for (var e : a) {
            try {
                JsonObject o = e.getAsJsonObject();
                String name = o.get("name").getAsString();
                if (name.length() <= 16) out.add(new Friend(UUID.fromString(o.get("uuid").getAsString()), name));
            } catch (RuntimeException ignored) {
            }
            if (out.size() >= 200) break;
        }
        return out;
    }

    private void save() {
        onChange.accept(friends());
    }

    // ---- state, for the screen ----

    public UUID account() { return me.uuid(); }
    public List<Friend> friends() { return List.copyOf(friends); }
    public boolean online(UUID friend) { return online.containsKey(friend); }
    /** False until the first round of lookups finished. */
    public boolean checked() { return checkedOnce; }
    public Invite invite(UUID friend) { return invites.get(friend); }
    public NetMatch match() { return match; }
    public UUID matchFriend() { return matchFriend; }
    public String status() { return status; }
    public boolean statusError() { return statusError; }

    // ---- the list ----

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    /** Adds a friend by Minecraft name (looked up with Mojang). Completes with why not, or null. */
    public CompletableFuture<String> addByName(String name) {
        String n = name.trim();
        if (!n.matches("[A-Za-z0-9_]{1,16}")) return CompletableFuture.completedFuture("That isn't a Minecraft name.");
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.mojang.com/users/profiles/minecraft/" + n))
                .timeout(Duration.ofSeconds(10)).GET().build();
        return HTTP.sendAsync(req, HttpResponse.BodyHandlers.ofString()).handle((res, err) -> {
            if (err != null) return "Couldn't reach Mojang to look the name up.";
            if (res.statusCode() == 404 || res.statusCode() == 204 || res.body().isBlank()) return "No Minecraft account is called " + n + ".";
            if (res.statusCode() != 200) return "Mojang's name lookup answered " + res.statusCode() + ".";
            try {
                JsonObject o = JsonParser.parseString(res.body()).getAsJsonObject();
                String hex = o.get("id").getAsString();
                UUID uuid = UUID.fromString(hex.replaceFirst("(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})", "$1-$2-$3-$4-$5"));
                return add(uuid, o.get("name").getAsString());
            } catch (RuntimeException e) {
                return "Mojang's answer couldn't be read.";
            }
        });
    }

    /** Adds a friend whose account id is known. Why not, or null. */
    public String add(UUID uuid, String name) {
        if (uuid.equals(me.uuid())) return "That's you.";
        for (Friend f : friends) if (f.uuid().equals(uuid)) return name + " is already on your list.";
        friends.add(new Friend(uuid, name));
        save();
        node.work.execute(this::cycleSafely);
        return null;
    }

    public void remove(UUID uuid) {
        friends.removeIf(f -> f.uuid().equals(uuid));
        online.remove(uuid);
        Invite i = invites.remove(uuid);
        if (i != null) close(i, "removed from friends");
        save();
    }

    private boolean isFriend(UUID uuid) {
        for (Friend f : friends) if (f.uuid().equals(uuid)) return true;
        return false;
    }

    // ---- presence and inbox ----

    public synchronized void start() {
        if (loop == null) loop = node.work.scheduleWithFixedDelay(this::cycleSafely, 0, settings.cycleMs(), TimeUnit.MILLISECONDS);
    }

    public synchronized void stop() {
        if (loop != null) loop.cancel(false);
        loop = null;
        for (Invite i : invites.values()) close(i, "the game closed");
        for (Invite i : pending) close(i, "the game closed");
        invites.clear();
        pending.clear();
        NetMatch m = match;
        if (m != null) m.cancel("the game closed");
    }

    private void cycleSafely() {
        try {
            cycle();
        } catch (Throwable t) {
            BattleNexusMod.LOG.warn("[Battle Nexus] friends check failed: {}", t.toString());
        }
    }

    private synchronized void cycle() {
        DhtClient dht = node.dht;
        long now = System.currentTimeMillis();
        long window = Rendezvous.window(now);
        dht.announce(FriendKeys.presence(me.uuid(), window), settings.lookup());
        InetSocketAddress self = dht.externalAddress();

        for (Friend f : friends) {
            InetSocketAddress at = null;
            for (InetSocketAddress a : dht.getPeers(FriendKeys.presence(f.uuid(), window), settings.lookup()).peers()) {
                if (!dht.isSelf(a) && !a.equals(self)) at = a;
            }
            if (at != null) {
                online.put(f.uuid(), at);
                lastSeen.put(f.uuid(), now);
            } else if (now - lastSeen.getOrDefault(f.uuid(), 0L) > 3 * settings.cycleMs() + settings.lookup().toMillis() * 2) {
                online.remove(f.uuid()); // missed a few rounds in a row: gone
            }
        }
        checkedOnce = true;

        // Keep outgoing invites findable until they're answered; drop the unanswered ones.
        for (Invite i : List.copyOf(invites.values())) {
            if (!i.answered && now - i.started > settings.answerMs()) {
                close(i, "no answer");
                invites.remove(i.friend);
                if (!i.incoming) say(i.name + " didn't answer the invite.", false);
            } else if (!i.incoming && !i.bound) {
                dht.announce(FriendKeys.inbox(i.friend, window), settings.lookup());
            }
        }
        pending.removeIf(i -> now - i.started > settings.inviteOptions().connectTimeoutMs() + 10_000 && close(i, "timed out"));

        // Someone invites us: connect back. Who it is shows once their account is proven.
        if (self == null) return;
        handled.values().removeIf(until -> until < now);
        for (InetSocketAddress a : dht.getPeers(FriendKeys.inbox(me.uuid(), window), settings.lookup()).peers()) {
            if (dht.isSelf(a) || a.equals(self) || handled.containsKey(a) || hasInviteAt(a)) continue;
            handled.put(a, now + settings.answerMs());
            Invite i = new Invite(true, null, "?", a, self);
            pending.add(i);
            connect(i, self);
        }
    }

    private boolean hasInviteAt(InetSocketAddress a) {
        for (Invite i : invites.values()) if (i.address.equals(a)) return true;
        for (Invite i : pending) if (i.address.equals(a)) return true;
        return false;
    }

    // ---- inviting ----

    /** Invites an online friend. Any thread. Why not, or null. */
    public String invite(UUID friend, MatchRules.GameType type, MatchRules.LevelRule levels) {
        InetSocketAddress at = online.get(friend);
        InetSocketAddress self = node.dht.externalAddress();
        if (!isFriend(friend)) return "Not on your friends list.";
        if (at == null) return "They're not online.";
        if (self == null) return "Still finding your public address: try again in a few seconds.";
        if (match != null && match.stage() != NetMatch.Stage.DONE && match.stage() != NetMatch.Stage.FAILED) return "You're already in a battle.";
        Invite old = invites.get(friend);
        if (old != null) return old.incoming ? "They already invited you: press Accept." : "Already invited.";
        String name = friends.stream().filter(f -> f.uuid().equals(friend)).map(Friend::name).findFirst().orElse("?");
        Invite i = new Invite(false, friend, name, at, self);
        i.format = type.name() + "/" + levels.name();
        i.nonce = UUID.randomUUID().toString();
        invites.put(friend, i);
        say("Inviting " + name + "…", false);
        node.work.execute(() -> {
            try {
                node.dht.announce(FriendKeys.inbox(friend, Rendezvous.window(System.currentTimeMillis())), settings.lookup());
                connect(i, self);
            } catch (Throwable t) {
                invites.remove(friend);
                say("Couldn't send the invite: " + t.getMessage(), true);
            }
        });
        return null;
    }

    /** Takes back an invite we sent. */
    public void cancel(UUID friend) {
        Invite i = invites.get(friend);
        if (i == null || i.incoming) return;
        invites.remove(friend);
        send(i, "friend-cancel");
        close(i, "invite taken back");
        say("Invite to " + i.name + " taken back.", false);
    }

    public String accept(UUID friend) {
        Invite i = invites.get(friend);
        if (i == null || !i.incoming || !i.ready()) return "There's no invite from them.";
        if (match != null && match.stage() != NetMatch.Stage.DONE && match.stage() != NetMatch.Stage.FAILED) return "You're already in a battle.";
        String why = onServer(() -> {
            ServerPlayer p = server.getPlayerList().getPlayer(playerId);
            return p == null ? "You're not in the world." : LockstepService.problem(p, MatchRules.GameType.valueOf(i.format.split("/")[0]));
        });
        if (why != null) return why;
        send(i, "friend-accept");
        startMatch(i);
        return null;
    }

    public void decline(UUID friend) {
        Invite i = invites.remove(friend);
        if (i == null || !i.incoming) return;
        send(i, "friend-decline");
        close(i, "declined");
    }

    private void connect(Invite i, InetSocketAddress self) {
        i.relay = Relays.choose(i.inviteId, Relays.find(node.dht, settings.lookup()), List.of(self, i.address));
        synchronized (i) {
            i.conn = node.mux.connect(PeerMux.pairId(i.inviteId), node.route(i.address), i.relay, settings.inviteOptions(), new InviteListener(i));
        }
    }

    private final class InviteListener implements PeerConnection.Listener, AccountBinding.Listener {
        private final Invite i;

        InviteListener(Invite i) { this.i = i; }

        @Override
        public void onOpen(PeerConnection.Path path) {
            synchronized (i) {
                i.binding = new AccountBinding(me, i.incoming ? null : i.friend, i.conn.sessionTranscript(), trust, i.conn::send, this,
                        System::currentTimeMillis);
                i.binding.start();
                for (JsonObject h : i.held) i.binding.receive(h);
                i.held.clear();
            }
        }

        @Override
        public void onMessage(String message) {
            JsonObject o;
            try {
                o = JsonParser.parseString(message).getAsJsonObject();
            } catch (RuntimeException e) {
                return;
            }
            String t = o.has("t") ? o.get("t").getAsString() : "";
            synchronized (i) {
                if (AccountBinding.handles(t)) {
                    if (i.binding == null) i.held.add(o); else i.binding.receive(o);
                    return;
                }
            }
            if (!i.bound) return; // nothing counts before both accounts are proven
            switch (t) {
                case "friend-invite" -> {
                    if (!i.incoming || !o.has("format") || !o.has("nonce")) return;
                    String f = o.get("format").getAsString();
                    if (!f.matches("(SINGLES|DOUBLES)/(AS_IS|LEVEL_50|LEVEL_100)")) return;
                    i.format = f;
                    i.nonce = o.get("nonce").getAsString();
                    pending.remove(i);
                    Invite old = invites.put(i.friend, i);
                    if (old != null && old != i) close(old, "replaced");
                    tell(Component.literal("[Battle Nexus] " + i.name + " invites you to a battle (" + pretty(f) + "). Press N, Play tab, to answer.")
                            .withStyle(ChatFormatting.AQUA));
                }
                case "friend-accept" -> {
                    if (!i.incoming && invites.get(i.friend) == i) startMatch(i);
                }
                case "friend-decline", "friend-cancel" -> {
                    if (invites.remove(i.friend, i)) {
                        say(i.name + (t.equals("friend-decline") ? " declined your invite." : " took the invite back."), false);
                    }
                    close(i, "answered");
                }
                default -> { }
            }
        }

        @Override
        public void onClosed(String reason, boolean byPeer) {
            pending.remove(i);
            if (!i.answered && i.friend != null && invites.remove(i.friend, i) && !i.incoming) {
                say("The invite to " + i.name + " ended: " + reason, true);
            }
        }

        @Override
        public void onBound(AccountBinding.PeerIdentity peer) {
            if (i.incoming && !isFriend(peer.uuid())) {
                close(i, "not on their friends list");
                pending.remove(i);
                return;
            }
            i.friend = peer.uuid();
            i.name = peer.name();
            i.bound = true;
            if (!i.incoming) {
                JsonObject o = new JsonObject();
                o.addProperty("t", "friend-invite");
                o.addProperty("format", i.format);
                o.addProperty("nonce", i.nonce);
                i.conn.send(o.toString());
                say("Waiting for " + i.name + " to accept…", false);
            }
        }

        @Override
        public void onFailed(String reason, boolean byPeer) {
            pending.remove(i);
            if (!i.incoming && invites.remove(i.friend, i)) say("Couldn't invite " + i.name + ": " + reason, true);
            close(i, reason);
        }
    }

    private void startMatch(Invite i) {
        i.answered = true;
        invites.remove(i.friend, i);
        String[] f = i.format.split("/");
        MatchRules.GameType type = MatchRules.GameType.valueOf(f[0]);
        MatchRules.LevelRule levels = MatchRules.LevelRule.valueOf(f[1]);
        UUID matchId = FriendKeys.matchId(i.inviteId, i.nonce);
        matchFriend = i.friend;
        say("Starting the battle with " + i.name + "…", false);
        // Let the answer arrive before hanging up the invite connection.
        node.work.schedule(() -> close(i, "starting the battle"), 2, TimeUnit.SECONDS);
        server.execute(() -> {
            ServerPlayer p = server.getPlayerList().getPlayer(playerId);
            if (p == null) {
                say("You left the world.", true);
                return;
            }
            String problem = LockstepService.problem(p, type);
            if (problem != null) {
                say(problem, true);
                return;
            }
            match = NetMatch.start(server, p, matchId, i.friend, type, levels, me, installB64, trust, node.mux, node.route(i.address), i.relay,
                    settings.matchOptions(), r -> { });
            BattleNexusMod.LOG.info("[Battle Nexus] friend battle with {} ({}) starting, match {}", i.name, i.friend, matchId);
        });
    }

    // ---- helpers ----

    private void send(Invite i, String type) {
        PeerConnection c = i.conn;
        if (c == null || !i.bound) return;
        JsonObject o = new JsonObject();
        o.addProperty("t", type);
        c.send(o.toString());
    }

    private boolean close(Invite i, String reason) {
        i.answered = i.answered || reason.equals("starting the battle");
        PeerConnection c = i.conn;
        if (c != null) c.close(reason);
        return true;
    }

    private void say(String text, boolean error) {
        status = text;
        statusError = error;
    }

    static String pretty(String format) {
        StringBuilder b = new StringBuilder();
        for (String part : format.split("[/_]")) {
            if (part.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            b.append(part.charAt(0)).append(part.substring(1).toLowerCase());
        }
        return b.toString();
    }

    private <T> T onServer(java.util.function.Supplier<T> task) {
        if (server.isSameThread()) return task.get();
        return CompletableFuture.supplyAsync(task, server).join();
    }

    private void tell(Component message) {
        server.execute(() -> {
            ServerPlayer p = server.getPlayerList().getPlayer(playerId);
            if (p != null) p.sendSystemMessage(message);
        });
    }
}

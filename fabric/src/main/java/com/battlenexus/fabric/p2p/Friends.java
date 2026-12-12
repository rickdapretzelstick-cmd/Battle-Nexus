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
        /** Flips to true when both of us invited at once and theirs stands (see "friend-invite"). */
        public volatile boolean incoming;
        final String inviteId;
        final InetSocketAddress address;
        volatile long started = System.currentTimeMillis();
        /** When both accounts were proven (0 before). */
        volatile long boundAt;
        final List<JsonObject> held = new ArrayList<>();
        volatile UUID friend;
        volatile String name;
        volatile String format = "";
        volatile String nonce;
        volatile boolean bound, answered;
        /** Only a friend request ("add me back"), not a battle invite. */
        /** A friend request's connection. Cleared when their invite arrives over it instead (see "friend-invite"). */
        volatile boolean request;
        /** Incoming from an account that isn't on our list: only a friend request can come of it. */
        volatile boolean stranger;
        InetSocketAddress relay;
        /**
         * Over brokers, each invite or friend request has its own tag, sent in its knock: its connection is
         * apart from any other between the same two players (a finished friend request, a crossed invite).
         * Empty over the DHT, where a knock can't carry one.
         */
        volatile String tag = "";
        PeerConnection conn;
        AccountBinding binding;

        Invite(boolean incoming, UUID friend, String name, InetSocketAddress address, InetSocketAddress self) {
            this(incoming, friend, name, address, self, false);
        }

        Invite(boolean incoming, UUID friend, String name, InetSocketAddress address, InetSocketAddress self, boolean request) {
            this.incoming = incoming;
            this.request = request;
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
    private final Map<String, Long> handled = new ConcurrentHashMap<>();
    /** Friend requests to us, by account: name. */
    private final Map<UUID, String> requests = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> ignored = ConcurrentHashMap.newKeySet();
    /** Our friend requests on their way, by friend; and who has had one this session. */
    private final Map<UUID, Invite> requesting = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> requested = ConcurrentHashMap.newKeySet();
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
    /** Accounts asking to be friends (they added us; we haven't added them): account to name. */
    public Map<UUID, String> requests() { return Map.copyOf(requests); }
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

    /** Adds the account that sent us a friend request. Why not, or null. */
    public String acceptRequest(UUID uuid) {
        String name = requests.remove(uuid);
        if (name == null) return "There's no friend request from them.";
        String why = add(uuid, name);
        if (why == null) say(name + " is now on your friends list.", false);
        return why;
    }

    /** Hides a friend request until the game restarts. */
    public void ignoreRequest(UUID uuid) {
        requests.remove(uuid);
        ignored.add(uuid);
    }

    public void remove(UUID uuid) {
        friends.removeIf(f -> f.uuid().equals(uuid));
        online.remove(uuid);
        Invite i = invites.remove(uuid);
        if (i != null) close(i, "removed from friends");
        save();
    }

    // ---- live presence and inbox over the brokers ----
    // DHT entries outlive the game that made them by many minutes, so a friend who left still looked
    // online and old inbox entries were answered. With brokers up, a game says "I'm here" on its own topic
    // every two seconds and a friend is online while that keeps coming; an invite is a note on the friend's
    // inbox topic, repeated until they connect. The DHT is used only when no broker can be reached.
    private static final long LIVE_MS = 8_000, HERE_EVERY_MS = 2_000;
    private final Map<UUID, Long> heardAt = new ConcurrentHashMap<>();
    private final Map<UUID, InetSocketAddress> heardFrom = new ConcurrentHashMap<>();
    private record Knock(InetSocketAddress from, String tag, long at) { }
    private final Map<String, Knock> inbox = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> listeningTo = ConcurrentHashMap.newKeySet();
    private final java.util.function.Consumer<byte[]> onInbox = b -> {
        InetSocketAddress a = parseAddress(b);
        if (a == null) return;
        String tag = parseTag(b);
        inbox.put(a + "|" + tag, new Knock(a, tag, System.currentTimeMillis()));
    };

    private static String parseTag(byte[] payload) {
        try {
            JsonObject o = JsonParser.parseString(new String(payload, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            String t = o.has("k") ? o.get("k").getAsString() : "";
            return t.matches("[0-9a-f]{0,32}") ? t : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String newTag() {
        return java.util.HexFormat.of().formatHex(randomBytes());
    }

    private static byte[] randomBytes() {
        byte[] b = new byte[8];
        new java.security.SecureRandom().nextBytes(b);
        return b;
    }
    private boolean inboxListening;
    private long liveSince;
    private long lastHere;
    /** Tests: keeps a test's broker topics apart from real players'. */
    public volatile String topicSalt = "";

    private String topic(String kind, UUID who) {
        return "battle-nexus/v1/" + kind + "/" + java.util.HexFormat.of().formatHex(Rendezvous.sha1(topicSalt + "|" + kind + "|" + who)).substring(0, 24);
    }

    private static InetSocketAddress parseAddress(byte[] payload) {
        try {
            JsonObject o = JsonParser.parseString(new String(payload, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            return new InetSocketAddress(java.net.InetAddress.getByName(o.get("ip").getAsString()), o.get("port").getAsInt());
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] addressNote(InetSocketAddress self) {
        JsonObject o = new JsonObject();
        o.addProperty("ip", self.getAddress().getHostAddress());
        o.addProperty("port", self.getPort());
        return o.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private boolean live() { return node.bus != null && node.bus.connected(); }

    /** Makes an invite (or friend request) to {@code friend} findable: an inbox note, or a DHT inbox entry. */
    private void knock(UUID friend, InetSocketAddress self, long window, String tag) {
        if (live()) {
            byte[] note = addressNote(self);
            JsonObject o = JsonParser.parseString(new String(note, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            o.addProperty("k", tag);
            node.bus.publish(topic("inbox", friend), o.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        else node.dht.announce(FriendKeys.inbox(friend, window), settings.lookup());
    }

    private void listenLive() {
        if (!inboxListening) {
            inboxListening = true;
            node.bus.subscribe(topic("inbox", me.uuid()), onInbox);
        }
        for (Friend f : friends) {
            if (!listeningTo.add(f.uuid())) continue;
            UUID u = f.uuid();
            node.bus.subscribe(topic("here", u), b -> {
                InetSocketAddress a = parseAddress(b);
                if (a == null) return;
                heardAt.put(u, System.currentTimeMillis());
                heardFrom.put(u, a);
            });
        }
    }

    private boolean isFriend(UUID uuid) {
        for (Friend f : friends) if (f.uuid().equals(uuid)) return true;
        return false;
    }

    // ---- presence and inbox ----

    public synchronized void start() {
        long every = node.bus != null ? Math.min(settings.cycleMs(), 1000) : settings.cycleMs();
        if (loop == null) loop = node.work.scheduleWithFixedDelay(this::cycleSafely, 0, every, TimeUnit.MILLISECONDS);
    }

    public synchronized void stop() {
        if (loop != null) loop.cancel(false);
        loop = null;
        for (Invite i : invites.values()) close(i, "the game closed");
        for (Invite i : pending) close(i, "the game closed");
        for (Invite i : requesting.values()) close(i, "the game closed");
        requesting.clear();
        invites.clear();
        pending.clear();
        NetMatch m = match;
        if (m != null) m.cancel("the game closed");
    }

    private void cycleSafely() {
        try {
            cycle();
        } catch (Throwable t) {
            BattleNexusMod.LOG.warn("[Battle Nexus] friends check failed", t);
        }
    }

    private synchronized void cycle() {
        DhtClient dht = node.dht;
        long now = System.currentTimeMillis();
        long window = Rendezvous.window(now);
        boolean live = live();
        if (!live) dht.announce(FriendKeys.presence(me.uuid(), window), settings.lookup());
        InetSocketAddress self = node.identity();

        if (live) {
            listenLive();
            if (self != null && now - lastHere >= HERE_EVERY_MS) {
                lastHere = now;
                node.bus.publish(topic("here", me.uuid()), addressNote(self));
            }
            for (Friend f : friends) {
                Long t = heardAt.get(f.uuid());
                InetSocketAddress a = heardFrom.get(f.uuid());
                if (t != null && now - t < LIVE_MS && a != null && !a.equals(self)) online.put(f.uuid(), a);
                else online.remove(f.uuid());
            }
            // Listening needs a moment before "offline" means anything.
            if (liveSince == 0) liveSince = now;
            if (now - liveSince >= LIVE_MS || online.size() == friends.size()) checkedOnce = true;
        } else {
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
        }

        // A friend request to each friend who's online, once per session: if they haven't added us yet,
        // their game shows it so they can add us back.
        if (self != null) {
            for (Friend f : friends) {
                InetSocketAddress at = online.get(f.uuid());
                if (at == null || requested.contains(f.uuid()) || invites.containsKey(f.uuid()) || hasAnyInviteAt(at)) continue;
                requested.add(f.uuid());
                Invite r = new Invite(false, f.uuid(), f.name(), at, self, true);
                if (live) r.tag = newTag();
                requesting.put(f.uuid(), r);
                connect(r, self);
            }
        }
        for (Invite r : List.copyOf(requesting.values())) {
            if (now - r.started > settings.answerMs()) {
                close(r, "no answer");
                requesting.remove(r.friend, r);
            } else if (!r.bound && self != null) {
                knock(r.friend, self, window, r.tag);
            }
        }

        // Keep outgoing invites findable until they're answered; drop the unanswered ones.
        for (Invite i : List.copyOf(invites.values())) {
            if (!i.answered && now - i.started > settings.answerMs()) {
                close(i, "no answer");
                invites.remove(i.friend);
                if (!i.incoming) say(i.name + " didn't answer the invite.", false);
            } else if (!i.incoming && !i.bound && self != null) {
                knock(i.friend, self, window, i.tag);
            }
        }
        // Close outside the list walk: closing calls back into onClosed, which removes from this list.
        for (Invite i : List.copyOf(pending)) {
            if (now - i.started > settings.inviteOptions().connectTimeoutMs() + 10_000) {
                pending.remove(i);
                close(i, "timed out");
            }
        }

        // Someone invites us: connect back. Who it is shows once their account is proven.
        if (self == null) return;
        handled.values().removeIf(until -> until < now);
        List<Knock> knocking = new ArrayList<>();
        if (live) {
            inbox.values().removeIf(k -> now - k.at() > LIVE_MS);
            knocking.addAll(inbox.values());
        } else {
            for (InetSocketAddress a : dht.getPeers(FriendKeys.inbox(me.uuid(), window), settings.lookup()).peers()) knocking.add(new Knock(a, "", now));
        }
        for (Knock k : knocking) {
            InetSocketAddress a = k.from();
            String key = a + "|" + k.tag();
            if (dht.isSelf(a) || a.equals(self) || handled.containsKey(key) || hasInviteAt(a, k.tag())) continue;
            handled.put(key, now + settings.answerMs());
            Invite i = new Invite(true, null, "?", a, self);
            i.tag = k.tag();
            try {
                connect(i, self);
                pending.add(i);
            } catch (IllegalStateException busy) {
                // The last connection with them is still closing: answer on a later round.
                handled.remove(key);
            }
        }
    }

    /** A connection with this player for this tag already exists. */
    private boolean hasInviteAt(InetSocketAddress a, String tag) {
        for (Invite i : invites.values()) if (i.address.equals(a) && i.tag.equals(tag)) return true;
        for (Invite i : pending) if (i.address.equals(a) && i.tag.equals(tag)) return true;
        for (Invite i : requesting.values()) if (i.address.equals(a) && i.tag.equals(tag)) return true;
        return false;
    }

    private boolean hasAnyInviteAt(InetSocketAddress a) {
        for (Invite i : invites.values()) if (i.address.equals(a)) return true;
        for (Invite i : pending) if (i.address.equals(a)) return true;
        for (Invite i : requesting.values()) if (i.address.equals(a)) return true;
        return false;
    }

    // ---- inviting ----

    /** Invites an online friend. Any thread. Why not, or null. */
    public String invite(UUID friend, MatchRules.GameType type, MatchRules.LevelRule levels) {
        InetSocketAddress at = online.get(friend);
        InetSocketAddress self = node.identity();
        if (!isFriend(friend)) return "Not on your friends list.";
        if (at == null) return "They're not online.";
        if (self == null) return "Still finding your public address: try again in a few seconds.";
        if (match != null && match.stage() != NetMatch.Stage.DONE && match.stage() != NetMatch.Stage.FAILED) return "You're already in a battle.";
        Invite old = invites.get(friend);
        if (old != null) return old.incoming ? "They already invited you: press Accept." : "Already invited.";
        long now = System.currentTimeMillis();
        Invite idle = null;
        for (Invite p : List.copyOf(pending)) {
            if (!p.address.equals(at) || p.request || !p.format.isEmpty()) continue;
            if (p.bound && !p.stranger && now - p.boundAt < INVITE_FOLLOWS_MS) {
                // Their invite is on its way (accounts proven a moment ago, the invite itself not here yet).
                return "They're inviting you right now: their invite shows in a moment.";
            }
            // Over the DHT a knock can't carry a tag, so every connection between the two of us shares one id,
            // and both games answer each other's old knocks (a finished friend request) for a while. Such a
            // connection carries nothing, but a new one for the invite would collide with it ("already
            // connected for this pair") and the invite would be lost. Send the invite over it instead, or,
            // if it isn't open yet, drop it to make room.
            if (p.bound && !p.stranger && p.tag.isEmpty() && idle == null) idle = p;
            else if (p.tag.isEmpty()) {
                pending.remove(p);
                close(p, "replaced by an invite");
            }
        }
        if (idle != null && idle.conn != null) {
            String name = friends.stream().filter(f -> f.uuid().equals(friend)).map(Friend::name).findFirst().orElse(idle.name);
            pending.remove(idle);
            idle.incoming = false;
            idle.name = name;
            idle.format = type.name() + "/" + levels.name();
            idle.nonce = UUID.randomUUID().toString();
            idle.started = now;
            invites.put(friend, idle);
            Invite req = requesting.remove(friend);
            if (req != null && req != idle) close(req, "an invite replaces the friend request");
            JsonObject o = new JsonObject();
            o.addProperty("t", "friend-invite");
            o.addProperty("format", idle.format);
            o.addProperty("nonce", idle.nonce);
            idle.conn.send(o.toString());
            say("Inviting " + name + "…", false);
            say("Waiting for " + name + " to accept…", false);
            return null;
        }
        Invite req = requesting.remove(friend);
        if (req != null) close(req, "an invite replaces the friend request"); // one connection per pair
        String name = friends.stream().filter(f -> f.uuid().equals(friend)).map(Friend::name).findFirst().orElse("?");
        Invite i = new Invite(false, friend, name, at, self);
        if (live()) i.tag = newTag();
        i.format = type.name() + "/" + levels.name();
        i.nonce = UUID.randomUUID().toString();
        invites.put(friend, i);
        say("Inviting " + name + "…", false);
        node.work.execute(() -> {
            try {
                knock(friend, self, Rendezvous.window(System.currentTimeMillis()), i.tag);
            } catch (Throwable t) {
                invites.remove(friend, i);
                say("Couldn't send the invite: " + t.getMessage(), true);
                return;
            }
            connectWhenFree(i, self, System.currentTimeMillis() + CONNECT_FREE_MS);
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

    /** How soon after both accounts are proven an inviter's invite message arrives (well under this). */
    private static final long INVITE_FOLLOWS_MS = 1500;

    /**
     * Connects, waiting up to {@link #CONNECT_FREE_MS} for an older connection with the same id (one still
     * closing: a friend request, an invite just taken back) to finish closing, instead of failing at once.
     */
    private void connectWhenFree(Invite i, InetSocketAddress self, long until) {
        if (invites.get(i.friend) != i) return; // taken back meanwhile
        try {
            connect(i, self);
        } catch (IllegalStateException busy) {
            if (System.currentTimeMillis() < until) {
                node.work.schedule(() -> connectWhenFree(i, self, until), 250, TimeUnit.MILLISECONDS);
            } else {
                invites.remove(i.friend, i);
                say("Couldn't send the invite: the last connection with " + i.name + " is still closing. Try again.", true);
            }
        } catch (Throwable t) {
            invites.remove(i.friend, i);
            say("Couldn't send the invite: " + t.getMessage(), true);
        }
    }

    private static final long CONNECT_FREE_MS = 8000;

    private void connect(Invite i, InetSocketAddress self) {
        i.relay = node.viaBrokers() ? null : Relays.choose(i.inviteId, Relays.find(node.dht, settings.lookup()), List.of(self, i.address));
        synchronized (i) {
            i.conn = node.matchMux().connect(PeerMux.pairId(i.tag.isEmpty() ? i.inviteId : i.inviteId + "|" + i.tag), node.addressFor(i.address), i.relay, settings.inviteOptions(), new InviteListener(i));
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
            if (t.equals("friend-request") || (i.stranger && t.equals("friend-invite"))) {
                // They added us. A battle invite from someone not on our list never shows: it asks to be friends instead.
                if (!isFriend(i.friend) && !ignored.contains(i.friend) && requests.putIfAbsent(i.friend, i.name) == null) {
                    tell(Component.literal("[Battle Nexus] " + i.name + " wants to be friends. Press N, Play tab, to add them back.")
                            .withStyle(ChatFormatting.AQUA));
                }
                pending.remove(i);
                if (i.incoming) close(i, "friend request delivered");
                return;
            }
            if (i.stranger) return;
            switch (t) {
                case "friend-invite" -> {
                    if (!o.has("format") || !o.has("nonce")) return;
                    String f = o.get("format").getAsString();
                    if (!f.matches("(SINGLES|DOUBLES)/(AS_IS|LEVEL_50|LEVEL_100)")) return;
                    if (!i.incoming && invites.get(i.friend) == null) {
                        // Over the DHT every connection between two players shares one id, so their invite can
                        // arrive over a connection we opened (our friend request, or our answer to their old
                        // knock). We haven't invited them: it's simply their invite. Take it as incoming.
                        i.incoming = true;
                        i.request = false;
                        requesting.remove(i.friend, i);
                    }
                    if (!i.incoming) {
                        // We invited each other at the same moment: both invites came over the one connection
                        // between us. The invite from the account with the lower UUID stands; the other game
                        // shows it as an invite to answer, and the battle uses its format and nonce.
                        if (invites.get(i.friend) != i || me.uuid().compareTo(i.friend) < 0) return;
                        i.format = f;
                        i.nonce = o.get("nonce").getAsString();
                        i.incoming = true;
                        tell(Component.literal("[Battle Nexus] You and " + i.name + " invited each other: theirs is " + pretty(f)
                                + ". Press N, Play tab, to accept.").withStyle(ChatFormatting.AQUA));
                        return;
                    }
                    i.format = f;
                    i.nonce = o.get("nonce").getAsString();
                    pending.remove(i);
                    Invite mine = invites.get(i.friend);
                    if (mine != null && mine != i && !mine.incoming) {
                        // We invited each other at once, over two connections. The invite from the account
                        // with the lower UUID stands, on both sides.
                        if (me.uuid().compareTo(i.friend) < 0) {
                            close(i, "crossed invites: ours stands");
                            return;
                        }
                        tell(Component.literal("[Battle Nexus] You and " + i.name + " invited each other: theirs is " + pretty(f)
                                + ". Press N, Play tab, to accept.").withStyle(ChatFormatting.AQUA));
                        mine.answered = true; // replaced, not failed: no "invite ended" message
                        invites.put(i.friend, i);
                        close(mine, "crossed invites: theirs stands");
                        return;
                    }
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
            // An old inbox entry (a finished friend request, say) must not stop us answering a real invite from there.
            if (i.incoming && i.tag.isEmpty()) handled.remove(i.address + "|");
            if (i.request) {
                requesting.remove(i.friend, i);
                return;
            }
            if (!i.answered && i.friend != null && invites.remove(i.friend, i) && !i.incoming) {
                if (reason.contains("friend request")) say(i.name + " hasn't added you back yet: they got a friend request from you.", true);
                else say("The invite to " + i.name + " ended: " + reason, true);
            }
        }

        @Override
        public void onBound(AccountBinding.PeerIdentity peer) {
            i.friend = peer.uuid();
            i.name = peer.name();
            i.stranger = i.incoming && !isFriend(peer.uuid()); // can still deliver a friend request
            i.boundAt = System.currentTimeMillis();
            i.bound = true;
            if (i.request) {
                JsonObject o = new JsonObject();
                o.addProperty("t", "friend-request");
                o.addProperty("name", me.name());
                i.conn.send(o.toString());
                node.work.schedule(() -> {
                    if (!i.request) return; // their invite came over it meanwhile: it carries that now
                    close(i, "friend request sent");
                    requesting.remove(i.friend, i);
                }, 3, TimeUnit.SECONDS);
                return;
            }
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
            if (i.incoming && i.tag.isEmpty()) handled.remove(i.address + "|");
            if (i.request) requesting.remove(i.friend, i);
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
            match = NetMatch.start(server, p, matchId, i.friend, type, levels, me, installB64, trust, node.matchMux(), node.addressFor(i.address), i.relay,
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

package com.battlenexus.fabric.p2p;

import com.battlenexus.core.crypto.Ed25519;
import com.battlenexus.core.dht.DhtClient;
import com.battlenexus.core.dht.NexusRecords;
import com.battlenexus.core.dht.PlayerIndex;
import com.battlenexus.core.dht.Rendezvous;
import com.battlenexus.core.dht.Relays;
import com.battlenexus.core.identity.LocalIdentity;
import com.battlenexus.core.identity.MojangTrust;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.net.PeerConnection;
import com.battlenexus.core.receipt.MatchReceipt;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.lockstep.LockstepService;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * "Find a match" with nothing hosted: queue on the DHT, pair up, play, sign, publish.
 *
 * <p>Every few seconds the game announces itself under this ten-minute window's queue key for the
 * format (and mod version, so only compatible games meet) and looks up who else did. Pairing needs no
 * coordinator: everyone sorts the same list (the players found plus themselves) by a hash, and pairs
 * neighbours 0–1, 2–3, … Both players derive the same match id from their two addresses, and connect.
 * Someone who has gone, or whose view differed, just doesn't answer: they're skipped for a minute and
 * the next round tries again.
 *
 * <p>Once both games agree on the result and both accounts signed it, the receipt goes into this
 * account's {@link ReceiptBook} and is published: the receipt, this account's record (signed with its
 * install key), and an entry in the public {@link PlayerIndex}. DHT items expire after a couple of
 * hours, so the record is republished every {@link #REPUBLISH_MINUTES} minutes while the game runs.
 */
public final class Matchmaker {
    public static final long REPUBLISH_MINUTES = 45;

    public enum State { IDLE, SEARCHING, PLAYING, DONE, FAILED }

    /** Timing. {@link #DEFAULT} for real use; tests shorten it. */
    public record Settings(Duration lookup, long roundMs, long skipMs, PeerConnection.Options options) {
        public static final Settings DEFAULT = new Settings(Duration.ofSeconds(6), 4000, 60_000, PeerConnection.Options.DEFAULT);
    }

    private final MinecraftServer server;
    private final NexusNode node;
    private final LocalIdentity me;
    /** The player's id on this server: the account's id, except on offline-mode servers. */
    private final UUID playerId;
    private final KeyPair install;
    private final String installB64;
    private final MojangTrust trust;
    private final ReceiptBook book;
    private final Settings settings;

    private volatile State state = State.IDLE;
    private volatile String status = "";
    private volatile String format = "";
    private volatile NetMatch match;
    private volatile MatchReceipt lastReceipt;
    private volatile boolean stopRequested;
    private volatile boolean published;
    private java.util.concurrent.ScheduledFuture<?> republishing;

    public Matchmaker(MinecraftServer server, NexusNode node, LocalIdentity me, KeyPair install, MojangTrust trust,
                      ReceiptBook book, Settings settings) {
        this(server, node, me, me.uuid(), install, trust, book, settings);
    }

    public Matchmaker(MinecraftServer server, NexusNode node, LocalIdentity me, UUID playerId, KeyPair install, MojangTrust trust,
                      ReceiptBook book, Settings settings) {
        this.server = server;
        this.node = node;
        this.me = me;
        this.playerId = playerId;
        this.install = install;
        this.installB64 = Ed25519.encodePublic(install.getPublic());
        this.trust = trust;
        this.book = book;
        this.settings = settings;
    }


    // ---- state, for the screen ----

    public State state() { return state; }
    public String status() { return status; }
    public String format() { return format; }

    /** Tests: DHT queue entries to act as if this game never saw (to check pairing works one-sided). */
    public volatile java.util.function.Predicate<InetSocketAddress> ignorePeers = a -> false;

    // The DHT is slow and uneven: one game often sees the other in the queue several seconds before the
    // reverse, so each side would try alone and give up. Whoever picks a partner also sends them a note
    // over the brokers ("I'm connecting to you"), and a game that gets one answers at once.
    private record Nudge(InetSocketAddress from, long window, long at) { }
    private final java.util.concurrent.ConcurrentLinkedQueue<Nudge> nudges = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final java.util.function.Consumer<byte[]> onNudge = this::received;
    private String listening;
    private static final long NUDGE_MAX_AGE_MS = 15_000;

    static String nudgeTopic(String format, InetSocketAddress who) {
        return "battle-nexus/v1/q/" + HexFormat.of().formatHex(Rendezvous.sha1(format + "|" + LockstepService.fingerprint() + "|" + who)).substring(0, 24);
    }

    private void received(byte[] payload) {
        try {
            com.google.gson.JsonObject o = com.google.gson.JsonParser.parseString(new String(payload, StandardCharsets.UTF_8)).getAsJsonObject();
            InetSocketAddress from = new InetSocketAddress(java.net.InetAddress.getByName(o.get("ip").getAsString()), o.get("port").getAsInt());
            nudges.add(new Nudge(from, o.get("window").getAsLong(), System.currentTimeMillis()));
        } catch (Exception e) {
            // Not one of ours.
        }
    }

    /** Listens for notes addressed to how the DHT sees us (that can change while searching). */
    private void listen(InetSocketAddress self) {
        if (node.bus == null) return;
        String t = nudgeTopic(format, self);
        if (t.equals(listening)) return;
        if (listening != null) node.bus.unsubscribe(listening, onNudge);
        listening = t;
        node.bus.subscribe(t, onNudge);
    }

    private void stopListening() {
        if (node.bus != null && listening != null) node.bus.unsubscribe(listening, onNudge);
        listening = null;
        nudges.clear();
    }

    private void nudge(InetSocketAddress partner, InetSocketAddress self, long window) {
        if (node.bus == null) return;
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        o.addProperty("ip", self.getAddress().getHostAddress());
        o.addProperty("port", self.getPort());
        o.addProperty("window", window);
        node.bus.publish(nudgeTopic(format, partner), o.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** The newest usable note, or null. */
    private Nudge takeNudge(InetSocketAddress self, long window, Map<InetSocketAddress, Long> skip) {
        Nudge best = null;
        for (Nudge n; (n = nudges.poll()) != null; ) {
            if (System.currentTimeMillis() - n.at() > NUDGE_MAX_AGE_MS || Math.abs(n.window() - window) > 1
                    || n.from().equals(self) || skip.containsKey(n.from())) continue;
            best = n;
        }
        return best;
    }

    /** Sleeps, waking early when a note arrives. */
    private void nap(long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end && nudges.isEmpty() && !stopRequested) Thread.sleep(25);
    }
    public NetMatch match() { return match; }
    public MatchReceipt lastReceipt() { return lastReceipt; }
    public ReceiptBook book() { return book; }
    public UUID account() { return me.uuid(); }
    /** True once the last result was stored on the DHT. */
    public boolean published() { return published; }

    // ---- searching ----

    /**
     * Starts searching. Server thread.
     *
     * @return why it can't start, or null
     */
    public synchronized String search(ServerPlayer player, MatchRules.GameType type, MatchRules.LevelRule levels) {
        if (!player.getUUID().equals(playerId)) return "That's not this player.";
        if (state == State.SEARCHING || state == State.PLAYING) return "Already " + (state == State.PLAYING ? "playing." : "searching.");
        String problem = LockstepService.problem(player, type);
        if (problem != null) return problem;
        stopRequested = false;
        published = false;
        match = null;
        format = type.name() + "/" + levels.name();
        state = State.SEARCHING;
        status = "Looking for players…";
        node.work.execute(() -> {
            try {
                loop(type, levels);
            } catch (Throwable t) {
                BattleNexusMod.LOG.warn("[Battle Nexus] matchmaking stopped", t);
                finish(State.FAILED, "Matchmaking stopped: " + t.getMessage());
            } finally {
                stopListening();
            }
        });
        return null;
    }

    /** The player left: stop searching and republishing (a battle under way ends with the player leaving). */
    public synchronized void close() {
        stop();
        if (republishing != null) republishing.cancel(false);
        republishing = null;
    }

    /** Stops searching. A battle already under way is not called off from here (give up in the battle instead). */
    public synchronized void stop() {
        stopRequested = true;
        NetMatch m = match;
        if (m != null && m.stage() == NetMatch.Stage.CONNECTING) m.cancel("stopped searching");
        if (state == State.SEARCHING) finish(State.IDLE, "Stopped searching.");
    }

    private void loop(MatchRules.GameType type, MatchRules.LevelRule levels) throws InterruptedException {
        DhtClient dht = node.dht;
        Map<InetSocketAddress, Long> skip = new HashMap<>();
        while (!stopRequested) {
            long now = System.currentTimeMillis();
            long window = Rendezvous.window(now);
            byte[] key = Rendezvous.queueKey(format, LockstepService.fingerprint(), window);
            dht.announce(key, settings.lookup());
            InetSocketAddress self = dht.identity();
            if (self == null) {
                status = "Finding your public address…";
                Thread.sleep(settings.roundMs());
                continue;
            }
            listen(self);
            skip.values().removeIf(until -> until < System.currentTimeMillis());
            long pairWindow = window;
            InetSocketAddress partner;
            Nudge asked = takeNudge(self, window, skip);
            if (asked == null) {
                List<InetSocketAddress> others = new ArrayList<>();
                for (InetSocketAddress a : dht.getPeers(key, settings.lookup()).peers()) {
                    if (!dht.isSelf(a) && !a.equals(self) && !skip.containsKey(a) && !ignorePeers.test(a)) others.add(a);
                }
                if (stopRequested) break;
                asked = takeNudge(self, window, skip);
                if (asked == null) {
                    partner = pick(self, others, window);
                    if (partner == null) {
                        status = others.isEmpty() ? "Looking for players…" : "Waiting for a free player…";
                        nap(settings.roundMs());
                        continue;
                    }
                    nudge(partner, self, window);
                    status = "Found someone, connecting…";
                } else {
                    partner = null;
                }
            } else {
                partner = null;
            }
            if (asked != null) {
                partner = asked.from();
                pairWindow = asked.window();
                status = "Someone found you, connecting…";
                BattleNexusMod.LOG.info("[Battle Nexus] a player in the queue asked to connect; answering");
            }
            UUID matchId = matchId(self, partner, pairWindow);
            final InetSocketAddress target = partner;
            // A volunteer relay, in case our routers won't let us reach each other directly. Both sides
            // pick the same one from the DHT's list without talking.
            InetSocketAddress relay = node.viaBrokers() ? null : Relays.choose(matchId.toString(), Relays.find(dht, settings.lookup()), List.of(self, partner));
            NetMatch m = onServer(() -> {
                ServerPlayer p = server.getPlayerList().getPlayer(playerId);
                if (p == null || stopRequested) return null;
                if (LockstepService.problem(p, type) != null) return null;
                return NetMatch.start(server, p, matchId, null, type, levels, me, installB64, trust, node.matchMux(), node.addressFor(target), relay,
                        settings.options(), r -> { });
            });
            if (m == null) {
                if (!stopRequested) finish(State.FAILED, "You can't start an online battle right now.");
                return;
            }
            match = m;
            while (m.stage() == NetMatch.Stage.CONNECTING || m.stage() == NetMatch.Stage.ACCOUNTS) Thread.sleep(50);
            if (m.stage() == NetMatch.Stage.FAILED && m.peer() == null) {
                // Gone, busy with someone else, unreachable, or an account that couldn't be proven: next round.
                if (stopRequested) break;
                skip.put(partner, System.currentTimeMillis() + settings.skipMs());
                status = "Couldn't connect to them. Still looking…";
                continue;
            }

            state = State.PLAYING;
            String opponent = m.peer() == null ? "?" : m.peer().name();
            status = "Playing " + opponent + " (account proven)";
            tell(Component.literal("[Battle Nexus] Found a ranked match: " + opponent + " (Minecraft account proven).").withStyle(ChatFormatting.AQUA));
            while (m.stage() != NetMatch.Stage.DONE && m.stage() != NetMatch.Stage.FAILED) Thread.sleep(100);
            if (m.stage() == NetMatch.Stage.FAILED) {
                finish(State.FAILED, "Match ended without a result: " + m.failure());
                return;
            }
            MatchReceipt r = m.receipt();
            lastReceipt = r;
            book.add(r);
            boolean won = me.uuid().equals(r.winner());
            finish(State.DONE, (won ? "You beat " : "You lost to ") + opponent + ". Both players signed the result.");
            tell(Component.literal("[Battle Nexus] " + status + " Publishing it…").withStyle(won ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
            published = publish();
            if (published) status = status + " Published.";
            return;
        }
        if (state == State.SEARCHING) finish(State.IDLE, "Stopped searching.");
    }

    private void finish(State s, String text) {
        state = s;
        status = text;
        if (s == State.FAILED) tell(Component.literal("[Battle Nexus] " + text).withStyle(ChatFormatting.RED));
    }

    /**
     * Publishes this account's recent receipts, its record and its index entry.
     *
     * @return true when the record was stored
     */
    public boolean publish() {
        List<MatchReceipt> recent = book.recent(30);
        if (recent.isEmpty()) return false;
        NexusRecords records = new NexusRecords(node.dht, settings.lookup());
        List<String> ids = new ArrayList<>();
        for (MatchReceipt r : recent) {
            try {
                ids.add(records.putReceipt(r));
            } catch (RuntimeException e) {
                BattleNexusMod.LOG.warn("[Battle Nexus] could not publish receipt {}: {}", r.id(), e.toString());
            }
        }
        if (ids.isEmpty()) return false;
        // Seconds since 1970: always higher than the last version this install published.
        boolean stored = records.putRecord(install, me.uuid(), ids, System.currentTimeMillis() / 1000) > 0;
        boolean listed = new PlayerIndex(node.dht, settings.lookup()).add(installB64);
        BattleNexusMod.LOG.info("[Battle Nexus] published {} receipts; record {}, index {}", ids.size(),
                stored ? "stored" : "NOT stored", listed ? "listed" : "not listed");
        return stored;
    }

    public synchronized void startRepublishing() {
        if (republishing != null) return;
        republishing = node.work.scheduleWithFixedDelay(() -> {
            try {
                if (state != State.SEARCHING && state != State.PLAYING) publish();
            } catch (Throwable t) {
                BattleNexusMod.LOG.warn("[Battle Nexus] republishing failed: {}", t.toString());
            }
        }, 1, REPUBLISH_MINUTES, TimeUnit.MINUTES);
    }

    // ---- pairing (pure) ----

    /** Who to pair with: everyone sorts the same list the same way and pairs neighbours. Null when unpaired. */
    static InetSocketAddress pick(InetSocketAddress self, List<InetSocketAddress> others, long window) {
        List<InetSocketAddress> all = new ArrayList<>(others);
        all.add(self);
        all.sort(Comparator.comparing((InetSocketAddress a) -> HexFormat.of().formatHex(Rendezvous.sha1(a + "|" + window)))
                .thenComparing(InetSocketAddress::toString));
        int i = all.indexOf(self);
        if (i % 2 == 0) return i + 1 < all.size() ? all.get(i + 1) : null;
        return all.get(i - 1);
    }

    /** The same id on both sides: from the two addresses and the window. */
    static UUID matchId(InetSocketAddress a, InetSocketAddress b, long window) {
        String x = a.toString(), y = b.toString();
        String pair = x.compareTo(y) < 0 ? x + "|" + y : y + "|" + x;
        return UUID.nameUUIDFromBytes(("battle-nexus/v1/match|" + pair + "|" + window).getBytes(StandardCharsets.UTF_8));
    }

    /** For tests. */
    public static InetSocketAddress pickForTest(InetSocketAddress self, List<InetSocketAddress> others, long window) {
        return pick(self, others, window);
    }

    /** For tests. */
    public static UUID matchIdForTest(InetSocketAddress a, InetSocketAddress b, long window) {
        return matchId(a, b, window);
    }

    private <T> T onServer(java.util.function.Supplier<T> task) {
        CompletableFuture<T> f = new CompletableFuture<>();
        server.execute(() -> {
            try {
                f.complete(task.get());
            } catch (Throwable t) {
                f.completeExceptionally(t);
            }
        });
        return f.join();
    }

    private void tell(Component message) {
        server.execute(() -> {
            ServerPlayer p = server.getPlayerList().getPlayer(playerId);
            if (p != null) p.sendSystemMessage(message);
        });
    }
}

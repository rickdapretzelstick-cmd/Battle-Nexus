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
    /** Tests: keeps a test's broker topics apart from real players' (same format, same mod version). */
    public volatile String topicSalt = "";
    /** Tests: when the last search started and when a partner's battle began (ms). */
    public volatile long searchStartedAt, pairedAt;

    // Over the brokers the queue is fast and the same for everyone: each searching game says "I'm here"
    // on its format's queue topic every two seconds, so all of them see each other within seconds (the DHT
    // can take half a minute and shows one player to the other long before the reverse). Whoever picks a
    // partner also sends them a note ("I'm connecting to you"), every two seconds while connecting, and a
    // game that gets one answers at once even if it hasn't seen the sender yet. The DHT still runs in the
    // background, for games without brokers.
    private record Nudge(InetSocketAddress from, long window, long at) { }
    private final java.util.concurrent.ConcurrentLinkedQueue<Nudge> nudges = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final Map<InetSocketAddress, Long> present = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<InetSocketAddress, Long> presentWindow = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.function.Consumer<byte[]> onNudge = b -> { Nudge n = parse(b); if (n != null) nudges.add(n); };
    private final java.util.function.Consumer<byte[]> onPresence = b -> {
        Nudge n = parse(b);
        if (n == null) return;
        present.put(n.from(), n.at());
        presentWindow.put(n.from(), n.window());
    };
    private String listening, queueListening;
    private volatile List<InetSocketAddress> dhtPeers = List.of();
    private volatile CompletableFuture<Void> dhtRound;
    private long lastPresence;
    private static final long NUDGE_MAX_AGE_MS = 15_000, PRESENT_MS = 7_000, PRESENCE_EVERY_MS = 2_000, NOTE_EVERY_MS = 2_000;
    private static final java.util.concurrent.ExecutorService DHT_POOL = java.util.concurrent.Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "battle-nexus-queue-dht");
        t.setDaemon(true);
        return t;
    });

    private String topic(String kind, String extra) {
        return "battle-nexus/v1/" + kind + "/" + HexFormat.of().formatHex(Rendezvous.sha1(topicSalt + "|" + format + "|"
                + LockstepService.fingerprint() + "|" + extra)).substring(0, 24);
    }

    private static Nudge parse(byte[] payload) {
        try {
            com.google.gson.JsonObject o = com.google.gson.JsonParser.parseString(new String(payload, StandardCharsets.UTF_8)).getAsJsonObject();
            InetSocketAddress from = new InetSocketAddress(java.net.InetAddress.getByName(o.get("ip").getAsString()), o.get("port").getAsInt());
            return new Nudge(from, o.get("window").getAsLong(), System.currentTimeMillis());
        } catch (Exception e) {
            return null; // not one of ours
        }
    }

    private static byte[] note(InetSocketAddress self, long window) {
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        o.addProperty("ip", self.getAddress().getHostAddress());
        o.addProperty("port", self.getPort());
        o.addProperty("window", window);
        return o.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Listens on the queue, and for notes addressed to how the DHT sees us (that can change while searching). */
    private void listen(InetSocketAddress self) {
        if (node.bus == null) return;
        if (queueListening == null) {
            queueListening = topic("queue", "");
            node.bus.subscribe(queueListening, onPresence);
        }
        String t = topic("note", self.toString());
        if (t.equals(listening)) return;
        if (listening != null) node.bus.unsubscribe(listening, onNudge);
        listening = t;
        node.bus.subscribe(t, onNudge);
    }

    private void stopListening() {
        if (node.bus != null && listening != null) node.bus.unsubscribe(listening, onNudge);
        if (node.bus != null && queueListening != null) node.bus.unsubscribe(queueListening, onPresence);
        listening = queueListening = null;
        nudges.clear();
        present.clear();
        presentWindow.clear();
    }

    /** "I'm here" on the queue, at most every two seconds. */
    private void here(InetSocketAddress self, long window) {
        if (node.bus == null || System.currentTimeMillis() - lastPresence < PRESENCE_EVERY_MS) return;
        lastPresence = System.currentTimeMillis();
        node.bus.publish(topic("queue", ""), note(self, window));
    }

    private void nudge(InetSocketAddress partner, InetSocketAddress self, long window) {
        if (node.bus != null) node.bus.publish(topic("note", partner.toString()), note(self, window));
    }

    /**
     * The newest usable note, or null. A note from someone we just failed with is dropped, but one sent
     * after that (they are trying now) is answered.
     */
    private Nudge takeNudge(InetSocketAddress self, long window, Map<InetSocketAddress, Long> skip) {
        Nudge best = null;
        for (Nudge n; (n = nudges.poll()) != null; ) {
            if (System.currentTimeMillis() - n.at() > NUDGE_MAX_AGE_MS || Math.abs(n.window() - window) > 1 || n.from().equals(self)) continue;
            Long until = skip.get(n.from());
            if (until != null && n.at() < until - skipMs() + 1500) continue;
            best = n;
        }
        if (best != null) skip.remove(best.from());
        return best;
    }

    private long skipMs() { return node.bus != null ? Math.min(settings.skipMs(), 8_000) : settings.skipMs(); }
    private long roundMs() { return node.bus != null ? Math.min(settings.roundMs(), 1_000) : settings.roundMs(); }

    /** Sleeps, saying "I'm here" meanwhile and waking early when a note arrives. */
    private void nap(long ms, InetSocketAddress self, long window) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end && nudges.isEmpty() && !stopRequested) {
            if (self != null) here(self, window);
            Thread.sleep(25);
        }
    }

    /**
     * Everyone searching right now. With brokers up, only games that said "I'm here" in the last few
     * seconds: DHT queue entries outlive the search that made them by many minutes (a player who stopped,
     * or this game's own last session under another port), and trying those meant 20 s connecting to nobody.
     * The DHT list is only used when no broker can be reached.
     */
    private List<InetSocketAddress> searching(DhtClient dht, byte[] key) {
        if (node.bus == null) return new ArrayList<>(dht.getPeers(key, settings.lookup()).peers());
        long now = System.currentTimeMillis();
        present.entrySet().removeIf(e -> now - e.getValue() > PRESENT_MS);
        if (node.bus.connected()) return new ArrayList<>(present.keySet());
        return new ArrayList<>(dhtPeers);
    }

    /** Over brokers the DHT announce and lookup run beside the loop, so they never slow a round. */
    private void dhtInBackground(DhtClient dht, byte[] key) {
        CompletableFuture<Void> r = dhtRound;
        if (r != null && !r.isDone()) return;
        dhtRound = CompletableFuture.runAsync(() -> {
            try {
                dht.announce(key, settings.lookup());
                dhtPeers = new ArrayList<>(dht.getPeers(key, settings.lookup()).peers());
            } catch (RuntimeException e) {
                BattleNexusMod.LOG.debug("[Battle Nexus] queue DHT round failed: {}", e.toString());
            }
        }, DHT_POOL);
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
        String problem = LockstepService.problem(player, type, true);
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
        searchStartedAt = System.currentTimeMillis();
        pairedAt = 0;
        while (!stopRequested) {
            long now = System.currentTimeMillis();
            long window = Rendezvous.window(now);
            byte[] key = Rendezvous.queueKey(format, LockstepService.fingerprint(), window);
            if (node.bus == null) dht.announce(key, settings.lookup());
            else dhtInBackground(dht, key);
            InetSocketAddress self = node.identity();
            if (self == null) {
                status = "Finding your public address…";
                nap(node.bus == null ? settings.roundMs() : 250, null, window);
                continue;
            }
            listen(self);
            here(self, window);
            skip.values().removeIf(until -> until < System.currentTimeMillis());
            long pairWindow = window;
            InetSocketAddress partner = null;
            Nudge asked = takeNudge(self, window, skip);
            if (asked == null) {
                List<InetSocketAddress> others = new ArrayList<>();
                for (InetSocketAddress a : searching(dht, key)) {
                    if (!dht.isSelf(a) && !a.equals(self) && !skip.containsKey(a) && !ignorePeers.test(a)) others.add(a);
                }
                if (stopRequested) break;
                asked = takeNudge(self, window, skip);
                if (asked == null) {
                    partner = pick(self, others, window);
                    if (partner == null) {
                        status = others.isEmpty() ? "Looking for players…" : "Waiting for a free player…";
                        nap(roundMs(), self, window);
                        continue;
                    }
                    // PC clocks can disagree across a window boundary: both sides take the earlier window.
                    Long theirs = presentWindow.get(partner);
                    if (theirs != null && Math.abs(theirs - window) <= 1) pairWindow = Math.min(window, theirs);
                    status = "Found someone, connecting…";
                    BattleNexusMod.LOG.info("[Battle Nexus] found a player in the queue; connecting");
                }
            }
            if (asked != null) {
                partner = asked.from();
                pairWindow = asked.window();
                status = "Someone found you, connecting…";
                BattleNexusMod.LOG.info("[Battle Nexus] a player in the queue asked to connect; answering");
            }
            nudge(partner, self, pairWindow);
            UUID matchId = matchId(self, partner, pairWindow);
            final InetSocketAddress target = partner;
            // A volunteer relay, in case our routers won't let us reach each other directly. Both sides
            // pick the same one from the DHT's list without talking.
            InetSocketAddress relay = node.viaBrokers() ? null : Relays.choose(matchId.toString(), Relays.find(dht, settings.lookup()), List.of(self, partner));
            NetMatch m = onServer(() -> {
                ServerPlayer p = server.getPlayerList().getPlayer(playerId);
                if (p == null || stopRequested) return null;
                if (LockstepService.problem(p, type, true) != null) return null;
                return NetMatch.start(server, p, matchId, null, type, levels, me, installB64, trust, node.matchMux(), node.addressFor(target), relay,
                        settings.options(), r -> { });
            });
            if (m == null) {
                if (!stopRequested) finish(State.FAILED, "You can't start an online battle right now.");
                return;
            }
            match = m;
            long nextNote = System.currentTimeMillis() + NOTE_EVERY_MS;
            while (m.stage() == NetMatch.Stage.CONNECTING || m.stage() == NetMatch.Stage.ACCOUNTS) {
                if (m.stage() == NetMatch.Stage.CONNECTING && System.currentTimeMillis() >= nextNote) {
                    nudge(target, self, pairWindow);
                    nextNote += NOTE_EVERY_MS;
                }
                Thread.sleep(50);
            }
            if (m.stage() == NetMatch.Stage.FAILED && m.peer() == null) {
                // Gone, busy with someone else, unreachable, or an account that couldn't be proven: next round.
                if (stopRequested) break;
                BattleNexusMod.LOG.info("[Battle Nexus] couldn't pair: {}", m.failure());
                skip.put(partner, System.currentTimeMillis() + skipMs());
                status = "Couldn't connect to them. Still looking…";
                continue;
            }
            pairedAt = System.currentTimeMillis();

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

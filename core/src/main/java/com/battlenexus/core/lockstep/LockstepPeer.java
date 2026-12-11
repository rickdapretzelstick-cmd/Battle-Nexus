package com.battlenexus.core.lockstep;

import com.battlenexus.core.match.SeedProtocol;
import com.battlenexus.core.util.Hashing;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One player's end of a lockstep battle (docs/LOCKSTEP_PLAN.md). Both games run the same battle;
 * this class agrees on everything that has to be shared and nothing else. It knows nothing about
 * Minecraft or how messages travel: it writes JSON strings to {@code out} and reads them with
 * {@link #receive(String)}.
 *
 * <ol>
 *   <li><b>Hello</b>: player, ruleset fingerprint, format, team, and a commitment to a random nonce.</li>
 *   <li><b>Seed</b>: both reveal their nonce; the seed is derived from both, so neither picks it.</li>
 *   <li><b>Choices</b>: each choice is committed (hash) before it is revealed. A choice is revealed
 *       only when the other player has nothing hidden to change: either they are not choosing at this
 *       point, or their own choice is already committed. So nobody sees the other's move first.
 *       Every reveal carries the sender's state hash, which the receiver compares with its own.</li>
 *   <li><b>Result</b>: both send the winning side and the final state hash.</li>
 * </ol>
 * A move that does not match its commitment, a nonce that does not match, or a wrong player aborts
 * the match. Side 1 is the player whose UUID sorts first, so both games build the same battle.
 *
 * Thread-safe: messages may arrive on any thread; listener calls happen on the calling thread.
 */
public final class LockstepPeer {

    /** {@code partner}: cosmetic JSON for the VS intro ("" when the other game sends none). */
    public record Hello(UUID player, String name, String fingerprint, String format, List<String> team, String partner) {
        public Hello(UUID player, String name, String fingerprint, String format, List<String> team) {
            this(player, name, fingerprint, format, team, "");
        }
    }

    public interface Listener {
        /** Both hellos are in and agree; the peer's team is known. */
        default void onPeerHello(Hello peer) { }

        /** The seed is agreed: start the battle. {@code localIsSide1} says which side this player is. */
        default void onSeed(int[] seed, boolean localIsSide1) { }

        /** The peer's next choice, in order, with the peer's state hash at the moment it chose. */
        default void onRemoteChoice(int seq, String choice, String peerState) { }

        /** The peer's view of the end: winning side (1, 2, or 0 for none) and its final state hash. */
        default void onPeerResult(int winnerSide, String peerState) { }

        /** The match is void. {@code byPeer} is true when the other game called it off. */
        default void onAbort(String reason, boolean byPeer) { }
    }

    private final UUID matchId;
    private final UUID localPlayer;
    private final UUID expectedPeer;
    private final Consumer<String> out;
    private final Listener listener;

    private Hello localHello, peerHello;
    private final String nonce = SeedProtocol.newNonce();
    private String peerNonceCommit, peerNonce;
    private boolean seedSent, seeded, aborted;

    private int nextLocalSeq;
    /** My committed-but-unrevealed choice, waiting until the peer has nothing hidden to change. */
    private PendingReveal pending;
    private final Map<Integer, String> peerCommits = new HashMap<>();
    private final Map<Integer, String[]> peerReveals = new HashMap<>();
    private int nextPeerSeqToDeliver;

    private record PendingReveal(int seq, String choice, String salt, String state) { }

    public LockstepPeer(UUID matchId, UUID localPlayer, UUID expectedPeer, Consumer<String> out, Listener listener) {
        this.matchId = matchId;
        this.localPlayer = localPlayer;
        this.expectedPeer = expectedPeer;
        this.out = out;
        this.listener = listener;
    }

    public boolean localIsSide1() {
        return localPlayer.toString().compareTo(expectedPeer.toString()) < 0;
    }

    public synchronized boolean aborted() {
        return aborted;
    }

    public synchronized boolean seeded() {
        return seeded;
    }

    // ---- outgoing ----

    public void sendHello(String name, String fingerprint, String format, List<String> team) {
        sendHello(name, fingerprint, format, team, "");
    }

    /** {@code partner}: cosmetic, shown behind this player in the other game's VS intro. */
    public void sendHello(String name, String fingerprint, String format, List<String> team, String partner) {
        List<Runnable> events = new ArrayList<>();
        synchronized (this) {
            if (localHello != null) throw new IllegalStateException("hello already sent");
            localHello = new Hello(localPlayer, name, fingerprint, format, List.copyOf(team), partner == null ? "" : partner);
            JsonObject o = msg("hello");
            o.addProperty("player", localPlayer.toString());
            o.addProperty("name", name);
            o.addProperty("fingerprint", fingerprint);
            o.addProperty("format", format);
            JsonArray t = new JsonArray();
            team.forEach(t::add);
            o.add("team", t);
            if (partner != null && !partner.isEmpty()) o.addProperty("partner", partner);
            o.addProperty("nonceCommit", SeedProtocol.commitment(nonce));
            send(o);
            checkHellosAgree(events);
            maybeRevealSeed();
        }
        flush(events);
    }

    /**
     * My next choice (any JSON text the game layer understands), with my state hash at this moment.
     * {@code peerIsChoosing}: whether the other side also has to choose at this point. If it does, the
     * reveal waits until the peer's own choice is committed.
     */
    public synchronized void localChoice(String choice, String state, boolean peerIsChoosing) {
        if (aborted || !seeded) return;
        if (pending != null) throw new IllegalStateException("previous choice " + pending.seq + " not revealed yet");
        int seq = nextLocalSeq++;
        String salt = SeedProtocol.newNonce();
        JsonObject c = msg("commit");
        c.addProperty("seq", seq);
        c.addProperty("hash", commitment(seq, choice, salt, state));
        send(c);
        pending = new PendingReveal(seq, choice, salt, state);
        if (!peerIsChoosing || peerHasUnrevealedCommit()) revealPending();
    }

    /** Reveals a waiting choice now. Used after a timeout, in case the two games disagreed on who is choosing. */
    public synchronized void flushPendingReveal() {
        if (pending != null && !aborted) revealPending();
    }

    public synchronized boolean hasPendingReveal() {
        return pending != null;
    }

    public synchronized void sendResult(int winnerSide, String state) {
        if (aborted) return;
        JsonObject o = msg("result");
        o.addProperty("winner", winnerSide);
        o.addProperty("state", state);
        send(o);
    }

    /** Calls the match off on both ends (desync, timeout, disconnect...). */
    public void abort(String reason) {
        synchronized (this) {
            if (aborted) return;
            aborted = true;
            JsonObject o = msg("abort");
            o.addProperty("reason", reason);
            send(o);
        }
        listener.onAbort(reason, false);
    }

    // ---- incoming ----

    public void receive(String text) {
        List<Runnable> events = new ArrayList<>();
        synchronized (this) {
            if (aborted) return;
            JsonObject o;
            try {
                o = JsonParser.parseString(text).getAsJsonObject();
            } catch (RuntimeException e) {
                failLocked("unreadable message from the other game", events);
                flush(events);
                return;
            }
            if (!o.has("match") || !matchId.toString().equals(o.get("match").getAsString())) return; // another match's traffic
            String type = o.has("t") ? o.get("t").getAsString() : "";
            switch (type) {
                case "hello" -> onHello(o, events);
                case "seed" -> onSeedMsg(o, events);
                case "commit" -> onCommit(o, events);
                case "reveal" -> onReveal(o, events);
                case "result" -> {
                    int w = o.get("winner").getAsInt();
                    String s = o.get("state").getAsString();
                    events.add(() -> listener.onPeerResult(w, s));
                }
                case "abort" -> {
                    aborted = true;
                    String r = o.has("reason") ? o.get("reason").getAsString() : "no reason given";
                    events.add(() -> listener.onAbort(r, true));
                }
                default -> failLocked("unknown message type '" + type + "'", events);
            }
        }
        flush(events);
    }

    private void onHello(JsonObject o, List<Runnable> events) {
        if (peerHello != null) { failLocked("the other game said hello twice", events); return; }
        UUID player = UUID.fromString(o.get("player").getAsString());
        if (!player.equals(expectedPeer)) { failLocked("hello from the wrong player " + player, events); return; }
        List<String> team = new ArrayList<>();
        o.getAsJsonArray("team").forEach(e -> team.add(e.getAsString()));
        peerHello = new Hello(player, o.get("name").getAsString(), o.get("fingerprint").getAsString(), o.get("format").getAsString(), team,
                o.has("partner") ? o.get("partner").getAsString() : "");
        peerNonceCommit = o.get("nonceCommit").getAsString();
        Hello ph = peerHello;
        events.add(() -> listener.onPeerHello(ph));
        checkHellosAgree(events);
        maybeRevealSeed();
    }

    private void checkHellosAgree(List<Runnable> events) {
        if (localHello == null || peerHello == null) return;
        if (!localHello.fingerprint().equals(peerHello.fingerprint())) {
            failLocked("the two games have different rules or mods (" + localHello.fingerprint() + " vs " + peerHello.fingerprint() + ")", events);
        } else if (!localHello.format().equals(peerHello.format())) {
            failLocked("the two games asked for different formats", events);
        }
    }

    private void maybeRevealSeed() {
        if (seedSent || localHello == null || peerHello == null || aborted) return;
        seedSent = true;
        JsonObject o = msg("seed");
        o.addProperty("nonce", nonce);
        send(o);
    }

    private void onSeedMsg(JsonObject o, List<Runnable> events) {
        if (peerNonceCommit == null || peerNonce != null) { failLocked("seed reveal out of order", events); return; }
        String n = o.get("nonce").getAsString();
        if (!SeedProtocol.commitment(n).equals(peerNonceCommit)) { failLocked("the other game's seed reveal does not match its commitment", events); return; }
        peerNonce = n;
        boolean side1 = localIsSide1();
        String side1Nonce = side1 ? nonce : peerNonce;
        String side2Nonce = side1 ? peerNonce : nonce;
        UUID side2 = side1 ? expectedPeer : localPlayer;
        int[] seed = SeedProtocol.deriveSeed(matchId, side1Nonce, Map.of(side2, side2Nonce));
        seeded = true;
        events.add(() -> listener.onSeed(seed.clone(), side1));
    }

    private void onCommit(JsonObject o, List<Runnable> events) {
        if (!seeded) { failLocked("move commitment before the seed", events); return; }
        int seq = o.get("seq").getAsInt();
        if (peerCommits.containsKey(seq)) { failLocked("the other game committed move " + seq + " twice", events); return; }
        peerCommits.put(seq, o.get("hash").getAsString());
        // The peer's choice is locked now: mine can be shown.
        if (pending != null) revealPending();
    }

    private void onReveal(JsonObject o, List<Runnable> events) {
        int seq = o.get("seq").getAsInt();
        String hash = peerCommits.get(seq);
        if (hash == null) { failLocked("the other game revealed move " + seq + " without committing it", events); return; }
        String choice = o.get("choice").getAsString();
        String salt = o.get("salt").getAsString();
        String state = o.get("state").getAsString();
        if (!commitment(seq, choice, salt, state).equals(hash)) {
            failLocked("the other game's move " + seq + " does not match what it committed to", events);
            return;
        }
        peerReveals.put(seq, new String[]{choice, state});
        while (peerReveals.containsKey(nextPeerSeqToDeliver)) {
            int s = nextPeerSeqToDeliver++;
            String[] r = peerReveals.remove(s);
            peerCommits.remove(s);
            events.add(() -> listener.onRemoteChoice(s, r[0], r[1]));
        }
    }

    private boolean peerHasUnrevealedCommit() {
        return !peerCommits.isEmpty();
    }

    private void revealPending() {
        PendingReveal p = pending;
        pending = null;
        JsonObject r = msg("reveal");
        r.addProperty("seq", p.seq);
        r.addProperty("choice", p.choice);
        r.addProperty("salt", p.salt);
        r.addProperty("state", p.state);
        send(r);
    }

    private void failLocked(String reason, List<Runnable> events) {
        if (aborted) return;
        aborted = true;
        JsonObject o = msg("abort");
        o.addProperty("reason", reason);
        send(o);
        events.add(() -> listener.onAbort(reason, false));
    }

    // ---- helpers ----

    private JsonObject msg(String type) {
        JsonObject o = new JsonObject();
        o.addProperty("t", type);
        o.addProperty("match", matchId.toString());
        return o;
    }

    private void send(JsonObject o) {
        out.accept(o.toString());
    }

    private static void flush(List<Runnable> events) {
        events.forEach(Runnable::run);
    }

    static String commitment(int seq, String choice, String salt, String state) {
        return Hashing.sha256Hex(seq + "\n" + choice + "\n" + salt + "\n" + state);
    }
}

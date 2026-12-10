package com.battlenexus.core.net;

import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * The relay a volunteer player runs for others whose NATs can't be punched through. It pairs up the two
 * addresses that send packets for the same pair id and forwards between them. Everything it forwards
 * is already encrypted end to end, so it can't read or change the battle.
 *
 * <p>Limits keep it cheap to volunteer: at most two ends per pair (a third address is ignored), a byte
 * cap per pair (a whole battle is a few dozen KB), a cap on pairs, and idle ends expire.
 */
public final class RelayNode {

    public record Limits(int maxPairs, long maxBytesPerPair, long idleMs) {
        public static final Limits DEFAULT = new Limits(256, 4L << 20, 30_000);
    }

    private static final class Pair {
        final InetSocketAddress[] ends = new InetSocketAddress[2];
        final long[] seen = new long[2];
        long bytes;
    }

    private final Limits limits;
    private final Map<String, Pair> pairs = new HashMap<>();
    private long forwarded, refused;
    private volatile BiConsumer<InetSocketAddress, byte[]> tap = (a, b) -> {};

    public RelayNode() { this(Limits.DEFAULT); }

    public RelayNode(Limits limits) { this.limits = limits; }

    public synchronized long forwardedPackets() { return forwarded; }

    public synchronized long refusedPackets() { return refused; }

    public synchronized int activePairs() { return pairs.size(); }

    /** Sees every forwarded packet (for tests and diagnostics). */
    public void setTap(BiConsumer<InetSocketAddress, byte[]> tap) { this.tap = tap == null ? (a, b) -> {} : tap; }

    /** Handles one {@code RELAY_TO} packet: [0x10][inner type][pair id 8][...]. */
    synchronized void handle(InetSocketAddress from, byte[] data, BiConsumer<InetSocketAddress, byte[]> send) {
        if (data.length < 10 || data[0] != PeerConnection.RELAY_TO) return;
        long now = System.nanoTime() / 1_000_000;
        String key = HexFormat.of().formatHex(data, 2, 10);
        Pair p = pairs.get(key);
        if (p == null) {
            if (pairs.size() >= limits.maxPairs()) expire(now);
            if (pairs.size() >= limits.maxPairs()) {
                refused++;
                return;
            }
            p = new Pair();
            pairs.put(key, p);
        }
        int me = -1;
        for (int i = 0; i < 2; i++) if (from.equals(p.ends[i])) me = i;
        if (me < 0) {
            for (int i = 0; i < 2 && me < 0; i++) {
                if (p.ends[i] == null || now - p.seen[i] > limits.idleMs()) me = i;
            }
            if (me < 0) {
                refused++; // a third address for a pair that already has two live ends
                return;
            }
            p.ends[me] = from;
        }
        p.seen[me] = now;
        if (data[1] == PeerConnection.RELAY_REGISTER) return;
        InetSocketAddress other = p.ends[1 - me];
        if (other == null || now - p.seen[1 - me] > limits.idleMs()) return;
        if (p.bytes + data.length > limits.maxBytesPerPair()) {
            refused++;
            return;
        }
        p.bytes += data.length;
        byte[] out = data.clone();
        out[0] = PeerConnection.RELAYED;
        forwarded++;
        tap.accept(other, out);
        send.accept(other, out);
    }

    private void expire(long now) {
        pairs.values().removeIf(p -> {
            for (int i = 0; i < 2; i++) if (p.ends[i] != null && now - p.seen[i] <= limits.idleMs()) return false;
            return true;
        });
    }
}

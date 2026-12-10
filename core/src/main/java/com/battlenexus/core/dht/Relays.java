package com.battlenexus.core.dht;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Finding a volunteer relay, with nothing hosted.
 *
 * <p>Two players whose routers won't let them punch through to each other (symmetric NATs, strict
 * firewalls) need a third game both can reach. Any player's game whose port strangers can reach
 * ({@link DhtClient#strangersHeardFrom()}) lists itself under this hour's relay key on the DHT. A relay
 * only forwards encrypted packets it can't read or alter (see {@code RelayNode}).
 *
 * <p>Both players of a match look up the list and pick the same relay without talking: the one whose
 * hash with the match id is lowest, leaving out the two players themselves.
 */
public final class Relays {
    private Relays() {}

    public static final long HOUR_MS = 3_600_000L;
    /** Different strangers that must have reached us before we offer to relay. */
    public static final int MIN_STRANGERS = 3;

    public static long hour(long nowMs) {
        return Math.floorDiv(nowMs, HOUR_MS);
    }

    public static byte[] key(long hour) {
        return Rendezvous.sha1("battle-nexus/v1/relays/" + hour);
    }

    /** True when strangers can reach this node (so other players could reach it as a relay). */
    public static boolean reachable(DhtClient dht) {
        return dht.strangersHeardFrom() >= MIN_STRANGERS;
    }

    /** Lists this node as a relay for the current hour. Returns how many DHT nodes stored it. */
    public static int announce(DhtClient dht, Duration budget) {
        return dht.announce(key(hour(System.currentTimeMillis())), budget).stored();
    }

    /** Relays listed this hour or last hour. */
    public static Set<InetSocketAddress> find(DhtClient dht, Duration budget) {
        long h = hour(System.currentTimeMillis());
        Set<InetSocketAddress> out = new LinkedHashSet<>(dht.getPeers(key(h), budget).peers());
        out.addAll(dht.getPeers(key(h - 1), budget).peers());
        return out;
    }

    /** The relay both players of {@code matchId} pick, or null when there is none to pick. */
    public static InetSocketAddress choose(String matchId, Collection<InetSocketAddress> relays, Collection<InetSocketAddress> exclude) {
        return relays.stream()
                .filter(r -> !exclude.contains(r))
                .min(Comparator.comparing((InetSocketAddress r) -> HexFormat.of().formatHex(Rendezvous.sha1(matchId + "|" + r)))
                        .thenComparing(InetSocketAddress::toString))
                .orElse(null);
    }
}

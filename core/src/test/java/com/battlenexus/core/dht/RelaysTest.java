package com.battlenexus.core.dht;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Volunteer relays: reachability, listing and picking, on a private 20-node DHT over localhost UDP. */
class RelaysTest {
    static final InetAddress LO = InetAddress.getLoopbackAddress();
    static final List<DhtClient> network = new ArrayList<>();
    static InetSocketAddress seed;
    static final Duration T = Duration.ofSeconds(4);

    @BeforeAll
    static void buildNetwork() throws Exception {
        DhtClient first = new DhtClient(new DatagramSocket(new InetSocketAddress(LO, 0)), null, false, List.of());
        network.add(first);
        seed = new InetSocketAddress(LO, first.localPort());
        for (int i = 1; i < 20; i++) network.add(new DhtClient(new DatagramSocket(new InetSocketAddress(LO, 0)), null, false, List.of(seed)));
        for (int round = 0; round < 2; round++) {
            for (DhtClient n : network) n.getPeers(DhtClient.sha1(UUID.randomUUID().toString().getBytes()), Duration.ofSeconds(3));
        }
    }

    @AfterAll
    static void tearDown() {
        network.forEach(DhtClient::close);
    }

    static DhtClient node(boolean readOnly) throws Exception {
        return new DhtClient(new DatagramSocket(new InetSocketAddress(LO, 0)), null, readOnly, List.of(seed));
    }

    static InetSocketAddress addr(DhtClient d) {
        return new InetSocketAddress(LO, d.localPort());
    }

    @Test
    void onlyQueriesFromNodesWeNeverWroteToProveStrangersCanReachUs() throws Exception {
        try (DhtClient volunteer = node(false); DhtClient friend = node(false)) {
            // We write to friend first: its queries back would pass any NAT, so they prove nothing.
            volunteer.query(addr(friend), "ping", Map.of()).get(3, TimeUnit.SECONDS);
            friend.query(addr(volunteer), "ping", Map.of()).get(3, TimeUnit.SECONDS);
            assertEquals(0, volunteer.strangersHeardFrom());
            assertFalse(Relays.reachable(volunteer));

            List<DhtClient> strangers = new ArrayList<>();
            try {
                for (int i = 0; i < Relays.MIN_STRANGERS; i++) {
                    DhtClient s = node(true);
                    strangers.add(s);
                    s.query(addr(volunteer), "ping", Map.of()).get(3, TimeUnit.SECONDS);
                }
                assertEquals(Relays.MIN_STRANGERS, volunteer.strangersHeardFrom());
                assertTrue(Relays.reachable(volunteer));
            } finally {
                strangers.forEach(DhtClient::close);
            }
        }
    }

    @Test
    void aReadOnlyPlayerNeverClaimsToBeReachable() throws Exception {
        try (DhtClient player = node(true); DhtClient other = node(false)) {
            assertThrows(Exception.class, () -> other.query(addr(player), "ping", Map.of()).get(2, TimeUnit.SECONDS));
            assertEquals(0, player.strangersHeardFrom());
        }
    }

    @Test
    void bothPlayersFindTheListedRelaysAndPickTheSameOne() throws Exception {
        try (DhtClient r1 = node(false); DhtClient r2 = node(false); DhtClient a = node(true); DhtClient b = node(true)) {
            assertTrue(Relays.announce(r1, T) > 0);
            assertTrue(Relays.announce(r2, T) > 0);
            Set<InetSocketAddress> seenByA = Relays.find(a, T), seenByB = Relays.find(b, T);
            assertTrue(seenByA.containsAll(List.of(addr(r1), addr(r2))), "A saw " + seenByA);
            assertEquals(seenByA, seenByB);
            String match = UUID.randomUUID().toString();
            List<InetSocketAddress> players = List.of(addr(a), addr(b));
            InetSocketAddress pickA = Relays.choose(match, seenByA, players), pickB = Relays.choose(match, seenByB, players);
            assertNotNull(pickA);
            assertEquals(pickA, pickB);
            // A player is never picked as the relay for their own match.
            assertNull(Relays.choose(match, List.of(addr(a)), players));
        }
    }
}

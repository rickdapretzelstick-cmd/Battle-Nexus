package com.battlenexus.core.dht;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs the real client code against a private DHT of 30 answering nodes on localhost UDP. Nothing is
 * mocked: every message is bencoded, sent over a socket, and parsed by another node.
 */
class DhtClientTest {

    static final InetAddress LO = InetAddress.getLoopbackAddress();
    static final List<DhtClient> network = new ArrayList<>();
    static InetSocketAddress seed;

    static DatagramSocket loopbackSocket() throws Exception {
        return new DatagramSocket(new InetSocketAddress(LO, 0));
    }

    @BeforeAll
    static void buildNetwork() throws Exception {
        DhtClient first = new DhtClient(loopbackSocket(), null, false, List.of());
        network.add(first);
        seed = new InetSocketAddress(LO, first.localPort());
        for (int i = 1; i < 30; i++) network.add(new DhtClient(loopbackSocket(), null, false, List.of(seed)));
        // Let the nodes find each other, as real nodes do by looking up random keys.
        for (int round = 0; round < 2; round++) {
            for (DhtClient n : network) n.getPeers(Rendezvous.sha1(UUID.randomUUID().toString()), Duration.ofSeconds(3));
        }
    }

    @AfterAll
    static void tearDown() {
        network.forEach(DhtClient::close);
    }

    static DhtClient player() throws Exception {
        return new DhtClient(loopbackSocket(), null, true, List.of(seed));
    }

    @Test
    void twoPlayersMeetUnderAQueueKey() throws Exception {
        try (DhtClient a = player(); DhtClient b = player()) {
            byte[] key = Rendezvous.queueKey("SINGLES/LEVEL_50", "test-" + UUID.randomUUID(), 1);

            DhtClient.AnnounceResult announced = a.announce(key, Duration.ofSeconds(5));
            assertTrue(announced.stored() >= 4, "announce should land on several of the closest nodes, got " + announced.stored());

            DhtClient.LookupResult found = b.getPeers(key, Duration.ofSeconds(5));
            InetSocketAddress aSeen = new InetSocketAddress(LO, a.localPort());
            assertTrue(found.peers().contains(aSeen), "b should find a at " + aSeen + " but found " + found.peers());
            assertFalse(found.peers().stream().anyMatch(b::isSelf));

            // Both learned how the network sees them (BEP 42 "ip"), which hole punching will need.
            assertEquals(aSeen, a.externalAddress());
            assertEquals(new InetSocketAddress(LO, b.localPort()), b.externalAddress());
            assertTrue(a.isSelf(aSeen));
        }
    }

    @Test
    void anUnrelatedKeyFindsNobody() throws Exception {
        try (DhtClient a = player(); DhtClient b = player()) {
            a.announce(Rendezvous.queueKey("SINGLES/LEVEL_50", "x", 7), Duration.ofSeconds(5));
            DhtClient.LookupResult other = b.getPeers(Rendezvous.queueKey("DOUBLES/LEVEL_50", "x", 7), Duration.ofSeconds(5));
            assertTrue(other.peers().isEmpty(), "found " + other.peers());
            assertTrue(other.responded() >= DhtClient.K);
        }
    }

    @Test
    void anAnnounceWithAForgedTokenIsRefused() throws Exception {
        try (DhtClient a = player(); DhtClient b = player()) {
            byte[] key = Rendezvous.sha1("forged-" + UUID.randomUUID());
            Map<String, Object> args = new HashMap<>();
            args.put("info_hash", key);
            args.put("port", 4444L);
            args.put("token", new byte[] {1, 2, 3, 4, 5, 6, 7, 8});
            ExecutionException e = assertThrows(ExecutionException.class,
                    () -> a.query(seed, "announce_peer", args).get(3, TimeUnit.SECONDS));
            assertInstanceOf(DhtClient.KrpcError.class, e.getCause());
            assertEquals(203, ((DhtClient.KrpcError) e.getCause()).code);
            assertTrue(b.getPeers(key, Duration.ofSeconds(5)).peers().isEmpty());
        }
    }

    @Test
    void readOnlyPlayersStayOutOfRoutingTables() throws Exception {
        try (DhtClient a = player()) {
            a.getPeers(Rendezvous.sha1("ro-" + UUID.randomUUID()), Duration.ofSeconds(5));
            InetSocketAddress me = new InetSocketAddress(LO, a.localPort());
            for (DhtClient n : network) assertFalse(n.knows(me), "a read-only player ended up in a routing table");
            // and it doesn't answer queries it receives
            try (DhtClient asker = player()) {
                CompletableFuture<byte[]> ping = asker.ping(me);
                assertThrows(ExecutionException.class, () -> ping.get(4, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void otherDatagramsOnTheSameSocketReachTheGame() throws Exception {
        try (DhtClient a = player(); DhtClient b = player()) {
            CompletableFuture<String> got = new CompletableFuture<>();
            b.onRawDatagram((from, data) -> got.complete(from.getPort() + ":" + new String(data)));
            a.sendRaw(new InetSocketAddress(LO, b.localPort()), "\u0001hello".getBytes());
            assertEquals(a.localPort() + ":\u0001hello", got.get(3, TimeUnit.SECONDS));
            assertThrows(IllegalArgumentException.class, () -> a.sendRaw(seed, "d1:ae".getBytes()));
            // and the DHT side of b still works while raw traffic flows
            assertNotNull(b.ping(seed).get(3, TimeUnit.SECONDS));
        }
    }

    @Test
    void aLookupWithNobodyAnsweringEndsWithinItsBudget() throws Exception {
        DatagramSocket dead = loopbackSocket();
        InetSocketAddress deadAddress = new InetSocketAddress(LO, dead.getLocalPort());
        dead.close();
        try (DhtClient lonely = new DhtClient(loopbackSocket(), null, true, List.of(deadAddress))) {
            long t0 = System.nanoTime();
            DhtClient.LookupResult r = lonely.getPeers(Rendezvous.sha1("nobody"), Duration.ofMillis(1500));
            long ms = (System.nanoTime() - t0) / 1_000_000;
            assertEquals(0, r.responded());
            assertTrue(ms < 3000, "took " + ms + " ms");
        }
    }

    /**
     * Regression: on Windows, a datagram sent to a closed port makes the next receive() throw "connection
     * reset". That used to stop the receive loop for good, so one reply to a player who had just left made
     * a node (or a player's own DHT client) deaf.
     */
    @Test
    void talkingToAClosedPortDoesNotDeafenTheSocket() throws Exception {
        DatagramSocket gone = loopbackSocket();
        InetSocketAddress goneAddress = new InetSocketAddress(LO, gone.getLocalPort());
        gone.close();
        try (DhtClient a = player()) {
            for (int i = 0; i < 3; i++) {
                CompletableFuture<byte[]> dead = a.ping(goneAddress);
                assertThrows(ExecutionException.class, () -> dead.get(3, TimeUnit.SECONDS));
                assertNotNull(a.ping(seed).get(3, TimeUnit.SECONDS), "the client stopped hearing answers");
            }
        }
    }

    @Test
    void queueKeysAgreeAcrossGamesAndRollOver() {
        assertArrayEquals(Rendezvous.queueKey("S", "f", 5), Rendezvous.queueKey("S", "f", 5));
        assertFalse(java.util.Arrays.equals(Rendezvous.queueKey("S", "f", 5), Rendezvous.queueKey("S", "f", 6)));
        assertFalse(java.util.Arrays.equals(Rendezvous.queueKey("S", "f", 5), Rendezvous.queueKey("S", "g", 5)));
        assertEquals(Rendezvous.window(0), Rendezvous.window(Rendezvous.WINDOW_MS - 1));
        assertEquals(Rendezvous.window(0) + 1, Rendezvous.window(Rendezvous.WINDOW_MS));
    }

    /**
     * The phase 2 milestone on the real, public BitTorrent DHT: one game announces, a second finds it.
     * Needs internet; run with {@code gradlew :core:test -PrealDht=true --tests *DhtClientTest*}.
     */
    @Test
    @EnabledIfSystemProperty(named = "nexus.realDht", matches = "true")
    void twoGamesFindEachOtherOnThePublicDht() throws Exception {
        try (DhtClient a = DhtClient.open(); DhtClient b = DhtClient.open()) {
            a.setLog(s -> System.out.println("[a] " + s));
            b.setLog(s -> System.out.println("[b] " + s));
            byte[] key = Rendezvous.sha1("battle-nexus/v1/spike/" + UUID.randomUUID());

            long t0 = System.nanoTime();
            DhtClient.AnnounceResult announced = a.announce(key, Duration.ofSeconds(8));
            long announceMs = (System.nanoTime() - t0) / 1_000_000;
            System.out.println("[a] announced in " + announceMs + " ms, stored on " + announced.stored()
                    + " nodes; DHT sees a as " + a.externalAddress());
            assertTrue(announced.stored() > 0, "no DHT node accepted the announce");
            assertNotNull(a.externalAddress(), "no node told us our public address");

            long t1 = System.nanoTime();
            boolean found = false;
            while (!found && System.nanoTime() - t1 < 10_000_000_000L) {
                DhtClient.LookupResult r = b.getPeers(key, Duration.ofSeconds(5));
                found = r.peers().contains(a.externalAddress());
                System.out.println("[b] lookup: " + r.responded() + "/" + r.queried() + " answered, peers " + r.peers().size()
                        + (found ? " - found a" : ""));
            }
            long findMs = (System.nanoTime() - t1) / 1_000_000;
            System.out.println("[b] " + (found ? "found a" : "did NOT find a") + " after " + findMs + " ms");
            assertTrue(found, "b did not find a within 10 s");
        }
    }
}

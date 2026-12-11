package com.battlenexus.core.net;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Peer connections carried over message brokers: an in-memory broker that behaves like several public
 * ones at once (every message twice, late, out of order, some lost), and, with internet, the real brokers.
 */
class BrokerDatagramsTest {
    static final PeerConnection.Options OPTS = new PeerConnection.Options(800, 15000, 300, 1200, 8000);
    final List<AutoCloseable> cleanup = new ArrayList<>();

    @AfterEach
    void closeAll() throws Exception {
        Collections.reverse(cleanup);
        for (AutoCloseable c : cleanup) c.close();
    }

    /** Topics in memory. Each message is delivered {@code copies} times after a random delay; {@code loss} of copies vanish. */
    static final class MemoryBus implements MessageBus, AutoCloseable {
        final Map<String, List<Consumer<byte[]>>> subs = new ConcurrentHashMap<>();
        final ScheduledExecutorService pool = Executors.newScheduledThreadPool(4);
        final Random random = new Random(7);
        final int copies;
        final double loss;
        volatile int published;

        MemoryBus(int copies, double loss) {
            this.copies = copies;
            this.loss = loss;
        }

        @Override
        public void publish(String topic, byte[] payload) {
            published++;
            for (Consumer<byte[]> h : subs.getOrDefault(topic, List.of())) {
                for (int i = 0; i < copies; i++) {
                    double r;
                    long delay;
                    synchronized (random) {
                        r = random.nextDouble();
                        delay = 20 + random.nextInt(120);
                    }
                    if (r < loss) continue;
                    pool.schedule(() -> h.accept(payload.clone()), delay, TimeUnit.MILLISECONDS);
                }
            }
        }

        @Override
        public void subscribe(String topic, Consumer<byte[]> handler) {
            subs.computeIfAbsent(topic, t -> new CopyOnWriteArrayList<>()).add(handler);
        }

        @Override
        public void unsubscribe(String topic, Consumer<byte[]> handler) {
            List<Consumer<byte[]>> l = subs.get(topic);
            if (l != null) l.remove(handler);
        }

        @Override
        public boolean connected() { return true; }

        @Override
        public void close() { pool.shutdownNow(); }
    }

    PeerMux mux(MessageBus bus) {
        BrokerDatagrams d = new BrokerDatagrams(bus);
        PeerMux m = new PeerMux(d);
        cleanup.add(d);
        cleanup.add(m);
        return m;
    }

    /** Connects two ends over {@code a} and {@code b} and has them exchange 40 messages each way, some bigger than a fragment. */
    void exchange(MessageBus a, MessageBus b, long openWithinMs) throws Exception {
        byte[] pair = PeerMux.pairId("broker-test-" + System.nanoTime());
        PeerConnectionTest.End x = new PeerConnectionTest.End(), y = new PeerConnectionTest.End();
        // Addresses are only names over brokers: a symmetric NAT could show any port, and it still works.
        x.conn = mux(a).connect(pair, new InetSocketAddress("203.0.113.7", 1111), null, OPTS, x);
        y.conn = mux(b).connect(pair, new InetSocketAddress("198.51.100.9", 2222), null, OPTS, y);
        x.opened.get(openWithinMs, TimeUnit.MILLISECONDS);
        y.opened.get(openWithinMs, TimeUnit.MILLISECONDS);
        assertEquals(y.conn.sessionTranscript(), x.conn.sessionTranscript(), "both ends agree on the encrypted session");
        String big = "x".repeat(2500);
        for (int i = 0; i < 40; i++) {
            x.conn.send("x" + i + (i % 10 == 0 ? big : ""));
            y.conn.send("y" + i);
        }
        y.waitFor(40, 20000);
        x.waitFor(40, 20000);
        for (int i = 0; i < 40; i++) {
            assertEquals("x" + i + (i % 10 == 0 ? big : ""), y.got.get(i), "in order, once each");
            assertEquals("y" + i, x.got.get(i));
        }
    }

    @Test
    void connectionsWorkOverBrokersThatRepeatAndReorder() throws Exception {
        MemoryBus bus = new MemoryBus(3, 0.0);
        cleanup.add(bus);
        exchange(bus, bus, 5000);
    }

    @Test
    void connectionsSurviveLostBrokerMessages() throws Exception {
        MemoryBus bus = new MemoryBus(1, 0.2);
        cleanup.add(bus);
        exchange(bus, bus, 8000);
    }

    @Test
    void otherPairsOnTheSameBrokerAreNotMixedIn() throws Exception {
        MemoryBus bus = new MemoryBus(1, 0.0);
        cleanup.add(bus);
        PeerMux a = mux(bus), b = mux(bus), c = mux(bus);
        PeerConnectionTest.End x = new PeerConnectionTest.End(), y = new PeerConnectionTest.End(), z = new PeerConnectionTest.End();
        x.conn = a.connect(PeerMux.pairId("one"), new InetSocketAddress("203.0.113.7", 1), null, OPTS, x);
        y.conn = b.connect(PeerMux.pairId("one"), new InetSocketAddress("203.0.113.8", 1), null, OPTS, y);
        z.conn = c.connect(PeerMux.pairId("two"), new InetSocketAddress("203.0.113.9", 1), null, OPTS, z);
        x.opened.get(5, TimeUnit.SECONDS);
        x.conn.send("hello");
        y.waitFor(1, 5000);
        Thread.sleep(1500);
        assertFalse(z.opened.isDone(), "a connection with nobody on its topic never opens");
        assertTrue(z.got.isEmpty());
    }

    /** Needs internet: which candidate broker addresses accept us (prints only). */
    @Test
    @EnabledIfSystemProperty(named = "nexus.brokerProbe", matches = "true")
    void probeBrokerAddresses() throws Exception {
        List<String> candidates = List.of(System.getProperty("nexus.brokerCandidates").split(","));
        List<MqttBroker> all = new ArrayList<>();
        for (String u : candidates) {
            MqttBroker m = new MqttBroker(java.net.URI.create(u));
            m.setLog(s -> System.out.println("[probe] " + s));
            all.add(m);
            cleanup.add(m);
        }
        Thread.sleep(12000);
        for (MqttBroker m : all) System.out.println("[probe] RESULT " + m.uri + " -> " + (m.connected() ? "UP" : "down"));
    }

    /** Needs internet: {@code gradlew :core:test -PrealDht=true --tests *BrokerDatagramsTest* -i}. */
    @Test
    @EnabledIfSystemProperty(named = "nexus.realDht", matches = "true")
    void twoGamesConnectThroughThePublicBrokers() throws Exception {
        BrokerSet a = new BrokerSet(BrokerSet.PUBLIC), b = new BrokerSet(BrokerSet.PUBLIC);
        cleanup.add(a);
        cleanup.add(b);
        a.setLog(s -> System.out.println("[a] " + s));
        long t0 = System.currentTimeMillis();
        while ((a.connectedCount() < BrokerSet.PUBLIC.size() || b.connectedCount() < BrokerSet.PUBLIC.size())
                && System.currentTimeMillis() - t0 < 15000) Thread.sleep(100);
        System.out.println("[brokers] connected: a " + a.connectedCount() + ", b " + b.connectedCount() + " of " + BrokerSet.PUBLIC.size()
                + " after " + (System.currentTimeMillis() - t0) + " ms");
        for (MqttBroker m : a.brokers) System.out.println("[brokers] " + m.uri.getHost() + ": " + (m.connected() ? "up" : "DOWN"));
        assertTrue(a.connected() && b.connected(), "at least one public broker is reachable");
        long t1 = System.currentTimeMillis();
        exchange(a, b, 15000);
        System.out.println("[brokers] connected, proved the session and exchanged 80 messages in " + (System.currentTimeMillis() - t1) + " ms");
    }
}

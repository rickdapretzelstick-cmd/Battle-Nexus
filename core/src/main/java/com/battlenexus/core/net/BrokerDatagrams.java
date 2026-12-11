package com.battlenexus.core.net;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * {@link PeerConnection} packets carried over message brokers instead of UDP, so two players connect no
 * matter how strict their routers are: both only make outgoing connections to the brokers.
 *
 * <p>Each connection's packets go to a topic named after its pair id (which both sides derive from the
 * match id), subscribed when the connection first sends. Every message carries a random sender id and a
 * counter: our own messages coming back and copies from the other brokers are dropped. Addresses mean
 * nothing here: packets arriving on a topic are reported as coming from the address that connection
 * sends to, so {@link PeerConnection} works unchanged.
 */
public final class BrokerDatagrams implements Datagrams, AutoCloseable {
    static final String PREFIX = "battle-nexus/v1/p/";
    private static final long IDLE_MS = 120_000;
    /** Packets are gathered this long into one broker message, and at most one message goes out per {@link #GAP_MS} per topic. */
    static final long GATHER_MS = 15, GAP_MS = 50;
    /** Largest broker message: packets beyond it wait for the next one. */
    static final int MAX_MESSAGE = 24_000;

    private final MessageBus bus;
    private final long sender = new SecureRandom().nextLong();
    private final AtomicInteger counter = new AtomicInteger();
    private final Map<String, Topic> topics = new ConcurrentHashMap<>();
    private final ScheduledFuture<?> sweeper;
    private volatile BiConsumer<InetSocketAddress, byte[]> receiver = (a, b) -> { };

    private final class Topic {
        final String name;
        volatile InetSocketAddress peer;
        volatile long lastSent;
        final Map<Long, Boolean> seen = new LinkedHashMap<>(256, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, Boolean> e) { return size() > 4096; }
        };
        final Consumer<byte[]> handler = this::onMessage;
        final java.util.ArrayDeque<byte[]> pending = new java.util.ArrayDeque<>();
        boolean flushScheduled;
        long nextAllowed;

        Topic(String name, InetSocketAddress peer) {
            this.name = name;
            this.peer = peer;
        }

        /** A broker message: sender id, counter, then packets each with a 2-byte length. */
        void onMessage(byte[] m) {
            if (m.length < 12 + 2) return;
            ByteBuffer b = ByteBuffer.wrap(m);
            long from = b.getLong();
            int n = b.getInt();
            if (from == sender) return; // our own, back from the broker
            long key = from * 31 + n;
            synchronized (seen) {
                if (seen.put(key, Boolean.TRUE) != null) return; // the same message through another broker
            }
            while (b.remaining() >= 2) {
                int len = b.getShort() & 0xFFFF;
                if (len > b.remaining()) return;
                byte[] data = new byte[len];
                b.get(data);
                receiver.accept(peer, data);
            }
        }

        /** Sends what has gathered, as one message; more waits for the next turn. */
        void flush() {
            ByteBuffer m;
            synchronized (this) {
                flushScheduled = false;
                if (pending.isEmpty()) return;
                int size = 12;
                List<byte[]> take = new ArrayList<>();
                while (!pending.isEmpty() && (take.isEmpty() || size + 2 + pending.peek().length <= MAX_MESSAGE)) {
                    byte[] p = pending.poll();
                    take.add(p);
                    size += 2 + p.length;
                }
                m = ByteBuffer.allocate(size);
                m.putLong(sender).putInt(counter.incrementAndGet());
                for (byte[] p : take) m.putShort((short) p.length).put(p);
                nextAllowed = System.currentTimeMillis() + GAP_MS;
                if (!pending.isEmpty()) schedule(GAP_MS);
            }
            bus.publish(name, m.array());
        }

        /** Holds the lock. */
        void schedule(long delay) {
            if (flushScheduled) return;
            flushScheduled = true;
            MqttBroker.TIMER.schedule(this::flush, delay, TimeUnit.MILLISECONDS);
        }
    }

    public BrokerDatagrams(MessageBus bus) {
        this.bus = bus;
        this.sweeper = MqttBroker.TIMER.scheduleWithFixedDelay(this::sweep, 30, 30, TimeUnit.SECONDS);
    }

    /** The topic a connection with this pair id uses. */
    static String topic(byte[] pair) {
        return PREFIX + HexFormat.of().formatHex(pair, 0, 8);
    }

    @Override
    public void send(InetSocketAddress to, byte[] data) {
        if (data.length < 9 || (data[0] != PeerConnection.HELLO && data[0] != PeerConnection.DATA)) return;
        String name = PREFIX + HexFormat.of().formatHex(data, 1, 9);
        Topic t = topics.computeIfAbsent(name, k -> {
            Topic n = new Topic(k, to);
            bus.subscribe(k, n.handler);
            return n;
        });
        if (to != null) t.peer = to;
        long now = System.currentTimeMillis();
        t.lastSent = now;
        synchronized (t) {
            if (t.pending.size() > 512) t.pending.poll(); // a stalled broker: drop the oldest (it will be sent again)
            t.pending.add(data.clone());
            t.schedule(Math.max(GATHER_MS, t.nextAllowed - now));
        }
    }

    @Override
    public void setReceiver(BiConsumer<InetSocketAddress, byte[]> receiver) { this.receiver = receiver; }

    /** Leaves topics no connection has sent on for a while (the connection is over). */
    private void sweep() {
        long now = System.currentTimeMillis();
        for (Topic t : topics.values()) {
            if (now - t.lastSent > IDLE_MS && topics.remove(t.name, t)) bus.unsubscribe(t.name, t.handler);
        }
    }

    /** Topics currently subscribed (for tests). */
    int openTopics() { return topics.size(); }

    @Override
    public void close() {
        sweeper.cancel(false);
        for (Topic t : topics.values()) bus.unsubscribe(t.name, t.handler);
        topics.clear();
    }
}

package com.battlenexus.core.net;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Shares one UDP socket between any number of {@link PeerConnection}s (routed by pair id) and, if this
 * player volunteers, a {@link RelayNode}. Drives the connections' timers.
 */
public final class PeerMux implements AutoCloseable {
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "battle-nexus-net-timer");
        t.setDaemon(true);
        return t;
    });

    private final Datagrams io;
    private final Map<String, PeerConnection> connections = new ConcurrentHashMap<>();
    private volatile RelayNode relay;
    private final ScheduledFuture<?> ticker;

    public PeerMux(Datagrams io) {
        this.io = io;
        io.setReceiver(this::onDatagram);
        ticker = TIMER.scheduleAtFixedRate(this::tick, 25, 25, TimeUnit.MILLISECONDS);
    }

    /** Pair id both sides derive from the match id. */
    public static byte[] pairId(String matchId) {
        return Arrays.copyOf(com.battlenexus.core.dht.Rendezvous.sha1("battle-nexus/v1/pair/" + matchId), 8);
    }

    /**
     * Starts connecting to the other player.
     *
     * @param peerDirect their public address from the DHT, or null to use only the relay
     * @param relay      a relay both sides agreed on, or null for direct only
     */
    public PeerConnection connect(byte[] pair, InetSocketAddress peerDirect, InetSocketAddress relay,
                                  PeerConnection.Options options, PeerConnection.Listener listener) {
        PeerConnection c = new PeerConnection(this, pair, peerDirect, relay, options, listener);
        if (connections.putIfAbsent(key(pair, 0), c) != null) throw new IllegalStateException("already connected for this pair");
        return c;
    }

    /** Also forward packets for other players (volunteer relay). */
    public void serveRelay(RelayNode node) { this.relay = node; }

    void unregister(PeerConnection c) { connections.remove(key(c.pair, 0), c); }

    void send(InetSocketAddress to, byte[] data) {
        try {
            io.send(to, data);
        } catch (IOException ignored) {
            // UDP: a failed send is a lost packet, which the protocol already handles
        }
    }

    private static String key(byte[] b, int off) {
        return HexFormat.of().formatHex(b, off, off + 8);
    }

    private void onDatagram(InetSocketAddress from, byte[] data) {
        if (data.length < 9) return;
        switch (data[0]) {
            case PeerConnection.HELLO, PeerConnection.DATA -> {
                PeerConnection c = connections.get(key(data, 1));
                if (c != null) c.receive(from, data, false);
            }
            case PeerConnection.RELAYED -> {
                if (data.length < 10) return;
                PeerConnection c = connections.get(key(data, 2));
                if (c != null && from.equals(c.relay)) c.receive(from, Arrays.copyOfRange(data, 1, data.length), true);
            }
            case PeerConnection.RELAY_TO -> {
                RelayNode r = relay;
                if (r != null) r.handle(from, data, this::send);
            }
            default -> {}
        }
    }

    private void tick() {
        for (PeerConnection c : connections.values()) {
            try {
                c.tick();
            } catch (RuntimeException ignored) {
                // one broken connection must not stop the others
            }
        }
    }

    @Override
    public void close() {
        ticker.cancel(false);
        for (PeerConnection c : connections.values()) c.close("game closed");
        connections.clear();
    }
}

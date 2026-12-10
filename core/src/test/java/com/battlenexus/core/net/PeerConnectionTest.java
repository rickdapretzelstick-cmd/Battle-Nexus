package com.battlenexus.core.net;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Two ends of a {@link PeerConnection} over real UDP sockets on this machine, through software NATs,
 * lossy links, tampering links and a real {@link RelayNode}.
 */
class PeerConnectionTest {

    static final InetAddress LO = InetAddress.getLoopbackAddress();
    /** Stands in for a DHT node that tells each player its public address. */
    static final InetSocketAddress OBSERVER = new InetSocketAddress(LO, 9);
    static final PeerConnection.Options FAST = new PeerConnection.Options(800, 8000, 300, 1200, 6000);

    final List<AutoCloseable> cleanup = new ArrayList<>();

    @AfterEach
    void closeAll() throws Exception {
        Collections.reverse(cleanup);
        for (AutoCloseable c : cleanup) c.close();
    }

    /** One player's end: what it was told, in order. */
    static final class End implements PeerConnection.Listener {
        final List<String> got = Collections.synchronizedList(new ArrayList<>());
        final CompletableFuture<PeerConnection.Path> opened = new CompletableFuture<>();
        final CompletableFuture<String> closed = new CompletableFuture<>();
        volatile PeerConnection.Path changedTo;
        volatile boolean closedByPeer;
        PeerConnection conn;

        @Override public void onMessage(String m) { got.add(m); }
        @Override public void onOpen(PeerConnection.Path p) { opened.complete(p); }
        @Override public void onPathChanged(PeerConnection.Path p) { changedTo = p; }
        @Override public void onClosed(String reason, boolean byPeer) { closedByPeer = byPeer; closed.complete(reason); }

        void waitFor(int count, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (got.size() < count && System.currentTimeMillis() < end) Thread.sleep(10);
            assertEquals(count, got.size(), "messages arrived: " + got.size());
        }
    }

    SocketDatagrams socket() throws IOException {
        SocketDatagrams s = new SocketDatagrams(new InetSocketAddress(LO, 0));
        cleanup.add(s);
        return s;
    }

    EmulatedNat nat(EmulatedNat.Kind kind) {
        EmulatedNat n = new EmulatedNat(kind);
        cleanup.add(n);
        return n;
    }

    PeerMux mux(Datagrams io) {
        PeerMux m = new PeerMux(io);
        cleanup.add(m);
        return m;
    }

    /** A volunteer relay on its own socket. */
    record Relay(RelayNode node, InetSocketAddress address) {}

    Relay relay() throws IOException {
        SocketDatagrams s = socket();
        RelayNode node = new RelayNode();
        mux(s).serveRelay(node);
        return new Relay(node, s.localAddress());
    }

    End[] pair(PeerMux ma, InetSocketAddress aPublic, PeerMux mb, InetSocketAddress bPublic, InetSocketAddress relay) {
        byte[] pair = PeerMux.pairId(UUID.randomUUID().toString());
        End a = new End(), b = new End();
        a.conn = ma.connect(pair, bPublic, relay, FAST, a);
        b.conn = mb.connect(pair, aPublic, relay, FAST, b);
        return new End[] {a, b};
    }

    static List<String> numbered(String prefix, int n) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(prefix + i);
        return out;
    }

    // ------------------------------------------------------------------

    @Test
    void connectsDirectlyAndDeliversEverythingInOrder() throws Exception {
        SocketDatagrams sa = socket(), sb = socket();
        End[] e = pair(mux(sa), sa.localAddress(), mux(sb), sb.localAddress(), null);
        // Sent before the connection is even open: it must be queued, not lost.
        List<String> fromA = numbered("a", 300);
        String big = "X".repeat(150_000) + "end"; // a team JSON is a few KB; this is far bigger
        fromA.forEach(e[0].conn::send);
        e[0].conn.send(big);
        e[1].conn.send("hi from b");

        assertEquals(PeerConnection.Path.DIRECT, e[0].opened.get(3, TimeUnit.SECONDS));
        assertEquals(PeerConnection.Path.DIRECT, e[1].opened.get(3, TimeUnit.SECONDS));
        e[1].waitFor(301, 10_000);
        assertEquals(fromA, e[1].got.subList(0, 300));
        assertEquals(big, e[1].got.get(300));
        e[0].waitFor(1, 3000);
        assertEquals("hi from b", e[0].got.get(0));
    }

    /** Drops a share of packets on the way out and again on the way in (0.2 each is about 36% lost end to end), and sometimes delivers one twice. */
    static Datagrams lossy(Datagrams inner, double drop, long seed) {
        Random rnd = new Random(seed);
        return new Datagrams() {
            @Override
            public void send(InetSocketAddress to, byte[] data) throws IOException {
                synchronized (rnd) {
                    if (rnd.nextDouble() < drop) return;
                    if (rnd.nextDouble() < 0.05) inner.send(to, data);
                }
                inner.send(to, data);
            }

            @Override
            public void setReceiver(BiConsumer<InetSocketAddress, byte[]> r) {
                inner.setReceiver((from, data) -> {
                    synchronized (rnd) {
                        if (rnd.nextDouble() < drop) return;
                    }
                    r.accept(from, data);
                });
            }
        };
    }

    @Test
    void survivesHeavyPacketLoss() throws Exception {
        SocketDatagrams sa = socket(), sb = socket();
        End[] e = pair(mux(lossy(sa, 0.2, 1)), sa.localAddress(), mux(lossy(sb, 0.2, 2)), sb.localAddress(), null);
        List<String> fromA = numbered("move-", 200), fromB = numbered("reply-", 200);
        fromA.forEach(e[0].conn::send);
        fromB.forEach(e[1].conn::send);
        e[1].waitFor(200, 20_000);
        e[0].waitFor(200, 20_000);
        assertEquals(fromA, e[1].got);
        assertEquals(fromB, e[0].got);
    }

    @Test
    void alteredPacketsAreThrownAwayAndResent() throws Exception {
        SocketDatagrams sa = socket(), sb = socket();
        AtomicInteger altered = new AtomicInteger();
        Random rnd = new Random(3);
        Datagrams tampering = new Datagrams() {
            @Override
            public void send(InetSocketAddress to, byte[] data) throws IOException {
                if (data[0] == PeerConnection.DATA && data.length > 20 && rnd.nextInt(4) == 0) {
                    data = data.clone();
                    data[data.length - 20] ^= 0x01; // flip one bit in the ciphertext
                    altered.incrementAndGet();
                }
                sa.send(to, data);
            }

            @Override
            public void setReceiver(BiConsumer<InetSocketAddress, byte[]> r) { sa.setReceiver(r); }
        };
        End[] e = pair(mux(tampering), sa.localAddress(), mux(sb), sb.localAddress(), null);
        List<String> fromA = numbered("{\"t\":\"reveal\",\"choice\":\"move ", 100);
        fromA.forEach(e[0].conn::send);
        e[1].waitFor(100, 15_000);
        assertEquals(fromA, e[1].got, "only the real messages, unchanged");
        assertTrue(altered.get() > 5);
        assertTrue(e[1].conn.tamperedDropped() > 0);
    }

    @Test
    void holePunchingWorksThroughTwoHomeRouters() throws Exception {
        EmulatedNat na = nat(EmulatedNat.Kind.CONE), nb = nat(EmulatedNat.Kind.CONE);
        InetSocketAddress aPublic = na.publicAddressSeenBy(OBSERVER), bPublic = nb.publicAddressSeenBy(OBSERVER);
        Relay relay = relay();
        End[] e = pair(mux(na), aPublic, mux(nb), bPublic, relay.address());
        e[0].conn.send("hello through the routers");
        assertEquals(PeerConnection.Path.DIRECT, e[0].opened.get(3, TimeUnit.SECONDS));
        assertEquals(PeerConnection.Path.DIRECT, e[1].opened.get(3, TimeUnit.SECONDS));
        e[1].waitFor(1, 3000);
        assertEquals(0, relay.node().forwardedPackets(), "the relay should not be needed");
    }

    @Test
    void routersThatCantBePunchedFallBackToARelayThatSeesOnlyCiphertext() throws Exception {
        EmulatedNat na = nat(EmulatedNat.Kind.SYMMETRIC), nb = nat(EmulatedNat.Kind.SYMMETRIC);
        InetSocketAddress aPublic = na.publicAddressSeenBy(OBSERVER), bPublic = nb.publicAddressSeenBy(OBSERVER);
        Relay relay = relay();
        StringBuilder relaySaw = new StringBuilder();
        relay.node().setTap((to, data) -> {
            synchronized (relaySaw) { relaySaw.append(new String(data, StandardCharsets.ISO_8859_1)); }
        });
        End[] e = pair(mux(na), aPublic, mux(nb), bPublic, relay.address());
        List<String> fromA = numbered("SECRET-MOVE-", 50);
        fromA.forEach(e[0].conn::send);
        e[1].conn.send("SECRET-REPLY");
        assertEquals(PeerConnection.Path.RELAY, e[0].opened.get(5, TimeUnit.SECONDS));
        assertEquals(PeerConnection.Path.RELAY, e[1].opened.get(5, TimeUnit.SECONDS));
        e[1].waitFor(50, 8000);
        e[0].waitFor(1, 8000);
        assertEquals(fromA, e[1].got);
        assertTrue(relay.node().forwardedPackets() > 50);
        synchronized (relaySaw) {
            assertFalse(relaySaw.toString().contains("SECRET"), "the relay could read the battle");
        }
    }

    @Test
    void aBlockedDirectPathUsesTheRelay() throws Exception {
        SocketDatagrams sa = socket(), sb = socket();
        Relay relay = relay();
        Datagrams aBlocked = Datagrams.blocking(sa, addr -> addr.equals(sb.localAddress()), () -> true);
        End[] e = pair(mux(aBlocked), sa.localAddress(), mux(sb), sb.localAddress(), relay.address());
        e[0].conn.send("via relay");
        assertEquals(PeerConnection.Path.RELAY, e[0].opened.get(5, TimeUnit.SECONDS));
        e[1].waitFor(1, 5000);
    }

    @Test
    void movesToTheRelayWhenTheDirectPathDiesMidBattle() throws Exception {
        SocketDatagrams sa = socket(), sb = socket();
        Relay relay = relay();
        AtomicBoolean cut = new AtomicBoolean(false);
        BooleanSupplier isCut = cut::get;
        Datagrams aIo = Datagrams.blocking(sa, addr -> addr.equals(sb.localAddress()), isCut);
        End[] e = pair(mux(aIo), sa.localAddress(), mux(sb), sb.localAddress(), relay.address());
        List<String> before = numbered("before-", 20), after = numbered("after-", 20);
        before.forEach(e[0].conn::send);
        assertEquals(PeerConnection.Path.DIRECT, e[0].opened.get(3, TimeUnit.SECONDS));
        e[1].waitFor(20, 5000);

        cut.set(true); // e.g. the router reboots and loses the mapping
        after.forEach(e[0].conn::send);
        e[1].waitFor(40, 10_000);
        List<String> all = new ArrayList<>(before);
        all.addAll(after);
        assertEquals(all, e[1].got, "nothing lost or reordered across the switch");
        assertEquals(PeerConnection.Path.RELAY, e[0].conn.path());
        assertEquals(PeerConnection.Path.RELAY, e[1].conn.path());
    }

    @Test
    void withNoWayThroughItGivesUpCleanly() throws Exception {
        SocketDatagrams sa = socket(), sb = socket();
        Datagrams aBlocked = Datagrams.blocking(sa, addr -> addr.equals(sb.localAddress()), () -> true);
        End[] e = pair(mux(aBlocked), sa.localAddress(), mux(sb), sb.localAddress(), null);
        assertEquals("couldn't reach the other player", e[0].closed.get(12, TimeUnit.SECONDS));
        assertEquals(PeerConnection.State.CLOSED, e[0].conn.state());
    }

    @Test
    void closingIsSeenByTheOtherSide() throws Exception {
        SocketDatagrams sa = socket(), sb = socket();
        End[] e = pair(mux(sa), sa.localAddress(), mux(sb), sb.localAddress(), null);
        e[0].opened.get(3, TimeUnit.SECONDS);
        e[1].opened.get(3, TimeUnit.SECONDS);
        e[0].conn.close("battle over");
        assertEquals("battle over", e[1].closed.get(3, TimeUnit.SECONDS));
        assertTrue(e[1].closedByPeer);
    }

    @Test
    void relayIgnoresAThirdAddressAndCapsBytes() {
        RelayNode node = new RelayNode(new RelayNode.Limits(10, 300, 30_000));
        List<InetSocketAddress> sentTo = new ArrayList<>();
        BiConsumer<InetSocketAddress, byte[]> send = (to, d) -> sentTo.add(to);
        InetSocketAddress a = new InetSocketAddress(LO, 1001), b = new InetSocketAddress(LO, 1002), c = new InetSocketAddress(LO, 1003);
        byte[] pairId = PeerMux.pairId("m");
        byte[] reg = packet(PeerConnection.RELAY_REGISTER, pairId, 0), data = packet(PeerConnection.DATA, pairId, 90);

        node.handle(a, reg, send);
        node.handle(b, reg, send);
        node.handle(c, data, send); // a stranger with the same pair id
        assertTrue(sentTo.isEmpty());
        assertEquals(1, node.refusedPackets());

        node.handle(a, data, send);
        node.handle(b, data, send);
        node.handle(a, data, send);
        assertEquals(List.of(b, a, b), sentTo);
        node.handle(a, data, send); // over the 300-byte cap
        assertEquals(3, sentTo.size());
        assertEquals(2, node.refusedPackets());
    }

    static byte[] packet(byte type, byte[] pairId, int body) {
        byte[] p = new byte[10 + body];
        p[0] = PeerConnection.RELAY_TO;
        p[1] = type;
        System.arraycopy(pairId, 0, p, 2, 8);
        return p;
    }
}

package com.battlenexus.core.net;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * A home router in software, on real loopback sockets. Its outside sockets are the "public" addresses.
 * Like nearly all routers it filters inbound traffic: a packet only gets in from an address the inside
 * host has already sent to (port-restricted).
 *
 * <ul>
 * <li>CONE: one outside port for everything the host sends. The address a DHT node sees is the one a
 *     peer can reach, so simultaneous sending punches through.</li>
 * <li>SYMMETRIC: a new outside port for every destination. The address the DHT saw is useless to a
 *     peer, so punching fails and only a relay works (common on mobile carriers and some offices).</li>
 * </ul>
 */
final class EmulatedNat implements Datagrams, AutoCloseable {
    enum Kind { CONE, SYMMETRIC }

    private final Kind kind;
    private final Map<InetSocketAddress, DatagramSocket> perDestination = new ConcurrentHashMap<>();
    private DatagramSocket cone;
    private final Set<InetSocketAddress> contacted = ConcurrentHashMap.newKeySet();
    private final List<DatagramSocket> all = new CopyOnWriteArrayList<>();
    private volatile BiConsumer<InetSocketAddress, byte[]> receiver = (a, b) -> {};

    EmulatedNat(Kind kind) {
        this.kind = kind;
    }

    /** The public address an outside observer (like a DHT node) sees when this host talks to it. */
    synchronized InetSocketAddress publicAddressSeenBy(InetSocketAddress observer) {
        contacted.add(observer);
        return (InetSocketAddress) socketFor(observer).getLocalSocketAddress();
    }

    @Override
    public void send(InetSocketAddress to, byte[] data) throws IOException {
        DatagramSocket s;
        synchronized (this) {
            contacted.add(to);
            s = socketFor(to);
        }
        s.send(new DatagramPacket(data, data.length, to));
    }

    @Override
    public void setReceiver(BiConsumer<InetSocketAddress, byte[]> receiver) {
        this.receiver = receiver;
    }

    private DatagramSocket socketFor(InetSocketAddress to) {
        if (kind == Kind.CONE) {
            if (cone == null) cone = open(null);
            return cone;
        }
        return perDestination.computeIfAbsent(to, this::open);
    }

    private DatagramSocket open(InetSocketAddress onlyFrom) {
        try {
            DatagramSocket s = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            all.add(s);
            Thread t = new Thread(() -> loop(s, onlyFrom), "emulated-nat");
            t.setDaemon(true);
            t.start();
            return s;
        } catch (SocketException e) {
            throw new IllegalStateException(e);
        }
    }

    private void loop(DatagramSocket s, InetSocketAddress onlyFrom) {
        byte[] buf = new byte[65536];
        while (!s.isClosed()) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                s.receive(p);
            } catch (IOException e) {
                if (s.isClosed()) break;
                continue;
            }
            InetSocketAddress from = (InetSocketAddress) p.getSocketAddress();
            boolean allowed = onlyFrom != null ? onlyFrom.equals(from) : contacted.contains(from);
            if (!allowed) continue; // unsolicited: the router drops it
            receiver.accept(from, Arrays.copyOfRange(buf, p.getOffset(), p.getOffset() + p.getLength()));
        }
    }

    @Override
    public void close() {
        all.forEach(DatagramSocket::close);
    }
}

package com.battlenexus.core.net;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.Arrays;
import java.util.function.BiConsumer;

/** {@link Datagrams} on a socket of its own, with one receive thread. */
public final class SocketDatagrams implements Datagrams, AutoCloseable {
    private final DatagramSocket socket;
    private volatile BiConsumer<InetSocketAddress, byte[]> receiver = (a, b) -> {};

    public SocketDatagrams(InetSocketAddress bind) throws SocketException {
        this.socket = new DatagramSocket(bind);
        Thread t = new Thread(this::loop, "battle-nexus-udp-" + socket.getLocalPort());
        t.setDaemon(true);
        t.start();
    }

    public InetSocketAddress localAddress() {
        return (InetSocketAddress) socket.getLocalSocketAddress();
    }

    @Override
    public void send(InetSocketAddress to, byte[] data) throws IOException {
        socket.send(new DatagramPacket(data, data.length, to));
    }

    @Override
    public void setReceiver(BiConsumer<InetSocketAddress, byte[]> receiver) {
        this.receiver = receiver == null ? (a, b) -> {} : receiver;
    }

    private void loop() {
        byte[] buf = new byte[65536];
        while (!socket.isClosed()) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                socket.receive(p);
            } catch (IOException e) {
                // On Windows a datagram we sent to a closed port comes back as "connection reset" on the
                // next receive. That says nothing about this socket: keep listening unless it was closed.
                if (socket.isClosed()) break;
                continue;
            }
            try {
                receiver.accept((InetSocketAddress) p.getSocketAddress(),
                        Arrays.copyOfRange(buf, p.getOffset(), p.getOffset() + p.getLength()));
            } catch (RuntimeException ignored) {
                // a bad packet must not stop the socket
            }
        }
    }

    @Override
    public void close() {
        socket.close();
    }
}

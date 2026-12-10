package com.battlenexus.core.net;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * Something that sends and receives UDP datagrams: a plain socket, the DHT client's shared socket, or
 * (in tests) an emulated NAT. Peer connections and relays are written against this.
 */
public interface Datagrams {
    void send(InetSocketAddress to, byte[] data) throws IOException;

    /** Called for every datagram that arrives, from a receive thread. */
    void setReceiver(BiConsumer<InetSocketAddress, byte[]> receiver);

    /**
     * The same datagrams, except that traffic to or from addresses matching {@code blocked} is silently
     * dropped in both directions while {@code active} says so: a firewall that blocks a path.
     */
    static Datagrams blocking(Datagrams inner, Predicate<InetSocketAddress> blocked, java.util.function.BooleanSupplier active) {
        return new Datagrams() {
            @Override
            public void send(InetSocketAddress to, byte[] data) throws IOException {
                if (active.getAsBoolean() && blocked.test(to)) return;
                inner.send(to, data);
            }

            @Override
            public void setReceiver(BiConsumer<InetSocketAddress, byte[]> receiver) {
                inner.setReceiver((from, data) -> {
                    if (active.getAsBoolean() && blocked.test(from)) return;
                    receiver.accept(from, data);
                });
            }
        };
    }
}

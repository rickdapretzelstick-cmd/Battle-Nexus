package com.battlenexus.core.net;

import java.util.function.Consumer;

/**
 * Publish/subscribe by topic: what the public MQTT brokers offer. Delivery is best-effort (a message may be
 * lost or arrive twice); {@link BrokerDatagrams} and {@link PeerConnection} cope with both.
 */
public interface MessageBus {
    void publish(String topic, byte[] payload);

    /** Calls {@code handler} for every message on {@code topic}, from a network thread. */
    void subscribe(String topic, Consumer<byte[]> handler);

    void unsubscribe(String topic, Consumer<byte[]> handler);

    /** True when at least one broker is connected. */
    boolean connected();
}

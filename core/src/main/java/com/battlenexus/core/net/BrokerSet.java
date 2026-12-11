package com.battlenexus.core.net;

import java.net.URI;
import java.util.List;
import java.util.function.Consumer;

/**
 * Several public brokers used together: every message goes through all of them, so one being down or slow
 * changes nothing. Receivers drop the copies ({@link BrokerDatagrams}).
 */
public final class BrokerSet implements MessageBus, AutoCloseable {
    /**
     * Free public brokers that need no account (checked 2026-12-10). Two providers, EMQX and HiveMQ, over
     * secure WebSockets, plus HiveMQ's plain WebSocket for networks where its secure port misbehaves: what
     * goes through them is already encrypted and signed end to end, so plain costs no privacy.
     */
    public static final List<String> PUBLIC = List.of(
            "wss://broker.emqx.io:8084/mqtt",
            "wss://broker-cn.emqx.io:8084/mqtt",
            "wss://mqtt-dashboard.com:8884/mqtt",
            "ws://broker.hivemq.com:8000/mqtt");

    public final List<MqttBroker> brokers;

    public BrokerSet(List<String> uris) {
        this.brokers = uris.stream().map(u -> new MqttBroker(URI.create(u))).toList();
    }

    public void setLog(Consumer<String> log) { brokers.forEach(b -> b.setLog(log)); }

    @Override
    public void publish(String topic, byte[] payload) { brokers.forEach(b -> b.publish(topic, payload)); }

    @Override
    public void subscribe(String topic, Consumer<byte[]> handler) { brokers.forEach(b -> b.subscribe(topic, handler)); }

    @Override
    public void unsubscribe(String topic, Consumer<byte[]> handler) { brokers.forEach(b -> b.unsubscribe(topic, handler)); }

    @Override
    public boolean connected() { return brokers.stream().anyMatch(MqttBroker::connected); }

    /** How many brokers are connected right now. */
    public int connectedCount() { return (int) brokers.stream().filter(MqttBroker::connected).count(); }

    @Override
    public void close() { brokers.forEach(MqttBroker::close); }
}

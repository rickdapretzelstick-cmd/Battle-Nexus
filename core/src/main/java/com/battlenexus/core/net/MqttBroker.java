package com.battlenexus.core.net;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * One public MQTT broker, reached over a secure WebSocket (an ordinary outgoing HTTPS-style connection, so
 * any home router lets it through). A minimal MQTT 3.1.1 client: connect, subscribe, publish at QoS 0,
 * keep-alive pings, and reconnecting (with the subscriptions) whenever the connection drops.
 *
 * <p>Brokers only ever see encrypted, signed packets: {@link PeerConnection} encrypts end to end and the
 * accounts are proven over it, so a broker can drop or repeat messages but can't read or change a battle.
 */
public final class MqttBroker implements MessageBus, AutoCloseable {
    static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "battle-nexus-mqtt");
        t.setDaemon(true);
        return t;
    });
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private static final int KEEP_ALIVE_S = 60;

    public final URI uri;
    private final String clientId;
    private final Map<String, List<Consumer<byte[]>>> subs = new ConcurrentHashMap<>();
    private final ByteArrayOutputStream in = new ByteArrayOutputStream();
    private volatile WebSocket ws;
    private volatile boolean connected, closed;
    private CompletableFuture<?> sending = CompletableFuture.completedFuture(null);
    private int packetId;
    private long backoffMs = 1000;
    private volatile Consumer<String> log = s -> { };

    public MqttBroker(URI uri) {
        this.uri = uri;
        byte[] id = new byte[8];
        new SecureRandom().nextBytes(id);
        this.clientId = "bnx" + HexFormat.of().formatHex(id);
        TIMER.scheduleAtFixedRate(() -> { if (connected && !closed) send(new byte[]{(byte) 0xC0, 0}); }, 20, 20, TimeUnit.SECONDS);
        connect();
    }

    public void setLog(Consumer<String> log) { this.log = log == null ? s -> { } : log; }

    @Override
    public boolean connected() { return connected; }

    private void connect() {
        if (closed) return;
        HTTP.newWebSocketBuilder().subprotocols("mqtt").connectTimeout(Duration.ofSeconds(8))
                .buildAsync(uri, new Listener())
                .whenComplete((w, err) -> {
                    if (err != null) {
                        Throwable why = err.getCause() != null ? err.getCause() : err;
                        log.accept(uri.getHost() + ": can't connect (" + why + ")");
                        retry(null);
                        return;
                    }
                    ws = w;
                    send(connectPacket());
                });
    }

    private boolean reconnecting;

    /** The connection {@code from} failed (null: the attempt to connect failed): try again after a pause. */
    private synchronized void retry(WebSocket from) {
        if (reconnecting || closed || (from != null && from != ws)) return; // already handled, or an old socket
        reconnecting = true;
        connected = false;
        ws = null;
        synchronized (in) { in.reset(); }
        long wait = backoffMs;
        backoffMs = Math.min(backoffMs * 2, 30_000);
        TIMER.schedule(() -> {
            synchronized (this) { reconnecting = false; }
            connect();
        }, wait, TimeUnit.MILLISECONDS);
    }

    private final class Listener implements WebSocket.Listener {
        @Override
        public void onOpen(WebSocket w) { w.request(1); }

        @Override
        public CompletionStage<?> onBinary(WebSocket w, ByteBuffer data, boolean last) {
            byte[] b = new byte[data.remaining()];
            data.get(b);
            synchronized (in) {
                in.writeBytes(b);
                parse();
            }
            w.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket w, int code, String reason) {
            log.accept(uri.getHost() + ": closed (" + code + ")");
            retry(w);
            return null;
        }

        @Override
        public void onError(WebSocket w, Throwable error) {
            log.accept(uri.getHost() + ": " + error);
            retry(w);
        }
    }

    /** Takes every complete MQTT packet off the front of the buffer. Holds {@code in}. */
    private void parse() {
        byte[] buf = in.toByteArray();
        int pos = 0;
        while (buf.length - pos >= 2) {
            int len = 0, mul = 1, i = pos + 1;
            boolean complete = false;
            for (int n = 0; n < 4 && i < buf.length; n++, i++) {
                len += (buf[i] & 0x7F) * mul;
                mul *= 128;
                if ((buf[i] & 0x80) == 0) {
                    complete = true;
                    i++;
                    break;
                }
            }
            if (!complete || buf.length - i < len) break;
            handle(buf[pos] & 0xFF, buf, i, len);
            pos = i + len;
        }
        in.reset();
        in.write(buf, pos, buf.length - pos);
    }

    private void handle(int header, byte[] b, int off, int len) {
        switch (header >> 4) {
            case 2 -> { // CONNACK
                if (len >= 2 && b[off + 1] == 0) {
                    connected = true;
                    synchronized (this) { backoffMs = 1000; }
                    for (String topic : subs.keySet()) send(subscribePacket(topic, true));
                    log.accept(uri.getHost() + ": connected");
                } else {
                    log.accept(uri.getHost() + ": refused the connection");
                    WebSocket w = ws;
                    if (w != null) w.abort();
                    retry(w);
                }
            }
            case 3 -> { // PUBLISH
                if (len < 2) return;
                int tl = ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
                if (2 + tl > len) return;
                String topic = new String(b, off + 2, tl, StandardCharsets.UTF_8);
                int p = off + 2 + tl;
                if (((header >> 1) & 3) > 0) p += 2; // packet id (we only subscribe at QoS 0)
                if (p > off + len) return;
                byte[] payload = java.util.Arrays.copyOfRange(b, p, off + len);
                List<Consumer<byte[]>> hs = subs.get(topic);
                if (hs != null) for (Consumer<byte[]> h : hs) {
                    try {
                        h.accept(payload);
                    } catch (RuntimeException ignored) {
                        // one bad handler must not stop the connection
                    }
                }
            }
            default -> { } // SUBACK, UNSUBACK, PINGRESP
        }
    }

    @Override
    public void publish(String topic, byte[] payload) {
        if (!connected) return;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeString(body, topic);
        body.writeBytes(payload);
        send(packet(0x30, body.toByteArray()));
    }

    @Override
    public void subscribe(String topic, Consumer<byte[]> handler) {
        boolean first;
        synchronized (subs) {
            List<Consumer<byte[]>> hs = subs.computeIfAbsent(topic, t -> new CopyOnWriteArrayList<>());
            first = hs.isEmpty();
            hs.add(handler);
        }
        if (first && connected) send(subscribePacket(topic, true));
    }

    @Override
    public void unsubscribe(String topic, Consumer<byte[]> handler) {
        boolean last = false;
        synchronized (subs) {
            List<Consumer<byte[]>> hs = subs.get(topic);
            if (hs == null) return;
            hs.remove(handler);
            if (hs.isEmpty()) {
                subs.remove(topic);
                last = true;
            }
        }
        if (last && connected) send(subscribePacket(topic, false));
    }

    private byte[] connectPacket() {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeString(body, "MQTT");
        body.write(4);    // protocol level 3.1.1
        body.write(0x02); // clean session
        body.write(KEEP_ALIVE_S >> 8);
        body.write(KEEP_ALIVE_S & 0xFF);
        writeString(body, clientId);
        return packet(0x10, body.toByteArray());
    }

    private synchronized byte[] subscribePacket(String topic, boolean subscribe) {
        packetId = packetId % 65535 + 1;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(packetId >> 8);
        body.write(packetId & 0xFF);
        writeString(body, topic);
        if (subscribe) body.write(0); // QoS 0
        return packet(subscribe ? 0x82 : 0xA2, body.toByteArray());
    }

    static byte[] packet(int header, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(header);
        int len = body.length;
        do {
            int d = len % 128;
            len /= 128;
            out.write(len > 0 ? d | 0x80 : d);
        } while (len > 0);
        out.writeBytes(body);
        return out.toByteArray();
    }

    private static void writeString(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.write(b.length >> 8);
        out.write(b.length & 0xFF);
        out.writeBytes(b);
    }

    /** One send at a time (the WebSocket allows no more), in order. */
    private synchronized void send(byte[] p) {
        WebSocket w = ws;
        if (w == null) return;
        sending = sending.handle((v, e) -> null).thenCompose(v -> w.sendBinary(ByteBuffer.wrap(p), true));
    }

    @Override
    public void close() {
        closed = true;
        connected = false;
        WebSocket w = ws;
        if (w != null) w.sendClose(WebSocket.NORMAL_CLOSURE, "");
    }
}

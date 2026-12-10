package com.battlenexus.core.net;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.TreeMap;

/**
 * An encrypted, reliable, ordered message channel to one other player over UDP.
 *
 * <p><b>Connecting.</b> Both sides know a shared 8-byte pair id (from the match id), the other side's
 * public address (from the DHT), and optionally a relay. Both start sending HELLO packets to each
 * other's address at once: each side's outgoing packet opens its own NAT for the other's replies,
 * which is UDP hole punching. If no direct HELLO gets through within {@code punchMs}, HELLOs also go
 * through the relay, and whichever path completes first is used.
 *
 * <p><b>Security.</b> HELLO carries an ephemeral X25519 key; everything after is AES-256-GCM with a key
 * from the shared secret, so a relay only ever forwards ciphertext and can't alter anything unnoticed.
 * Binding these keys to Minecraft accounts (so nobody can sit in the middle) is the next phase.
 *
 * <p><b>Reliability.</b> Messages are split into ~1000-byte fragments with sequence numbers, sent with a
 * window of 64, acknowledged (cumulative plus a 64-bit selective bitmap), retransmitted with backoff and
 * delivered whole and in order. Pings keep NAT mappings alive. If a direct path goes quiet and a relay
 * is known, the connection moves to the relay without losing anything in flight.
 *
 * <p>Thread-safe; listener methods are called while the connection's lock is held, so they must not
 * block (hand work to another thread, e.g. the server thread).
 */
public final class PeerConnection {

    public enum Path { DIRECT, RELAY }

    public enum State { CONNECTING, OPEN, CLOSED }

    public interface Listener {
        void onMessage(String message);

        default void onOpen(Path path) {}

        default void onPathChanged(Path path) {}

        default void onClosed(String reason, boolean byPeer) {}
    }

    /**
     * @param punchMs          how long to try only the direct path before also trying the relay
     * @param connectTimeoutMs give up if nothing works by then
     * @param pingMs           send a ping when nothing else was sent for this long
     * @param failoverMs       move to the relay when the direct path was silent this long
     * @param silenceMs        close when nothing at all was heard for this long
     */
    public record Options(long punchMs, long connectTimeoutMs, long pingMs, long failoverMs, long silenceMs) {
        public static final Options DEFAULT = new Options(3000, 20000, 1000, 4000, 20000);
    }

    // Packet types (first byte). None is 'd', so they never look like DHT messages.
    static final byte HELLO = 0x01, DATA = 0x02, RELAY_REGISTER = 0x00, RELAY_TO = 0x10, RELAYED = 0x11;
    // Frame kinds inside encrypted DATA.
    static final byte F_MSG = 1, F_ACK = 2, F_PING = 3, F_CLOSE = 4;

    static final int FRAGMENT = 1000, WINDOW = 64, MAX_MESSAGE = 1 << 20;
    static final long HELLO_EVERY_MS = 200, REGISTER_EVERY_MS = 5000, RTO_MS = 250, MAX_RTO_MS = 1000;

    private final PeerMux mux;
    final byte[] pair;
    final InetSocketAddress relay;
    private InetSocketAddress peerDirect;
    private final Listener listener;
    private final Options opt;

    private final KeyPair keys;
    private final byte[] myPub;
    private byte[] peerPub;
    private SecretKeySpec key;
    private byte myDir;
    private String transcript;

    private State state = State.CONNECTING;
    private Path sendPath;
    private boolean peerConfirmed;
    private final long startedAt;
    private long lastHeard, lastHeardDirect, lastHelloSent, lastRegister = -REGISTER_EVERY_MS, lastSent;
    private long sendCounter;
    private int tamperedDropped;

    private static final class Out {
        final int seq;
        final byte[] frame;
        long lastSent;
        long rto = RTO_MS;

        Out(int seq, byte[] frame) {
            this.seq = seq;
            this.frame = frame;
        }
    }

    private int nextSeq;
    private final ArrayDeque<Out> queued = new ArrayDeque<>();
    private final TreeMap<Integer, Out> unacked = new TreeMap<>();
    private int expected;
    private final TreeMap<Integer, byte[]> early = new TreeMap<>();
    private final ByteArrayOutputStream partial = new ByteArrayOutputStream();

    PeerConnection(PeerMux mux, byte[] pair, InetSocketAddress peerDirect, InetSocketAddress relay, Options opt, Listener listener) {
        if (pair.length != 8) throw new IllegalArgumentException("pair id must be 8 bytes");
        if (peerDirect == null && relay == null) throw new IllegalArgumentException("need a direct address or a relay");
        this.mux = mux;
        this.pair = pair.clone();
        this.peerDirect = peerDirect;
        this.relay = relay;
        this.opt = opt;
        this.listener = listener;
        try {
            keys = KeyPairGenerator.getInstance("X25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("X25519 not available", e);
        }
        byte[] enc = keys.getPublic().getEncoded();
        myPub = Arrays.copyOfRange(enc, enc.length - 32, enc.length);
        startedAt = now();
    }

    private static long now() { return System.nanoTime() / 1_000_000; }

    // ---------------------------------------------------------------- public API

    public synchronized State state() { return state; }

    /** The path messages currently go out on, or null before the connection opens. */
    public synchronized Path path() { return sendPath; }

    /** The other side's direct address as last seen (it may differ from the announced one behind some NATs). */
    public synchronized InetSocketAddress peerAddress() { return peerDirect; }

    /**
     * A fingerprint of this encrypted session (both ephemeral keys), the same on both ends unless someone
     * sits in the middle with keys of their own. Players sign it with their account keys to prove that
     * the encrypted channel really ends at the account they think. Null until the keys are agreed.
     */
    public synchronized String sessionTranscript() { return transcript; }

    /** Packets that failed authentication and were thrown away. */
    public synchronized int tamperedDropped() { return tamperedDropped; }

    /** Queues a message. It is sent once the connection opens, and arrives whole, once, and in order. */
    public synchronized void send(String message) {
        if (state == State.CLOSED) return;
        byte[] data = message.getBytes(StandardCharsets.UTF_8);
        if (data.length > MAX_MESSAGE) throw new IllegalArgumentException("message too large");
        int count = Math.max(1, (data.length + FRAGMENT - 1) / FRAGMENT);
        for (int i = 0; i < count; i++) {
            int from = i * FRAGMENT, len = Math.min(FRAGMENT, data.length - from);
            ByteBuffer f = ByteBuffer.allocate(9 + len);
            f.put(F_MSG).putInt(nextSeq).putShort((short) i).putShort((short) count).put(data, from, len);
            queued.add(new Out(nextSeq++, f.array()));
        }
        pump(now());
    }

    public synchronized void close(String reason) {
        if (state == State.CLOSED) return;
        if (state == State.OPEN) {
            byte[] r = reason.getBytes(StandardCharsets.UTF_8);
            byte[] f = new byte[1 + Math.min(r.length, 200)];
            f[0] = F_CLOSE;
            System.arraycopy(r, 0, f, 1, f.length - 1);
            sendFrame(f);
        }
        finish(reason, false);
    }

    // ---------------------------------------------------------------- incoming

    synchronized void receive(InetSocketAddress from, byte[] p, boolean viaRelay) {
        if (state == State.CLOSED || p.length < 9) return;
        long now = now();
        Path path = viaRelay ? Path.RELAY : Path.DIRECT;
        if (p[0] == HELLO) {
            if (p.length != 1 + 8 + 32 + 1) return;
            if (!viaRelay && (peerDirect == null || !peerDirect.getAddress().equals(from.getAddress()))) return;
            byte[] pub = Arrays.copyOfRange(p, 9, 41);
            if (peerPub == null) {
                if (!deriveKey(pub)) return;
            } else if (!Arrays.equals(pub, peerPub)) {
                return; // someone else's key: ignore
            }
            if (!viaRelay) {
                peerDirect = from;
                lastHeardDirect = now;
            }
            boolean peerHasMine = (p[41] & 1) != 0;
            if (state == State.CONNECTING) {
                if (peerHasMine) open(path, now);
                else sendHello(path, true, now);
            } else if (!peerHasMine) {
                sendHello(path, true, now);
            }
            return;
        }
        if (p[0] == DATA) {
            if (key == null || p.length < 1 + 8 + 8 + 16) return;
            byte[] frame = decrypt(p);
            if (frame == null) {
                tamperedDropped++;
                return;
            }
            lastHeard = now;
            if (!viaRelay) {
                peerDirect = from;
                lastHeardDirect = now;
            }
            peerConfirmed = true;
            if (state == State.CONNECTING) open(path, now);
            else if (viaRelay && sendPath == Path.DIRECT) switchToRelay(now);
            handleFrame(frame, now);
        }
    }

    private void open(Path path, long now) {
        state = State.OPEN;
        sendPath = path;
        lastHeard = now;
        if (lastHeardDirect == 0) lastHeardDirect = now;
        listener.onOpen(path);
        sendFrame(new byte[] {F_PING}); // lets the other side open too, if our flagged HELLO was lost
        pump(now);
    }

    private void switchToRelay(long now) {
        sendPath = Path.RELAY;
        for (Out o : unacked.values()) o.lastSent = 0; // resend everything in flight on the new path
        listener.onPathChanged(Path.RELAY);
        sendFrame(new byte[] {F_PING});
        retransmit(now);
    }

    private void handleFrame(byte[] f, long now) {
        if (f.length == 0) return;
        switch (f[0]) {
            case F_MSG -> {
                if (f.length < 9) return;
                int seq = ByteBuffer.wrap(f, 1, 4).getInt();
                if (seq == expected) {
                    accept(f);
                    expected++;
                    while (state != State.CLOSED && !early.isEmpty() && early.firstKey() == expected) {
                        accept(early.pollFirstEntry().getValue());
                        expected++;
                    }
                } else if (seq > expected && seq < expected + WINDOW * 2) {
                    early.putIfAbsent(seq, f);
                }
                sendAck();
            }
            case F_ACK -> {
                if (f.length < 13) return;
                ByteBuffer b = ByteBuffer.wrap(f, 1, 12);
                int next = b.getInt();
                long bits = b.getLong();
                unacked.headMap(next).clear();
                for (int i = 0; i < 64; i++) if ((bits >>> i & 1) != 0) unacked.remove(next + 1 + i);
                pump(now);
            }
            case F_CLOSE -> finish(new String(f, 1, f.length - 1, StandardCharsets.UTF_8), true);
            default -> {} // F_PING: being heard is the point
        }
    }

    private void accept(byte[] f) {
        ByteBuffer b = ByteBuffer.wrap(f, 5, 4);
        int index = b.getShort() & 0xffff, count = b.getShort() & 0xffff;
        if (index == 0) partial.reset();
        partial.write(f, 9, f.length - 9);
        if (partial.size() > MAX_MESSAGE) {
            close("message too large");
            return;
        }
        if (index == count - 1) {
            String msg = partial.toString(StandardCharsets.UTF_8);
            partial.reset();
            listener.onMessage(msg);
        }
    }

    private void sendAck() {
        long bits = 0;
        for (int seq : early.keySet()) {
            int i = seq - expected - 1;
            if (i >= 0 && i < 64) bits |= 1L << i;
        }
        sendFrame(ByteBuffer.allocate(13).put(F_ACK).putInt(expected).putLong(bits).array());
    }

    // ---------------------------------------------------------------- timers

    synchronized void tick() {
        if (state == State.CLOSED) return;
        long now = now();
        if (relay != null && now - lastRegister >= REGISTER_EVERY_MS) {
            lastRegister = now;
            byte[] reg = new byte[10];
            reg[0] = RELAY_TO;
            reg[1] = RELAY_REGISTER;
            System.arraycopy(pair, 0, reg, 2, 8);
            mux.send(relay, reg);
        }
        if (state == State.CONNECTING) {
            if (now - startedAt > opt.connectTimeoutMs()) {
                finish("couldn't reach the other player", false);
                return;
            }
            if (now - lastHelloSent >= HELLO_EVERY_MS) {
                if (peerDirect != null) sendHello(Path.DIRECT, false, now);
                if (relay != null && (peerDirect == null || now - startedAt >= opt.punchMs())) sendHello(Path.RELAY, false, now);
            }
            return;
        }
        if (now - lastHeard > opt.silenceMs()) {
            finish("lost contact with the other player", false);
            return;
        }
        if (!peerConfirmed && now - lastHelloSent >= HELLO_EVERY_MS) sendHello(sendPath, true, now);
        if (sendPath == Path.DIRECT && relay != null && now - lastHeardDirect > opt.failoverMs()) switchToRelay(now);
        retransmit(now);
        pump(now);
        if (now - lastSent >= opt.pingMs()) sendFrame(new byte[] {F_PING});
    }

    private void retransmit(long now) {
        for (Out o : unacked.values()) {
            if (now - o.lastSent >= o.rto) {
                if (o.lastSent != 0) o.rto = Math.min(o.rto * 2, MAX_RTO_MS);
                o.lastSent = now;
                sendFrame(o.frame);
            }
        }
    }

    private void pump(long now) {
        if (state != State.OPEN) return;
        while (unacked.size() < WINDOW && !queued.isEmpty()) {
            Out o = queued.poll();
            unacked.put(o.seq, o);
            o.lastSent = now;
            sendFrame(o.frame);
        }
    }

    private void finish(String reason, boolean byPeer) {
        if (state == State.CLOSED) return;
        state = State.CLOSED;
        queued.clear();
        unacked.clear();
        mux.unregister(this);
        listener.onClosed(reason, byPeer);
    }

    // ---------------------------------------------------------------- packets

    private void sendHello(Path path, boolean haveYours, long now) {
        lastHelloSent = now;
        byte[] p = new byte[1 + 8 + 32 + 1];
        p[0] = HELLO;
        System.arraycopy(pair, 0, p, 1, 8);
        System.arraycopy(myPub, 0, p, 9, 32);
        p[41] = (byte) (haveYours || peerPub != null ? 1 : 0);
        sendOn(path, p);
    }

    private void sendFrame(byte[] frame) {
        if (key == null || sendPath == null) return;
        sendOn(sendPath, encrypt(frame));
        lastSent = now();
    }

    private void sendOn(Path path, byte[] packet) {
        if (path == Path.RELAY) {
            if (relay == null) return;
            byte[] wrapped = new byte[packet.length + 1];
            wrapped[0] = RELAY_TO;
            System.arraycopy(packet, 0, wrapped, 1, packet.length);
            mux.send(relay, wrapped);
        } else if (peerDirect != null) {
            mux.send(peerDirect, packet);
        }
    }

    private boolean deriveKey(byte[] pub) {
        try {
            byte[] prefix = keys.getPublic().getEncoded();
            byte[] enc = Arrays.copyOf(prefix, prefix.length);
            System.arraycopy(pub, 0, enc, enc.length - 32, 32);
            PublicKey peer = KeyFactory.getInstance("X25519").generatePublic(new X509EncodedKeySpec(enc));
            KeyAgreement ka = KeyAgreement.getInstance("X25519");
            ka.init(keys.getPrivate());
            ka.doPhase(peer, true);
            byte[] shared = ka.generateSecret();
            boolean mineLower = Arrays.compareUnsigned(myPub, pub) < 0;
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update("battle-nexus/v1/link".getBytes(StandardCharsets.US_ASCII));
            sha.update(shared);
            sha.update(pair);
            sha.update(mineLower ? myPub : pub);
            sha.update(mineLower ? pub : myPub);
            key = new SecretKeySpec(sha.digest(), "AES");
            MessageDigest t = MessageDigest.getInstance("SHA-256");
            t.update("battle-nexus/v1/transcript".getBytes(StandardCharsets.US_ASCII));
            t.update(pair);
            t.update(mineLower ? myPub : pub);
            t.update(mineLower ? pub : myPub);
            transcript = java.util.HexFormat.of().formatHex(t.digest());
            myDir = (byte) (mineLower ? 0 : 1);
            peerPub = pub;
            return true;
        } catch (GeneralSecurityException | IllegalStateException e) {
            return false; // not a valid key (e.g. all zeros)
        }
    }

    private byte[] encrypt(byte[] frame) {
        try {
            long counter = sendCounter++;
            byte[] header = ByteBuffer.allocate(17).put(DATA).put(pair).putLong(counter).array();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce(myDir, counter)));
            c.updateAAD(header);
            byte[] ct = c.doFinal(frame);
            byte[] out = Arrays.copyOf(header, header.length + ct.length);
            System.arraycopy(ct, 0, out, header.length, ct.length);
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private byte[] decrypt(byte[] p) {
        try {
            long counter = ByteBuffer.wrap(p, 9, 8).getLong();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonce((byte) (1 - myDir), counter)));
            c.updateAAD(p, 0, 17);
            return c.doFinal(p, 17, p.length - 17);
        } catch (GeneralSecurityException e) {
            return null;
        }
    }

    private static byte[] nonce(byte dir, long counter) {
        return ByteBuffer.allocate(12).put(dir).put(new byte[3]).putLong(counter).array();
    }
}

package com.battlenexus.core.dht;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * A small client for the BitTorrent Mainline DHT (BEP 5): the public, serverless peer network that
 * torrent clients share. Battle Nexus uses it only as a meeting point: a game announces itself under
 * a key (for example "queue for format X") and looks up who else announced under that key.
 *
 * <p>By default it is a read-only node (BEP 43, {@code "ro":1}): it asks questions but other nodes
 * don't store it in their routing tables or send it queries. With {@code readOnly = false} it also
 * answers ping, find_node, get_peers, announce_peer, get and put (BEP 44), which the unit tests use to build a private
 * DHT on localhost.
 *
 * <p>The socket is meant to be shared with game traffic later (hole punching needs the same port):
 * any datagram that isn't a KRPC message is handed to {@link #onRawDatagram}.
 */
public final class DhtClient implements AutoCloseable {

    /** Long-running public bootstrap nodes. Resolved when a lookup starts. */
    public static final List<InetSocketAddress> PUBLIC_BOOTSTRAP = List.of(
            InetSocketAddress.createUnresolved("router.bittorrent.com", 6881),
            InetSocketAddress.createUnresolved("dht.transmissionbt.com", 6881),
            InetSocketAddress.createUnresolved("router.utorrent.com", 6881),
            InetSocketAddress.createUnresolved("dht.libtorrent.org", 25401));

    public static final int K = 8;
    static final int ALPHA = 8;
    static final int QUERY_TIMEOUT_MS = 2000;
    static final int MAX_QUERIES_PER_LOOKUP = 250;
    static final int MAX_KNOWN = 4000;
    static final long PEER_TTL_MS = 30 * 60_000L;

    public record Node(byte[] id, InetSocketAddress address) {}

    /** What a get_peers lookup found: announced peers, and the closest nodes that answered (with tokens). */
    public record LookupResult(Set<InetSocketAddress> peers, List<Node> closest, int queried, int responded) {}

    public record AnnounceResult(LookupResult lookup, int stored) {}

    public static final class KrpcError extends RuntimeException {
        public final long code;
        KrpcError(long code, String message) {
            super(code + ": " + message);
            this.code = code;
        }
    }

    private record Pending(CompletableFuture<Map<String, Object>> future, InetSocketAddress to) {}

    private final DatagramSocket socket;
    private final byte[] id;
    private final boolean readOnly;
    private final List<InetSocketAddress> bootstrap;
    private final SecureRandom random = new SecureRandom();
    private final AtomicInteger nextTid = new AtomicInteger();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final Map<InetSocketAddress, byte[]> known = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<InetSocketAddress, byte[]> eldest) {
            return size() > MAX_KNOWN;
        }
    };
    private final Map<InetSocketAddress, Integer> addressVotes = new HashMap<>();
    /** Everyone we sent a query to (recent ones): their replies and queries get through any NAT. */
    private final Map<InetSocketAddress, Boolean> contacted = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<InetSocketAddress, Boolean> eldest) {
            return size() > 20_000;
        }
    };
    /** Nodes that queried us without us ever writing to them first: proof strangers can reach us. */
    private final Set<InetSocketAddress> strangers = ConcurrentHashMap.newKeySet();
    private volatile InetSocketAddress externalAddress;
    private volatile BiConsumer<InetSocketAddress, byte[]> rawListener = (a, b) -> {};
    private volatile Consumer<String> log = s -> {};

    // Answering side (readOnly = false only).
    private final byte[] tokenSecret = new byte[16];
    private final Map<String, Map<InetSocketAddress, Long>> stored = new ConcurrentHashMap<>();
    private record StoredItem(Object value, byte[] key, long seq, byte[] sig, long expires) {}
    private final Map<String, StoredItem> items = new ConcurrentHashMap<>();
    static final int MAX_ITEMS = 5000;

    private final Thread receiver;

    /** A read-only client on a random port that bootstraps from the public DHT. */
    public static DhtClient open() throws SocketException {
        return new DhtClient(new DatagramSocket(0), null, true, PUBLIC_BOOTSTRAP);
    }

    /**
     * @param id        20-byte node id, or null for a random one
     * @param readOnly  true to only ask (the normal mode for players), false to also answer
     * @param bootstrap nodes to start lookups from when nothing better is known
     */
    public DhtClient(DatagramSocket socket, byte[] id, boolean readOnly, List<InetSocketAddress> bootstrap) {
        this.socket = socket;
        this.readOnly = readOnly;
        this.bootstrap = List.copyOf(bootstrap);
        if (id == null) {
            id = new byte[20];
            random.nextBytes(id);
        }
        if (id.length != 20) throw new IllegalArgumentException("node id must be 20 bytes");
        this.id = id.clone();
        random.nextBytes(tokenSecret);
        receiver = new Thread(this::receiveLoop, "battle-nexus-dht");
        receiver.setDaemon(true);
        receiver.start();
    }

    public byte[] id() { return id.clone(); }

    public int localPort() { return socket.getLocalPort(); }

    /** Our address as other DHT nodes see it (public IP and NAT-mapped port), once known. */
    public InetSocketAddress externalAddress() { return externalAddress; }

    private volatile int announcePort;

    /**
     * Announce this number as our port instead of the one routers show (0 = the router's port). When matches
     * don't travel over this socket (they go through message brokers), the port is only a name: a fixed
     * one keeps it the same for everyone, even behind routers that show a new port to every destination.
     */
    public void setAnnouncePort(int port) {
        if (port < 0 || port > 65535) throw new IllegalArgumentException("port");
        announcePort = port;
    }

    /** How other players see us in announce results: our public IP with the announced port. Null until known. */
    public InetSocketAddress identity() {
        InetSocketAddress ext = externalAddress;
        if (ext == null || announcePort == 0) return ext;
        return new InetSocketAddress(ext.getAddress(), announcePort);
    }

    /** Every public address DHT nodes have reported for us, with how many said so. Several ports for one IP = a NAT that maps per destination. */
    public Map<InetSocketAddress, Integer> externalAddressVotes() {
        synchronized (addressVotes) { return new java.util.HashMap<>(addressVotes); }
    }

    public int knownNodes() {
        synchronized (known) { return known.size(); }
    }

    /**
     * How many different nodes have sent us a query without us contacting them first. A NAT or firewall
     * drops such packets unless this port is open to the internet, so a few of them mean strangers can
     * reach us: we could relay for players who can't reach each other. Always 0 in read-only mode
     * (nobody queries a read-only node).
     */
    public int strangersHeardFrom() {
        return strangers.size();
    }

    boolean knows(InetSocketAddress address) {
        synchronized (known) { return known.containsKey(address); }
    }

    public void onRawDatagram(BiConsumer<InetSocketAddress, byte[]> listener) {
        this.rawListener = listener == null ? (a, b) -> {} : listener;
    }

    public void setLog(Consumer<String> log) { this.log = log == null ? s -> {} : log; }

    /** Sends a non-DHT datagram from the shared socket. It must not start with 'd'. */
    public void sendRaw(InetSocketAddress to, byte[] data) throws IOException {
        if (data.length > 0 && data[0] == 'd') throw new IllegalArgumentException("raw datagrams must not start with 'd'");
        socket.send(new DatagramPacket(data, data.length, to));
    }

    /**
     * The shared socket's non-DHT traffic as {@link com.battlenexus.core.net.Datagrams}, so peer
     * connections punch holes from the same port the DHT announced (the port other players will try).
     */
    public com.battlenexus.core.net.Datagrams datagrams() {
        return new com.battlenexus.core.net.Datagrams() {
            @Override
            public void send(InetSocketAddress to, byte[] data) throws IOException { sendRaw(to, data); }

            @Override
            public void setReceiver(BiConsumer<InetSocketAddress, byte[]> receiver) { onRawDatagram(receiver); }
        };
    }

    /** True if this address is us, either as the DHT sees us or as our local socket. */
    public boolean isSelf(InetSocketAddress a) {
        if (a == null) return false;
        if (a.equals(externalAddress)) return true;
        InetSocketAddress me = identity();
        if (a.equals(me)) return true;
        return a.getPort() == socket.getLocalPort()
                && (a.getAddress().isLoopbackAddress() || a.getAddress().isAnyLocalAddress());
    }

    @Override
    public void close() {
        socket.close();
        for (Pending p : pending.values()) p.future.completeExceptionally(new IOException("closed"));
        pending.clear();
    }

    // ---------------------------------------------------------------- lookups

    /** Finds the peers announced under {@code infohash} (20 bytes). */
    public LookupResult getPeers(byte[] infohash, Duration budget) {
        Set<InetSocketAddress> peers = new LinkedHashSet<>();
        Lookup l = lookup("get_peers", infohash, Map.of("info_hash", infohash), budget, r -> {
            if (r.get("values") instanceof List<?> values) {
                for (Object v : values) {
                    InetSocketAddress peer = v instanceof byte[] b && b.length == 6 ? decodeAddress(b, 0) : null;
                    if (peer != null) peers.add(peer);
                }
            }
            return false;
        });
        log.accept("get_peers " + HexFormat.of().formatHex(infohash, 0, 4) + ": asked " + l.queried + ", " + l.responded
                + " answered, " + peers.size() + " peers");
        return new LookupResult(Set.copyOf(peers), l.closest, l.queried, l.responded);
    }

    /**
     * Announces this socket's port under {@code infohash}: looks up the closest nodes, then asks each to
     * store us. Uses implied_port, so nodes record the port they see (the NAT mapping), not our local one,
     * unless {@link #setAnnouncePort} set a fixed port.
     */
    public AnnounceResult announce(byte[] infohash, Duration budget) {
        long start = System.nanoTime();
        LookupResult lookup = getPeers(infohash, budget);
        Map<InetSocketAddress, byte[]> tokens = lastTokens.getOrDefault(HexFormat.of().formatHex(infohash), Map.of());
        Map<String, Object> args = new HashMap<>();
        args.put("info_hash", infohash);
        int fixed = announcePort;
        args.put("port", (long) (fixed != 0 ? fixed : socket.getLocalPort()));
        args.put("implied_port", fixed != 0 ? 0L : 1L);
        int ok = storeOnClosest("announce_peer", args, lookup.closest(), tokens, budget, start);
        log.accept("announce " + HexFormat.of().formatHex(infohash, 0, 4) + ": stored on " + ok);
        return new AnnounceResult(lookup, ok);
    }

    // ---------------------------------------------------------------- BEP 44: storing data in the DHT

    /** A signed, updatable item (BEP 44). {@code key} is the raw 32-byte Ed25519 public key. */
    public record MutableItem(byte[] key, byte[] salt, long seq, Object value, byte[] signature) {}

    /** Largest bencoded value a DHT node will store (BEP 44). */
    public static final int MAX_ITEM_BYTES = 1000;

    /** Stores an immutable value; it is addressed by the SHA-1 of its bencoding, which is returned. */
    public byte[] putImmutable(Object value, Duration budget) {
        long start = System.nanoTime();
        byte[] encoded = Bencode.encode(value);
        if (encoded.length > MAX_ITEM_BYTES) throw new IllegalArgumentException("item over " + MAX_ITEM_BYTES + " bytes");
        byte[] target = sha1(encoded);
        Lookup l = lookup("get", target, Map.of("target", target), budget, r -> false);
        Map<String, Object> args = new HashMap<>();
        args.put("v", value);
        int ok = storeOnClosest("put", args, l.closest, l.tokens, budget, start);
        log.accept("put immutable " + HexFormat.of().formatHex(target, 0, 4) + ": stored on " + ok);
        if (ok == 0) throw new IllegalStateException("no DHT node stored the item");
        return target;
    }

    /** Fetches an immutable value by its address, or null if no node has it. The value is checked against the address. */
    public Object getImmutable(byte[] target, Duration budget) {
        Object[] found = new Object[1];
        lookup("get", target, Map.of("target", target), budget, K * 3, r -> {
            Object v = r.get("v");
            if (v != null && Arrays.equals(sha1(Bencode.encode(v)), target)) {
                found[0] = v;
                return true;
            }
            return false;
        });
        return found[0];
    }

    /**
     * Stores a mutable item signed with an Ed25519 key: its address is SHA-1(public key + salt), and nodes
     * keep the highest sequence number they've seen, so only the key holder can update it.
     */
    public int putMutable(java.security.KeyPair ed25519, byte[] salt, long seq, Object value, Duration budget) {
        long start = System.nanoTime();
        byte[] encoded = Bencode.encode(value);
        if (encoded.length > MAX_ITEM_BYTES) throw new IllegalArgumentException("item over " + MAX_ITEM_BYTES + " bytes");
        byte[] k = rawEd25519(ed25519.getPublic());
        byte[] target = mutableTarget(k, salt);
        Lookup l = lookup("get", target, Map.of("target", target), budget, r -> false);
        byte[] sig;
        try {
            java.security.Signature s = java.security.Signature.getInstance("Ed25519");
            s.initSign(ed25519.getPrivate());
            s.update(signedBuffer(salt, seq, encoded));
            sig = s.sign();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        Map<String, Object> args = new HashMap<>();
        args.put("v", value);
        args.put("k", k);
        args.put("seq", seq);
        args.put("sig", sig);
        if (salt != null && salt.length > 0) args.put("salt", salt);
        int ok = storeOnClosest("put", args, l.closest, l.tokens, budget, start);
        log.accept("put mutable " + HexFormat.of().formatHex(target, 0, 4) + " seq " + seq + ": stored on " + ok);
        return ok;
    }

    /** Fetches the newest correctly signed version of a mutable item, or null. */
    public MutableItem getMutable(byte[] key, byte[] salt, Duration budget) {
        byte[] target = mutableTarget(key, salt);
        MutableItem[] best = new MutableItem[1];
        lookup("get", target, Map.of("target", target), budget, K * 3, r -> {
            MutableItem item = readMutable(r, key, salt);
            if (item != null && (best[0] == null || item.seq() > best[0].seq())) best[0] = item;
            return false;
        });
        return best[0];
    }

    private static MutableItem readMutable(Map<String, Object> r, byte[] key, byte[] salt) {
        byte[] k = Bencode.bytes(r, "k"), sig = Bencode.bytes(r, "sig");
        Object v = r.get("v");
        if (k == null || sig == null || v == null || !(r.get("seq") instanceof Long seq) || !Arrays.equals(k, key)) return null;
        return verifyMutable(k, salt, seq, Bencode.encode(v), sig) ? new MutableItem(k, salt, seq, v, sig) : null;
    }

    static byte[] mutableTarget(byte[] key, byte[] salt) {
        byte[] in = salt == null ? key : Arrays.copyOf(key, key.length + salt.length);
        if (salt != null) System.arraycopy(salt, 0, in, key.length, salt.length);
        return sha1(in);
    }

    /** What BEP 44 signs: [4:salt + salt] + 3:seqi{seq}e1:v + bencoded value. */
    static byte[] signedBuffer(byte[] salt, long seq, byte[] encodedValue) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        if (salt != null && salt.length > 0) {
            out.writeBytes("4:salt".getBytes(StandardCharsets.US_ASCII));
            out.writeBytes(Bencode.encode(salt));
        }
        out.writeBytes(("3:seqi" + seq + "e1:v").getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(encodedValue);
        return out.toByteArray();
    }

    private static final byte[] ED25519_X509_PREFIX = HexFormat.of().parseHex("302a300506032b6570032100");

    public static byte[] rawEd25519(java.security.PublicKey key) {
        byte[] enc = key.getEncoded();
        return Arrays.copyOfRange(enc, enc.length - 32, enc.length);
    }

    static boolean verifyMutable(byte[] key, byte[] salt, long seq, byte[] encodedValue, byte[] sig) {
        try {
            byte[] x509 = Arrays.copyOf(ED25519_X509_PREFIX, 44);
            System.arraycopy(key, 0, x509, 12, 32);
            java.security.PublicKey pk = java.security.KeyFactory.getInstance("Ed25519")
                    .generatePublic(new java.security.spec.X509EncodedKeySpec(x509));
            java.security.Signature s = java.security.Signature.getInstance("Ed25519");
            s.initVerify(pk);
            s.update(signedBuffer(salt, seq, encodedValue));
            return s.verify(sig);
        } catch (java.security.GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }

    public static byte[] sha1(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- iterative lookup

    private static final class Lookup {
        List<Node> closest = List.of();
        // Late answers keep arriving on the network thread while an announce reads these.
        Map<InetSocketAddress, byte[]> tokens = new ConcurrentHashMap<>();
        int queried, responded;
    }

    private final Map<String, Map<InetSocketAddress, byte[]>> lastTokens = new ConcurrentHashMap<>();

    /**
     * Walks toward {@code target}, asking {@code method} of the closest nodes found so far, with up to
     * {@link #ALPHA} queries in flight. {@code onResponse} sees each answer; returning true stops early.
     */
    private Lookup lookup(String method, byte[] target, Map<String, Object> args, Duration budget,
                          java.util.function.Predicate<Map<String, Object>> onResponse) {
        return lookup(method, target, args, budget, K, onResponse);
    }

    /**
     * @param breadth how many of the closest nodes must have answered before the walk stops. Fetching
     *                stored data uses more than {@link #K}: the node that stored it may have known the
     *                network a little differently, so its closest eight can differ from ours.
     */
    private Lookup lookup(String method, byte[] target, Map<String, Object> args, Duration budget, int breadth,
                          java.util.function.Predicate<Map<String, Object>> onResponse) {
        if (target.length != 20) throw new IllegalArgumentException("target must be 20 bytes");
        long deadline = System.nanoTime() + budget.toNanos();
        Comparator<Candidate> byDistance = (a, b) -> compareDistance(a.id, b.id, target);

        Map<InetSocketAddress, Candidate> candidates = new HashMap<>();
        for (Node n : closestKnown(target, K * 2)) candidates.put(n.address(), new Candidate(n.id(), n.address()));
        if (candidates.size() < K) {
            for (InetSocketAddress b : bootstrap) {
                InetSocketAddress r = resolve(b);
                if (r != null) candidates.putIfAbsent(r, new Candidate(null, r));
            }
        }

        LinkedBlockingQueue<Object[]> done = new LinkedBlockingQueue<>();
        Lookup l = new Lookup();
        int inFlight = 0;
        boolean stop = false;

        while (!stop) {
            while (inFlight < ALPHA && l.queried < MAX_QUERIES_PER_LOOKUP) {
                Candidate next = nextToAsk(candidates, byDistance, breadth);
                if (next == null) break;
                next.asked = true;
                inFlight++;
                l.queried++;
                Candidate c = next;
                query(c.address, method, args).whenComplete((r, e) -> done.add(new Object[] {c, r}));
            }
            if (inFlight == 0) break;
            if (nextToAsk(candidates, byDistance, breadth) == null && answeredCount(candidates) >= Math.min(breadth, K)) break;

            long waitNs = deadline - System.nanoTime();
            if (waitNs <= 0) break;
            Object[] ev;
            try {
                ev = done.poll(waitNs, TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (ev == null) break;
            inFlight--;
            Candidate c = (Candidate) ev[0];
            @SuppressWarnings("unchecked")
            Map<String, Object> r = (Map<String, Object>) ev[1];
            if (r == null) {
                c.failed = true;
                continue;
            }
            l.responded++;
            c.answered = true;
            byte[] rid = Bencode.bytes(r, "id");
            if (rid != null && rid.length == 20) c.id = rid;
            c.token = Bencode.bytes(r, "token");
            for (Node n : decodeNodes(Bencode.bytes(r, "nodes"))) {
                if (candidates.size() < MAX_QUERIES_PER_LOOKUP * 4) candidates.putIfAbsent(n.address(), new Candidate(n.id(), n.address()));
            }
            stop = onResponse.test(r);
        }

        l.closest = candidates.values().stream()
                .filter(c -> c.answered && c.id != null)
                .sorted(byDistance)
                .limit(K)
                .map(c -> new Node(c.id, c.address))
                .toList();
        for (Candidate c : candidates.values()) if (c.token != null) l.tokens.put(c.address, c.token);
        lastTokens.put(HexFormat.of().formatHex(target), l.tokens);
        return l;
    }

    /** Sends a store request (announce_peer or put) with each node's token to the closest nodes; counts acks. */
    private int storeOnClosest(String method, Map<String, Object> args, List<Node> closest, Map<InetSocketAddress, byte[]> tokens,
                               Duration budget, long startNs) {
        List<CompletableFuture<Map<String, Object>>> acks = new ArrayList<>();
        for (Node n : closest) {
            byte[] token = tokens.get(n.address());
            if (token == null) continue;
            Map<String, Object> a = new HashMap<>(args);
            a.put("token", token);
            acks.add(query(n.address(), method, a));
        }
        long left = Math.max(QUERY_TIMEOUT_MS, budget.toMillis() - (System.nanoTime() - startNs) / 1_000_000);
        int ok = 0;
        for (CompletableFuture<Map<String, Object>> f : acks) {
            try {
                f.get(left, TimeUnit.MILLISECONDS);
                ok++;
            } catch (Exception ignored) {
                // a node that didn't take it; the others still count
            }
        }
        return ok;
    }

    /** Pings a node; completes with its id. */
    public CompletableFuture<byte[]> ping(InetSocketAddress to) {
        return query(to, "ping", Map.of()).thenApply(r -> Bencode.bytes(r, "id"));
    }

    private static final class Candidate {
        byte[] id;
        final InetSocketAddress address;
        boolean asked, answered, failed;
        byte[] token;

        Candidate(byte[] id, InetSocketAddress address) {
            this.id = id;
            this.address = address;
        }
    }

    /** The closest candidate not yet asked, if it could still beat the {@code breadth} closest that answered. */
    private static Candidate nextToAsk(Map<InetSocketAddress, Candidate> candidates, Comparator<Candidate> byDistance, int breadth) {
        Candidate best = null;
        for (Candidate c : candidates.values()) {
            if (c.asked) continue;
            if (best == null || byDistance.compare(c, best) < 0) best = c;
        }
        if (best == null || best.id == null) return best;
        int closerAnswered = 0;
        for (Candidate c : candidates.values()) {
            if (c.answered && c.id != null && byDistance.compare(c, best) < 0 && ++closerAnswered >= breadth) return null;
        }
        return best;
    }

    private static int answeredCount(Map<InetSocketAddress, Candidate> candidates) {
        int n = 0;
        for (Candidate c : candidates.values()) if (c.answered) n++;
        return n;
    }

    /** Orders ids by XOR distance to target; an unknown id (a bootstrap node) sorts first. */
    static int compareDistance(byte[] a, byte[] b, byte[] target) {
        if (a == null || b == null) return a == null ? (b == null ? 0 : -1) : 1;
        for (int i = 0; i < 20; i++) {
            int da = (a[i] ^ target[i]) & 0xff, db = (b[i] ^ target[i]) & 0xff;
            if (da != db) return Integer.compare(da, db);
        }
        return 0;
    }

    private List<Node> closestKnown(byte[] target, int n) {
        List<Node> all = new ArrayList<>();
        synchronized (known) {
            for (var e : known.entrySet()) all.add(new Node(e.getValue(), e.getKey()));
        }
        all.sort((x, y) -> compareDistance(x.id(), y.id(), target));
        return all.size() > n ? new ArrayList<>(all.subList(0, n)) : all;
    }

    private static InetSocketAddress resolve(InetSocketAddress a) {
        if (!a.isUnresolved()) return a;
        try {
            for (InetAddress ip : InetAddress.getAllByName(a.getHostString())) {
                if (ip instanceof Inet4Address) return new InetSocketAddress(ip, a.getPort());
            }
        } catch (UnknownHostException ignored) {
            // offline or DNS blocked: skip this one
        }
        return null;
    }

    // ---------------------------------------------------------------- KRPC

    CompletableFuture<Map<String, Object>> query(InetSocketAddress to, String method, Map<String, Object> args) {
        CompletableFuture<Map<String, Object>> f = new CompletableFuture<>();
        if (to == null || to.isUnresolved() || !(to.getAddress() instanceof Inet4Address)) {
            f.completeExceptionally(new IOException("not an IPv4 address: " + to));
            return f;
        }
        int t = nextTid.getAndIncrement();
        byte[] tid = new byte[] {(byte) (t >> 8), (byte) t};
        String key = new String(tid, StandardCharsets.ISO_8859_1);
        Map<String, Object> a = new HashMap<>(args);
        a.put("id", id);
        Map<String, Object> msg = new HashMap<>();
        msg.put("t", tid);
        msg.put("y", "q");
        msg.put("q", method);
        msg.put("a", a);
        if (readOnly) msg.put("ro", 1L);
        pending.put(key, new Pending(f, to));
        synchronized (contacted) { contacted.put(to, Boolean.TRUE); }
        f.orTimeout(QUERY_TIMEOUT_MS, TimeUnit.MILLISECONDS).whenComplete((r, e) -> pending.computeIfPresent(key, (k, v) -> v.future == f ? null : v));
        try {
            byte[] data = Bencode.encode(msg);
            socket.send(new DatagramPacket(data, data.length, to));
        } catch (IOException e) {
            pending.remove(key);
            f.completeExceptionally(e);
        }
        return f;
    }

    private void receiveLoop() {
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
            InetSocketAddress from = (InetSocketAddress) p.getSocketAddress();
            byte[] data = Arrays.copyOfRange(buf, p.getOffset(), p.getOffset() + p.getLength());
            try {
                if (data.length > 0 && data[0] == 'd' && Bencode.decode(data) instanceof Map<?, ?> m && m.containsKey("y")) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> msg = (Map<String, Object>) m;
                    handleKrpc(from, msg);
                    continue;
                }
            } catch (RuntimeException e) {
                // not KRPC after all: hand it on as raw
            }
            try {
                rawListener.accept(from, data);
            } catch (RuntimeException e) {
                log.accept("raw datagram listener failed: " + e);
            }
        }
    }

    private void handleKrpc(InetSocketAddress from, Map<String, Object> msg) {
        String y = Bencode.string(msg, "y");
        byte[] tid = Bencode.bytes(msg, "t");
        if (tid == null || y == null) return;
        String key = new String(tid, StandardCharsets.ISO_8859_1);
        switch (y) {
            case "r" -> {
                Pending p = pending.get(key);
                if (p == null || !p.to.equals(from)) return; // late, unknown, or spoofed
                pending.remove(key);
                Map<String, Object> r = Bencode.dict(msg, "r");
                if (r == null) {
                    p.future.completeExceptionally(new KrpcError(203, "response without r"));
                    return;
                }
                byte[] rid = Bencode.bytes(r, "id");
                if (rid != null && rid.length == 20) remember(from, rid);
                byte[] ip = Bencode.bytes(msg, "ip");
                if (ip != null && ip.length == 6) voteForExternal(decodeAddress(ip, 0));
                for (Node n : decodeNodes(Bencode.bytes(r, "nodes"))) remember(n.address(), n.id());
                p.future.complete(r);
            }
            case "e" -> {
                Pending p = pending.get(key);
                if (p == null || !p.to.equals(from)) return;
                pending.remove(key);
                long code = 0;
                String text = "error";
                if (msg.get("e") instanceof List<?> l && l.size() >= 2) {
                    if (l.get(0) instanceof Long c) code = c;
                    if (l.get(1) instanceof byte[] b) text = new String(b, StandardCharsets.UTF_8);
                }
                p.future.completeExceptionally(new KrpcError(code, text));
            }
            case "q" -> {
                if (readOnly) return;
                boolean known;
                synchronized (contacted) { known = contacted.containsKey(from); }
                if (!known && strangers.size() < 1000) strangers.add(from);
                answer(from, tid, msg);
            }
            default -> {}
        }
    }

    private void voteForExternal(InetSocketAddress seen) {
        if (seen == null) return;
        synchronized (addressVotes) {
            addressVotes.merge(seen, 1, Integer::sum);
            externalAddress = addressVotes.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
        }
    }

    private void remember(InetSocketAddress address, byte[] nodeId) {
        if (address.getPort() == 0 || Arrays.equals(nodeId, id)) return;
        synchronized (known) { known.put(address, nodeId); }
    }

    // ---------------------------------------------------------------- answering (readOnly = false)

    private void answer(InetSocketAddress from, byte[] tid, Map<String, Object> msg) {
        String q = Bencode.string(msg, "q");
        Map<String, Object> a = Bencode.dict(msg, "a");
        if (q == null || a == null) {
            sendError(from, tid, 203, "malformed query");
            return;
        }
        byte[] qid = Bencode.bytes(a, "id");
        if (qid == null || qid.length != 20) {
            sendError(from, tid, 203, "bad id");
            return;
        }
        boolean querierReadOnly = msg.get("ro") instanceof Long ro && ro == 1L;
        if (!querierReadOnly) remember(from, qid);

        Map<String, Object> r = new HashMap<>();
        r.put("id", id);
        switch (q) {
            case "ping" -> {}
            case "find_node" -> {
                byte[] target = Bencode.bytes(a, "target");
                if (target == null || target.length != 20) {
                    sendError(from, tid, 203, "bad target");
                    return;
                }
                r.put("nodes", encodeNodes(closestKnown(target, K)));
            }
            case "get_peers" -> {
                byte[] ih = Bencode.bytes(a, "info_hash");
                if (ih == null || ih.length != 20) {
                    sendError(from, tid, 203, "bad info_hash");
                    return;
                }
                r.put("token", tokenFor(from.getAddress()));
                r.put("nodes", encodeNodes(closestKnown(ih, K)));
                List<Object> values = new ArrayList<>();
                Map<InetSocketAddress, Long> peers = stored.get(HexFormat.of().formatHex(ih));
                if (peers != null) {
                    long now = System.currentTimeMillis();
                    peers.values().removeIf(exp -> exp < now);
                    for (InetSocketAddress peer : peers.keySet()) {
                        byte[] b = encodeAddress(peer);
                        if (b != null) values.add(b);
                    }
                }
                if (!values.isEmpty()) r.put("values", values);
            }
            case "announce_peer" -> {
                byte[] ih = Bencode.bytes(a, "info_hash");
                byte[] token = Bencode.bytes(a, "token");
                if (ih == null || ih.length != 20 || token == null || !Arrays.equals(token, tokenFor(from.getAddress()))) {
                    sendError(from, tid, 203, "bad token");
                    return;
                }
                boolean implied = a.get("implied_port") instanceof Long ip && ip == 1L;
                int port = implied ? from.getPort() : (a.get("port") instanceof Long p ? p.intValue() : 0);
                if (port <= 0 || port > 65535) {
                    sendError(from, tid, 203, "bad port");
                    return;
                }
                stored.computeIfAbsent(HexFormat.of().formatHex(ih), k -> new ConcurrentHashMap<>())
                        .put(new InetSocketAddress(from.getAddress(), port), System.currentTimeMillis() + PEER_TTL_MS);
            }
            case "get" -> {
                byte[] target = Bencode.bytes(a, "target");
                if (target == null || target.length != 20) {
                    sendError(from, tid, 203, "bad target");
                    return;
                }
                r.put("token", tokenFor(from.getAddress()));
                r.put("nodes", encodeNodes(closestKnown(target, K)));
                StoredItem item = items.get(HexFormat.of().formatHex(target));
                if (item != null && item.expires > System.currentTimeMillis()) {
                    r.put("v", item.value);
                    if (item.key != null) {
                        r.put("k", item.key);
                        r.put("seq", item.seq);
                        r.put("sig", item.sig);
                    }
                }
            }
            case "put" -> {
                byte[] token = Bencode.bytes(a, "token");
                Object v = a.get("v");
                if (token == null || !Arrays.equals(token, tokenFor(from.getAddress()))) {
                    sendError(from, tid, 203, "bad token");
                    return;
                }
                if (v == null || Bencode.encode(v).length > MAX_ITEM_BYTES) {
                    sendError(from, tid, 205, "message (v field) too big");
                    return;
                }
                byte[] k = Bencode.bytes(a, "k");
                long expires = System.currentTimeMillis() + PEER_TTL_MS * 4;
                if (k == null) {
                    items.put(HexFormat.of().formatHex(sha1(Bencode.encode(v))), new StoredItem(v, null, 0, null, expires));
                } else {
                    byte[] sig = Bencode.bytes(a, "sig");
                    byte[] salt = Bencode.bytes(a, "salt");
                    if (k.length != 32 || sig == null || !(a.get("seq") instanceof Long seq) || (salt != null && salt.length > 64)) {
                        sendError(from, tid, 203, "bad mutable item");
                        return;
                    }
                    if (!verifyMutable(k, salt, seq, Bencode.encode(v), sig)) {
                        sendError(from, tid, 206, "invalid signature");
                        return;
                    }
                    String key = HexFormat.of().formatHex(mutableTarget(k, salt));
                    StoredItem old = items.get(key);
                    if (old != null && old.seq > seq) {
                        sendError(from, tid, 302, "sequence number less than current");
                        return;
                    }
                    items.put(key, new StoredItem(v, k, seq, sig, expires));
                }
                if (items.size() > MAX_ITEMS) {
                    long now = System.currentTimeMillis();
                    items.values().removeIf(i -> i.expires < now);
                }
            }
            default -> {
                sendError(from, tid, 204, "method unknown");
                return;
            }
        }
        Map<String, Object> reply = new HashMap<>();
        reply.put("t", tid);
        reply.put("y", "r");
        reply.put("r", r);
        byte[] seen = encodeAddress(from);
        if (seen != null) reply.put("ip", seen); // BEP 42: tell the querier how we see it
        send(from, reply);
    }

    private void sendError(InetSocketAddress to, byte[] tid, long code, String text) {
        Map<String, Object> reply = new HashMap<>();
        reply.put("t", tid);
        reply.put("y", "e");
        reply.put("e", List.of(code, text));
        send(to, reply);
    }

    private void send(InetSocketAddress to, Map<String, Object> msg) {
        try {
            byte[] data = Bencode.encode(msg);
            socket.send(new DatagramPacket(data, data.length, to));
        } catch (IOException e) {
            log.accept("send to " + to + " failed: " + e);
        }
    }

    /** Tokens are tied to the asker's IP, so only the asker can use one to announce. */
    private byte[] tokenFor(InetAddress ip) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            sha1.update(tokenSecret);
            sha1.update(ip.getAddress());
            return Arrays.copyOf(sha1.digest(), 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- compact formats

    static InetSocketAddress decodeAddress(byte[] b, int off) {
        try {
            InetAddress ip = InetAddress.getByAddress(Arrays.copyOfRange(b, off, off + 4));
            int port = ((b[off + 4] & 0xff) << 8) | (b[off + 5] & 0xff);
            if (port == 0 || ip.isAnyLocalAddress()) return null;
            return new InetSocketAddress(ip, port);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    static byte[] encodeAddress(InetSocketAddress a) {
        if (a.getAddress() == null || !(a.getAddress() instanceof Inet4Address)) return null;
        byte[] out = new byte[6];
        System.arraycopy(a.getAddress().getAddress(), 0, out, 0, 4);
        out[4] = (byte) (a.getPort() >> 8);
        out[5] = (byte) a.getPort();
        return out;
    }

    static List<Node> decodeNodes(byte[] compact) {
        List<Node> out = new ArrayList<>();
        if (compact == null) return out;
        for (int off = 0; off + 26 <= compact.length; off += 26) {
            InetSocketAddress a = decodeAddress(compact, off + 20);
            if (a != null) out.add(new Node(Arrays.copyOfRange(compact, off, off + 20), a));
        }
        return out;
    }

    static byte[] encodeNodes(List<Node> nodes) {
        byte[] out = new byte[nodes.size() * 26];
        int off = 0;
        for (Node n : nodes) {
            byte[] addr = encodeAddress(n.address());
            if (addr == null) continue;
            System.arraycopy(n.id(), 0, out, off, 20);
            System.arraycopy(addr, 0, out, off + 20, 6);
            off += 26;
        }
        return Arrays.copyOf(out, off);
    }
}

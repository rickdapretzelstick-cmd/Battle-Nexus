package com.battlenexus.fabric.p2p;

import com.battlenexus.core.dht.DhtClient;
import com.battlenexus.core.dht.Relays;
import com.battlenexus.core.net.BrokerDatagrams;
import com.battlenexus.core.net.BrokerSet;
import com.battlenexus.core.net.Datagrams;
import com.battlenexus.core.net.MessageBus;
import com.battlenexus.core.net.PeerMux;
import com.battlenexus.core.net.RelayNode;
import com.battlenexus.fabric.BattleNexusMod;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.net.DatagramSocket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

/**
 * This game's presence on the network: one UDP socket that carries both the DHT (finding players,
 * publishing results) and the matches themselves, so the NAT mapping the DHT saw is the one opponents
 * punch through to.
 *
 * <p>With {@code relayForOthers} on (the default, in {@code config/battle_nexus.json}), the node also
 * answers DHT queries like a normal BitTorrent node, and once strangers have reached it (its port is
 * open to the internet) it lists itself as a relay and forwards encrypted packets for players who can't
 * reach each other: a few kilobytes per battle, at most {@link #RELAY_LIMITS} at once. Games behind a
 * closed NAT never become relays.
 *
 * <p>Matches and friend invites travel over public message brokers by default ({@link BrokerSet}): both
 * games only connect out to them, so it works however strict the routers are. The DHT still finds players.
 */
public final class NexusNode implements AutoCloseable {
    public static final RelayNode.Limits RELAY_LIMITS = new RelayNode.Limits(32, 4L << 20, 30_000);

    public final DhtClient dht;
    public final PeerMux mux;
    /** Null when this node doesn't relay for others. */
    public final RelayNode relay;
    /** Background work: searches, publishing, republishing. */
    public final ScheduledExecutorService work;
    private volatile boolean listedAsRelay;
    private final BrokerDatagrams brokerIo;
    private final PeerMux brokerMux;
    /** The message brokers, or null when connections go straight over UDP. */
    public final MessageBus bus;
    private final java.net.InetSocketAddress sessionName;

    /**
     * How other games name this one in the queue, notes and invites. Over brokers an address only names a
     * game (packets go by topic), so it is a random one for this session, in a range never used on the
     * internet: no waiting for the DHT to tell us our public address (networks that block the DHT never
     * would), and no IP address in queue messages. Without brokers, the public address from the DHT.
     */
    public java.net.InetSocketAddress identity() { return bus != null ? sessionName : dht.identity(); }

    /** True when matches and invites travel over message brokers (works through any router). */
    public boolean viaBrokers() { return brokerMux != null; }

    /** What match and invite connections are made on. */
    public PeerMux matchMux() { return brokerMux != null ? brokerMux : mux; }

    /** The address to give a connection to {@code peer} (over brokers it only names them). */
    public java.net.InetSocketAddress addressFor(java.net.InetSocketAddress peer) {
        return brokerMux != null ? peer : route(peer);
    }

    /**
     * @param wrap  wraps the socket's game traffic (tests use it to block paths); identity in real use
     * @param relay a relay to serve, or null
     */
    public NexusNode(DhtClient dht, UnaryOperator<Datagrams> wrap, RelayNode relay) {
        this(dht, wrap, relay, null);
    }

    /**
     * @param bus message brokers to carry matches and invites over, or null to send them straight over UDP.
     *            Over brokers the DHT announces a fixed port, so match ids agree even behind routers that
     *            show a new port to every destination.
     */
    public NexusNode(DhtClient dht, UnaryOperator<Datagrams> wrap, RelayNode relay, MessageBus bus) {
        this.dht = dht;
        this.mux = new PeerMux(wrap.apply(dht.datagrams()));
        this.bus = bus;
        java.security.SecureRandom rnd = new java.security.SecureRandom();
        byte[] ip = {(byte) 240, (byte) rnd.nextInt(256), (byte) rnd.nextInt(256), (byte) (1 + rnd.nextInt(254))};
        try {
            this.sessionName = new java.net.InetSocketAddress(java.net.InetAddress.getByAddress(ip), 1024 + rnd.nextInt(64511));
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException(e);
        }
        if (bus != null) {
            brokerIo = new BrokerDatagrams(bus);
            brokerMux = new PeerMux(brokerIo);
            dht.setAnnouncePort(1024 + new java.security.SecureRandom().nextInt(64511));
        } else {
            brokerIo = null;
            brokerMux = null;
        }
        this.relay = relay;
        if (relay != null) mux.serveRelay(relay);
        this.work = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "battle-nexus-p2p");
            t.setDaemon(true);
            return t;
        });
        OPEN.add(this);
    }

    /** Every node open in this game (two players on one server each have their own). */
    private static final java.util.Set<NexusNode> OPEN = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Where to send to reach {@code peer}: another node in this same game (two players on one server)
     * is reached over loopback, since routers often won't loop packets back to their own public address.
     */
    public java.net.InetSocketAddress route(java.net.InetSocketAddress peer) {
        if (peer == null) return null;
        for (NexusNode n : OPEN) {
            if (n != this && peer.equals(n.dht.externalAddress())) {
                return new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), n.dht.localPort());
            }
        }
        return peer;
    }

    /** A node of its own for a second player on the same server: it reads the DHT but doesn't serve or relay. */
    public static NexusNode open() throws SocketException {
        return new NexusNode(new DhtClient(new DatagramSocket(0), null, true, DhtClient.PUBLIC_BOOTSTRAP),
                UnaryOperator.identity(), null, brokers());
    }

    private static BrokerSet brokers;

    /**
     * The public message brokers this game connects to (one set for every player in it), or null when
     * {@code "connectVia": "direct"} in config/battle_nexus.json. {@code "brokers": [...]} replaces the list.
     */
    static synchronized BrokerSet brokers() {
        JsonObject o = config();
        if (o.has("connectVia") && "direct".equalsIgnoreCase(o.get("connectVia").getAsString())) return null;
        if (brokers == null) {
            java.util.List<String> list = new java.util.ArrayList<>();
            if (o.has("brokers") && o.get("brokers").isJsonArray()) o.getAsJsonArray("brokers").forEach(e -> list.add(e.getAsString()));
            brokers = new BrokerSet(list.isEmpty() ? BrokerSet.PUBLIC : list);
            brokers.setLog(s -> BattleNexusMod.LOG.info("[Battle Nexus] broker {}", s));
        }
        return brokers;
    }

    /** How many brokers are connected (for the screen), or -1 when matches go straight over UDP. */
    public static synchronized int brokersUp() {
        return brokers == null ? -1 : brokers.connectedCount();
    }

    private static JsonObject config() {
        Path cfg = FabricLoader.getInstance().getConfigDir().resolve("battle_nexus.json");
        try {
            if (!Files.exists(cfg)) return new JsonObject();
            return JsonParser.parseString(Files.readString(cfg, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    public NexusNode(DhtClient dht) {
        this(dht, UnaryOperator.identity(), null);
    }

    /** True once this game has listed itself as a relay (strangers can reach it). */
    public boolean listedAsRelay() { return listedAsRelay; }

    /**
     * Every 10 minutes: keep the routing table fresh, and if strangers can reach us, list us as a relay
     * for this hour.
     */
    public void volunteer(Duration budget) {
        work.scheduleWithFixedDelay(() -> {
            try {
                dht.getPeers(DhtClient.sha1(UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII)), budget);
                if (Relays.reachable(dht)) {
                    boolean listed = Relays.announce(dht, budget) > 0;
                    if (listed && !listedAsRelay) BattleNexusMod.LOG.info("[Battle Nexus] this game is reachable and relays for other players");
                    listedAsRelay = listed;
                }
            } catch (Throwable t) {
                BattleNexusMod.LOG.warn("[Battle Nexus] relay check failed: {}", t.toString());
            }
        }, 2, 10, TimeUnit.MINUTES);
    }

    private static NexusNode shared;

    /** The game's node on the public DHT, opened on first use. */
    public static synchronized NexusNode shared() throws SocketException {
        if (shared == null) {
            boolean relay = relayForOthers();
            DhtClient dht = new DhtClient(new DatagramSocket(0), null, !relay, DhtClient.PUBLIC_BOOTSTRAP);
            shared = new NexusNode(dht, UnaryOperator.identity(), relay ? new RelayNode(RELAY_LIMITS) : null, brokers());
            if (relay) shared.volunteer(Duration.ofSeconds(6));
        }
        return shared;
    }

    /** {@code relayForOthers} in config/battle_nexus.json; true when absent. */
    static boolean relayForOthers() {
        Path cfg = FabricLoader.getInstance().getConfigDir().resolve("battle_nexus.json");
        try {
            if (!Files.exists(cfg)) return true;
            JsonObject o = JsonParser.parseString(Files.readString(cfg, StandardCharsets.UTF_8)).getAsJsonObject();
            return !o.has("relayForOthers") || o.get("relayForOthers").getAsBoolean();
        } catch (Exception e) {
            return true;
        }
    }

    /** Closes the shared node (the world is closing). */
    public static synchronized void shutdown() {
        if (shared != null) shared.close();
        shared = null;
    }

    @Override
    public void close() {
        OPEN.remove(this);
        work.shutdownNow();
        if (brokerMux != null) brokerMux.close();
        if (brokerIo != null) brokerIo.close();
        mux.close();
        dht.close();
    }
}

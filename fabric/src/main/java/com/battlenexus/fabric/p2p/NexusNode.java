package com.battlenexus.fabric.p2p;

import com.battlenexus.core.dht.DhtClient;
import com.battlenexus.core.dht.Relays;
import com.battlenexus.core.net.Datagrams;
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

    /**
     * @param wrap  wraps the socket's game traffic (tests use it to block paths); identity in real use
     * @param relay a relay to serve, or null
     */
    public NexusNode(DhtClient dht, UnaryOperator<Datagrams> wrap, RelayNode relay) {
        this.dht = dht;
        this.mux = new PeerMux(wrap.apply(dht.datagrams()));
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
        return new NexusNode(new DhtClient(new DatagramSocket(0), null, true, DhtClient.PUBLIC_BOOTSTRAP));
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
            shared = new NexusNode(dht, UnaryOperator.identity(), relay ? new RelayNode(RELAY_LIMITS) : null);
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
        mux.close();
        dht.close();
    }
}

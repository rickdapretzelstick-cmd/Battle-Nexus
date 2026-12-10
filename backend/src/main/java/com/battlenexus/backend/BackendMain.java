package com.battlenexus.backend;

import java.nio.file.Path;
import java.time.Clock;

/**
 * Runs the Nexus Backend as a small standalone HTTP service.
 *
 * <pre>
 * gradlew :backend:run --args="--port 8787 --data backend-data"
 * gradlew :backend:run --args="--port 8787 --data backend-data --dev-offline"   (development only)
 * gradlew :backend:run --args="--port 8787 --data backend-data --admin-token SECRET"   (enables /v1/admin/*)
 * </pre>
 */
public final class BackendMain {
    private static final java.util.concurrent.ScheduledExecutorService TIMERS =
            java.util.concurrent.Executors.newScheduledThreadPool(1, r -> {
                Thread t = new Thread(r, "nexus-timers");
                t.setDaemon(true);
                return t;
            });

    public static void main(String[] args) throws Exception {
        int port = envInt("PORT", 8787);
        int relayPort = envInt("NEXUS_RELAY_PORT", 8788);
        Path data = Path.of(System.getenv().getOrDefault("NEXUS_DATA", "backend-data"));
        boolean devOffline = false;
        String adminToken = System.getenv("NEXUS_ADMIN_TOKEN");
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--relay-port" -> relayPort = Integer.parseInt(args[++i]);
                case "--no-relay" -> relayPort = -1;
                case "--data" -> data = Path.of(args[++i]);
                case "--dev-offline" -> devOffline = true;
                case "--admin-token" -> adminToken = args[++i];
                default -> throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        IdentityVerifier verifier = devOffline ? new IdentityVerifier.OfflineDev() : new IdentityVerifier.Mojang();
        BackendService service = new BackendService(new BackendStore(data.resolve("state.json")), verifier,
                ReceiptSigner.persistent(data), Clock.systemUTC());
        HttpTransport http = new HttpTransport(new Backend(service, adminToken));
        http.start(port);
        // Matchmaking and no-show checks run every second, not only when a game asks.
        TIMERS.scheduleAtFixedRate(() -> {
            try {
                service.matchmake();
            } catch (RuntimeException e) {
                System.err.println("[backend] matchmaking failed: " + e);
            }
        }, 1, 1, java.util.concurrent.TimeUnit.SECONDS);
        System.out.println("[backend] Battle Nexus backend listening on port " + http.port() + ", data in " + data.toAbsolutePath());
        if (relayPort >= 0) {
            RelayServer relay = new RelayServer(service::relayTokenValid, service.relayEvents());
            relay.start(relayPort);
            service.setRelayPort(relay.port());
            TIMERS.scheduleAtFixedRate(relay::sweep, 1, 1, java.util.concurrent.TimeUnit.MINUTES);
            System.out.println("[backend] relay listening on TCP port " + relay.port());
        } else {
            System.out.println("[backend] relay disabled (--no-relay)");
        }
        System.out.println("[backend] admin API " + (adminToken == null || adminToken.isBlank() ? "disabled (no --admin-token / NEXUS_ADMIN_TOKEN)" : "enabled"));
        if (devOffline) {
            System.out.println("[backend] WARNING: --dev-offline trusts any player name. Development only; never expose this publicly.");
        }
    }

    private static int envInt(String name, int fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : Integer.parseInt(v.trim());
    }
}

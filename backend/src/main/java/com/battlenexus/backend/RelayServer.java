package com.battlenexus.backend;

import com.battlenexus.core.relay.RelayProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * TCP relay for matches whose host is unreachable (see {@link RelayProtocol}). Only tokens the backend
 * issued for an accepted match are served, with a cap on idle and active pipes per token.
 */
public final class RelayServer implements AutoCloseable {
    static final int MAX_PARKED_PER_TOKEN = 4;
    static final int MAX_ACTIVE_PER_TOKEN = 8;
    private static final int HANDSHAKE_TIMEOUT_MS = 10_000;
    private static final int GUEST_WAIT_MS = 15_000;
    private static final int CONFIRM_TIMEOUT_MS = 5_000;
    /** Minecraft sends keep-alives every 15 s, so a quiet pipe this long is dead. */
    private static final int IDLE_TIMEOUT_MS = 120_000;

    /** What the relay saw, so the backend can tell who missed a ranked match without trusting either game. */
    public interface Events {
        /** A guest came to the relay with this token. */
        void guestTried(String token);
        /** A live host answered and the guest's connection is being carried. */
        void guestConnected(String token);

        Events NONE = new Events() {
            public void guestTried(String token) {}
            public void guestConnected(String token) {}
        };
    }

    private final Predicate<String> tokenValid;
    private final Events events;
    private final Map<String, Deque<Socket>> parked = new HashMap<>();
    private final Map<String, Integer> active = new HashMap<>();
    private ServerSocket server;
    private volatile boolean running;

    public RelayServer(Predicate<String> tokenValid) {
        this(tokenValid, Events.NONE);
    }

    public RelayServer(Predicate<String> tokenValid, Events events) {
        this.tokenValid = tokenValid;
        this.events = events;
    }

    public void start(int port) throws IOException {
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(port));
        running = true;
        Thread.ofPlatform().daemon().name("nexus-relay-accept").start(() -> {
            while (running) {
                try {
                    Socket s = server.accept();
                    Thread.ofVirtual().start(() -> handle(s));
                } catch (IOException e) {
                    if (running) System.err.println("[relay] accept failed: " + e);
                }
            }
        });
    }

    public int port() {
        return server.getLocalPort();
    }

    private void handle(Socket s) {
        String token;
        String role;
        try {
            s.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            String[] parts = RelayProtocol.readLine(s.getInputStream()).split(" ");
            if (parts.length != 3 || !parts[0].equals(RelayProtocol.MAGIC) || !RelayProtocol.validToken(parts[2])
                    || !tokenValid.test(parts[2])) {
                RelayProtocol.writeLine(s.getOutputStream(), RelayProtocol.DENIED);
                RelayProtocol.closeQuietly(s);
                return;
            }
            role = parts[1];
            token = parts[2];
        } catch (IOException e) {
            RelayProtocol.closeQuietly(s);
            return;
        }
        try {
            switch (role) {
                case "HOST" -> park(token, s);
                case "GUEST" -> pairGuest(token, s);
                default -> {
                    RelayProtocol.writeLine(s.getOutputStream(), RelayProtocol.DENIED);
                    RelayProtocol.closeQuietly(s);
                }
            }
        } catch (IOException e) {
            RelayProtocol.closeQuietly(s);
        }
    }

    private void park(String token, Socket host) throws IOException {
        host.setSoTimeout(0); // idles until a guest comes
        host.setKeepAlive(true);
        Socket evicted = null;
        synchronized (this) {
            Deque<Socket> q = parked.computeIfAbsent(token, k -> new ArrayDeque<>());
            q.addLast(host);
            if (q.size() > MAX_PARKED_PER_TOKEN) evicted = q.pollFirst();
        }
        RelayProtocol.closeQuietly(evicted);
    }

    private void pairGuest(String token, Socket guest) throws IOException {
        events.guestTried(token);
        long deadline = System.currentTimeMillis() + GUEST_WAIT_MS;
        Socket host = null;
        while (host == null && System.currentTimeMillis() < deadline) {
            Socket candidate = null;
            synchronized (this) {
                int busy = active.getOrDefault(token, 0);
                if (busy >= MAX_ACTIVE_PER_TOKEN) break;
                Deque<Socket> q = parked.get(token);
                while (q != null && !q.isEmpty() && candidate == null) {
                    Socket h = q.pollFirst();
                    if (!h.isClosed()) candidate = h;
                }
                if (candidate != null) active.merge(token, 1, Integer::sum);
            }
            if (candidate != null) {
                // A parked connection can be dead without the relay knowing (the host's game was killed):
                // only a host that answers READY gets the guest; otherwise try the next one.
                if (confirm(candidate)) {
                    host = candidate;
                } else {
                    RelayProtocol.closeQuietly(candidate);
                    release(token);
                }
                continue;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                break;
            }
        }
        if (host == null) {
            RelayProtocol.writeLine(guest.getOutputStream(), RelayProtocol.NO_HOST);
            RelayProtocol.closeQuietly(guest);
            return;
        }
        events.guestConnected(token);
        try {
            RelayProtocol.writeLine(guest.getOutputStream(), RelayProtocol.OK);
            host.setSoTimeout(IDLE_TIMEOUT_MS);
            guest.setSoTimeout(IDLE_TIMEOUT_MS);
            RelayProtocol.pipe(host, guest);
        } catch (IOException e) {
            RelayProtocol.closeQuietly(host);
            RelayProtocol.closeQuietly(guest);
        } finally {
            release(token);
        }
    }

    private synchronized void release(String token) {
        active.merge(token, -1, Integer::sum);
        if (active.get(token) <= 0) active.remove(token);
    }

    /** Tells a parked host it has a guest and waits for its READY. */
    private static boolean confirm(Socket host) {
        try {
            host.setSoTimeout(CONFIRM_TIMEOUT_MS);
            RelayProtocol.writeLine(host.getOutputStream(), RelayProtocol.PAIRED);
            return RelayProtocol.READY.equals(RelayProtocol.readLine(host.getInputStream()));
        } catch (IOException e) {
            return false;
        }
    }

    /** Drops parked host connections of tokens that are no longer valid (match over or expired). */
    public void sweep() {
        java.util.List<Socket> drop = new java.util.ArrayList<>();
        synchronized (this) {
            parked.entrySet().removeIf(e -> {
                if (tokenValid.test(e.getKey())) return false;
                drop.addAll(e.getValue());
                return true;
            });
        }
        drop.forEach(RelayProtocol::closeQuietly);
    }

    @Override
    public void close() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        synchronized (this) {
            parked.values().forEach(q -> q.forEach(RelayProtocol::closeQuietly));
            parked.clear();
        }
    }
}

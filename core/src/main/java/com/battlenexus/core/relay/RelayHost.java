package com.battlenexus.core.relay;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.function.Consumer;

/**
 * Host side of the relay: keeps one idle connection parked at the relay. When a guest is paired with it,
 * it connects that pipe to the host's own world (open on this computer only) and parks a fresh idle connection, so
 * any number of game connections can come through.
 */
public final class RelayHost implements AutoCloseable {
    private final String relayHost;
    private final int relayPort;
    private final String token;
    private final int localPort;
    private final Consumer<String> log;
    private volatile boolean running = true;
    private volatile Socket parked;
    private final Thread loop;

    public RelayHost(String relayHost, int relayPort, String token, int localPort, Consumer<String> log) {
        if (!RelayProtocol.validToken(token)) throw new IllegalArgumentException("bad relay token");
        this.relayHost = relayHost;
        this.relayPort = relayPort;
        this.token = token;
        this.localPort = localPort;
        this.log = log;
        this.loop = Thread.ofVirtual().name("battle-nexus-relay-host").start(this::run);
    }

    private void run() {
        int failures = 0;
        while (running) {
            Socket relay = null;
            try {
                relay = new Socket();
                relay.connect(new InetSocketAddress(relayHost, relayPort), 10_000);
                relay.setKeepAlive(true);
                parked = relay;
                RelayProtocol.writeLine(relay.getOutputStream(), RelayProtocol.MAGIC + " HOST " + token);
                String reply = RelayProtocol.readLine(relay.getInputStream()); // blocks until a guest arrives
                if (!RelayProtocol.PAIRED.equals(reply)) throw new IOException("relay refused: " + reply);
                failures = 0;
                Socket local = new Socket();
                local.connect(new InetSocketAddress("127.0.0.1", localPort), 5_000);
                RelayProtocol.writeLine(relay.getOutputStream(), RelayProtocol.READY);
                Socket pairedRelay = relay;
                Thread.ofVirtual().start(() -> RelayProtocol.pipe(pairedRelay, local));
            } catch (IOException e) {
                RelayProtocol.closeQuietly(relay);
                if (!running) return;
                failures++;
                log.accept("relay host connection failed (" + e.getMessage() + ")");
                if (failures >= 5) {
                    log.accept("giving up on the relay after 5 failures");
                    running = false;
                    return;
                }
                try {
                    Thread.sleep(1000L * failures);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    public boolean running() {
        return running;
    }

    @Override
    public void close() {
        running = false;
        RelayProtocol.closeQuietly(parked);
        loop.interrupt();
    }
}

package com.battlenexus.core.relay;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.function.Consumer;

/**
 * Guest side of the relay: listens on a local port only this computer can reach (127.0.0.1). The game
 * connects there as if it were a normal server; each connection is carried to the host through the relay.
 */
public final class RelayGuestProxy implements AutoCloseable {
    private final ServerSocket local;
    private final String relayHost;
    private final int relayPort;
    private final String token;
    private final Consumer<String> log;
    private volatile boolean running = true;

    public RelayGuestProxy(String relayHost, int relayPort, String token, Consumer<String> log) throws IOException {
        if (!RelayProtocol.validToken(token)) throw new IllegalArgumentException("bad relay token");
        this.relayHost = relayHost;
        this.relayPort = relayPort;
        this.token = token;
        this.log = log;
        this.local = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().name("battle-nexus-relay-guest").start(this::acceptLoop);
    }

    /** The port the game should connect to on 127.0.0.1. */
    public int localPort() {
        return local.getLocalPort();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket game = local.accept();
                Thread.ofVirtual().start(() -> carry(game));
            } catch (IOException e) {
                if (running) log.accept("relay proxy stopped: " + e.getMessage());
                return;
            }
        }
    }

    private void carry(Socket game) {
        Socket relay = new Socket();
        try {
            relay.connect(new InetSocketAddress(relayHost, relayPort), 10_000);
            relay.setKeepAlive(true);
            RelayProtocol.writeLine(relay.getOutputStream(), RelayProtocol.MAGIC + " GUEST " + token);
            String reply = RelayProtocol.readLine(relay.getInputStream());
            if (!RelayProtocol.OK.equals(reply)) throw new IOException(RelayProtocol.NO_HOST.equals(reply)
                    ? "the host is not connected to the relay" : "relay refused: " + reply);
            RelayProtocol.pipe(game, relay);
        } catch (IOException e) {
            log.accept("could not reach the host through the relay: " + e.getMessage());
            RelayProtocol.closeQuietly(game);
            RelayProtocol.closeQuietly(relay);
        }
    }

    @Override
    public void close() {
        running = false;
        try {
            local.close();
        } catch (IOException ignored) {
        }
    }
}

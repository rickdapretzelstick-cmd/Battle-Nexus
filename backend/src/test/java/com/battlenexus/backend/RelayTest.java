package com.battlenexus.backend;

import com.battlenexus.core.api.NexusApiClient;
import com.battlenexus.core.relay.RelayGuestProxy;
import com.battlenexus.core.relay.RelayHost;
import com.battlenexus.core.relay.RelayProtocol;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The relay over real sockets: backend-issued token, host behind "NAT" (outbound only), guest through a local proxy. */
class RelayTest {
    HttpTransport http;
    RelayServer relay;
    BackendService service;
    String base;
    ServerSocket game;
    final List<AutoCloseable> closers = new ArrayList<>();

    @BeforeEach
    void start() throws Exception {
        service = new BackendService(new BackendStore(null), new BackendServiceTest.TestVerifier(), ReceiptSigner.ephemeral(), Clock.systemUTC());
        http = new HttpTransport(service);
        http.start(0);
        relay = new RelayServer(service::relayTokenValid);
        relay.start(0);
        service.setRelayPort(relay.port());
        base = "http://127.0.0.1:" + http.port();
        // Stand-in for the host's LAN-published world: echoes everything back, uppercased, on every connection.
        game = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(() -> {
            while (!game.isClosed()) {
                try {
                    Socket s = game.accept();
                    Thread.ofVirtual().start(() -> {
                        try (s) {
                            InputStream in = s.getInputStream();
                            OutputStream out = s.getOutputStream();
                            int b;
                            while ((b = in.read()) >= 0) out.write(Character.toUpperCase(b));
                        } catch (Exception ignored) {
                        }
                    });
                } catch (Exception e) {
                    return;
                }
            }
        });
    }

    @AfterEach
    void stop() throws Exception {
        for (AutoCloseable c : closers) c.close();
        game.close();
        relay.close();
        http.stop();
    }

    NexusApiClient client(String name) throws Exception {
        NexusApiClient c = new NexusApiClient(base);
        c.login(name, id -> { });
        return c;
    }

    String acceptedChallenge(NexusApiClient host, NexusApiClient guest) throws Exception {
        host.friendRequest(guest.name());
        guest.friendAccept(host.uuid());
        String id = host.challenge(guest.uuid(), com.battlenexus.core.api.NexusApi.parseFormatKey("singles-50")).get("id").getAsString();
        guest.answerChallenge(id, true);
        return id;
    }

    static String roundTrip(int port, String text) throws Exception {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
            s.setSoTimeout(10_000);
            s.getOutputStream().write(text.getBytes(StandardCharsets.US_ASCII));
            s.getOutputStream().flush();
            byte[] back = new byte[text.length()];
            new DataInputStream(s.getInputStream()).readFully(back);
            return new String(back, StandardCharsets.US_ASCII);
        }
    }

    @Test
    void guestReachesTheHostsWorldThroughTheRelay() throws Exception {
        NexusApiClient ash = client("Ash"), misty = client("Misty");
        String id = acceptedChallenge(ash, misty);

        JsonObject open = ash.relayOpen(id);
        assertEquals(relay.port(), open.get("port").getAsInt());
        String token = open.get("token").getAsString();
        assertEquals("127.0.0.1", ash.relayHost());

        RelayHost host = new RelayHost("127.0.0.1", relay.port(), token, game.getLocalPort(), m -> { });
        closers.add(host);
        RelayGuestProxy proxy = new RelayGuestProxy("127.0.0.1", relay.port(), token, m -> { });
        closers.add(proxy);

        assertEquals("HELLO NEXUS", roundTrip(proxy.localPort(), "hello nexus"));
        // A second connection (e.g. the server-list ping before the real join) also gets through.
        assertEquals("SECOND", roundTrip(proxy.localPort(), "second"));
    }

    @Test
    void aDeadParkedHostDoesNotSwallowTheGuest() throws Exception {
        NexusApiClient ash = client("Ash"), misty = client("Misty");
        String token = ash.relayOpen(acceptedChallenge(ash, misty)).get("token").getAsString();
        // A host whose game was killed: parked, but it never answers PAIRED.
        Socket dead = new Socket(InetAddress.getLoopbackAddress(), relay.port());
        closers.add(dead);
        RelayProtocol.writeLine(dead.getOutputStream(), RelayProtocol.MAGIC + " HOST " + token);
        Thread.sleep(200);
        RelayHost host = new RelayHost("127.0.0.1", relay.port(), token, game.getLocalPort(), m -> { });
        closers.add(host);
        Thread.sleep(200);
        RelayGuestProxy proxy = new RelayGuestProxy("127.0.0.1", relay.port(), token, m -> { });
        closers.add(proxy);
        assertEquals("STILL WORKS", roundTrip(proxy.localPort(), "still works"));
    }

    @Test
    void onlyTheHostOfAnAcceptedMatchGetsAToken() throws Exception {
        NexusApiClient ash = client("Ash"), misty = client("Misty");
        ash.friendRequest("Misty");
        misty.friendAccept(ash.uuid());
        String id = ash.challenge(misty.uuid(), com.battlenexus.core.api.NexusApi.parseFormatKey("singles-50")).get("id").getAsString();
        assertEquals(409, assertThrows(NexusApiClient.ApiError.class, () -> ash.relayOpen(id)).status, "not accepted yet");
        misty.answerChallenge(id, true);
        assertEquals(403, assertThrows(NexusApiClient.ApiError.class, () -> misty.relayOpen(id)).status, "the guest does not host");
        NexusApiClient brock = client("Brock");
        assertEquals(404, assertThrows(NexusApiClient.ApiError.class, () -> brock.relayOpen(id)).status, "strangers see nothing");
    }

    @Test
    void unknownOrFinishedTokensAreDenied() throws Exception {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), relay.port())) {
            s.setSoTimeout(5_000);
            RelayProtocol.writeLine(s.getOutputStream(), RelayProtocol.MAGIC + " GUEST " + "0".repeat(32));
            assertEquals(RelayProtocol.DENIED, RelayProtocol.readLine(s.getInputStream()));
        }
        NexusApiClient ash = client("Ash"), misty = client("Misty");
        String id = acceptedChallenge(ash, misty);
        String token = ash.relayOpen(id).get("token").getAsString();
        assertTrue(service.relayTokenValid(token));
        ash.cancelChallenge(id);
        assertFalse(service.relayTokenValid(token), "a cancelled match's relay closes");
    }

    @Test
    void guestWithNoHostIsToldSo() throws Exception {
        NexusApiClient ash = client("Ash"), misty = client("Misty");
        String token = ash.relayOpen(acceptedChallenge(ash, misty)).get("token").getAsString();
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), relay.port())) {
            s.setSoTimeout(20_000);
            RelayProtocol.writeLine(s.getOutputStream(), RelayProtocol.MAGIC + " GUEST " + token);
            assertEquals(RelayProtocol.NO_HOST, RelayProtocol.readLine(s.getInputStream()));
        }
    }
}

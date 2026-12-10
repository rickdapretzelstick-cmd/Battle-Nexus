package com.battlenexus.backend;

import com.battlenexus.core.api.NexusApiClient;
import com.battlenexus.core.match.MatchRecord;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** The mod's API client against the real backend over HTTP: the whole ranked flow from both players' side. */
class ApiClientTest {
    HttpTransport http;
    String base;

    @BeforeEach
    void start() throws Exception {
        http = new HttpTransport(new BackendService(new BackendStore(null), new BackendServiceTest.TestVerifier(),
                ReceiptSigner.ephemeral(), Clock.systemUTC()));
        http.start(0);
        base = "http://127.0.0.1:" + http.port() + "/";
    }

    @AfterEach
    void stop() {
        http.stop();
    }

    NexusApiClient client(String name) throws Exception {
        NexusApiClient c = new NexusApiClient(base);
        boolean[] joined = {false};
        c.login(name, serverId -> joined[0] = !serverId.isBlank());
        assertTrue(joined[0], "the Mojang join step must be called with the backend's serverId");
        return c;
    }

    @Test
    void rankedFlowFromBothClients() throws Exception {
        NexusApiClient ash = client("Ash"), misty = client("Misty");
        assertEquals("Ash", ash.me().get("name").getAsString());

        ash.friendRequest("Misty");
        misty.friendAccept(ash.uuid());
        assertEquals(1, ash.friends().getAsJsonArray("friends").size());

        assertEquals("searching", ash.queueJoin("singles-100").get("state").getAsString());
        JsonObject ticket = misty.queueJoin("singles-100").getAsJsonObject("ticket");
        UUID matchId = UUID.fromString(ticket.get("id").getAsString());
        assertEquals(ticket.get("id"), ash.queueStatus().getAsJsonObject("ticket").get("id"));

        ash.signal(ticket.get("id").getAsString(), "address:example");
        assertEquals("address:example", misty.signals(ticket.get("id").getAsString(), 0)
                .getAsJsonArray("messages").get(0).getAsJsonObject().get("payload").getAsString());

        MatchRecord record = BackendServiceTest.record(matchId, ash.uuid(), misty.uuid(), misty.uuid(), MatchRecord.ReplayStatus.VERIFIED);
        record = new MatchRecord(record.matchId(), record.hostOriginId(), record.startedAt(), record.endedAt(),
                com.battlenexus.core.api.NexusApi.parseFormatKey("singles-100"), record.participants(), record.winner(),
                record.endReason(), record.turns(), record.seed(), record.replay());
        assertEquals("PENDING", ash.report(record).get("status").getAsString());
        JsonObject done = misty.report(record);
        assertEquals("CONFIRMED", done.get("status").getAsString());
        assertTrue(ReceiptSigner.verify(ash.keys().get("publicKey").getAsString(), BackendService.receiptText(record),
                done.get("receipt").getAsString()));

        JsonObject top = ash.leaderboard("singles-100", 5);
        assertEquals("Misty", top.getAsJsonArray("entries").get(0).getAsJsonObject().get("name").getAsString());
    }

    @Test
    void errorsComeBackAsApiErrors() throws Exception {
        NexusApiClient anon = new NexusApiClient(base);
        assertEquals(401, assertThrows(NexusApiClient.ApiError.class, anon::me).status);
        NexusApiClient ash = client("Ash");
        assertEquals(404, assertThrows(NexusApiClient.ApiError.class, () -> ash.friendRequest("Nobody")).status);
        NexusApiClient dead = new NexusApiClient("http://127.0.0.1:1");
        assertEquals(0, assertThrows(NexusApiClient.ApiError.class, () -> dead.leaderboard("singles-50", 5)).status);
    }
}

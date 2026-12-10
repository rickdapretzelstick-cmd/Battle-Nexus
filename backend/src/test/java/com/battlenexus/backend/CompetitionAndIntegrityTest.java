package com.battlenexus.backend;

import com.battlenexus.core.crypto.Ed25519;
import com.battlenexus.core.json.MatchJson;
import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.model.BattleProfile;
import com.battlenexus.core.model.Origin;
import com.battlenexus.core.model.PokemonSnapshot;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.model.StatSpread;
import com.battlenexus.core.provenance.AcquisitionMethod;
import com.battlenexus.core.provenance.OriginAttestation;
import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.provenance.ProvenanceEntry;
import com.battlenexus.core.provenance.VerdictEngine;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CompetitionAndIntegrityTest {
    static final String ADMIN = "test-admin-token";

    BackendServiceTest.TestClock clock;
    Backend backend;
    BackendService service;

    @BeforeEach
    void setUp() {
        clock = new BackendServiceTest.TestClock();
        service = new BackendService(new BackendStore(null), new BackendServiceTest.TestVerifier(), ReceiptSigner.ephemeral(), clock);
        backend = new Backend(service, ADMIN);
    }

    BackendService.Caller login(String name) {
        String serverId = service.authChallenge(new JsonObject()).get("serverId").getAsString();
        String token = service.authVerify(BackendServiceTest.obj("name", name, "serverId", serverId)).get("token").getAsString();
        return service.authenticate(token);
    }

    JsonObject report(MatchRecord r) {
        JsonObject o = new JsonObject();
        o.add("record", MatchJson.record(r));
        return o;
    }

    /** Plays a confirmed ranked game: both join the queue, both report the same record. */
    UUID rankedGame(BackendService.Caller a, BackendService.Caller b, BackendService.Caller winner) {
        service.queueJoin(a, BackendServiceTest.obj("format", "singles-50"));
        // The matching window widens while waiting; after a minute any rating gap seen here fits.
        clock.advance(Duration.ofSeconds(60));
        JsonObject ticket = service.queueJoin(b, BackendServiceTest.obj("format", "singles-50")).getAsJsonObject("ticket");
        UUID id = UUID.fromString(ticket.get("id").getAsString());
        MatchRecord r = BackendServiceTest.record(id, a.uuid(), b.uuid(), winner.uuid(), MatchRecord.ReplayStatus.VERIFIED);
        service.reportMatch(a, report(r));
        assertEquals("CONFIRMED", service.reportMatch(b, report(r)).get("status").getAsString());
        return id;
    }

    // ---- Phase 4: decay, disputes, admin

    @Test
    void inactivityWidensDeviation() {
        BackendService.Caller ash = login("Ash"), misty = login("Misty");
        rankedGame(ash, misty, ash);
        double rd = service.me(ash).getAsJsonObject("ratings").getAsJsonObject("singles-50").get("deviation").getAsDouble();
        clock.advance(Duration.ofDays(6));
        assertEquals(rd, service.me(ash).getAsJsonObject("ratings").getAsJsonObject("singles-50").get("deviation").getAsDouble(),
                "less than one rating period: unchanged");
        clock.advance(Duration.ofDays(22));
        double later = service.me(ash).getAsJsonObject("ratings").getAsJsonObject("singles-50").get("deviation").getAsDouble();
        assertTrue(later > rd, later + " should be wider than " + rd);
    }

    @Test
    void disputesAreReviewedAndResolvedByAnAdmin() {
        BackendService.Caller ash = login("Ash"), misty = login("Misty");
        service.queueJoin(ash, BackendServiceTest.obj("format", "singles-50"));
        UUID id = UUID.fromString(service.queueJoin(misty, BackendServiceTest.obj("format", "singles-50")).getAsJsonObject("ticket").get("id").getAsString());
        MatchRecord ashSays = BackendServiceTest.record(id, ash.uuid(), misty.uuid(), ash.uuid(), MatchRecord.ReplayStatus.VERIFIED);
        MatchRecord mistySays = BackendServiceTest.record(id, ash.uuid(), misty.uuid(), misty.uuid(), MatchRecord.ReplayStatus.VERIFIED);
        service.reportMatch(ash, report(ashSays));
        assertEquals("DISPUTED", service.reportMatch(misty, report(mistySays)).get("status").getAsString());
        assertEquals("DISPUTED", service.myMatches(ash).getAsJsonArray("matches").get(0).getAsJsonObject().get("status").getAsString());

        assertEquals(403, assertThrows(ApiException.class, () -> backend.admin.check("wrong")).status());
        assertEquals(403, assertThrows(ApiException.class, () -> new Backend(service, null).admin.check(ADMIN)).status());
        backend.admin.check(ADMIN);

        JsonObject d = backend.admin.disputes().getAsJsonArray("disputes").get(0).getAsJsonObject();
        assertEquals(2, d.getAsJsonObject("reports").size(), "the admin sees both sides' records");

        JsonObject resolve = BackendServiceTest.obj("matchId", id.toString(), "decision", "confirm", "acceptReportOf", ash.uuid().toString(), "note", "checked the replay");
        JsonObject res = backend.admin.resolve(resolve);
        assertEquals("CONFIRMED", res.get("status").getAsString());
        assertTrue(res.has("receipt"));
        assertEquals(1, service.me(ash).getAsJsonObject("ratings").getAsJsonObject("singles-50").get("games").getAsInt());
        assertEquals(409, assertThrows(ApiException.class, () -> backend.admin.resolve(resolve)).status(), "cannot resolve twice");
        assertTrue(backend.admin.disputes().getAsJsonArray("disputes").isEmpty());
    }

    // ---- Phase 5: anchoring, export, ORIGIN servers

    static Registration reg(UUID mon, UUID owner, ProvenanceChain chain, List<OriginAttestation> atts) {
        BattleProfile profile = new BattleProfile("cobblemon:gible", "Normal", 20, "cobblemon:jolly", "roughskin",
                StatSpread.uniform(31), StatSpread.uniform(0), List.of("tackle"), null, Set.of(), false);
        PokemonSnapshot s = PokemonSnapshot.create(mon, owner, new Origin(Origin.Type.SINGLEPLAYER, "sp:x", "W"), "1.8.4",
                new byte[]{(byte) chain.entries().size(), 1, 2}, profile, chain, Instant.ofEpochMilli(chain.entries().size()));
        return new Registration(s, VerdictEngine.evaluate(chain, mon, owner), List.of(), Instant.ofEpochMilli(5), atts);
    }

    @Test
    void anchoringStopsDuplicatesRewritesAndTradedAwayCopies() {
        BackendService.Caller ash = login("Ash"), misty = login("Misty");
        UUID mon = UUID.randomUUID();
        ProvenanceChain caught = ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.CAPTURE, mon, ash.uuid(),
                "sp:x", 10, "cobblemon:gible", 5, "ball");
        service.putRegistration(ash, NexusJson.registration(reg(mon, ash.uuid(), caught, List.of())));

        // A different history for the same Pokémon (an edited save, a duplicate made another way) is refused.
        ProvenanceChain forged = ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.HATCH, mon, ash.uuid(),
                "sp:x", 11, "cobblemon:gible", 1, "egg");
        assertEquals(409, assertThrows(ApiException.class,
                () -> service.putRegistration(ash, NexusJson.registration(reg(mon, ash.uuid(), forged, List.of())))).status());

        // Growing history is fine; then it is traded to Misty, who registers it.
        ProvenanceChain traded = caught.append(ProvenanceEntry.Type.TRADE, null, mon, misty.uuid(), "sp:x", 20, "cobblemon:gible", 20, "trade");
        service.putRegistration(misty, NexusJson.registration(reg(mon, misty.uuid(), traded, List.of())));

        // Ash still has the old snapshot: re-uploading it would put the same Pokémon on two rosters.
        ApiException stale = assertThrows(ApiException.class,
                () -> service.putRegistration(ash, NexusJson.registration(reg(mon, ash.uuid(), caught, List.of()))));
        assertEquals(409, stale.status());
        assertTrue(stale.getMessage().contains("newer history"), stale.getMessage());
    }

    @Test
    void exportsAreSignedAndCheckable() {
        BackendService.Caller ash = login("Ash"), misty = login("Misty");
        UUID mon = UUID.randomUUID();
        ProvenanceChain caught = ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.CAPTURE, mon, ash.uuid(),
                "sp:x", 10, "cobblemon:gible", 5, "ball");
        Registration r = reg(mon, ash.uuid(), caught, List.of());
        service.putRegistration(ash, NexusJson.registration(r));

        JsonObject export = backend.integrity.export(ash, r.key());
        JsonObject ok = backend.integrity.verifyExport(export);
        assertTrue(ok.get("valid").getAsBoolean(), ok.toString());
        assertEquals("LEGITIMATE", ok.get("verdict").getAsString());

        JsonObject edited = export.deepCopy();
        edited.addProperty("anchoredAt", "1999-01-01T00:00:00Z");
        assertFalse(backend.integrity.verifyExport(edited).get("valid").getAsBoolean());

        // After a trade the old export still verifies (it was true when made) but is marked superseded.
        ProvenanceChain traded = caught.append(ProvenanceEntry.Type.TRADE, null, mon, misty.uuid(), "sp:x", 20, "cobblemon:gible", 20, "trade");
        service.putRegistration(misty, NexusJson.registration(reg(mon, misty.uuid(), traded, List.of())));
        assertTrue(backend.integrity.verifyExport(export).has("superseded"));
    }

    @Test
    void trustedOriginServersVouchForCaptures() {
        BackendService.Caller ash = login("Ash");
        KeyPair serverKey = Ed25519.generate();
        String pub = Ed25519.encodePublic(serverKey.getPublic());
        UUID mon = UUID.randomUUID();
        ProvenanceChain caught = ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.CAPTURE, mon, ash.uuid(),
                "server:test", 10, "cobblemon:gible", 5, "ball");
        OriginAttestation att = OriginAttestation.sign(caught.entries().get(0), pub, serverKey.getPrivate());
        Registration r = reg(mon, ash.uuid(), caught, List.of(att));
        service.putRegistration(ash, NexusJson.registration(r));

        assertTrue(originsOf(service.registrations(ash)).isEmpty(), "an untrusted key vouches for nothing");
        assertEquals(400, assertThrows(ApiException.class,
                () -> backend.admin.trustOrigin(BackendServiceTest.obj("name", "Bad", "publicKey", "not-a-key"))).status());
        String keyId = backend.admin.trustOrigin(BackendServiceTest.obj("name", "Test Server", "publicKey", pub)).get("keyId").getAsString();
        assertEquals(List.of("Test Server"), originsOf(service.registrations(ash)));
        assertEquals(1, backend.integrity.origins().getAsJsonArray("origins").size());
        assertEquals("Test Server", backend.integrity.export(ash, r.key()).getAsJsonArray("originVerified").get(0).getAsString());

        backend.admin.untrustOrigin(BackendServiceTest.obj("keyId", keyId));
        assertTrue(originsOf(service.registrations(ash)).isEmpty(), "a revoked key vouches for nothing");
    }

    static List<String> originsOf(JsonObject list) {
        List<String> out = new ArrayList<>();
        list.getAsJsonArray("registrations").get(0).getAsJsonObject().getAsJsonArray("originVerified").forEach(e -> out.add(e.getAsString()));
        return out;
    }

    // ---- Phase 7: tournaments, seasons

    @Test
    void fourPlayerTournamentRunsToAChampion() {
        BackendService.Caller org = login("Oak");
        List<BackendService.Caller> players = List.of(login("Ash"), login("Misty"), login("Brock"), login("Gary"));
        JsonObject t = backend.competition.create(org, BackendServiceTest.obj("name", "Pallet Cup", "format", "singles-50"));
        String id = t.get("id").getAsString();
        for (BackendService.Caller p : players) backend.competition.join(p, BackendServiceTest.obj("id", id));
        assertEquals(403, assertThrows(ApiException.class, () -> backend.competition.start(players.get(0), BackendServiceTest.obj("id", id))).status());
        backend.competition.start(org, BackendServiceTest.obj("id", id));
        assertEquals(409, assertThrows(ApiException.class, () -> backend.competition.join(login("Late"), BackendServiceTest.obj("id", id))).status());

        // Play every arranged pairing until the tournament ends; the host (first player) always wins.
        int played = 0;
        while (!"DONE".equals(backend.competition.get(id).get("state").getAsString())) {
            boolean any = false;
            for (BackendService.Caller p : players) {
                for (JsonElement e : service.challenges(p).getAsJsonArray("active")) {
                    JsonObject ch = e.getAsJsonObject();
                    if (!ch.has("tournament") || !ch.get("youHost").getAsBoolean()) continue;
                    UUID matchId = UUID.fromString(ch.get("id").getAsString());
                    if (service.store().match(matchId.toString()) != null) continue;
                    BackendService.Caller guest = players.stream().filter(x -> x.uuid().toString().equals(ch.get("to").getAsString())).findFirst().orElseThrow();
                    MatchRecord r = BackendServiceTest.record(matchId, p.uuid(), guest.uuid(), p.uuid(), MatchRecord.ReplayStatus.VERIFIED);
                    service.reportMatch(p, report(r));
                    assertEquals("CONFIRMED", service.reportMatch(guest, report(r)).get("status").getAsString());
                    played++;
                    any = true;
                }
            }
            assertTrue(any, "tournament is stuck: " + backend.competition.get(id));
        }
        assertEquals(3, played, "4 players: two semi-finals and a final");
        JsonObject done = backend.competition.get(id);
        assertTrue(done.has("champion"));
        assertEquals(2, done.getAsJsonArray("bracket").size());
        for (BackendService.Caller p : players) {
            assertTrue(service.me(p).getAsJsonObject("ratings").entrySet().isEmpty(), "tournament games must not change ratings");
        }
    }

    @Test
    void rollingASeasonArchivesAndSoftResets() {
        BackendService.Caller ash = login("Ash"), misty = login("Misty");
        rankedGame(ash, misty, ash);
        rankedGame(ash, misty, ash);
        double before = service.me(ash).getAsJsonObject("ratings").getAsJsonObject("singles-50").get("rating").getAsDouble();

        JsonObject rolled = backend.admin.rollSeason(new JsonObject());
        assertEquals(1, rolled.get("archived").getAsInt());
        assertEquals(2, backend.competition.seasons().get("current").getAsInt());
        JsonObject s1 = backend.competition.season(1);
        assertEquals("Ash", s1.getAsJsonObject("ladders").getAsJsonArray("singles-50").get(0).getAsJsonObject().get("name").getAsString());

        JsonObject now = service.me(ash).getAsJsonObject("ratings").getAsJsonObject("singles-50");
        assertEquals(0, now.get("games").getAsInt());
        assertEquals(1500 + (before - 1500) / 2, now.get("rating").getAsDouble(), 0.2);
        assertTrue(now.get("deviation").getAsDouble() >= 200);
    }
}

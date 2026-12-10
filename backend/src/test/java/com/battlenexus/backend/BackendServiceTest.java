package com.battlenexus.backend;

import com.battlenexus.core.json.MatchJson;
import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.match.SeedProtocol;
import com.battlenexus.core.model.BattleProfile;
import com.battlenexus.core.model.Origin;
import com.battlenexus.core.model.PokemonSnapshot;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.model.StatSpread;
import com.battlenexus.core.provenance.AcquisitionMethod;
import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.provenance.ProvenanceEntry;
import com.battlenexus.core.provenance.VerdictEngine;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BackendServiceTest {
    /** A clock the test can move forward. */
    static final class TestClock extends Clock {
        Instant now = Instant.parse("2026-12-06T12:00:00Z");
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    /** Test identity check: confirms whoever the test says has joined (Mojang is not called in unit tests). */
    static final class TestVerifier implements IdentityVerifier {
        @Override
        public Optional<Identity> hasJoined(String name, String serverId) {
            return Optional.of(new Identity(UUID.nameUUIDFromBytes(name.getBytes()), name));
        }
    }

    TestClock clock;
    BackendService service;

    @BeforeEach
    void setUp() {
        clock = new TestClock();
        service = new BackendService(new BackendStore(null), new TestVerifier(), ReceiptSigner.ephemeral(), clock);
    }

    BackendService.Caller login(String name) {
        JsonObject ch = service.authChallenge(new JsonObject());
        JsonObject body = new JsonObject();
        body.addProperty("name", name);
        body.addProperty("serverId", ch.get("serverId").getAsString());
        String token = service.authVerify(body).get("token").getAsString();
        return service.authenticate(token);
    }

    static JsonObject obj(String... kv) {
        JsonObject o = new JsonObject();
        for (int i = 0; i < kv.length; i += 2) o.addProperty(kv[i], kv[i + 1]);
        return o;
    }

    void befriend(BackendService.Caller a, BackendService.Caller b) {
        service.friendRequest(a, obj("name", b.name()));
        service.friendAccept(b, obj("uuid", a.uuid().toString()));
    }

    static Registration registration(UUID owner) {
        UUID mon = UUID.randomUUID();
        ProvenanceChain chain = ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.CAPTURE, mon, owner,
                "sp:x", 10, "cobblemon:gible", 5, "ball=cobblemon:poke_ball");
        BattleProfile profile = new BattleProfile("cobblemon:gible", "Normal", 5, "cobblemon:jolly", "roughskin",
                StatSpread.uniform(31), StatSpread.uniform(0), List.of("tackle"), null, Set.of("male"), false);
        PokemonSnapshot s = PokemonSnapshot.create(mon, owner, new Origin(Origin.Type.SINGLEPLAYER, "sp:x", "World"),
                "1.8.4", new byte[]{1, 2, 3}, profile, chain, Instant.ofEpochMilli(1));
        return new Registration(s, VerdictEngine.evaluate(chain, mon, owner), List.of(), Instant.ofEpochMilli(2));
    }

    // ---- auth

    @Test
    void loginNeedsAFreshServerIdAndGivesASession() {
        BackendService.Caller c = login("Ash");
        assertEquals("Ash", c.name());
        JsonObject reuse = obj("name", "Ash", "serverId", "not-issued");
        assertEquals(401, assertThrows(ApiException.class, () -> service.authVerify(reuse)).status());
        assertEquals(401, assertThrows(ApiException.class, () -> service.authenticate("bogus")).status());
    }

    @Test
    void serverIdCannotBeReplayed() {
        String serverId = service.authChallenge(new JsonObject()).get("serverId").getAsString();
        service.authVerify(obj("name", "Ash", "serverId", serverId));
        assertThrows(ApiException.class, () -> service.authVerify(obj("name", "Ash", "serverId", serverId)));
    }

    @Test
    void sessionsExpire() {
        JsonObject ch = service.authChallenge(new JsonObject());
        String token = service.authVerify(obj("name", "Ash", "serverId", ch.get("serverId").getAsString())).get("token").getAsString();
        clock.advance(BackendService.SESSION_TTL.plusSeconds(1));
        assertThrows(ApiException.class, () -> service.authenticate(token));
    }

    // ---- registrations

    @Test
    void registrationsAreCheckedAndPrivateToFriends() {
        BackendService.Caller ash = login("Ash"), misty = login("Misty"), brock = login("Brock");
        Registration mine = registration(ash.uuid());
        assertFalse(service.putRegistration(ash, NexusJson.registration(mine)).get("replaced").getAsBoolean());
        assertTrue(service.putRegistration(ash, NexusJson.registration(mine)).get("replaced").getAsBoolean());
        assertEquals(1, service.registrations(ash).getAsJsonArray("registrations").size());

        // Someone else's Pokémon, or a record whose payload was edited, is refused.
        assertEquals(403, assertThrows(ApiException.class,
                () -> service.putRegistration(misty, NexusJson.registration(mine))).status());
        JsonObject edited = NexusJson.registration(registration(ash.uuid()));
        edited.getAsJsonObject("snapshot").addProperty("payload", "AAAA");
        assertEquals(400, assertThrows(ApiException.class, () -> service.putRegistration(ash, edited)).status());

        assertEquals(403, assertThrows(ApiException.class, () -> service.registrationsOf(brock, ash.uuid())).status());
        befriend(ash, brock);
        assertEquals(1, service.registrationsOf(brock, ash.uuid()).getAsJsonArray("registrations").size());

        assertTrue(service.removeRegistration(ash, mine.key()).get("removed").getAsBoolean());
        assertEquals(0, service.registrations(ash).getAsJsonArray("registrations").size());
    }

    // ---- friends

    @Test
    void friendRequestsAcceptRemoveAndMutualRequests() {
        BackendService.Caller ash = login("Ash"), misty = login("Misty");
        service.friendRequest(ash, obj("name", "misty")); // names match case-insensitively
        assertEquals(1, service.friends(misty).getAsJsonArray("incoming").size());
        assertEquals(1, service.friends(ash).getAsJsonArray("outgoing").size());
        service.friendAccept(misty, obj("uuid", ash.uuid().toString()));
        assertEquals(1, service.friends(ash).getAsJsonArray("friends").size());
        assertTrue(service.friends(ash).getAsJsonArray("friends").get(0).getAsJsonObject().get("online").getAsBoolean());

        service.friendRemove(ash, obj("uuid", misty.uuid().toString()));
        assertEquals(0, service.friends(misty).getAsJsonArray("friends").size());

        // Two players asking each other become friends without a separate accept.
        service.friendRequest(ash, obj("name", "Misty"));
        service.friendRequest(misty, obj("name", "Ash"));
        assertEquals(1, service.friends(ash).getAsJsonArray("friends").size());

        assertEquals(404, assertThrows(ApiException.class, () -> service.friendRequest(ash, obj("name", "Nobody"))).status());
        assertEquals(400, assertThrows(ApiException.class, () -> service.friendRequest(ash, obj("name", "Ash"))).status());
    }

    // ---- challenges & signaling

    @Test
    void friendsChallengeAndExchangeConnectionMessages() {
        BackendService.Caller ash = login("Ash"), misty = login("Misty"), gary = login("Gary");
        JsonObject body = new JsonObject();
        body.addProperty("to", misty.uuid().toString());
        body.add("rules", MatchJson.rules(new MatchRules(MatchRules.GameType.DOUBLES, MatchRules.LevelRule.LEVEL_100)));
        assertEquals(403, assertThrows(ApiException.class, () -> service.challenge(ash, body)).status());

        befriend(ash, misty);
        String id = service.challenge(ash, body).get("id").getAsString();
        JsonObject incoming = service.challenges(misty).getAsJsonArray("incoming").get(0).getAsJsonObject();
        assertEquals("doubles-100", incoming.get("format").getAsString());
        assertFalse(incoming.get("youHost").getAsBoolean());

        assertThrows(ApiException.class, () -> service.signal(ash, obj("id", id, "payload", "too early")));
        assertEquals(403, assertThrows(ApiException.class,
                () -> service.answerChallenge(ash, acceptBody(id, true))).status());
        service.answerChallenge(misty, acceptBody(id, true));
        assertTrue(service.challenges(ash).getAsJsonArray("active").get(0).getAsJsonObject().get("youHost").getAsBoolean());

        service.signal(ash, obj("id", id, "payload", "host-offer"));
        service.signal(misty, obj("id", id, "payload", "guest-answer"));
        var forMisty = service.signals(misty, id, 0).getAsJsonArray("messages");
        assertEquals(1, forMisty.size());
        assertEquals("host-offer", forMisty.get(0).getAsJsonObject().get("payload").getAsString());
        assertEquals(0, service.signals(misty, id, forMisty.get(0).getAsJsonObject().get("seq").getAsInt()).getAsJsonArray("messages").size());
        assertEquals(404, assertThrows(ApiException.class, () -> service.signals(gary, id, 0)).status());
    }

    @Test
    void unansweredChallengesExpire() {
        BackendService.Caller ash = login("Ash"), misty = login("Misty");
        befriend(ash, misty);
        JsonObject body = obj("to", misty.uuid().toString());
        service.challenge(ash, body);
        clock.advance(BackendService.CHALLENGE_TTL.plusSeconds(1));
        assertEquals(0, service.challenges(misty).getAsJsonArray("incoming").size());
    }

    static JsonObject acceptBody(String id, boolean accept) {
        JsonObject o = obj("id", id);
        o.addProperty("accept", accept);
        return o;
    }

    // ---- queue, results, ratings

    @Test
    void rankedQueuePairsPlayersAndConfirmedResultsMoveRatings() {
        BackendService.Caller ash = login("Ash"), misty = login("Misty");
        assertEquals("searching", service.queueJoin(ash, obj("format", "singles-50")).get("state").getAsString());
        clock.advance(Duration.ofSeconds(5));
        JsonObject m = service.queueJoin(misty, obj("format", "singles-50"));
        assertEquals("matched", m.get("state").getAsString());
        JsonObject ticket = m.getAsJsonObject("ticket");
        assertTrue(ticket.get("ranked").getAsBoolean());
        assertEquals(ash.uuid().toString(), ticket.get("host").getAsString(), "the player who waited longer hosts");
        assertEquals("matched", service.queueStatus(ash).get("state").getAsString());

        MatchRecord record = record(UUID.fromString(ticket.get("id").getAsString()), ash.uuid(), misty.uuid(), ash.uuid(),
                MatchRecord.ReplayStatus.VERIFIED);
        JsonObject report = new JsonObject();
        report.add("record", MatchJson.record(record));
        assertEquals("PENDING", service.reportMatch(ash, report).get("status").getAsString());
        JsonObject confirmed = service.reportMatch(misty, report);
        assertEquals("CONFIRMED", confirmed.get("status").getAsString());

        // The receipt is signed with the key the backend publishes.
        assertTrue(ReceiptSigner.verify(service.keys().get("publicKey").getAsString(),
                BackendService.receiptText(record), confirmed.get("receipt").getAsString()));

        double ashRating = service.me(ash).getAsJsonObject("ratings").getAsJsonObject("singles-50").get("rating").getAsDouble();
        double mistyRating = service.me(misty).getAsJsonObject("ratings").getAsJsonObject("singles-50").get("rating").getAsDouble();
        assertTrue(ashRating > 1500 && mistyRating < 1500, ashRating + " / " + mistyRating);
        assertEquals("Ash", service.leaderboard("singles-50", 10).getAsJsonArray("entries").get(0).getAsJsonObject().get("name").getAsString());

        // Reporting again changes nothing (no double rating).
        service.reportMatch(ash, report);
        assertEquals(1, service.me(ash).getAsJsonObject("ratings").getAsJsonObject("singles-50").get("games").getAsInt());
    }

    @Test
    void disagreeingOrUnverifiedReportsAreDisputedAndUnrated() {
        BackendService.Caller ash = login("Ash"), misty = login("Misty");
        service.queueJoin(ash, obj("format", "singles-50"));
        JsonObject ticket = service.queueJoin(misty, obj("format", "singles-50")).getAsJsonObject("ticket");
        UUID matchId = UUID.fromString(ticket.get("id").getAsString());

        JsonObject ashSays = new JsonObject();
        ashSays.add("record", MatchJson.record(record(matchId, ash.uuid(), misty.uuid(), ash.uuid(), MatchRecord.ReplayStatus.VERIFIED)));
        JsonObject mistySays = new JsonObject();
        mistySays.add("record", MatchJson.record(record(matchId, ash.uuid(), misty.uuid(), misty.uuid(), MatchRecord.ReplayStatus.VERIFIED)));
        service.reportMatch(ash, ashSays);
        JsonObject result = service.reportMatch(misty, mistySays);
        assertEquals("DISPUTED", result.get("status").getAsString());
        assertTrue(service.me(ash).getAsJsonObject("ratings").entrySet().isEmpty());

        // A friendly (non-queue) match never touches ratings, even when confirmed.
        UUID friendly = UUID.randomUUID();
        JsonObject f = new JsonObject();
        f.add("record", MatchJson.record(record(friendly, ash.uuid(), misty.uuid(), ash.uuid(), MatchRecord.ReplayStatus.VERIFIED)));
        service.reportMatch(ash, f);
        assertEquals("CONFIRMED", service.reportMatch(misty, f).get("status").getAsString());
        assertTrue(service.me(ash).getAsJsonObject("ratings").entrySet().isEmpty());

        // An unverified replay is disputed.
        UUID unverified = UUID.randomUUID();
        JsonObject u = new JsonObject();
        u.add("record", MatchJson.record(record(unverified, ash.uuid(), misty.uuid(), ash.uuid(), MatchRecord.ReplayStatus.MISMATCH)));
        service.reportMatch(ash, u);
        assertEquals("DISPUTED", service.reportMatch(misty, u).get("status").getAsString());

        // Outsiders cannot report.
        BackendService.Caller gary = login("Gary");
        assertEquals(403, assertThrows(ApiException.class, () -> service.reportMatch(gary, f)).status());
    }

    @Test
    void stateSurvivesARestart() throws Exception {
        Path dir = Files.createTempDirectory("bn-backend");
        BackendService first = new BackendService(new BackendStore(dir.resolve("state.json")), new TestVerifier(), ReceiptSigner.persistent(dir), clock);
        service = first;
        BackendService.Caller ash = login("Ash"), misty = login("Misty");
        befriend(ash, misty);
        service.putRegistration(ash, NexusJson.registration(registration(ash.uuid())));
        String key = first.keys().get("publicKey").getAsString();

        service = new BackendService(new BackendStore(dir.resolve("state.json")), new TestVerifier(), ReceiptSigner.persistent(dir), clock);
        BackendService.Caller ash2 = login("Ash");
        assertEquals(1, service.friends(ash2).getAsJsonArray("friends").size());
        assertEquals(1, service.registrations(ash2).getAsJsonArray("registrations").size());
        assertEquals(key, service.keys().get("publicKey").getAsString(), "signing key must persist");
    }

    static MatchRecord record(UUID matchId, UUID a, UUID b, UUID winner, MatchRecord.ReplayStatus replay) {
        String serverNonce = SeedProtocol.newNonce();
        Map<UUID, String> clientNonces = Map.of(a, SeedProtocol.newNonce(), b, SeedProtocol.newNonce());
        return new MatchRecord(matchId, "sp:host", Instant.ofEpochMilli(1000), Instant.ofEpochMilli(2000),
                MatchRules.DEFAULT,
                List.of(new MatchRecord.Participant(a, "A", "p1", List.of("h1"), List.of("Garchomp")),
                        new MatchRecord.Participant(b, "B", "p2", List.of("h2"), List.of("Magikarp"))),
                winner, MatchRecord.EndReason.VICTORY, 3,
                new MatchRecord.SeedInfo(SeedProtocol.commitment(serverNonce), serverNonce, clientNonces,
                        SeedProtocol.deriveSeed(matchId, serverNonce, clientNonces)),
                new MatchRecord.Replay(replay, "test", "loghash", List.of(">start {}")));
    }
}

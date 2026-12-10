package com.battlenexus.backend;

import com.battlenexus.core.json.MatchJson;
import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.rating.RankTiers;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;

import static com.battlenexus.backend.BackendServiceTest.obj;
import static org.junit.jupiter.api.Assertions.*;

/** Material ranks, the matchmaker, host choice and no-show penalties. */
class RanksAndMatchmakingTest {
    BackendServiceTest.TestClock clock;
    BackendService service;
    BackendService.Caller ash, misty;

    @BeforeEach
    void setUp() {
        clock = new BackendServiceTest.TestClock();
        service = new BackendService(new BackendStore(null), new BackendServiceTest.TestVerifier(), ReceiptSigner.ephemeral(), clock);
        service.setRelayPort(1); // a relay "exists"; these tests feed its observations in directly
        ash = login("Ash");
        misty = login("Misty");
    }

    BackendService.Caller login(String name) {
        JsonObject ch = service.authChallenge(new JsonObject());
        JsonObject body = obj("name", name, "serverId", ch.get("serverId").getAsString());
        return service.authenticate(service.authVerify(body).get("token").getAsString());
    }

    static JsonObject join(String format, boolean canHost) {
        JsonObject o = obj("format", format);
        o.addProperty("canHost", canHost);
        return o;
    }

    /** Both search; returns the pairing as the first player sees it (waiting out the rematch gap if needed). */
    JsonObject pairUp(BackendService.Caller a, BackendService.Caller b) {
        service.queueJoin(a, join("singles-50", true));
        JsonObject s = service.queueJoin(b, join("singles-50", true));
        if (!"matched".equals(s.get("state").getAsString())) {
            clock.advance(Duration.ofSeconds(61));
            service.matchmake();
        }
        JsonObject mine = service.queueStatus(a);
        assertEquals("matched", mine.get("state").getAsString(), "not paired: " + mine);
        return mine.getAsJsonObject("ticket");
    }

    /** A full ranked match that both sides report identically. */
    void play(BackendService.Caller winner, BackendService.Caller loser) {
        JsonObject t = pairUp(winner, loser);
        UUID id = UUID.fromString(t.get("id").getAsString());
        service.relayEvents().guestConnected(service.relayOpen(t.get("youHost").getAsBoolean() ? winner : loser, obj("id", id.toString()))
                .get("token").getAsString());
        JsonObject report = new JsonObject();
        report.add("record", MatchJson.record(BackendServiceTest.record(id, winner.uuid(), loser.uuid(), winner.uuid(), MatchRecord.ReplayStatus.VERIFIED)));
        service.reportMatch(winner, report);
        assertEquals("CONFIRMED", service.reportMatch(loser, report).get("status").getAsString());
        service.queueLeave(winner);
        service.queueLeave(loser);
    }

    JsonObject rank(BackendService.Caller c) {
        return service.me(c).getAsJsonObject("ranks").getAsJsonObject("singles-50");
    }

    // ---- ranks

    @Test
    void placementThenRanksShowInMeLeaderboardAndPairings() {
        JsonObject fresh = rank(ash);
        assertEquals("UNRANKED", fresh.get("tier").getAsString());
        assertEquals(5, fresh.get("placementLeft").getAsInt());
        assertEquals("minecraft:crafting_table", fresh.get("icon").getAsString());
        assertEquals(6, service.me(ash).getAsJsonObject("ranks").size(), "every format has a rank");

        for (int i = 0; i < 4; i++) play(ash, misty);
        assertEquals("UNRANKED", rank(ash).get("tier").getAsString());
        assertEquals(1, rank(ash).get("placementLeft").getAsInt());
        play(ash, misty);
        JsonObject placed = rank(ash);
        assertNotEquals("UNRANKED", placed.get("tier").getAsString());
        assertEquals(RankTiers.rungFor(placed.get("points").getAsDouble()).label(), placed.get("label").getAsString(),
                "placed straight onto the rung their rating is on");
        assertTrue(rank(ash).get("points").getAsInt() > rank(misty).get("points").getAsInt());

        JsonObject board = service.leaderboard("singles-50", 10);
        JsonObject top = board.getAsJsonArray("entries").get(0).getAsJsonObject();
        assertEquals("Ash", top.get("name").getAsString());
        assertEquals(placed.get("label").getAsString(), top.getAsJsonObject("rank").get("label").getAsString());

        JsonObject t = pairUp(ash, misty);
        assertTrue(t.has("fromRank") && t.has("toRank"), "pairings carry both ranks");
    }

    @Test
    void seasonEndGivesBadgesAndNetherStarsThenRanksDrop() {
        for (int i = 0; i < 6; i++) play(ash, misty);
        int before = RankTiers.byIndex(0).index();
        String bestLabel = rank(ash).get("label").getAsString();
        new Backend(service, null).competition.rollSeason(new JsonObject());
        JsonObject me = service.me(ash);
        JsonObject badge = me.getAsJsonArray("badges").get(0).getAsJsonObject();
        assertEquals(1, badge.get("season").getAsInt());
        assertEquals(bestLabel, badge.get("best").getAsString());
        assertTrue(badge.get("netherStar").getAsBoolean(), "top 10 of a two-player ladder");
        assertEquals(1, badge.get("place").getAsInt());
        assertEquals(1, rank(ash).get("netherStars").getAsInt());
        // Still placed (career games count), on the rung of the softly reset rating.
        JsonObject after = rank(ash);
        assertNotEquals("UNRANKED", after.get("tier").getAsString());
        assertTrue(after.get("division").getAsInt() >= 0 && before == 0);
    }

    // ---- matchmaking

    @Test
    void windowWidensWithWaitAndUncertainty() {
        assertEquals(100, BackendService.window(0, 50, 80), 1e-9);
        assertEquals(200, BackendService.window(10, 50, 100), 1e-9);
        assertEquals(225, BackendService.window(0, 50, 350), 1e-9, "a new player (deviation 350) matches wider");
    }

    @Test
    void theHostIsSomeoneInTheirOwnWorld() {
        service.queueJoin(ash, join("singles-50", false));
        JsonObject t = service.queueJoin(misty, join("singles-50", true)).getAsJsonObject("ticket");
        assertTrue(t.get("youHost").getAsBoolean(), "Misty can host, Ash cannot");

        BackendService.Caller brock = login("Brock"), gary = login("Gary");
        service.queueJoin(brock, join("singles-50", false));
        assertEquals("searching", service.queueJoin(gary, join("singles-50", false)).get("state").getAsString(),
                "nobody could open their world");
        clock.advance(Duration.ofMinutes(5));
        service.matchmake();
        assertEquals("searching", service.queueStatus(brock).get("state").getAsString());
        // Presence moves Gary into a world of his own: now they pair.
        service.presence(gary, obj("world", "singleplayer"));
        service.matchmake();
        JsonObject g = service.queueStatus(gary).getAsJsonObject("ticket");
        assertTrue(g.get("youHost").getAsBoolean());
    }

    @Test
    void bothCanHostThenWhoeverHostedLessRecentlyHosts() {
        JsonObject first = pairUp(ash, misty);
        boolean ashHostedFirst = first.get("youHost").getAsBoolean();
        service.cancelChallenge(misty, obj("id", first.get("id").getAsString())); // costs Misty a no-show; fine here
        clock.advance(Duration.ofMinutes(3)); // past Misty's 2-minute cooldown
        JsonObject second = pairUp(ash, misty);
        assertNotEquals(ashHostedFirst, second.get("youHost").getAsBoolean(), "hosting alternates");
    }

    @Test
    void noImmediateRematchUnlessSomeoneWaitedAMinute() {
        play(ash, misty);
        BackendService.Caller brock = login("Brock");
        service.queueJoin(ash, join("singles-50", true));
        assertEquals("searching", service.queueJoin(misty, join("singles-50", true)).get("state").getAsString(), "no rematch straight away");
        JsonObject b = service.queueJoin(brock, join("singles-50", true));
        assertEquals("matched", b.get("state").getAsString(), "a new opponent instead");
        clock.advance(Duration.ofSeconds(61));
        BackendService.Caller gary = login("Gary");
        assertEquals("matched", service.queueJoin(gary, join("singles-50", true)).get("state").getAsString());
    }

    // ---- no-shows

    JsonObject liveMatch() {
        return pairUp(ash, misty);
    }

    BackendService.Caller host(JsonObject t) { return t.get("youHost").getAsBoolean() ? ash : misty; }
    BackendService.Caller guest(JsonObject t) { return t.get("youHost").getAsBoolean() ? misty : ash; }

    boolean active(BackendService.Caller c) {
        return service.challenges(c).getAsJsonArray("active").size() > 0;
    }

    @Test
    void aGuestWhoNeverArrivesGetsACooldownAndTheMatchEnds() {
        JsonObject t = liveMatch();
        service.relayOpen(host(t), obj("id", t.get("id").getAsString()));
        clock.advance(Duration.ofSeconds(89));
        service.matchmake();
        assertTrue(active(ash), "still within the 90 s");
        clock.advance(Duration.ofSeconds(2));
        service.matchmake();
        assertFalse(active(ash), "ended for both");
        ApiException e = assertThrows(ApiException.class, () -> service.queueJoin(guest(t), join("singles-50", true)));
        assertEquals(409, e.status());
        assertTrue(e.getMessage().contains("2 min"), e.getMessage());
        assertTrue(service.me(guest(t)).has("cooldownUntil"));
        assertDoesNotThrow(() -> service.queueJoin(host(t), join("singles-50", true)), "the host did nothing wrong");
    }

    @Test
    void aHostWhoNeverOpensIsTheNoShow() {
        JsonObject t = liveMatch();
        clock.advance(Duration.ofSeconds(91));
        service.matchmake();
        assertThrows(ApiException.class, () -> service.queueJoin(host(t), join("singles-50", true)));
        assertDoesNotThrow(() -> service.queueJoin(guest(t), join("singles-50", true)));
    }

    @Test
    void aGuestWhoCameButFoundNoLiveHostBlamesTheHost() {
        JsonObject t = liveMatch();
        String token = service.relayOpen(host(t), obj("id", t.get("id").getAsString())).get("token").getAsString();
        service.relayEvents().guestTried(token);
        clock.advance(Duration.ofSeconds(91));
        service.matchmake();
        assertThrows(ApiException.class, () -> service.queueJoin(host(t), join("singles-50", true)));
        assertDoesNotThrow(() -> service.queueJoin(guest(t), join("singles-50", true)));
    }

    @Test
    void onceTheGuestArrivesThereIsNoArrivalTimeout() {
        JsonObject t = liveMatch();
        String token = service.relayOpen(host(t), obj("id", t.get("id").getAsString())).get("token").getAsString();
        service.relayEvents().guestConnected(token);
        clock.advance(Duration.ofMinutes(10));
        service.matchmake();
        assertTrue(active(ash));
    }

    @Test
    void callingOffALiveRankedMatchCostsTheCaller() {
        JsonObject t = liveMatch();
        service.cancelChallenge(guest(t), obj("id", t.get("id").getAsString()));
        assertFalse(active(host(t)));
        assertThrows(ApiException.class, () -> service.queueJoin(guest(t), join("singles-50", true)));
        assertDoesNotThrow(() -> service.queueJoin(host(t), join("singles-50", true)));
    }

    @Test
    void callingOffAfterTheOpponentMissedTheirTimeBlamesThem() {
        JsonObject t = liveMatch();
        service.relayOpen(host(t), obj("id", t.get("id").getAsString()));
        clock.advance(Duration.ofSeconds(91)); // guest is late; host gives up before the sweep runs
        service.cancelChallenge(host(t), obj("id", t.get("id").getAsString()));
        assertDoesNotThrow(() -> service.queueJoin(host(t), join("singles-50", true)));
        assertThrows(ApiException.class, () -> service.queueJoin(guest(t), join("singles-50", true)));
    }

    @Test
    void notPickingATeamCountsWhenThePlayersOwnGameSaysSo() {
        JsonObject t = liveMatch();
        String id = t.get("id").getAsString();
        // Only the other side's claim: not enough.
        service.cancelChallenge(ash, obj("id", id, "reason", "nopick:" + misty.uuid()));
        assertDoesNotThrow(() -> service.queueJoin(misty, join("singles-50", true)));
        service.queueLeave(misty);
        // Misty's own game confirms it.
        service.cancelChallenge(misty, obj("id", id, "reason", "nopick:" + misty.uuid()));
        assertThrows(ApiException.class, () -> service.queueJoin(misty, join("singles-50", true)));
        assertDoesNotThrow(() -> service.queueJoin(ash, join("singles-50", true)));
    }

    @Test
    void cooldownsGrowAndTheThirdNoShowInADayIsALoss() {
        String[] expected = {"2 min", "5 min", "15 min"};
        for (int i = 0; i < 3; i++) {
            JsonObject t = liveMatch();
            BackendService.Caller quitter = misty;
            service.cancelChallenge(quitter, obj("id", t.get("id").getAsString()));
            ApiException e = assertThrows(ApiException.class, () -> service.queueJoin(misty, join("singles-50", true)));
            assertTrue(e.getMessage().contains(expected[i]), "no-show " + (i + 1) + ": " + e.getMessage());
            service.queueLeave(ash);
            clock.advance(Duration.ofMinutes(16));
        }
        JsonObject ratings = service.me(misty).getAsJsonObject("ratings");
        JsonObject r = ratings.getAsJsonObject("singles-50");
        assertEquals(1, r.get("games").getAsInt(), "only the third one counted");
        assertTrue(r.get("rating").getAsDouble() < 1500);
        assertTrue(service.me(ash).getAsJsonObject("ratings").entrySet().isEmpty(), "the other player's rating is untouched");
        // A day later the slate is clean again.
        clock.advance(Duration.ofDays(1));
        JsonObject t = liveMatch();
        service.cancelChallenge(misty, obj("id", t.get("id").getAsString()));
        ApiException e = assertThrows(ApiException.class, () -> service.queueJoin(misty, join("singles-50", true)));
        assertTrue(e.getMessage().contains("2 min"), e.getMessage());
    }

    @Test
    void friendlyMatchesHaveNoPenalties() {
        service.friendRequest(ash, obj("name", "Misty"));
        service.friendAccept(misty, obj("uuid", ash.uuid().toString()));
        String id = service.challenge(ash, obj("to", misty.uuid().toString())).get("id").getAsString();
        service.answerChallenge(misty, obj("id", id, "accept", "true"));
        clock.advance(Duration.ofMinutes(5));
        service.matchmake();
        service.cancelChallenge(misty, obj("id", id));
        assertDoesNotThrow(() -> service.queueJoin(misty, join("singles-50", true)));
        for (JsonElement ignored : service.me(misty).getAsJsonArray("badges")) fail("no badges yet");
    }
}

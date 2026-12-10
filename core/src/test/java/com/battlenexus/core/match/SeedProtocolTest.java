package com.battlenexus.core.match;

import com.battlenexus.core.json.MatchJson;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SeedProtocolTest {
    private final UUID match = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private final UUID alice = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final UUID bob = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void seedIsFourShowdownWords() {
        int[] seed = SeedProtocol.deriveSeed(match, "s", Map.of(alice, "a", bob, "b"));
        assertEquals(4, seed.length);
        for (int i : seed) assertTrue(i >= 0 && i <= 65535);
    }

    @Test
    void seedDoesNotDependOnNonceArrivalOrder() {
        Map<UUID, String> ab = new LinkedHashMap<>();
        ab.put(alice, "a"); ab.put(bob, "b");
        Map<UUID, String> ba = new LinkedHashMap<>();
        ba.put(bob, "b"); ba.put(alice, "a");
        assertArrayEquals(SeedProtocol.deriveSeed(match, "s", ab), SeedProtocol.deriveSeed(match, "s", ba));
    }

    @Test
    void everyInputChangesTheSeed() {
        int[] base = SeedProtocol.deriveSeed(match, "s", Map.of(alice, "a", bob, "b"));
        assertFalse(java.util.Arrays.equals(base, SeedProtocol.deriveSeed(match, "s2", Map.of(alice, "a", bob, "b"))));
        assertFalse(java.util.Arrays.equals(base, SeedProtocol.deriveSeed(match, "s", Map.of(alice, "a2", bob, "b"))));
        assertFalse(java.util.Arrays.equals(base, SeedProtocol.deriveSeed(UUID.randomUUID(), "s", Map.of(alice, "a", bob, "b"))));
    }

    @Test
    void honestHostVerifies() {
        String serverNonce = SeedProtocol.newNonce();
        String commitment = SeedProtocol.commitment(serverNonce);
        Map<UUID, String> nonces = Map.of(alice, "na", bob, "nb");
        int[] seed = SeedProtocol.deriveSeed(match, serverNonce, nonces);
        assertEquals(List.of(), SeedProtocol.verify(match, commitment, serverNonce, nonces, bob, "nb", seed));
    }

    @Test
    void hostThatChangesItsNonceAfterSeeingOursIsCaught() {
        String committed = SeedProtocol.newNonce();
        String commitment = SeedProtocol.commitment(committed);
        String swapped = SeedProtocol.newNonce();
        Map<UUID, String> nonces = Map.of(alice, "na", bob, "nb");
        int[] seed = SeedProtocol.deriveSeed(match, swapped, nonces);
        assertFalse(SeedProtocol.verify(match, commitment, swapped, nonces, bob, "nb", seed).isEmpty());
    }

    @Test
    void hostThatDropsOurNonceOrFakesTheSeedIsCaught() {
        String n = SeedProtocol.newNonce();
        String c = SeedProtocol.commitment(n);
        Map<UUID, String> forged = Map.of(alice, "na", bob, "not-bobs");
        assertFalse(SeedProtocol.verify(match, c, n, forged, bob, "nb", SeedProtocol.deriveSeed(match, n, forged)).isEmpty());
        Map<UUID, String> real = Map.of(alice, "na", bob, "nb");
        assertFalse(SeedProtocol.verify(match, c, n, real, bob, "nb", new int[]{1, 2, 3, 4}).isEmpty());
    }

    @Test
    void matchRecordJsonRoundTrip() {
        Map<UUID, String> nonces = Map.of(alice, "na", bob, "nb");
        MatchRecord r = new MatchRecord(match, "sp:world", Instant.ofEpochMilli(1000), Instant.ofEpochMilli(5000),
                new MatchRules(MatchRules.GameType.DOUBLES, MatchRules.LevelRule.LEVEL_100),
                List.of(new MatchRecord.Participant(alice, "Alice", "p1", List.of("h1", "h2"), List.of("garchomp", "gible")),
                        new MatchRecord.Participant(bob, "Bob", "p2", List.of("h3", "h4"), List.of("eevee", "pikachu"))),
                bob, MatchRecord.EndReason.FORFEIT, 7,
                new MatchRecord.SeedInfo("c", "n", nonces, new int[]{1, 2, 3, 4}),
                new MatchRecord.Replay(MatchRecord.ReplayStatus.VERIFIED, "ok", "abc", List.of(">start {}", ">p1 move 1")));
        MatchRecord back = MatchJson.record(MatchJson.record(r));
        assertEquals(r, back);
        assertEquals("WIN", back.outcomeFor(bob));
        assertEquals("LOSS", back.outcomeFor(alice));
        assertEquals("Bob", back.opponentOf(alice).orElseThrow().name());
    }

    @Test
    void rulesParsing() {
        assertEquals(MatchRules.LevelRule.LEVEL_50, MatchRules.parseLevelRule("level50"));
        assertEquals(MatchRules.GameType.DOUBLES, MatchRules.parseGameType("doubles"));
        assertNull(MatchRules.DEFAULT.teamSizeProblem(3));
        assertNotNull(new MatchRules(MatchRules.GameType.DOUBLES, MatchRules.LevelRule.AS_IS).teamSizeProblem(1));
        assertNotNull(MatchRules.DEFAULT.teamSizeProblem(7));
    }
}

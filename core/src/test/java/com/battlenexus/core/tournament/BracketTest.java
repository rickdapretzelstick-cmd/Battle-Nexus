package com.battlenexus.core.tournament;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BracketTest {
    static List<UUID> players(int n) {
        List<UUID> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(new UUID(0, i + 1)); // seed i+1
        return out;
    }

    @Test
    void seedOrderKeepsTopSeedsApart() {
        assertEquals(List.of(1, 8, 4, 5, 2, 7, 3, 6), Bracket.seedOrder(8));
    }

    @Test
    void fourPlayersPlayToAChampion() {
        List<UUID> p = players(4);
        Bracket b = new Bracket(p);
        assertEquals(2, b.roundCount());
        assertEquals(2, b.ready().size());
        assertEquals(p.get(0), b.match(0, 0).a());
        assertEquals(p.get(3), b.match(0, 0).b());
        b.recordWinner(0, 0, p.get(0));
        b.recordWinner(0, 1, p.get(2)); // seed 3 upsets seed 2
        assertTrue(b.champion().isEmpty());
        assertEquals(List.of(b.match(1, 0)), b.ready());
        b.recordWinner(1, 0, p.get(2));
        assertEquals(p.get(2), b.champion().orElseThrow());
        assertTrue(b.ready().isEmpty());
    }

    @Test
    void byesGoToTopSeedsAndAdvanceAtOnce() {
        List<UUID> p = players(5); // padded to 8: seeds 1–3 get byes
        Bracket b = new Bracket(p);
        assertEquals(3, b.roundCount());
        long byes = b.round(0).stream().filter(Bracket.Match::bye).count();
        assertEquals(3, byes);
        // Playable now: seed 4 vs 5 in round 0, and seeds 2 vs 3, who both had byes, in round 1.
        assertEquals(2, b.ready().size());
        assertTrue(b.ready().get(0).round == 0 && b.ready().get(0).involves(p.get(3)) && b.ready().get(0).involves(p.get(4)));
        assertTrue(b.ready().get(1).round == 1 && b.ready().get(1).involves(p.get(1)) && b.ready().get(1).involves(p.get(2)));
        assertEquals(p.get(0), b.match(1, 0).a(), "seed 1 already waits in round 1");
    }

    @Test
    void wrongResultsAreRefused() {
        List<UUID> p = players(4);
        Bracket b = new Bracket(p);
        assertThrows(IllegalArgumentException.class, () -> b.recordWinner(0, 0, p.get(1)));
        assertThrows(IllegalStateException.class, () -> b.recordWinner(1, 0, p.get(0)));
        b.recordWinner(0, 0, p.get(0));
        assertThrows(IllegalStateException.class, () -> b.recordWinner(0, 0, p.get(3)), "a result cannot be changed");
        assertThrows(IllegalArgumentException.class, () -> new Bracket(List.of(p.get(0), p.get(0))));
        assertThrows(IllegalArgumentException.class, () -> new Bracket(List.of(p.get(0))));
    }

    @Test
    void restoresFromStoredWinners() {
        List<UUID> p = players(6);
        Bracket b = new Bracket(p);
        for (Bracket.Match m : b.ready()) b.recordWinner(m.round, m.index, m.a());
        Bracket again = Bracket.restore(p, b.winners());
        assertEquals(b.winners(), again.winners());
        assertEquals(b.ready().size(), again.ready().size());
    }
}

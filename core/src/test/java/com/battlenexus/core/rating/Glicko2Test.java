package com.battlenexus.core.rating;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class Glicko2Test {

    /** Worked example from Glickman's "Example of the Glicko-2 system", tau = 0.5. */
    @Test
    void matchesGlickmanReferenceExample() {
        Glicko2 glicko = new Glicko2(0.5);
        Glicko2.Rating player = new Glicko2.Rating(1500, 200, 0.06);

        Glicko2.Rating updated = glicko.update(player, List.of(
                Glicko2.Result.win(new Glicko2.Rating(1400, 30, 0.06)),
                Glicko2.Result.loss(new Glicko2.Rating(1550, 100, 0.06)),
                Glicko2.Result.loss(new Glicko2.Rating(1700, 300, 0.06))));

        assertEquals(1464.06, updated.rating(), 0.01);
        assertEquals(151.52, updated.deviation(), 0.01);
        assertEquals(0.05999, updated.volatility(), 0.00001);
    }

    @Test
    void inactivityOnlyGrowsDeviation() {
        Glicko2 glicko = new Glicko2();
        Glicko2.Rating player = new Glicko2.Rating(1700, 50, 0.06);
        Glicko2.Rating after = glicko.update(player, List.of());
        assertEquals(1700, after.rating(), 1e-9);
        assertTrue(after.deviation() > 50);
        assertEquals(0.06, after.volatility(), 1e-12);
    }

    @Test
    void deviationNeverExceedsInitialAfterInactivity() {
        Glicko2 glicko = new Glicko2();
        Glicko2.Rating after = glicko.update(Glicko2.Rating.initial(), List.of());
        assertEquals(350.0, after.deviation(), 1e-9);
    }

    @Test
    void beatingAStrongerPlayerGainsMoreThanBeatingAWeakerOne() {
        Glicko2 glicko = new Glicko2();
        Glicko2.Rating me = new Glicko2.Rating(1500, 100, 0.06);
        double vsStrong = glicko.update(me, List.of(Glicko2.Result.win(new Glicko2.Rating(1800, 100, 0.06)))).rating();
        double vsWeak = glicko.update(me, List.of(Glicko2.Result.win(new Glicko2.Rating(1200, 100, 0.06)))).rating();
        assertTrue(vsStrong - 1500 > vsWeak - 1500);
    }

    @Test
    void winProbabilityIsSymmetric() {
        Glicko2.Rating a = new Glicko2.Rating(1600, 80, 0.06);
        Glicko2.Rating b = new Glicko2.Rating(1450, 120, 0.06);
        assertEquals(1.0, Glicko2.winProbability(a, b) + Glicko2.winProbability(b, a), 1e-9);
        assertTrue(Glicko2.winProbability(a, b) > 0.5);
    }

    @Test
    void rejectsInvalidScores() {
        assertThrows(IllegalArgumentException.class,
                () -> new Glicko2.Result(Glicko2.Rating.initial(), 0.7));
    }
}

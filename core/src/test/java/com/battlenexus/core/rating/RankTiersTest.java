package com.battlenexus.core.rating;

import com.battlenexus.core.rating.RankTiers.Rung;
import com.battlenexus.core.rating.RankTiers.Tier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RankTiersTest {

    @Test
    void everyNewPlayerStartsAtWoodAfterPlacement() {
        double start = RankTiers.conservative(Glicko2.Rating.initial());
        assertEquals(800, start, 1e-9);
        assertEquals(Tier.WOOD, RankTiers.rungFor(start).tier());
        assertEquals(RankTiers.UNRANKED, RankTiers.afterGame(RankTiers.UNRANKED, 1400, 4), "placement games come first");
        assertEquals("Iron II", RankTiers.afterGame(RankTiers.UNRANKED, 1400, 5).label());
    }

    @Test
    void tierLinesAndDivisions() {
        assertEquals("Wood", RankTiers.rungFor(999.9).label());
        assertEquals("Stone III", RankTiers.rungFor(1000).label());
        assertEquals("Stone I", RankTiers.rungFor(1199).label());
        assertEquals("Copper III", RankTiers.rungFor(1200).label());
        assertEquals("Copper II", RankTiers.rungFor(1250).label());
        assertEquals("Gold I", RankTiers.rungFor(1649).label());
        assertEquals("Emerald III", RankTiers.rungFor(1650).label());
        assertEquals("Diamond I", RankTiers.rungFor(1949).label());
        assertEquals("Netherite", RankTiers.rungFor(2400).label());
        assertEquals(1 + 6 * 3 + 1, RankTiers.LADDER.size(), "Wood, six tiers of three divisions, Netherite");
        assertEquals("minecraft:diamond", RankTiers.rungFor(1850).tier().icon);
    }

    @Test
    void promotionIsImmediateDemotionIsBuffered() {
        Rung gold3 = RankTiers.rungFor(1500);
        assertEquals("Gold III", gold3.label());
        // Just below the line: kept.
        assertEquals(gold3, RankTiers.afterGame(gold3, 1490, 20));
        assertEquals(gold3, RankTiers.afterGame(gold3, 1475.01, 20));
        // Clearly below: dropped to wherever the rating now is.
        assertEquals("Iron I", RankTiers.afterGame(gold3, 1474, 20).label());
        assertEquals("Iron III", RankTiers.afterGame(gold3, 1360, 20).label());
        // Up: straight away, several rungs at once if earned.
        assertEquals("Emerald II", RankTiers.afterGame(gold3, 1700, 20).label());
    }

    @Test
    void indexesFollowTheLadder() {
        assertEquals(-1, RankTiers.UNRANKED.index());
        assertEquals(0, RankTiers.rungFor(500).index());
        assertTrue(RankTiers.rungFor(1960).index() > RankTiers.rungFor(1940).index());
        for (int i = 0; i < RankTiers.LADDER.size(); i++) assertEquals(RankTiers.LADDER.get(i), RankTiers.byIndex(i));
    }
}

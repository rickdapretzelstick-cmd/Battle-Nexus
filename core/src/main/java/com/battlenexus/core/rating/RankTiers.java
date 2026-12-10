package com.battlenexus.core.rating;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Ranked tiers named after Minecraft materials, from the conservative rating (rating − 2·deviation)
 * the leaderboards use. Every new player starts at 1500 − 2·350 = 800, so everyone starts at Wood.
 *
 * Stone to Diamond have three divisions (III lowest, I highest). Wood has none; Netherite shows the
 * rating itself. A player is Unranked until {@link #PLACEMENT_GAMES} rated games.
 *
 * Demotion is buffered: a player keeps a rung until their rating is {@link #DEMOTION_BUFFER} below
 * its line. Promotion happens as soon as the line is crossed. Ranks change only after games, so
 * being away never demotes anyone.
 */
public final class RankTiers {
    public static final int PLACEMENT_GAMES = 5;
    public static final double DEMOTION_BUFFER = 25;
    /** How many players per format earn a Nether Star when a season ends. */
    public static final int NETHER_STAR_PLACES = 10;

    public enum Tier {
        UNRANKED("Unranked", "minecraft:crafting_table", Double.NEGATIVE_INFINITY, false),
        WOOD("Wood", "minecraft:oak_planks", Double.NEGATIVE_INFINITY, false),
        STONE("Stone", "minecraft:cobblestone", 1000, true),
        COPPER("Copper", "minecraft:copper_ingot", 1200, true),
        IRON("Iron", "minecraft:iron_ingot", 1350, true),
        GOLD("Gold", "minecraft:gold_ingot", 1500, true),
        EMERALD("Emerald", "minecraft:emerald", 1650, true),
        DIAMOND("Diamond", "minecraft:diamond", 1800, true),
        NETHERITE("Netherite", "minecraft:netherite_ingot", 1950, false);

        public final String display;
        /** The vanilla item drawn as this tier's icon. */
        public final String icon;
        /** Lowest conservative rating in this tier. */
        public final double min;
        public final boolean divisions;

        Tier(String display, String icon, double min, boolean divisions) {
            this.display = display;
            this.icon = icon;
            this.min = min;
            this.divisions = divisions;
        }

        /** Exclusive upper bound (the next tier's line); infinite for Netherite. */
        public double max() {
            return this == NETHERITE || this == UNRANKED ? Double.POSITIVE_INFINITY : values()[ordinal() + 1].min;
        }
    }

    public static final String NETHER_STAR_ICON = "minecraft:nether_star";

    /** One step on the ladder: a tier and, for Stone to Diamond, a division (3 = III lowest, 1 = I highest; 0 = none). */
    public record Rung(Tier tier, int division, double min) {
        public String label() {
            if (!tier.divisions) return tier.display;
            return tier.display + " " + "I".repeat(division);
        }

        /** Position on the ladder: higher is better. Unranked is -1. */
        public int index() {
            return tier == Tier.UNRANKED ? -1 : LADDER.indexOf(this);
        }
    }

    /** Every rung from Wood up to Netherite. */
    public static final List<Rung> LADDER;

    static {
        List<Rung> l = new ArrayList<>();
        for (Tier t : Tier.values()) {
            if (t == Tier.UNRANKED) continue;
            if (!t.divisions) {
                l.add(new Rung(t, 0, t.min));
            } else {
                double width = (t.max() - t.min) / 3;
                for (int d = 3; d >= 1; d--) l.add(new Rung(t, d, t.min + width * (3 - d)));
            }
        }
        LADDER = Collections.unmodifiableList(l);
    }

    public static final Rung UNRANKED = new Rung(Tier.UNRANKED, 0, Double.NEGATIVE_INFINITY);

    private RankTiers() {}

    public static double conservative(Glicko2.Rating r) {
        return r.rating() - 2 * r.deviation();
    }

    /** The rung a conservative rating falls on, ignoring placement and the demotion buffer. */
    public static Rung rungFor(double conservative) {
        Rung best = LADDER.get(0);
        for (Rung r : LADDER) if (conservative >= r.min()) best = r;
        return best;
    }

    public static Rung byIndex(int index) {
        return index < 0 ? UNRANKED : LADDER.get(Math.min(index, LADDER.size() - 1));
    }

    /**
     * The rung after a game.
     *
     * @param previous the rung the player held before (Unranked if none)
     * @param conservative their conservative rating after the game
     * @param games rated games played so far, including this one
     */
    public static Rung afterGame(Rung previous, double conservative, int games) {
        if (games < PLACEMENT_GAMES) return UNRANKED;
        Rung raw = rungFor(conservative);
        if (previous.tier() == Tier.UNRANKED || raw.index() >= previous.index()) return raw;
        // Going down: only once the rating is clearly below the line of the rung they hold.
        return conservative < previous.min() - DEMOTION_BUFFER ? raw : previous;
    }
}

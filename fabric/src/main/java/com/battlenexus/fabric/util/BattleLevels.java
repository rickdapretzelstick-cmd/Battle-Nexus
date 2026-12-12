package com.battlenexus.fabric.util;

import com.cobblemon.mod.common.battles.pokemon.BattlePokemon;

import java.util.List;

/**
 * The Level 50 / Level 100 rule. Cobblemon applies a format's level only in its own BattleBuilder (it sets each
 * battle copy's level); battles started straight through BattleRegistry, as practice and online battles are,
 * otherwise fight at every Pokémon's real level. Same change as BattleBuilder: the copy's level, then a heal so
 * HP matches the new maximum. Only the battle copies change, never the player's own Pokémon.
 */
public final class BattleLevels {
    private BattleLevels() {}

    public static List<BattlePokemon> apply(List<BattlePokemon> copies, int level) {
        if (level <= 0) return copies;
        for (BattlePokemon b : copies) {
            b.getEffectedPokemon().setLevel(level);
            b.getEffectedPokemon().heal();
        }
        return copies;
    }
}

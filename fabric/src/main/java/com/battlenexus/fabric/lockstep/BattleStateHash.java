package com.battlenexus.fabric.lockstep;

import com.battlenexus.core.util.Hashing;
import com.cobblemon.mod.common.api.battles.model.PokemonBattle;
import com.cobblemon.mod.common.api.battles.model.actor.BattleActor;
import com.cobblemon.mod.common.battles.ActiveBattlePokemon;
import com.cobblemon.mod.common.battles.BattleSide;
import com.cobblemon.mod.common.battles.pokemon.BattlePokemon;

/**
 * A short fingerprint of what both games must agree on at each decision: the turn, and for each side
 * in order, every Pokémon's species, HP and status plus which slot is active. Two games that disagree
 * here have stopped playing the same battle.
 */
public final class BattleStateHash {
    private BattleStateHash() {}

    public static String of(PokemonBattle battle) {
        return Hashing.sha256Hex(describe(battle)).substring(0, 16);
    }

    static String describe(PokemonBattle battle) {
        StringBuilder sb = new StringBuilder("t").append(battle.getTurn());
        side(sb.append("|1:"), battle.getSide1());
        side(sb.append("|2:"), battle.getSide2());
        return sb.toString();
    }

    private static void side(StringBuilder sb, BattleSide side) {
        for (BattleActor a : side.getActors()) {
            for (BattlePokemon b : a.getPokemonList()) {
                var status = b.getEffectedPokemon().getStatus();
                sb.append(b.getEffectedPokemon().getSpecies().getResourceIdentifier().getPath())
                        .append(' ').append(b.getHealth()).append('/').append(b.getMaxHealth())
                        .append(status == null ? "" : " " + status.getStatus().getShowdownName())
                        .append(',');
            }
            sb.append(" active=");
            for (ActiveBattlePokemon ap : a.getActivePokemon()) {
                sb.append(ap.getBattlePokemon() == null ? -1 : a.getPokemonList().indexOf(ap.getBattlePokemon())).append(',');
            }
        }
    }
}

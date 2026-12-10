package com.battlenexus.fabric.cobblemon;

import com.battlenexus.core.model.BattleProfile;
import com.battlenexus.core.model.StatSpread;
import com.cobblemon.mod.common.api.moves.Move;
import com.cobblemon.mod.common.api.pokemon.stats.Stat;
import com.cobblemon.mod.common.api.pokemon.stats.Stats;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.pokemon.PokemonStats;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Extracts the battle-relevant view of a Cobblemon Pokémon for rule checks and display. */
public final class ProfileExtractor {
    private ProfileExtractor() {}

    public static BattleProfile extract(Pokemon p) {
        List<String> moves = new ArrayList<>();
        for (Move move : p.getMoveSet().getMoves()) {
            moves.add(move.getName());
        }
        ItemStack held = p.heldItem();
        String heldId = held.isEmpty() ? null : BuiltInRegistries.ITEM.getKey(held.getItem()).toString();

        return new BattleProfile(
                p.getSpecies().getResourceIdentifier().toString(),
                p.getForm().getName(),
                p.getLevel(),
                p.getNature().getName().toString(),
                p.getAbility().getName(),
                spread(p.getIvs()),
                spread(p.getEvs()),
                moves,
                heldId,
                p.getAspects(),
                p.getShiny());
    }

    private static StatSpread spread(PokemonStats stats) {
        return new StatSpread(
                get(stats, Stats.HP), get(stats, Stats.ATTACK), get(stats, Stats.DEFENCE),
                get(stats, Stats.SPECIAL_ATTACK), get(stats, Stats.SPECIAL_DEFENCE), get(stats, Stats.SPEED));
    }

    private static int get(PokemonStats stats, Stat stat) {
        return stats.getOrDefault(stat);
    }
}

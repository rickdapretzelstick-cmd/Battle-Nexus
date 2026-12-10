package com.battlenexus.fabric.cobblemon;

import com.battlenexus.core.legality.SpeciesData;
import com.cobblemon.mod.common.api.abilities.PotentialAbility;
import com.cobblemon.mod.common.api.moves.MoveTemplate;
import com.cobblemon.mod.common.api.pokemon.PokemonSpecies;
import com.cobblemon.mod.common.api.pokemon.evolution.PreEvolution;
import com.cobblemon.mod.common.pokemon.Species;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * {@link SpeciesData} backed by Cobblemon's loaded species data. Move and ability ids use
 * Cobblemon's template names (e.g. "earthquake", "roughskin"), the same names
 * {@link ProfileExtractor} writes.
 *
 * A form's learnable moves include every move its pre-evolutions can learn, because a
 * Pokémon keeps moves it learned before evolving.
 */
public final class CobblemonSpeciesData implements SpeciesData {

    @Override
    public Optional<FormData> form(String speciesId, String formName) {
        ResourceLocation id = ResourceLocation.tryParse(speciesId);
        if (id == null) return Optional.empty();
        Species species = PokemonSpecies.getByIdentifier(id);
        if (species == null) return Optional.empty();
        com.cobblemon.mod.common.pokemon.FormData form = findForm(species, formName);
        if (form == null) return Optional.empty();

        Set<String> moves = new HashSet<>();
        collectMoves(form, moves, 0);
        Set<String> abilities = new HashSet<>();
        for (PotentialAbility a : form.getAbilities()) {
            abilities.add(a.getTemplate().getName());
        }
        return Optional.of(new FormData(moves, abilities));
    }

    @Override
    public boolean itemExists(String itemId) {
        ResourceLocation id = ResourceLocation.tryParse(itemId);
        return id != null && BuiltInRegistries.ITEM.containsKey(id);
    }

    private static com.cobblemon.mod.common.pokemon.FormData findForm(Species species, String formName) {
        for (com.cobblemon.mod.common.pokemon.FormData f : species.getForms()) {
            if (f.getName().equalsIgnoreCase(formName)) return f;
        }
        com.cobblemon.mod.common.pokemon.FormData standard = species.getStandardForm();
        return standard.getName().equalsIgnoreCase(formName) ? standard : null;
    }

    private static void collectMoves(com.cobblemon.mod.common.pokemon.FormData form, Set<String> out, int depth) {
        for (MoveTemplate m : form.getMoves().getAllLegalMoves()) {
            out.add(m.getName());
        }
        PreEvolution pre = form.getPreEvolution();
        if (pre != null && depth < 4) {
            collectMoves(pre.getForm(), out, depth + 1);
        }
    }
}

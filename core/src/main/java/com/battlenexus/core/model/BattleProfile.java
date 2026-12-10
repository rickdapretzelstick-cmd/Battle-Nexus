package com.battlenexus.core.model;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * The battle-relevant fields extracted from a serialized Cobblemon Pokémon.
 * Used for rule checks and display. The full serialized payload is always kept
 * alongside it, so nothing is lost; this is a view, not the source of truth.
 *
 * Identifiers use Cobblemon's resource-location style (e.g. "cobblemon:garchomp",
 * "cobblemon:earthquake"). {@code heldItem} is null when nothing is held.
 */
public record BattleProfile(
        String species,
        String form,
        int level,
        String nature,
        String ability,
        StatSpread ivs,
        StatSpread evs,
        List<String> moves,
        String heldItem,
        Set<String> aspects,
        boolean shiny
) {
    public BattleProfile {
        Objects.requireNonNull(species, "species");
        Objects.requireNonNull(form, "form");
        Objects.requireNonNull(nature, "nature");
        Objects.requireNonNull(ability, "ability");
        Objects.requireNonNull(ivs, "ivs");
        Objects.requireNonNull(evs, "evs");
        moves = List.copyOf(moves);
        aspects = Set.copyOf(aspects);
    }

    /** Deterministic text form for hashing (aspects sorted, fields in fixed order). */
    public String canonical() {
        return String.join("|",
                species, form, Integer.toString(level), nature, ability,
                ivs.canonical(), evs.canonical(),
                String.join(",", moves),
                heldItem == null ? "" : heldItem,
                String.join(",", new TreeSet<>(aspects)),
                Boolean.toString(shiny));
    }
}

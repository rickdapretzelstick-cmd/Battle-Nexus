package com.battlenexus.core.provenance;

/** How a Pokémon first came into a player's possession. See docs/PROVENANCE_FIREWALL.md. */
public enum AcquisitionMethod {
    /** Wild capture ({@code CobblemonEvents.POKEMON_CAPTURED}). */
    CAPTURE,
    /** Starter selection ({@code STARTER_CHOSEN}). */
    STARTER,
    /** Egg hatch, from Cobblemon breeding or an allow-listed breeding mod ({@code HATCH_EGG_POST}). */
    HATCH,
    /** Fossil revival ({@code FOSSIL_REVIVED}). */
    FOSSIL,
    /** Pre-existing Pokémon seen before the mod was installed, with matching original-trainer data. */
    LEGACY,
    /** Created by a command or an admin tool. Always tainted. */
    ADMIN_CREATED,
    /** Appeared with no recognised source (catch-all {@code POKEMON_GAINED} without a preceding known event). */
    UNKNOWN
}

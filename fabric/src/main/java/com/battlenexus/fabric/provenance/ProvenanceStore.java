package com.battlenexus.fabric.provenance;

import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.fabric.BattleNexusMod;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.gson.JsonParser;
import net.minecraft.nbt.CompoundTag;

/**
 * Reads and writes a Pokémon's provenance chain in its Cobblemon persistent data, so the
 * chain travels with the Pokémon (PC, party, trades, and into the snapshot payload).
 */
public final class ProvenanceStore {
    static final String CHAIN_KEY = "BattleNexusProvenance";
    /** Set on wild Pokémon whose entity was created while a command was running (e.g. /pokespawn). */
    static final String COMMAND_SPAWN_KEY = "BattleNexusCommandSpawned";

    private ProvenanceStore() {}

    public static boolean hasChain(Pokemon pokemon) {
        return pokemon.getPersistentData().contains(CHAIN_KEY);
    }

    /** The stored chain, or an empty chain. A chain that cannot be parsed reads as empty and is logged. */
    public static ProvenanceChain read(Pokemon pokemon) {
        CompoundTag data = pokemon.getPersistentData();
        if (!data.contains(CHAIN_KEY)) return ProvenanceChain.empty();
        try {
            return NexusJson.chain(JsonParser.parseString(data.getString(CHAIN_KEY)).getAsJsonArray());
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] unreadable provenance on Pokémon {}: {}", pokemon.getUuid(), e.toString());
            return ProvenanceChain.empty();
        }
    }

    public static void write(Pokemon pokemon, ProvenanceChain chain) {
        pokemon.getPersistentData().putString(CHAIN_KEY, NexusJson.chain(chain).toString());
        OriginSigner.signNewEntries(pokemon, chain); // no-op unless this is an ORIGIN server
        markChanged(pokemon);
    }

    public static void markCommandSpawned(Pokemon pokemon, String command) {
        pokemon.getPersistentData().putString(COMMAND_SPAWN_KEY, command);
        markChanged(pokemon);
    }

    /** The command that spawned this Pokémon's wild entity, or null. */
    public static String commandSpawnedBy(Pokemon pokemon) {
        CompoundTag data = pokemon.getPersistentData();
        return data.contains(COMMAND_SPAWN_KEY) ? data.getString(COMMAND_SPAWN_KEY) : null;
    }

    /** Persistent-data edits don't notify Cobblemon on their own; this marks the owning store dirty so it is saved. */
    private static void markChanged(Pokemon pokemon) {
        pokemon.onChange(null);
    }
}

package com.battlenexus.fabric.provenance;

import com.battlenexus.core.model.Origin;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Per-world Battle Nexus state, saved with the world (data/battle_nexus.dat):
 * a stable origin id for snapshots, and which players have had their pre-install
 * ("legacy") Pokémon stamped.
 */
public final class WorldIdentity extends SavedData {
    private static final String FILE = "battle_nexus";

    private UUID worldId;
    private final Set<UUID> legacySweptPlayers = new HashSet<>();

    private WorldIdentity(UUID worldId) {
        this.worldId = worldId;
    }

    public static WorldIdentity get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(() -> {
                    WorldIdentity fresh = new WorldIdentity(UUID.randomUUID());
                    fresh.setDirty();
                    return fresh;
                }, WorldIdentity::load, null),
                FILE);
    }

    private static WorldIdentity load(CompoundTag tag, HolderLookup.Provider registries) {
        WorldIdentity w = new WorldIdentity(tag.getUUID("worldId"));
        for (Tag t : tag.getList("legacySweptPlayers", Tag.TAG_STRING)) {
            w.legacySweptPlayers.add(UUID.fromString(t.getAsString()));
        }
        return w;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putUUID("worldId", worldId);
        ListTag swept = new ListTag();
        legacySweptPlayers.forEach(u -> swept.add(StringTag.valueOf(u.toString())));
        tag.put("legacySweptPlayers", swept);
        return tag;
    }

    /** "srv:&lt;uuid&gt;" on a dedicated server, "sp:&lt;uuid&gt;" for a singleplayer/LAN world. */
    public String originId(MinecraftServer server) {
        return (server.isDedicatedServer() ? "srv:" : "sp:") + worldId;
    }

    public Origin origin(MinecraftServer server) {
        return new Origin(server.isDedicatedServer() ? Origin.Type.SERVER : Origin.Type.SINGLEPLAYER,
                originId(server), server.getWorldData().getLevelName());
    }

    public boolean isLegacySwept(UUID player) {
        return legacySweptPlayers.contains(player);
    }

    public void markLegacySwept(UUID player) {
        if (legacySweptPlayers.add(player)) setDirty();
    }
}

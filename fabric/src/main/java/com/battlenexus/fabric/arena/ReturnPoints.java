package com.battlenexus.fabric.arena;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Where each player was before entering the arena, saved with the world
 * (data/battle_nexus_returns.dat) so a crash, disconnect or server stop never strands anyone
 * in the arena dimension.
 */
public final class ReturnPoints extends SavedData {
    private static final String FILE = "battle_nexus_returns";

    public record Point(ResourceKey<Level> dimension, double x, double y, double z, float yaw, float pitch, GameType gameType) {}

    private final Map<UUID, Point> points = new HashMap<>();

    public static ReturnPoints get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(ReturnPoints::new, ReturnPoints::load, null), FILE);
    }

    /** Remembers the player's current place unless one is already stored (re-entering never overwrites it). */
    public void remember(ServerPlayer p) {
        if (points.containsKey(p.getUUID())) return;
        points.put(p.getUUID(), new Point(p.level().dimension(), p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot(),
                p.gameMode.getGameModeForPlayer()));
        setDirty();
    }

    public Optional<Point> get(UUID player) {
        return Optional.ofNullable(points.get(player));
    }

    public boolean has(UUID player) {
        return points.containsKey(player);
    }

    /** Sends the player back and forgets the point. Returns false if there was nothing to return to. */
    public boolean returnPlayer(ServerPlayer p) {
        Point pt = points.remove(p.getUUID());
        if (pt == null) return false;
        setDirty();
        ServerLevel level = p.server.getLevel(pt.dimension());
        if (level == null) level = p.server.overworld();
        p.teleportTo(level, pt.x(), pt.y(), pt.z(), pt.yaw(), pt.pitch());
        p.setGameMode(pt.gameType());
        return true;
    }

    private static ReturnPoints load(CompoundTag tag, HolderLookup.Provider registries) {
        ReturnPoints r = new ReturnPoints();
        for (String key : tag.getAllKeys()) {
            CompoundTag t = tag.getCompound(key);
            r.points.put(UUID.fromString(key), new Point(
                    ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(t.getString("dim"))),
                    t.getDouble("x"), t.getDouble("y"), t.getDouble("z"), t.getFloat("yaw"), t.getFloat("pitch"),
                    GameType.byName(t.getString("mode"), GameType.SURVIVAL)));
        }
        return r;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        points.forEach((uuid, pt) -> {
            CompoundTag t = new CompoundTag();
            t.putString("dim", pt.dimension().location().toString());
            t.putDouble("x", pt.x());
            t.putDouble("y", pt.y());
            t.putDouble("z", pt.z());
            t.putFloat("yaw", pt.yaw());
            t.putFloat("pitch", pt.pitch());
            t.putString("mode", pt.gameType().getName());
            tag.put(uuid.toString(), t);
        });
        return tag;
    }
}

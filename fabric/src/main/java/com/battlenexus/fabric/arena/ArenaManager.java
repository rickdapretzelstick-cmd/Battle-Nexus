package com.battlenexus.fabric.arena;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.BitSet;

/**
 * The arena is its own dimension ({@code battle_nexus:arena}, a void world defined by this mod's
 * datapack). Each match gets its own stadium pad, 512 blocks from the next, so several matches can
 * run at once without seeing each other. Pads are built on first use and reused.
 */
public final class ArenaManager {
    public static final ResourceKey<Level> ARENA = ResourceKey.create(Registries.DIMENSION,
            ResourceLocation.fromNamespaceAndPath("battle_nexus", "arena"));

    public static final int FLOOR_Y = 64;
    static final int SPACING = 512;
    static final int HALF_LENGTH = 12; // x
    static final int HALF_WIDTH = 8;   // z
    static final int TRAINER_OFFSET = 9;

    private static final BitSet IN_USE = new BitSet();

    private ArenaManager() {}

    public record Slot(int index, BlockPos center) {
        /** Where the trainer on side 0 (p1) or 1 (p2) stands, facing the other side. */
        public Vec3 trainerPos(int side) {
            int dx = side == 0 ? -TRAINER_OFFSET : TRAINER_OFFSET;
            return new Vec3(center.getX() + dx + 0.5, FLOOR_Y + 1, center.getZ() + 0.5);
        }

        public float trainerYaw(int side) {
            return side == 0 ? -90f : 90f; // face +x / -x
        }
    }

    public static ServerLevel level(MinecraftServer server) {
        ServerLevel level = server.getLevel(ARENA);
        if (level == null) throw new IllegalStateException("arena dimension " + ARENA.location() + " is not loaded");
        return level;
    }

    public static synchronized Slot allocate(MinecraftServer server) {
        int index = IN_USE.nextClearBit(0);
        IN_USE.set(index);
        Slot slot = new Slot(index, new BlockPos(index * SPACING, FLOOR_Y, 0));
        ServerLevel level = level(server);
        // Keep the pad loaded for the whole match: if a player leaves, the chunks must not unload
        // while Cobblemon's battle Pokémon are still standing on them.
        setForced(level, slot, true);
        buildPad(level, slot);
        return slot;
    }

    public static synchronized void release(MinecraftServer server, Slot slot) {
        ServerLevel level = server.getLevel(ARENA);
        if (level != null) setForced(level, slot, false);
        IN_USE.clear(slot.index());
    }

    private static void setForced(ServerLevel level, Slot slot, boolean forced) {
        BlockPos c = slot.center();
        int minX = (c.getX() - HALF_LENGTH - 1) >> 4, maxX = (c.getX() + HALF_LENGTH + 1) >> 4;
        int minZ = (c.getZ() - HALF_WIDTH - 1) >> 4, maxZ = (c.getZ() + HALF_WIDTH + 1) >> 4;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) level.setChunkForced(x, z, forced);
        }
    }

    public static synchronized int slotsInUse() {
        return IN_USE.cardinality();
    }

    /** Idempotent: places the floor, markings and invisible walls. */
    static void buildPad(ServerLevel level, Slot slot) {
        BlockPos c = slot.center();
        BlockState floor = Blocks.SMOOTH_QUARTZ.defaultBlockState();
        BlockState border = Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState();
        BlockState line = Blocks.WHITE_CONCRETE.defaultBlockState();
        BlockState sideA = Blocks.RED_CONCRETE.defaultBlockState();
        BlockState sideB = Blocks.BLUE_CONCRETE.defaultBlockState();
        BlockState wall = Blocks.BARRIER.defaultBlockState();
        for (int dx = -HALF_LENGTH - 1; dx <= HALF_LENGTH + 1; dx++) {
            for (int dz = -HALF_WIDTH - 1; dz <= HALF_WIDTH + 1; dz++) {
                boolean edge = Math.abs(dx) == HALF_LENGTH + 1 || Math.abs(dz) == HALF_WIDTH + 1;
                BlockState s;
                if (edge) s = border;
                else if (dx == 0) s = line;
                else if (Math.abs(dx) == TRAINER_OFFSET && Math.abs(dz) <= 1) s = dx < 0 ? sideA : sideB;
                else s = floor;
                set(level, c.offset(dx, 0, dz), s);
                if (edge) {
                    for (int h = 1; h <= 6; h++) set(level, c.offset(dx, h, dz), wall);
                }
            }
        }
    }

    private static void set(ServerLevel level, BlockPos pos, BlockState state) {
        if (!level.getBlockState(pos).equals(state)) level.setBlock(pos, state, 2);
    }

    /** Saves where the player is, then moves them onto the pad in adventure mode. */
    public static void bringIn(ServerPlayer player, Slot slot, int side) {
        ReturnPoints.get(player.server).remember(player);
        Vec3 pos = slot.trainerPos(side);
        player.teleportTo(level(player.server), pos.x, pos.y, pos.z, slot.trainerYaw(side), 0f);
        player.setGameMode(GameType.ADVENTURE);
    }

    /** The waiting room for visitors: a walled pad in the arena dimension, away from every stadium. */
    public static final BlockPos LOBBY = new BlockPos(-SPACING, FLOOR_Y, 0);
    static final int LOBBY_HALF = 5;

    /** Moves a visitor to the lobby in adventure mode (building it the first time). */
    public static void toLobby(ServerPlayer player) {
        ServerLevel level = level(player.server);
        BlockState floor = Blocks.SMOOTH_QUARTZ.defaultBlockState();
        BlockState border = Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState();
        BlockState wall = Blocks.BARRIER.defaultBlockState();
        for (int dx = -LOBBY_HALF - 1; dx <= LOBBY_HALF + 1; dx++) {
            for (int dz = -LOBBY_HALF - 1; dz <= LOBBY_HALF + 1; dz++) {
                boolean edge = Math.abs(dx) == LOBBY_HALF + 1 || Math.abs(dz) == LOBBY_HALF + 1;
                set(level, LOBBY.offset(dx, 0, dz), edge ? border : floor);
                if (edge) for (int h = 1; h <= 4; h++) set(level, LOBBY.offset(dx, h, dz), wall);
            }
        }
        player.teleportTo(level, LOBBY.getX() + 0.5, FLOOR_Y + 1, LOBBY.getZ() + 0.5, player.getYRot(), 0f);
        player.setGameMode(GameType.ADVENTURE);
    }

    public static boolean isInArena(ServerPlayer player) {
        return player.level().dimension().equals(ARENA);
    }
}

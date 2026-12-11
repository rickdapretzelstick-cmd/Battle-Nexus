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
 * datapack). Each match gets its own stadium ({@link StadiumTemplate}, the bundled build), 512 blocks
 * from the next, so several matches can run at once without seeing each other. Stadiums are built on
 * first use and kept; one that a construction montage built is cleared again after its battle (in the
 * background, the slot stays taken until then) so the next montage starts from an empty site.
 */
public final class ArenaManager {
    public static final ResourceKey<Level> ARENA = ResourceKey.create(Registries.DIMENSION,
            ResourceLocation.fromNamespaceAndPath("battle_nexus", "arena"));

    public static final int FLOOR_Y = 64;
    public static final int SPACING = 512;
    static final int HALF_LENGTH = 12; // x
    static final int HALF_WIDTH = 8;   // z
    static final int TRAINER_OFFSET = 9;

    private static final BitSet IN_USE = new BitSet();
    /** Slots whose stadium was built by a construction montage: cleared after the battle. */
    private static final BitSet MONTAGE = new BitSet();
    /** The stadium's reach around the slot centre (blocks), for keeping its chunks loaded. */
    static final int STADIUM_HALF_X = 85, STADIUM_HALF_Z = 65;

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

    /** A slot with its stadium finished (built now if it isn't). */
    public static synchronized Slot allocate(MinecraftServer server) {
        Slot slot = allocateBare(server);
        StadiumBuilder.buildAll(level(server), slot.center());
        return slot;
    }

    /** A slot with its chunks loaded and nothing built or cleared: for {@link StadiumShow}, which builds per mode. */
    public static synchronized Slot allocateBare(MinecraftServer server) {
        int index = IN_USE.nextClearBit(0);
        IN_USE.set(index);
        Slot slot = new Slot(index, new BlockPos(index * SPACING, FLOOR_Y, 0));
        // Keep the stadium loaded for the whole match: if a player leaves, the chunks must not unload
        // while Cobblemon's battle Pokémon are still standing on them.
        setForced(level(server), slot, true);
        return slot;
    }

    /** The slot's stadium came from a construction montage: clear it after the battle. */
    public static synchronized void markMontage(Slot slot) {
        MONTAGE.set(slot.index());
    }

    public static synchronized void release(MinecraftServer server, Slot slot) {
        ServerLevel level = server.getLevel(ARENA);
        if (level != null && MONTAGE.get(slot.index())) {
            MONTAGE.clear(slot.index());
            // Still taken (and loaded) until it's an empty site again.
            StadiumBuilder.clearLater(level, slot.center(), () -> {
                synchronized (ArenaManager.class) {
                    setForced(level, slot, false);
                    IN_USE.clear(slot.index());
                }
            });
            return;
        }
        if (level != null) setForced(level, slot, false);
        IN_USE.clear(slot.index());
    }

    private static void setForced(ServerLevel level, Slot slot, boolean forced) {
        BlockPos c = slot.center();
        int minX = (c.getX() - STADIUM_HALF_X) >> 4, maxX = (c.getX() + STADIUM_HALF_X) >> 4;
        int minZ = (c.getZ() - STADIUM_HALF_Z) >> 4, maxZ = (c.getZ() + STADIUM_HALF_Z) >> 4;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) level.setChunkForced(x, z, forced);
        }
    }

    public static synchronized int slotsInUse() {
        return IN_USE.cardinality();
    }

    /** The old pad (before the stadium), kept for reference; no longer built. */
    @Deprecated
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
        Vec3 pos = slot.trainerPos(side);
        bringInAt(player, pos, slot.trainerYaw(side), GameType.ADVENTURE);
    }

    /** Saves where the player is (the first time only), then moves them to {@code pos} in {@code mode}. */
    public static void bringInAt(ServerPlayer player, Vec3 pos, float yaw, GameType mode) {
        ReturnPoints.get(player.server).remember(player);
        player.teleportTo(level(player.server), pos.x, pos.y, pos.z, yaw, 0f);
        player.setGameMode(mode);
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

package com.battlenexus.fabric.arena;

import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.arena.StadiumTemplate.Stage;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;

/**
 * Puts the stadium into arena slots: all at once (no show), as an empty construction site (for the
 * construction montage), stage by stage while the montage plays, and clears it again in the background.
 * Server thread only.
 */
public final class StadiumBuilder {
    private StadiumBuilder() {}

    /** No neighbour updates, no drops: the template's states are final (stairs shapes included). */
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    /** The old 25 x 17 pad (before the stadium): its barrier walls stood inside today's field. */
    private static final int OLD_HALF_LENGTH = 12, OLD_HALF_WIDTH = 8;

    /** The whole stadium, now. Blocks already right are skipped, so this is cheap on a built slot. */
    public static void buildAll(ServerLevel level, BlockPos center) {
        long t0 = System.nanoTime();
        clearOldPad(level, center, false);
        StadiumTemplate t = StadiumTemplate.get();
        int placed = 0;
        for (Stage s : Stage.values()) placed += place(level, center, t, s, 0, t.stage(s).length);
        if (placed > 0) BattleNexusMod.LOG.info("[Battle Nexus] stadium built at {} ({} blocks, {} ms)", center, placed, (System.nanoTime() - t0) / 1_000_000);
    }

    /** An empty site: the ground (SITE) only, everything above it gone. */
    public static void emptySite(ServerLevel level, BlockPos center) {
        StadiumTemplate t = StadiumTemplate.get();
        clearOldPad(level, center, true);
        for (Stage s : Stage.values()) {
            if (s == Stage.SITE) place(level, center, t, s, 0, t.stage(s).length);
            else clear(level, center, t, s, 0, t.stage(s).length);
        }
    }

    /** Whether the slot holds a finished stadium (its marker block is in place). */
    public static boolean looksBuilt(ServerLevel level, BlockPos center) {
        StadiumTemplate t = StadiumTemplate.get();
        BlockPos m = StadiumTemplate.world(center, StadiumTemplate.MARKER_X, StadiumTemplate.MARKER_Y, StadiumTemplate.MARKER_Z);
        return level.getBlockState(m).equals(t.state(StadiumTemplate.MARKER_X, StadiumTemplate.MARKER_Y, StadiumTemplate.MARKER_Z));
    }

    /** Places stage {@code s}'s blocks {@code from} (inclusive) to {@code to} (exclusive), in build order. */
    public static int place(ServerLevel level, BlockPos center, StadiumTemplate t, Stage s, int from, int to) {
        int[] list = t.stage(s);
        int n = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = Math.max(0, from); i < Math.min(to, list.length); i++) {
            int p = list[i];
            pos.set(center.getX() + StadiumTemplate.x(p) - StadiumTemplate.CX, center.getY() + StadiumTemplate.y(p) - StadiumTemplate.CY,
                    center.getZ() + StadiumTemplate.z(p) - StadiumTemplate.CZ);
            BlockState want = t.state(p);
            if (!level.getBlockState(pos).equals(want)) {
                level.setBlock(pos, want, FLAGS);
                n++;
            }
        }
        return n;
    }

    private static int clear(ServerLevel level, BlockPos center, StadiumTemplate t, Stage s, int from, int to) {
        int[] list = t.stage(s);
        int n = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int i = Math.max(0, from); i < Math.min(to, list.length); i++) {
            int p = list[i];
            pos.set(center.getX() + StadiumTemplate.x(p) - StadiumTemplate.CX, center.getY() + StadiumTemplate.y(p) - StadiumTemplate.CY,
                    center.getZ() + StadiumTemplate.z(p) - StadiumTemplate.CZ);
            if (!level.getBlockState(pos).isAir()) {
                level.setBlock(pos, AIR, FLAGS);
                n++;
            }
        }
        return n;
    }

    /** Worlds from before the stadium: the old pad's barrier walls (and, for an empty site, its floor). */
    private static void clearOldPad(ServerLevel level, BlockPos c, boolean floorToo) {
        for (int dx = -OLD_HALF_LENGTH - 1; dx <= OLD_HALF_LENGTH + 1; dx++) {
            for (int dz = -OLD_HALF_WIDTH - 1; dz <= OLD_HALF_WIDTH + 1; dz++) {
                for (int h = floorToo ? 0 : 1; h <= 6; h++) {
                    BlockPos p = c.offset(dx, h, dz);
                    BlockState st = level.getBlockState(p);
                    if (st.is(Blocks.BARRIER) || (h == 0 && floorToo && !st.isAir())) level.setBlock(p, AIR, FLAGS);
                }
            }
        }
    }

    // ---- clearing in the background (after a construction-montage battle, for the next one) ----

    private record Job(ServerLevel level, BlockPos center, Runnable done) { }

    private static final List<Job> JOBS = new ArrayList<>();
    private static final List<int[]> CURSORS = new ArrayList<>();
    private static boolean registered;
    private static final int CLEAR_PER_TICK = 4000;

    /** Clears everything above the ground over the next few seconds, then runs {@code done}. */
    public static void clearLater(ServerLevel level, BlockPos center, Runnable done) {
        if (!registered) {
            registered = true;
            ServerTickEvents.END_SERVER_TICK.register(s -> tickJobs());
        }
        JOBS.add(new Job(level, center, done));
        CURSORS.add(new int[]{Stage.FOUNDATION.ordinal(), 0});
    }

    private static void tickJobs() {
        if (JOBS.isEmpty()) return;
        StadiumTemplate t = StadiumTemplate.get();
        Job j = JOBS.get(0);
        int[] cur = CURSORS.get(0);
        int budget = CLEAR_PER_TICK;
        try {
            while (budget > 0 && cur[0] < Stage.values().length) {
                Stage s = Stage.values()[cur[0]];
                int len = t.stage(s).length;
                int to = Math.min(len, cur[1] + budget);
                clear(j.level(), j.center(), t, s, cur[1], to);
                budget -= to - cur[1];
                cur[1] = to;
                if (cur[1] >= len) {
                    cur[0]++;
                    cur[1] = 0;
                }
            }
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] clearing the stadium at {} failed: {}", j.center(), e.toString());
            cur[0] = Stage.values().length;
        }
        if (cur[0] >= Stage.values().length) {
            JOBS.remove(0);
            CURSORS.remove(0);
            clearOldPad(j.level(), j.center(), true);
            j.done().run();
        }
    }
}

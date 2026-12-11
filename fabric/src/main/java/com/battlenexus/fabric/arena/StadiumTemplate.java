package com.battlenexus.fabric.arena;

import com.battlenexus.fabric.BattleNexusMod;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * The stadium (a Sponge v3 schematic bundled at data/battle_nexus/stadium/stadium.schem, 169 x 65 x 129),
 * read once on each side. The server builds it into arena slots; the client uses the same data for seats,
 * jumbo screens and the entrance tunnels. Schematic coordinates: field surface at y = 4, field centre at
 * (84, 4, 64), red (side 0) tunnel on the west (x 3..24), blue (side 1) on the east, along z = 64.
 * Placed so the field centre lands on the slot centre at {@link ArenaManager#FLOOR_Y}.
 */
public final class StadiumTemplate {
    public static final String RESOURCE = "/data/battle_nexus/stadium/stadium.schem";
    /** Schematic position of the field centre (lands on the slot centre). */
    public static final int CX = 84, CY = 4, CZ = 64;

    /** Build stages, in order. SITE goes in before anything is shown; HIDDEN fills the stands' insides out of sight. */
    public enum Stage { SITE, FOUNDATION, STRUCTURE, SEATING, ROOF, LIGHTS, HIDDEN }

    public final int width, height, length;
    private final BlockState[] palette;
    private final short[] blocks;
    /** Per stage: packed positions (x | y << 8 | z << 16) in build order. */
    private final int[][] stages = new int[Stage.values().length][];
    /** Builders: each built stage is split into this many sections around the bowl, one builder each. */
    public static final int SECTIONS = 6;
    /** Per stage, per section: that builder's blocks in the order they go in (null for SITE and HIDDEN). */
    private final int[][][] sections = new int[Stage.values().length][][];
    /** Seats: stair blocks in the stands facing the field, packed. */
    public final int[] seats;

    private static volatile StadiumTemplate instance;

    public static StadiumTemplate get() {
        StadiumTemplate t = instance;
        if (t == null) {
            synchronized (StadiumTemplate.class) {
                if (instance == null) instance = load();
                t = instance;
            }
        }
        return t;
    }

    private static StadiumTemplate load() {
        try (InputStream in = StadiumTemplate.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("missing " + RESOURCE);
            CompoundTag root = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
            CompoundTag s = root.contains("Schematic") ? root.getCompound("Schematic") : root;
            return new StadiumTemplate(s);
        } catch (Exception e) {
            throw new IllegalStateException("couldn't read the stadium schematic: " + e, e);
        }
    }

    private StadiumTemplate(CompoundTag s) throws Exception {
        width = s.getShort("Width") & 0xFFFF;
        height = s.getShort("Height") & 0xFFFF;
        length = s.getShort("Length") & 0xFFFF;
        CompoundTag blocksTag = s.getCompound("Blocks");
        CompoundTag pal = blocksTag.getCompound("Palette");
        palette = new BlockState[pal.size()];
        for (String key : pal.getAllKeys()) {
            BlockState st;
            try {
                st = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), substitute(key), false).blockState();
            } catch (Exception e) {
                BattleNexusMod.LOG.warn("[Battle Nexus] stadium: unknown block {}, left out", key);
                st = Blocks.AIR.defaultBlockState();
            }
            palette[pal.getInt(key)] = st;
        }
        byte[] data = blocksTag.getByteArray("Data");
        blocks = new short[width * height * length];
        int i = 0, n = 0;
        while (i < data.length && n < blocks.length) {
            int v = 0, shift = 0, b;
            do {
                b = data[i++];
                v |= (b & 0x7F) << shift;
                shift += 7;
            } while ((b & 0x80) != 0);
            blocks[n++] = (short) v;
        }

        List<List<Integer>> lists = new ArrayList<>();
        for (int k = 0; k < Stage.values().length; k++) lists.add(new ArrayList<>());
        List<Integer> seatList = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            for (int z = 0; z < length; z++) {
                for (int x = 0; x < width; x++) {
                    BlockState st = state(x, y, z);
                    if (st.isAir()) continue;
                    int p = pack(x, y, z);
                    Stage stage = classify(x, y, z, st);
                    lists.get(stage.ordinal()).add(p);
                    if (y >= 5 && y <= 21 && st.getBlock() instanceof StairBlock && isSeatColour(st)) seatList.add(p);
                }
            }
        }
        Random r = new Random(4242);
        for (Stage st : Stage.values()) {
            List<Integer> l = lists.get(st.ordinal());
            int[] arr = l.stream().mapToInt(Integer::intValue).toArray();
            if (st == Stage.SITE || st == Stage.HIDDEN) stages[st.ordinal()] = order(st, arr, r);
            else bySection(st, arr);
        }
        seats = seatList.stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * The build was made in a newer Minecraft, which has concrete stairs; 1.21.1 doesn't. Each becomes the
     * closest-coloured vanilla stairs with the same facing and shape (blue goes teal, the mod's own blue side).
     */
    static String substitute(String key) {
        return key.replace("minecraft:red_concrete_stairs", "minecraft:red_nether_brick_stairs")
                .replace("minecraft:blue_concrete_stairs", "minecraft:warped_stairs")
                .replace("minecraft:white_concrete_stairs", "minecraft:smooth_quartz_stairs")
                .replace("minecraft:black_concrete_stairs", "minecraft:polished_blackstone_stairs");
    }

    private static boolean isSeatColour(BlockState st) {
        return st.is(Blocks.RED_NETHER_BRICK_STAIRS) || st.is(Blocks.WARPED_STAIRS);
    }

    private Stage classify(int x, int y, int z, BlockState st) {
        if (y <= 3) return Stage.SITE;
        if (y == 4) return Stage.FOUNDATION;
        if (isLight(st)) return Stage.LIGHTS;
        if (y >= 22) return Stage.ROOF;
        if (hidden(x, y, z)) return Stage.HIDDEN;
        if (st.getBlock() instanceof StairBlock || st.is(Blocks.RED_CONCRETE) || st.is(Blocks.BLUE_CONCRETE) || st.is(Blocks.WHITE_CONCRETE)
                || st.is(Blocks.LIGHT_GRAY_CONCRETE) || st.is(Blocks.BLACK_CONCRETE) || st.is(Blocks.SMOOTH_QUARTZ)) return Stage.SEATING;
        return Stage.STRUCTURE;
    }

    private static boolean isLight(BlockState st) {
        return st.is(Blocks.SEA_LANTERN) || st.is(Blocks.END_ROD) || st.is(Blocks.GLOWSTONE) || st.is(Blocks.REDSTONE_LAMP)
                || st.is(Blocks.RED_GLAZED_TERRACOTTA) || st.is(Blocks.BLUE_GLAZED_TERRACOTTA) || st.is(Blocks.RED_WOOL)
                || st.is(Blocks.BLUE_WOOL) || st.is(Blocks.WHITE_WOOL) || st.is(Blocks.BLACK_WOOL)
                || st.is(Blocks.RED_STAINED_GLASS) || st.is(Blocks.BLUE_STAINED_GLASS);
    }

    /** Never seen in the finished stadium: every neighbour is a full opaque block (the stands' insides). */
    private boolean hidden(int x, int y, int z) {
        if (!opaque(x, y, z)) return false;
        return opaque(x + 1, y, z) && opaque(x - 1, y, z) && opaque(x, y + 1, z) && opaque(x, y - 1, z)
                && opaque(x, y, z + 1) && opaque(x, y, z - 1);
    }

    private boolean opaque(int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0 || x >= width || y >= height || z >= length) return false;
        return state(x, y, z).isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    /** Which builder's section (a wedge of the bowl) a column belongs to. */
    static int sectionOf(int x, int z) {
        double a = Math.atan2((z - CZ) / 64.0, (x - CX) / 84.0);
        int k = (int) Math.floor((a + Math.PI) / (2 * Math.PI) * SECTIONS);
        return Math.max(0, Math.min(SECTIONS - 1, k));
    }

    /**
     * Splits a stage into the builders' sections, each built as one sweep across its wedge in thin slices
     * (ground to top within a slice), so the place where blocks appear moves steadily round the bowl and a
     * builder can walk along with it. The stage's overall order takes the sections in step (block i of a
     * section of n goes in at i/n), so at any moment each builder's newest blocks are the ones appearing
     * in their section. The wedges start all round the bowl, so the builders never bunch up.
     */
    private void bySection(Stage st, int[] arr) {
        List<List<double[]>> per = new ArrayList<>();
        for (int k = 0; k < SECTIONS; k++) per.add(new ArrayList<>());
        for (int p : arr) {
            int x = x(p), y = y(p), z = z(p);
            int k = sectionOf(x, z);
            double a = (Math.atan2((z - CZ) / 64.0, (x - CX) / 84.0) + Math.PI) / (2 * Math.PI) * SECTIONS - k; // 0..1 across the wedge
            double r = Math.hypot((x - CX) / 84.0, (z - CZ) / 64.0);
            double key = Math.floor(a * 240) + y / 100.0 + Math.min(0.009, r * 0.003);
            per.get(k).add(new double[]{key, p});
        }
        int[][] out = new int[SECTIONS][];
        List<double[]> global = new ArrayList<>();
        for (int k = 0; k < SECTIONS; k++) {
            List<double[]> l = per.get(k);
            l.sort((u, v) -> Double.compare(u[0], v[0]));
            int n = l.size();
            int[] sec = new int[n];
            for (int i = 0; i < n; i++) sec[i] = (int) l.get(i)[1];
            out[k] = sec;
            for (int i = 0; i < n; i++) global.add(new double[]{(i + 0.5) / n + k * 1e-9, sec[i]});
        }
        global.sort((u, v) -> Double.compare(u[0], v[0]));
        int[] all = new int[global.size()];
        for (int i = 0; i < all.length; i++) all[i] = (int) global.get(i)[1];
        stages[st.ordinal()] = all;
        sections[st.ordinal()] = out;
    }

    /** Builder {@code k}'s blocks in stage {@code s}, in order (empty for SITE and HIDDEN). */
    public int[] section(Stage s, int k) {
        int[][] sec = sections[s.ordinal()];
        return sec == null ? new int[0] : sec[k];
    }

    /** Build order: the field spreads from the middle, walls and seats rise, the roof sweeps round. */
    private int[] order(Stage st, int[] arr, Random r) {
        double[] key = new double[arr.length];
        for (int i = 0; i < arr.length; i++) {
            int p = arr[i], x = x(p), y = y(p), z = z(p);
            double ang = (Math.atan2(z - CZ, x - CX) + Math.PI) / (2 * Math.PI);
            double dist = Math.hypot((x - CX) / 84.0, (z - CZ) / 64.0);
            key[i] = switch (st) {
                case FOUNDATION -> dist + r.nextDouble() * 0.08;
                case STRUCTURE, SEATING -> y + ang * 0.9 + r.nextDouble() * 0.1;
                case ROOF -> ang * 3 + y * 0.02 + r.nextDouble() * 0.05;
                case LIGHTS -> ang + r.nextDouble() * 0.15;
                default -> y + r.nextDouble();
            };
        }
        Integer[] idx = new Integer[arr.length];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        Arrays.sort(idx, (a, b) -> Double.compare(key[a], key[b]));
        int[] out = new int[arr.length];
        for (int i = 0; i < out.length; i++) out[i] = arr[idx[i]];
        return out;
    }

    // ---- access ----

    public BlockState state(int x, int y, int z) {
        return palette[blocks[x + z * width + y * width * length]];
    }

    public BlockState state(int packed) {
        return state(x(packed), y(packed), z(packed));
    }

    public int[] stage(Stage s) {
        return stages[s.ordinal()];
    }

    public static int pack(int x, int y, int z) { return x | y << 8 | z << 16; }
    public static int x(int p) { return p & 0xFF; }
    public static int y(int p) { return p >> 8 & 0xFF; }
    public static int z(int p) { return p >> 16 & 0xFF; }

    /** World position of a schematic block, for a stadium centred on {@code center} (the slot centre). */
    public static BlockPos world(BlockPos center, int sx, int sy, int sz) {
        return new BlockPos(center.getX() + sx - CX, center.getY() + sy - CY, center.getZ() + sz - CZ);
    }

    public static Vec3 world(Vec3 center, double sx, double sy, double sz) {
        return new Vec3(center.x + sx - CX, center.y + sy - CY, center.z + sz - CZ);
    }

    // ---- geometry (schematic coordinates, measured from the bundled build) ----

    /** Where a walk-out starts inside each side's tunnel, where the tunnel meets the field, and the line it runs on. */
    public static final double TUNNEL_START_X0 = 10.5, TUNNEL_EXIT_X0 = 25.0, TUNNEL_START_X1 = 158.5, TUNNEL_EXIT_X1 = 144.0;
    public static final double TUNNEL_Z = 64.5;
    /** The jumbo screens: front faces (x range, y range, the z of the face plane, which way it faces). */
    public static final int SCREEN_X0 = 59, SCREEN_X1 = 110, SCREEN_Y0 = 35, SCREEN_Y1 = 62;
    public static final double SCREEN_NORTH_Z = 18.0, SCREEN_SOUTH_Z = 111.0;
    /** A block that is in place only when the stadium is complete (the north screen's middle). */
    public static final int MARKER_X = 84, MARKER_Y = 48, MARKER_Z = 17;
}

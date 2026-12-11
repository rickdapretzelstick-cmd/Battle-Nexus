package com.battlenexus.fabric.client.stadium;

import com.battlenexus.fabric.arena.ArenaManager;
import com.battlenexus.fabric.arena.StadiumTemplate;
import com.battlenexus.fabric.arena.StadiumTemplate.Stage;
import com.battlenexus.fabric.arena.StadiumTimeline;
import com.battlenexus.fabric.arena.StadiumTimeline.Mode;
import com.battlenexus.fabric.arena.StadiumTimeline.Segment;
import com.battlenexus.fabric.client.cine.BattleScene;
import com.battlenexus.fabric.client.cine.CineSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerData;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.VillagerType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * The people of the stadium show: a construction crew with personalities, then the crowd. They are
 * villagers that exist only in this player's game (negative entity ids, added to the client level, moved
 * with the game's own interpolation so they walk and turn smoothly). The server never hears of them, so
 * they can't touch the battle, the arena or anyone else. The crowd stays for the battle and reacts to it.
 */
final class StadiumCast {
    private StadiumCast() {}

    enum Role { FOREMAN, POINTER, CONFUSED, EAGER, EAGER2, EAGER3, CLUMSY }

    enum Mood { EXCITED, EXTREME, RELAXED, SOCIAL, NERVOUS }

    private static final class Actor {
        final Villager v;
        final Role role;
        final Mood mood;
        final double phase;
        Vec3 seat, entry;
        double arriveAt = -1, walkLen;
        Vec3 pos;
        float yaw, head, pitch;
        double hop;

        Actor(Villager v, Role role, Mood mood, double phase) {
            this.v = v;
            this.role = role;
            this.mood = mood;
            this.phase = phase;
        }
    }

    private static ClientLevel level;
    private static BlockPos center;
    private static Vec3 c;
    private static Mode mode;
    private static int side;
    private static Random rnd = new Random();
    private static final List<Actor> CREW = new ArrayList<>();
    private static final List<Actor> CROWD = new ArrayList<>();
    private static final List<Vec3[]> SEATS = new ArrayList<>(); // {stand position, look-at}
    private static int nextId = -2_000_000;
    private static boolean alive, seatsReady, crowdForever, battleSeen;
    private static double showEndedAt = -1;
    private static double lastSound;
    private static long lastEventSeen;
    private static double cheerUntil = -1, gaspUntil = -1;

    // ---------------------------------------------------------------- lifecycle

    static void begin(BlockPos centerIn, int sideIn, Mode modeIn, long seed) {
        clear();
        level = Minecraft.getInstance().level;
        center = centerIn;
        c = new Vec3(center.getX() + 0.5, center.getY(), center.getZ() + 0.5);
        mode = modeIn;
        side = sideIn;
        rnd = new Random(seed);
        alive = true;
        seatsReady = false;
        seatsTried = -1;
        crowdForever = false;
        battleSeen = false;
        showEndedAt = -1;
        lastEventSeen = BattleScene.lastEventAt();
        if (StadiumTimeline.builds(mode)) spawnCrew();
    }

    static void clear() {
        for (Actor a : CREW) remove(a);
        for (Actor a : CROWD) remove(a);
        CREW.clear();
        CROWD.clear();
        SEATS.clear();
        alive = false;
    }

    private static void remove(Actor a) {
        if (level != null && Minecraft.getInstance().level == level) level.removeEntity(a.v.getId(), Entity.RemovalReason.DISCARDED);
    }

    /** Skipped: no crew, everyone already in their seat. */
    static void skipToEnd() {
        for (Actor a : CREW) remove(a);
        CREW.clear();
        crowdForever = true;
    }

    static Vec3 foreman() {
        return roleAt(Role.FOREMAN);
    }

    static Vec3 pointer() {
        return roleAt(Role.POINTER);
    }

    private static Vec3 roleAt(Role r) {
        for (Actor a : CREW) if (a.role == r) return a.v.position();
        return null;
    }

    private static Villager villager(VillagerProfession prof, VillagerType type, Vec3 at, float yaw) {
        Villager v = new Villager(EntityType.VILLAGER, level);
        v.setId(nextId--);
        v.setVillagerData(new VillagerData(type, prof, 1 + rnd.nextInt(5)));
        v.noPhysics = true;
        v.setNoGravity(true);
        v.setSilent(true);
        v.setInvulnerable(true);
        v.moveTo(at.x, at.y, at.z, yaw, 0f);
        v.setYHeadRot(yaw);
        v.setYBodyRot(yaw);
        level.addEntity(v);
        return v;
    }

    private static final VillagerType[] TYPES = {VillagerType.PLAINS, VillagerType.DESERT, VillagerType.SAVANNA, VillagerType.TAIGA,
            VillagerType.SNOW, VillagerType.JUNGLE, VillagerType.SWAMP};
    private static final VillagerProfession[] FANS = {VillagerProfession.NONE, VillagerProfession.FARMER, VillagerProfession.FISHERMAN,
            VillagerProfession.SHEPHERD, VillagerProfession.FLETCHER, VillagerProfession.BUTCHER, VillagerProfession.CLERIC,
            VillagerProfession.LEATHERWORKER, VillagerProfession.LIBRARIAN, VillagerProfession.NITWIT, VillagerProfession.WEAPONSMITH};

    private static void spawnCrew() {
        Object[][] crew = {
                {Role.FOREMAN, VillagerProfession.CARTOGRAPHER, Items.MAP, "Foreman Brickley"},
                {Role.POINTER, VillagerProfession.CARTOGRAPHER, Items.PAPER, null},
                {Role.CONFUSED, VillagerProfession.LIBRARIAN, Items.BOOK, null},
                {Role.EAGER, VillagerProfession.MASON, Items.STONE_BRICKS, null},
                {Role.EAGER2, VillagerProfession.TOOLSMITH, Items.IRON_PICKAXE, null},
                {Role.EAGER3, VillagerProfession.ARMORER, Items.RED_CONCRETE, null},
                {Role.CLUMSY, VillagerProfession.NITWIT, Items.GLASS, null},
        };
        int i = 0;
        for (Object[] row : crew) {
            Vec3 at = c.add(-62 - i * 1.6, 0, -3 + i);
            if (mode == Mode.BUILD) {
                // No arrival: straight to work, each in their own section (the foreman by the red tunnel).
                Vec3 aim = i == 0 ? null : builderAim(i - 1, 0);
                at = aim != null ? aim : new Vec3(c.x - 52, center.getY() + 1, c.z - 7);
            }
            Villager v = villager((VillagerProfession) row[1], TYPES[rnd.nextInt(TYPES.length)], at, -90f);
            v.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack((net.minecraft.world.item.Item) row[2]));
            if (row[3] != null) {
                v.setCustomName(Component.literal((String) row[3]));
                v.setCustomNameVisible(true);
            }
            Actor a = new Actor(v, (Role) row[0], Mood.EXCITED, rnd.nextDouble() * 10);
            a.pos = mode == Mode.BUILD ? null : at;
            a.yaw = -90f;
            CREW.add(a);
            i++;
        }
    }

    // ---------------------------------------------------------------- per tick

    static void tick() {
        if (!alive) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.level != level || mc.player == null) {
            CREW.clear();
            CROWD.clear();
            alive = false;
            return;
        }
        boolean showOn = StadiumClient.directing();
        boolean inBattle = BattleScene.inBattle();
        if (inBattle) battleSeen = true;
        if (showOn || inBattle) showEndedAt = -1;
        else if (showEndedAt < 0) showEndedAt = StadiumClient.now();
        // The battle is over (or never came within 15 s of the show ending), or we've left: everyone goes home.
        if (!nearStadium(mc.player.position()) || (!showOn && !inBattle && (battleSeen || StadiumClient.now() - showEndedAt > 15))) {
            clear();
            return;
        }
        if (inBattle) crowdForever = true;
        double t = StadiumClient.t();
        Segment seg = StadiumClient.running() ? StadiumTimeline.at(mode, t) : Segment.ENTRANCE;
        if (!CREW.isEmpty()) {
            if (seg.ordinal() >= Segment.CROWD_FEW.ordinal() || !StadiumClient.running()) {
                for (Actor a : CREW) {
                    poof(a.v.position());
                    remove(a);
                }
                CREW.clear();
            } else {
                tickCrew(seg, t - StadiumTimeline.start(mode, seg), t);
            }
        }
        tickCrowd(seg, t);
    }

    private static boolean nearStadium(Vec3 p) {
        return Math.abs(p.x - c.x) < 120 && Math.abs(p.z - c.z) < 100;
    }

    private static void move(Actor a, Vec3 to, float yaw, float head, float pitch, int steps) {
        a.pos = to;
        a.yaw = yaw;
        a.v.lerpTo(to.x, to.y + a.hop, to.z, yaw, pitch, steps);
        a.v.lerpHeadTo(head, steps);
        a.v.setXRot(pitch);
    }

    private static float yawTo(Vec3 from, Vec3 to) {
        return (float) Math.toDegrees(Math.atan2(-(to.x - from.x), to.z - from.z));
    }

    private static float pitchTo(Vec3 from, Vec3 to) {
        double dx = to.x - from.x, dz = to.z - from.z;
        return (float) -Math.toDegrees(Math.atan2(to.y - from.y, Math.sqrt(dx * dx + dz * dz)));
    }

    private static Vec3 stand(double x, double z, double t) {
        // Before the field goes in, the crew stands on the bare site (one block lower).
        double y = t < 7.6 ? c.y : c.y + 1;
        return new Vec3(c.x + x, y, c.z + z);
    }

    // ---------------------------------------------------------------- crew

    private static void tickCrew(Segment seg, double u, double t) {
        int cuts = StadiumShots.cuts();
        boolean cut = cuts != lastCuts;
        lastCuts = cuts;
        int k = 0;
        for (Actor a : CREW) {
            a.hop = 0;
            switch (seg) {
                case ARRIVAL -> {
                    if (a.v.getPose() == Pose.SLEEPING && !(a.role == Role.CLUMSY && u > 5.6 && u < 6.8)) a.v.setPose(Pose.STANDING);
                    arrival(a, k, u, t);
                }
                case FOUNDATION, STRUCTURE, SEATING, ROOF -> build(a, k, seg, u, t, cut);
                case FINALE -> finale(a, k, u, t);
                default -> { }
            }
            k++;
        }
    }

    private static void arrival(Actor a, int k, double u, double t) {
        Vec3 gather = stand(-20, 0, t);
        double ang = Math.PI * (0.3 + k * 0.23);
        Vec3 spot = a.role == Role.FOREMAN ? gather : gather.add(Math.cos(ang) * 2.8, 0, Math.sin(ang) * 2.8 - 0.4);
        Vec3 from = stand(-62 - k * 1.6, -3 + k, t);
        double walk = Math.min(1, u / (3.6 + k * 0.12));
        Vec3 pos = from.lerp(spot, walk);
        Vec3 site = c.add(30, 14, 0);
        float yaw = walk < 1 ? yawTo(from, spot) : yawTo(spot, a.role == Role.FOREMAN ? site : gather.add(0, 1.4, 0));
        float head = yaw;
        float pitch = 0;
        if (walk >= 1) {
            switch (a.role) {
                case FOREMAN -> {
                    // Reads the blueprints (head down), then looks up at the site and signals the start.
                    if (u < 5.0) pitch = 38;
                    else {
                        yaw = yawTo(spot, site);
                        head = yaw;
                        pitch = -12;
                    }
                    if (u > 6.2 && u < 6.3) {
                        burst(pos.add(0, 2.2, 0), 8);
                        sound(pos, SoundEvents.VILLAGER_YES, 1f, 1f);
                    }
                }
                case POINTER -> {
                    // "That bit goes there": swings round to the site, nodding.
                    if (u > 4.6) {
                        yaw = yawTo(pos, site);
                        head = yaw + (float) Math.sin(u * 6) * 8;
                        pitch = (float) Math.sin(u * 9) * 10 - 8;
                    }
                }
                case CONFUSED -> {
                    // Looking at the blueprints from the wrong side, then at the wrong horizon.
                    head = yaw + 180 + (float) Math.sin(u * 2) * 40;
                    if (u > 4.5 && a.v.getUnhappyCounter() == 0 && ((int) (u * 2)) % 3 == 0) a.v.setUnhappyCounter(20);
                }
                case EAGER, EAGER2, EAGER3 -> a.hop = hop(u, a.phase, 0.45, 1.3);
                case CLUMSY -> {
                    if (u > 5.5 && !a.v.getMainHandItem().isEmpty()) {
                        a.v.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
                        blockBits(pos.add(0, 1, 0), Blocks.GLASS.defaultBlockState(), 20);
                        sound(pos, SoundEvents.GLASS_BREAK, 1f, 1f);
                        sound(pos, SoundEvents.VILLAGER_HURT, 0.8f, 1.2f);
                        a.v.hurtTime = a.v.hurtDuration = 10;
                    }
                    if (u > 5.6 && u < 6.8) a.v.setPose(Pose.SLEEPING);
                    if (u > 6.8 && a.v.getMainHandItem().isEmpty()) a.v.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.GLASS));
                }
            }
        }
        move(a, pos, yaw, head, pitch, 3);
    }

    /** The stage being built at {@code t} (between windows: the one just finished). */
    static Stage buildStage(double t) {
        Stage cur = Stage.FOUNDATION;
        for (Stage st : new Stage[]{Stage.FOUNDATION, Stage.STRUCTURE, Stage.SEATING, Stage.ROOF, Stage.LIGHTS}) {
            if (t >= StadiumTimeline.buildWindow(mode, st)[0]) cur = st;
        }
        return cur;
    }

    private static double buildFraction(Stage st, double t) {
        double[] w = StadiumTimeline.buildWindow(mode, st);
        return Math.max(0, Math.min(1, (t - w[0]) / (w[1] - w[0])));
    }

    private static ItemStack toolFor(Stage st, int k) {
        return new ItemStack(switch (st) {
            case FOUNDATION -> k % 2 == 0 ? Items.GRASS_BLOCK : Items.MOSS_BLOCK;
            case STRUCTURE -> k % 2 == 0 ? Items.STONE_BRICKS : Items.POLISHED_DEEPSLATE;
            case SEATING -> k % 2 == 0 ? Items.RED_NETHER_BRICK_STAIRS : Items.WARPED_STAIRS;
            default -> k % 2 == 0 ? Items.SEA_LANTERN : Items.GLASS;
        });
    }

    private static Vec3 blockAt(int p) {
        BlockPos w = StadiumTemplate.world(center, StadiumTemplate.x(p), StadiumTemplate.y(p), StadiumTemplate.z(p));
        return new Vec3(w.getX() + 0.5, w.getY(), w.getZ() + 0.5);
    }

    /**
     * Where builder {@code b} works at {@code t}: in the middle of the blocks that just went in in their
     * section (the last 3% of it), standing on top of whatever is built there. The same order the server
     * places blocks in, so this is where blocks are appearing. Null outside the build.
     */
    static Vec3 builderAim(int b, double t) {
        if (center == null || b < 0 || b >= StadiumTemplate.SECTIONS) return null;
        Stage st = buildStage(t);
        int[] list = StadiumTemplate.get().section(st, b);
        if (list.length == 0) return null;
        double f = buildFraction(st, t);
        double x = 0, z = 0;
        int n = 6;
        for (int i = 0; i < n; i++) {
            double g = Math.max(0, f - 0.03 * i / (n - 1));
            Vec3 at = blockAt(list[(int) Math.min(list.length - 1, g * list.length)]);
            x += at.x;
            z += at.z;
        }
        return onTop(x / n, z / n);
    }

    /** Standing on the highest block that's there (in this game) in that column, below the screens. */
    private static Vec3 onTop(double x, double z) {
        ClientLevel lv = Minecraft.getInstance().level;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        int top = center.getY() + (StadiumTemplate.SCREEN_Y0 - StadiumTemplate.CY) - 2;
        for (int y = top; y >= center.getY() - 6; y--) {
            m.set(Math.floor(x), y, Math.floor(z));
            if (!lv.getBlockState(m).isAir()) return new Vec3(x, y + 1 + (lv.getBlockState(m).getBlock() instanceof StairBlock ? -0.5 : 0), z);
        }
        return new Vec3(x, center.getY(), z);
    }

    /** The builder actor for section {@code b} (crew order: foreman first, then one builder per section). */
    static Vec3 builder(int b) {
        int i = b + 1;
        return i < CREW.size() ? CREW.get(i).v.position() : null;
    }

    private static int lastCuts = -1;

    /**
     * Each builder walks with the place their section is going up (fast: the build is a time-lapse), puts
     * blocks in where they stand (a puff of the block, its sound), and jumps with the picture at each cut.
     */
    private static void build(Actor a, int k, Segment seg, double u, double t, boolean cut) {
        Stage st = buildStage(t);
        if (a.role == Role.FOREMAN) {
            // Watches from the edge of the field by the red tunnel, checking the blueprints against the work.
            Vec3 pos = new Vec3(c.x - 52, center.getY() + 1, c.z - 7);
            int watch = ((int) (t / 1.5)) % StadiumTemplate.SECTIONS;
            Vec3 aim = builderAim(watch, t);
            float yaw = aim == null ? -90f : yawTo(pos, aim);
            float pitch = (t % 2.5) < 0.9 ? 38 : aim == null ? 0 : pitchTo(pos.add(0, 1.6, 0), aim);
            move(a, pos, yaw, yaw, pitch, 4);
            return;
        }
        int b = k - 1;
        Vec3 aim = builderAim(b, t);
        if (aim == null) return;
        ItemStack tool = toolFor(st, b);
        boolean tripped = a.role == Role.CLUMSY && st == Stage.SEATING && buildFraction(st, t) > 0.35 && buildFraction(st, t) < 0.6;
        if (!tripped && !ItemStack.isSameItem(a.v.getMainHandItem(), tool)) a.v.setItemSlot(EquipmentSlot.MAINHAND, tool);
        Vec3 pos;
        if (cut || a.pos == null || a.pos.distanceTo(aim) > 24) {
            pos = aim; // a jump in time: they're simply further along
        } else {
            // Catch up quickly but smoothly (time-lapse walking along the build).
            pos = a.pos.lerp(aim, 0.45);
        }
        Vec3 ahead = builderAim(b, t + 0.15);
        float yaw = ahead != null && ahead.distanceToSqr(pos) > 0.04 ? yawTo(pos, ahead) : a.yaw;
        if (tripped) {
            // The clumsy one trips over his own stairs, drops them, and lies there a moment.
            if (a.v.getPose() != Pose.SLEEPING) {
                a.v.setPose(Pose.SLEEPING);
                a.v.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
                a.v.hurtTime = a.v.hurtDuration = 10;
                sound(pos, SoundEvents.VILLAGER_HURT, 0.8f, 1.3f);
            }
            move(a, a.pos == null ? pos : a.pos, a.yaw, a.yaw, 0, 3);
            return;
        }
        if (a.v.getPose() == Pose.SLEEPING) a.v.setPose(Pose.STANDING);
        if (a.role == Role.CONFUSED && ((int) (t * 1.3)) % 4 == 0 && a.v.getUnhappyCounter() == 0) a.v.setUnhappyCounter(12);
        a.hop = hop(u, a.phase, 0.3, 0.45);
        move(a, pos, yaw, yaw, 28, cut ? 1 : 2);
        // Building: a puff and the sound of the block they're putting in at their feet.
        if (a.hop > 0.25 && ((int) (u * 20 + k)) % 3 == 0) {
            BlockPos under = BlockPos.containing(pos.x, pos.y - 0.6, pos.z);
            BlockState bs = Minecraft.getInstance().level.getBlockState(under);
            if (!bs.isAir()) blockBits(new Vec3(pos.x, pos.y + 0.1, pos.z), bs, 3);
            if (StadiumClient.now() - lastSound > 0.1) {
                lastSound = StadiumClient.now();
                SoundEvent snd = bs.isAir() ? SoundEvents.STONE_PLACE : bs.getSoundType().getPlaceSound();
                sound(pos, snd, 0.7f, 0.8f + rnd.nextFloat() * 0.4f);
            }
        }
    }

    /** Done: everyone stops where they are; one celebrates, one drops flat exhausted, the foreman checks the plans. */
    private static void finale(Actor a, int k, double u, double t) {
        Vec3 pos = a.pos == null ? a.v.position() : a.pos;
        float yaw = yawTo(pos, c.add(0, 1, 0));
        float head = yaw, pitch = -15;
        switch (a.role) {
            case FOREMAN -> {
                pitch = u < 1.2 ? 40 : -20 + (u > 1.4 && u < 2.2 ? (float) Math.sin((u - 1.4) * 16) * 14 : 0);
            }
            case EAGER -> {
                a.hop = hop(u, a.phase, 0.6, 0.55);
                if (a.hop > 0.5 && rnd.nextInt(3) == 0) burst(pos.add(0, 2.2, 0), 2);
                if (u > 0.2 && StadiumClient.now() - lastSound > 0.8) {
                    lastSound = StadiumClient.now();
                    sound(pos, SoundEvents.VILLAGER_CELEBRATE, 1f, 1.1f);
                }
            }
            case EAGER2 -> {
                if (u > 0.4) {
                    a.v.setPose(Pose.SLEEPING);
                    if (rnd.nextInt(14) == 0) level.addParticle(ParticleTypes.SPLASH, pos.x, pos.y + 0.5, pos.z, 0, 0.1, 0);
                } else pitch = 30;
            }
            case CONFUSED -> head = yaw + 160 + (float) Math.sin(u * 3) * 30;
            default -> a.hop = hop(u, a.phase, 0.25, 1.2);
        }
        move(a, pos, yaw, head, pitch, 4);
    }

    private static double hop(double u, double phase, double height, double period) {
        double x = ((u + phase) % period) / period;
        return x < 0.35 ? Math.sin(x / 0.35 * Math.PI) * height : 0;
    }

    // ---------------------------------------------------------------- crowd

    private static double crowdShare(Segment seg, double t) {
        if (crowdForever || !StadiumClient.running()) return 1;
        double few = StadiumTimeline.start(mode, Segment.CROWD_FEW), more = StadiumTimeline.start(mode, Segment.CROWD_MORE),
                packed = StadiumTimeline.start(mode, Segment.CROWD_PACKED);
        if (mode == Mode.ENTRANCE || mode == Mode.BUILD) {
            // One jump: most of the crowd is already in (time has passed), the last of them walk down.
            double since = t - packed;
            return since < 0 ? 0 : 0.7 + 0.3 * Math.min(1, since / 2.0);
        }
        if (t < few) return 0;
        if (t < more) return 0.22;
        if (t < packed) return 0.6;
        return 1;
    }

    private static double seatsTried = -1;

    /** Seats that are built in this game; tried again for a few seconds while the stadium's chunks arrive. */
    private static void findSeats() {
        double now = StadiumClient.now();
        if (seatsTried >= 0 && now - seatsTried < 1.0) return;
        if (seatsTried < 0) seatsFirstTried = now;
        seatsTried = now;
        SEATS.clear();
        StadiumTemplate tpl = StadiumTemplate.get();
        ClientLevel lv = Minecraft.getInstance().level;
        List<Vec3[]> all = new ArrayList<>();
        for (int p : tpl.seats) {
            int x = StadiumTemplate.x(p), y = StadiumTemplate.y(p), z = StadiumTemplate.z(p);
            if (y + 2 >= tpl.height || !tpl.state(x, y + 1, z).isAir() || !tpl.state(x, y + 2, z).isAir()) continue;
            BlockPos w = StadiumTemplate.world(center, x, y, z);
            if (!(lv.getBlockState(w).getBlock() instanceof StairBlock)) continue; // not built here (yet)
            Vec3 at = new Vec3(w.getX() + 0.5, w.getY() + 0.5, w.getZ() + 0.5);
            all.add(new Vec3[]{at, null});
        }
        Collections.shuffle(all, rnd);
        int max = Math.max(0, Math.min(1500, CineSettings.get().crowdSize));
        for (int i = 0; i < Math.min(max, all.size()); i++) SEATS.add(all.get(i));
        seatsReady = all.size() >= 200 || now - seatsFirstTried > 8;
    }

    private static double seatsFirstTried;

    private static void tickCrowd(Segment seg, double t) {
        double share = crowdShare(seg, t);
        if (share <= 0 && CROWD.isEmpty()) return;
        if (!seatsReady && CROWD.isEmpty()) findSeats();
        if (SEATS.isEmpty()) return;
        int want = (int) Math.round(share * SEATS.size());
        double now = StadiumClient.now();
        // Newcomers walk down the aisle to their seat; a few per tick, so it never stutters.
        for (int n = 0; n < 12 && CROWD.size() < want; n++) {
            Vec3[] s = SEATS.get(CROWD.size());
            Vec3 seat = s[0];
            Vec3 away = new Vec3(seat.x - c.x, 0, seat.z - c.z).normalize();
            Vec3 entry = seat.add(away.scale(3)).add(0, 3, 0);
            Mood mood = pickMood();
            boolean seated = crowdForever || (mode != Mode.FULL && CROWD.size() < SEATS.size() * 0.7);
            Vec3 start = seated ? seat : entry;
            Villager v = villager(FANS[rnd.nextInt(FANS.length)], TYPES[rnd.nextInt(TYPES.length)], start, yawTo(seat, c));
            Actor a = new Actor(v, null, mood, rnd.nextDouble() * 10);
            a.seat = seat;
            a.entry = entry;
            a.arriveAt = seated ? now - 10 : now;
            a.walkLen = 1.3 + rnd.nextDouble() * 1.6;
            a.pos = start;
            CROWD.add(a);
        }
        // Reactions to the battle (the scene's events).
        long ev = BattleScene.lastEventAt();
        if (ev != lastEventSeen) {
            lastEventSeen = ev;
            BattleScene.Kind k = BattleScene.lastEventKind();
            if (k == BattleScene.Kind.FAINT) gaspUntil = now + 1.8;
            if (k == BattleScene.Kind.HIT || k == BattleScene.Kind.SEND_OUT || k == BattleScene.Kind.FAINT || k == BattleScene.Kind.ATTACK) cheerUntil = now + 1.6;
            if (k != BattleScene.Kind.CHOOSE && now - lastSound > 0.5 && !CROWD.isEmpty()) {
                lastSound = now;
                for (int i = 0; i < 3; i++) {
                    Actor a = CROWD.get(rnd.nextInt(CROWD.size()));
                    sound(a.pos, k == BattleScene.Kind.FAINT ? SoundEvents.VILLAGER_NO : SoundEvents.VILLAGER_CELEBRATE, 1.2f, 0.85f + rnd.nextFloat() * 0.3f);
                }
            }
        }
        boolean cheer = now < cheerUntil, gasp = now < gaspUntil;
        LocalPlayerView view = LocalPlayerView.get();
        for (Actor a : CROWD) tickFan(a, now, view, cheer, gasp);
        // Ambient: now and then someone in the stands gets loud.
        if (!CROWD.isEmpty() && rnd.nextInt(cheer ? 3 : 25) == 0) {
            Actor a = CROWD.get(rnd.nextInt(CROWD.size()));
            if (a.mood == Mood.EXTREME || a.mood == Mood.EXCITED) {
                burst(a.pos.add(0, 2.3, 0), 2);
                if (now - lastSound > 0.9) {
                    lastSound = now;
                    sound(a.pos, rnd.nextBoolean() ? SoundEvents.VILLAGER_CELEBRATE : SoundEvents.VILLAGER_YES, 0.9f, 0.9f + rnd.nextFloat() * 0.3f);
                }
            }
        }
    }

    private static Mood pickMood() {
        int r = rnd.nextInt(100);
        return r < 30 ? Mood.EXCITED : r < 40 ? Mood.EXTREME : r < 65 ? Mood.RELAXED : r < 88 ? Mood.SOCIAL : Mood.NERVOUS;
    }

    /** What the crowd watches: the walking player during the walk-out, else the field (the action during the battle). */
    private record LocalPlayerView(Vec3 focus) {
        static LocalPlayerView get() {
            var p = Minecraft.getInstance().player;
            if (StadiumClient.walkT() >= 0 && p != null) return new LocalPlayerView(p.position().add(0, 1, 0));
            return new LocalPlayerView(c.add(0, 1, 0));
        }
    }

    private static void tickFan(Actor a, double now, LocalPlayerView view, boolean cheer, boolean gasp) {
        double u = now - a.arriveAt;
        Vec3 pos;
        float yaw;
        if (u < a.walkLen) {
            double g = Math.max(0, u / a.walkLen);
            pos = a.entry.lerp(a.seat, g);
            yaw = yawTo(a.entry, a.seat);
            a.hop = 0;
            move(a, pos, yaw, yaw, 10, 2);
            return;
        }
        pos = a.seat;
        Vec3 focus = view.focus().add(Math.sin(a.phase) * 6, 0, Math.cos(a.phase) * 4);
        yaw = yawTo(pos, focus);
        float head = yaw;
        float pitch = pitchTo(pos.add(0, 1.6, 0), focus);
        double x = now + a.phase;
        a.hop = 0;
        switch (a.mood) {
            case EXCITED -> {
                a.hop = hop(x, 0, cheer ? 0.5 : 0.3, cheer ? 0.7 : 2.6 + (a.phase % 1.5));
                if (cheer) pitch -= 15;
            }
            case EXTREME -> {
                a.hop = hop(x, 0, 0.55, cheer ? 0.45 : 0.8);
                head = yaw + (float) Math.sin(x * 5) * 30;
                pitch -= 20;
                if (rnd.nextInt(cheer ? 6 : 60) == 0) burst(pos.add(0, 2.4, 0), 1);
            }
            case RELAXED -> {
                head = yaw + (float) Math.sin(x * 0.4) * 10;
                if (cheer) a.hop = hop(x, 0, 0.15, 1.2);
            }
            case SOCIAL -> {
                // Chatting with the neighbour: turned to the side, nodding, now and then back to the field.
                boolean chatting = Math.sin(x * 0.35) > -0.2 && !cheer;
                head = chatting ? yaw + (a.phase % 2 < 1 ? 70 : -70) : yaw;
                pitch = chatting ? (float) Math.sin(x * 6) * 8 : pitch;
                if (cheer) a.hop = hop(x, 0, 0.35, 0.8);
            }
            case NERVOUS -> {
                head = yaw + (float) (Math.sin(x * 2.7) * 35 + Math.sin(x * 7.3) * 10);
                if ((gasp || rnd.nextInt(200) == 0) && a.v.getUnhappyCounter() == 0) a.v.setUnhappyCounter(gasp ? 30 : 15);
                pos = pos.add(Math.sin(x * 3) * 0.05, 0, 0);
            }
        }
        if (gasp && a.mood != Mood.NERVOUS) {
            a.hop = 0;
            pitch = Math.max(pitch, 10);
        }
        move(a, pos, yaw, head, pitch, 3);
    }

    // ---------------------------------------------------------------- effects

    private static void burst(Vec3 at, int n) {
        for (int i = 0; i < n; i++) {
            level.addParticle(ParticleTypes.HAPPY_VILLAGER, at.x + rnd.nextGaussian() * 0.3, at.y + rnd.nextDouble() * 0.4, at.z + rnd.nextGaussian() * 0.3, 0, 0.05, 0);
        }
    }

    private static void blockBits(Vec3 at, BlockState s, int n) {
        for (int i = 0; i < n; i++) {
            level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK, s), at.x + rnd.nextGaussian() * 0.25, at.y + rnd.nextDouble() * 0.3,
                    at.z + rnd.nextGaussian() * 0.25, rnd.nextGaussian() * 0.1, 0.15, rnd.nextGaussian() * 0.1);
        }
    }

    private static void poof(Vec3 at) {
        for (int i = 0; i < 6; i++) level.addParticle(ParticleTypes.POOF, at.x + rnd.nextGaussian() * 0.2, at.y + 1, at.z + rnd.nextGaussian() * 0.2, 0, 0.05, 0);
    }

    private static void sound(Vec3 at, SoundEvent s, float vol, float pitch) {
        level.playLocalSound(at.x, at.y, at.z, s, SoundSource.NEUTRAL, vol, pitch, false);
    }

    /** For the HUD: is anyone here yet (and is the arena the one this cast belongs to). */
    static boolean inArena() {
        var mc = Minecraft.getInstance();
        return mc.level != null && mc.level.dimension().equals(ArenaManager.ARENA);
    }
}

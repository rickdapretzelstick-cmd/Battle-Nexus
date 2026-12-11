package com.battlenexus.fabric.arena;

import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.arena.StadiumTemplate.Stage;
import com.battlenexus.fabric.arena.StadiumTimeline.Mode;
import com.battlenexus.fabric.arena.StadiumTimeline.Segment;
import com.battlenexus.fabric.net.NexusPayloads;
import com.google.gson.JsonObject;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The server half of the stadium show before a Nexus battle (practice and online): it prepares the slot
 * for the player's chosen mode, places the stadium's blocks in step with the construction montage, moves
 * the player into their own team's tunnel for the walk-out, walks the opponent out of the other tunnel,
 * and starts the battle (the {@code onReady} callback, exactly what used to run straight away) once the
 * player has really walked onto their spot. Everything the player sees besides the blocks (the camera,
 * workers, crowd, screens) is drawn by their own game ({@code client.stadium}).
 *
 * <p>Mode OFF (and any player whose game can't play the show, such as GameTest players) runs the old
 * path at once: finished stadium, straight onto the pad, battle starts in the same tick.
 */
public final class StadiumShow {
    private static final Map<UUID, Mode> PREFS = new ConcurrentHashMap<>();
    private static final Map<UUID, StadiumShow> RUNNING = new ConcurrentHashMap<>();
    private static boolean registered;
    /** Never longer than this, whatever happens (then the battle starts). */
    private static final int MAX_TICKS = 20 * 120;
    /** Backstop only: the player's game reports arriving when it has walked them onto the spot (within 0.35). */
    private static final double ARRIVE_DIST = 0.6;

    private final MinecraftServer server;
    private final UUID player;
    private final ArenaManager.Slot slot;
    private final int side;
    private final Mode mode;
    private final LivingEntity opponent;
    private final Runnable onReady;
    private final int startTick;
    private final int[] placed = new int[Stage.values().length];
    private boolean walking, arrived, done;
    private int entranceTick = -1;

    private StadiumShow(MinecraftServer server, UUID player, ArenaManager.Slot slot, int side, Mode mode, LivingEntity opponent, Runnable onReady) {
        this.server = server;
        this.player = player;
        this.slot = slot;
        this.side = side;
        this.mode = mode;
        this.opponent = opponent;
        this.onReady = onReady;
        this.startTick = server.getTickCount();
    }

    // ---------------------------------------------------------------- setup

    public static void init() {
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.StadiumPrefs.TYPE, (payload, ctx) ->
                PREFS.put(ctx.player().getUUID(), Mode.parse(payload.mode())));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.StadiumSignal.TYPE, (payload, ctx) -> ctx.server().execute(() -> {
            StadiumShow s = RUNNING.get(ctx.player().getUUID());
            if (s == null) return;
            if ("skip".equals(payload.kind())) s.finish(true);
            else if ("arrived".equals(payload.kind()) && s.walking) s.arrived = true;
        }));
        ServerPlayConnectionEvents.DISCONNECT.register((h, srv) -> PREFS.remove(h.getPlayer().getUUID()));
    }

    /** The show this player gets: their choice, or OFF if their game can't play it. */
    public static Mode modeFor(ServerPlayer p) {
        if (!ServerPlayNetworking.canSend(p, NexusPayloads.StadiumStart.TYPE)) return Mode.OFF;
        return PREFS.getOrDefault(p.getUUID(), Mode.OFF);
    }

    /** A slot ready for {@code p}'s show: an empty site for the construction montage, else the finished stadium. */
    public static ArenaManager.Slot prepare(ServerPlayer p) {
        ArenaManager.Slot slot = ArenaManager.allocateBare(p.server);
        try {
            if (StadiumTimeline.builds(modeFor(p))) {
                ArenaManager.markMontage(slot);
                StadiumBuilder.emptySite(ArenaManager.level(p.server), slot.center());
            } else {
                StadiumBuilder.buildAll(ArenaManager.level(p.server), slot.center());
            }
        } catch (RuntimeException e) {
            ArenaManager.release(p.server, slot);
            throw e;
        }
        return slot;
    }

    /**
     * Plays the show for {@code p} on {@code slot} (from {@link #prepare}), {@code side} 0 or 1 being their
     * pad and tunnel, then runs {@code onReady} on the server thread (also if the player leaves meanwhile:
     * it must cope with that, as the battle start always did). {@code opponent} (may be null) is the stand-in
     * already held on the far pad; it walks out of the far tunnel.
     */
    public static void run(ServerPlayer p, ArenaManager.Slot slot, int side, LivingEntity opponent, Runnable onReady) {
        Mode mode = modeFor(p);
        cancel(p.getUUID());
        if (mode == Mode.OFF) {
            ArenaManager.bringIn(p, slot, side);
            onReady.run();
            return;
        }
        if (!registered) {
            registered = true;
            ServerTickEvents.END_SERVER_TICK.register(srv -> {
                for (StadiumShow s : new ArrayList<>(RUNNING.values())) s.tick();
            });
        }
        StadiumShow s = new StadiumShow(p.server, p.getUUID(), slot, side, mode, opponent, onReady);
        RUNNING.put(p.getUUID(), s);
        // Parked under the field as a spectator (nothing to bump into, out of every shot) until the walk-out;
        // the stadium's chunks are all within view distance of there. Their own game moves the camera.
        Vec3 c = Vec3.atBottomCenterOf(slot.center());
        ArenaManager.bringInAt(p, c.add(0, -12, 0), slot.trainerYaw(side), GameType.SPECTATOR);
        if (opponent != null) {
            FaceForward.release(opponent);
            opponent.setInvisible(true);
            opponent.setNoGravity(true);
            Vec3 t = tunnelStart(slot, 1 - side);
            opponent.teleportTo(t.x, t.y, t.z);
            FaceForward.faceOnce(opponent, yawToField(1 - side));
        }
        JsonObject j = new JsonObject();
        j.addProperty("mode", mode.name());
        j.addProperty("cx", slot.center().getX());
        j.addProperty("cy", slot.center().getY());
        j.addProperty("cz", slot.center().getZ());
        j.addProperty("side", side);
        j.addProperty("seed", (int) (System.nanoTime() ^ p.getUUID().hashCode()));
        ServerPlayNetworking.send(p, new NexusPayloads.StadiumStart(j.toString()));
    }

    /** Ends {@code player}'s show without starting anything (the battle was called off). */
    public static void cancel(UUID player) {
        StadiumShow s = RUNNING.remove(player);
        if (s != null) s.done = true;
    }

    public static boolean isRunning(UUID player) {
        return RUNNING.containsKey(player);
    }

    // ---------------------------------------------------------------- geometry

    /** Where side {@code side}'s walk-out starts, inside its tunnel. */
    public static Vec3 tunnelStart(ArenaManager.Slot slot, int side) {
        return StadiumTemplate.world(Vec3.atLowerCornerOf(slot.center()), side == 0 ? StadiumTemplate.TUNNEL_START_X0 : StadiumTemplate.TUNNEL_START_X1,
                StadiumTemplate.CY + 1, StadiumTemplate.TUNNEL_Z);
    }

    public static Vec3 tunnelExit(ArenaManager.Slot slot, int side) {
        return StadiumTemplate.world(Vec3.atLowerCornerOf(slot.center()), side == 0 ? StadiumTemplate.TUNNEL_EXIT_X0 : StadiumTemplate.TUNNEL_EXIT_X1,
                StadiumTemplate.CY + 1, StadiumTemplate.TUNNEL_Z);
    }

    /** Facing out of the tunnel toward the field: side 0 walks +x (yaw -90), side 1 walks -x (yaw 90). */
    static float yawToField(int side) {
        return side == 0 ? -90f : 90f;
    }

    // ---------------------------------------------------------------- per tick

    private double seconds() {
        return (server.getTickCount() - startTick) / 20.0;
    }

    private void tick() {
        if (done) return;
        ServerPlayer p = server.getPlayerList().getPlayer(player);
        if (p == null) {
            finish(false);
            return;
        }
        double t = seconds();
        ServerLevel level = ArenaManager.level(server);
        try {
            if (StadiumTimeline.builds(mode)) build(level, t);
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] stadium construction failed, finishing it at once: {}", e.toString());
            finish(true);
            return;
        }
        double entrance = StadiumTimeline.start(mode, Segment.ENTRANCE);
        if (!walking && t >= entrance) beginWalk(p);
        if (walking) {
            double walkT = (server.getTickCount() - entranceTick) / 20.0;
            walkOpponent(walkT);
            Vec3 pad = slot.trainerPos(side);
            double dx = p.getX() - pad.x, dz = p.getZ() - pad.z;
            if (dx * dx + dz * dz < ARRIVE_DIST * ARRIVE_DIST) arrived = true;
            // The opponent reaches their spot too before anything starts (they set off at the same moment).
            if ((arrived && walkT > 2.0 && walkT >= opponentWalkSeconds()) || walkT > StadiumTimeline.WALK_TIMEOUT) finish(false);
        }
        if (server.getTickCount() - startTick > MAX_TICKS) finish(true);
    }

    /** Each stage's blocks go in across its window, in the template's build order. */
    private void build(ServerLevel level, double t) {
        StadiumTemplate tpl = StadiumTemplate.get();
        for (Stage st : Stage.values()) {
            if (st == Stage.SITE) continue;
            double[] w = StadiumTimeline.buildWindow(mode, st);
            int len = tpl.stage(st).length;
            if (placed[st.ordinal()] >= len || t < w[0]) continue;
            double f = Math.min(1, (t - w[0]) / Math.max(0.05, w[1] - w[0]));
            int to = (int) Math.ceil(f * len);
            StadiumBuilder.place(level, slot.center(), tpl, st, placed[st.ordinal()], to);
            placed[st.ordinal()] = to;
        }
    }

    private void beginWalk(ServerPlayer p) {
        walking = true;
        entranceTick = server.getTickCount();
        if (StadiumTimeline.builds(mode)) StadiumBuilder.buildAll(ArenaManager.level(server), slot.center()); // anything left
        Vec3 start = tunnelStart(slot, side);
        ArenaManager.bringInAt(p, start, yawToField(side), GameType.ADVENTURE);
        if (opponent != null) opponent.setInvisible(false);
    }

    private double opponentWalkSeconds() {
        if (opponent == null) return 0;
        int s = 1 - side;
        Vec3 a = tunnelStart(slot, s), b = tunnelExit(slot, s), c = slot.trainerPos(s);
        return StadiumTimeline.WALK_DELAY + 0.4 + a.distanceTo(b) / StadiumTimeline.TUNNEL_SPEED + b.distanceTo(c) / StadiumTimeline.FIELD_SPEED;
    }

    /** The stand-in walks its own tunnel and the field at the player's pace, then turns to face them. */
    private void walkOpponent(double walkT) {
        if (opponent == null || opponent.isRemoved()) return;
        int s = 1 - side;
        Vec3 a = tunnelStart(slot, s), b = tunnelExit(slot, s), c = slot.trainerPos(s);
        double t = Math.max(0, walkT - StadiumTimeline.WALK_DELAY - 0.4);
        double d1 = a.distanceTo(b), d2 = b.distanceTo(c);
        double t1 = d1 / StadiumTimeline.TUNNEL_SPEED, t2 = d2 / StadiumTimeline.FIELD_SPEED;
        Vec3 pos;
        Vec3 dir;
        if (t < t1) {
            pos = a.lerp(b, t / t1);
            dir = b.subtract(a);
        } else if (t < t1 + t2) {
            pos = b.lerp(c, (t - t1) / t2);
            dir = c.subtract(b);
        } else {
            pos = c;
            dir = null;
        }
        opponent.teleportTo(pos.x, pos.y, pos.z);
        float yaw = dir == null ? slot.trainerYaw(s) : (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
        FaceForward.faceOnce(opponent, yaw);
    }

    /** Everything in place (the rest of the stadium, the player on their spot, the opponent on theirs), then the battle. */
    private void finish(boolean skipped) {
        if (done) return;
        done = true;
        RUNNING.remove(player, this);
        ServerPlayer p = server.getPlayerList().getPlayer(player);
        try {
            if (StadiumTimeline.builds(mode)) StadiumBuilder.buildAll(ArenaManager.level(server), slot.center());
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] finishing the stadium failed: {}", e.toString());
        }
        if (p != null) ArenaManager.bringIn(p, slot, side);
        if (opponent != null && !opponent.isRemoved()) {
            opponent.setInvisible(false);
            opponent.setNoGravity(false);
            Vec3 c = slot.trainerPos(1 - side);
            opponent.teleportTo(c.x, c.y, c.z);
            FaceForward.hold(opponent, slot.trainerYaw(1 - side));
        }
        if (skipped && p != null) BattleNexusMod.LOG.debug("[Battle Nexus] stadium show skipped for {}", p.getGameProfile().getName());
        onReady.run();
    }

    /** For tests: the stages placed so far on a running show. */
    static List<Integer> progress(UUID player) {
        StadiumShow s = RUNNING.get(player);
        List<Integer> out = new ArrayList<>();
        if (s != null) for (int n : s.placed) out.add(n);
        return out;
    }

    static BlockPos centerOf(UUID player) {
        StadiumShow s = RUNNING.get(player);
        return s == null ? null : s.slot.center();
    }
}

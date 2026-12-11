package com.battlenexus.fabric.client.stadium;

import com.battlenexus.fabric.arena.ArenaManager;
import com.battlenexus.fabric.arena.StadiumTemplate;
import com.battlenexus.fabric.arena.StadiumTimeline;
import com.battlenexus.fabric.arena.StadiumTimeline.Mode;
import com.battlenexus.fabric.arena.StadiumTimeline.Segment;
import com.battlenexus.fabric.client.cine.BattleCamera;
import com.battlenexus.fabric.client.cine.BattleScene;
import com.battlenexus.fabric.net.NexusPayloads;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.Input;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * The client half of the stadium show: the shot list (construction montage, crowd, walk-out), the scripted
 * walk out of the player's own tunnel (real movement: the input is steered, nothing is teleported), and the
 * hand-off into {@link BattleCamera} once the battle starts (a 1.6 s blend from the last shot, no snap).
 * Started by the server's StadiumStart message; the server places the blocks on the same timeline.
 */
public final class StadiumClient {
    private StadiumClient() {}

    private static boolean active;
    private static Mode mode = Mode.OFF;
    private static BlockPos center;
    private static Vec3 c;
    private static int side;
    private static long seed;
    private static double t0;
    private static double walkStart = -1, handoffStart = -1, notInArenaSince = -1;
    private static boolean arrivedSent, battleSeen;
    private static Pose lastPose;
    private static double[] handoffFrom;

    static final double HANDOFF = 1.6;
    private static final double MAX_SECONDS = 160;

    record Pose(Vec3 pos, Vec3 look) { }

    static double now() {
        return System.nanoTime() / 1e9;
    }

    // ---------------------------------------------------------------- lifecycle

    public static void start(String json) {
        try {
            JsonObject j = JsonParser.parseString(json).getAsJsonObject();
            mode = Mode.parse(j.get("mode").getAsString());
            center = new BlockPos(j.get("cx").getAsInt(), j.get("cy").getAsInt(), j.get("cz").getAsInt());
            side = j.get("side").getAsInt();
            seed = j.has("seed") ? j.get("seed").getAsLong() : 1;
        } catch (RuntimeException e) {
            return;
        }
        if (mode == Mode.OFF) return;
        c = new Vec3(center.getX() + 0.5, center.getY() + 1, center.getZ() + 0.5);
        t0 = now();
        walkStart = -1;
        handoffStart = -1;
        notInArenaSince = -1;
        arrivedSent = false;
        battleSeen = false;
        lastPose = null;
        handoffFrom = null;
        active = true;
        StadiumShots.reset();
        StadiumCast.begin(center, side, mode, seed);
        StadiumHud.begin();
    }

    /** The show's camera is in charge (including the hand-off blend). */
    public static boolean directing() {
        return active;
    }

    public static boolean running() {
        return active && handoffStart < 0;
    }

    static double t() {
        return now() - t0;
    }

    static Mode mode() { return mode; }
    static int side() { return side; }
    static Vec3 center() { return c; }
    static BlockPos centerBlock() { return center; }

    static double walkT() {
        return walkStart < 0 ? -1 : now() - walkStart;
    }

    /** Ends the show now (the server puts everything in place and starts the battle). */
    public static void skip() {
        if (!running()) return;
        if (ClientPlayNetworking.canSend(NexusPayloads.StadiumSignal.TYPE)) ClientPlayNetworking.send(new NexusPayloads.StadiumSignal("skip"));
        StadiumCast.skipToEnd();
        end();
    }

    private static void end() {
        active = false;
        walkStart = -1;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.setSprinting(false);
    }

    public static void reset() {
        end();
        StadiumCast.clear();
    }

    /** End of every client tick. */
    public static void tick() {
        StadiumCast.tick();
        if (!active) return;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) {
            reset();
            return;
        }
        boolean inArena = mc.level.dimension().equals(ArenaManager.ARENA);
        if (!inArena) {
            if (notInArenaSince < 0) notInArenaSince = now();
            if (now() - notInArenaSince > 4) { reset(); return; }
        } else notInArenaSince = -1;
        if (t() > MAX_SECONDS) { end(); return; }

        double entrance = StadiumTimeline.start(mode, Segment.ENTRANCE);
        if (walkStart < 0 && t() >= entrance - 0.5 && !p.isSpectator() && inArena && near(p.position(), tunnelStart(), 6)) walkStart = now();

        if (BattleScene.inBattle()) battleSeen = true;
        if (battleSeen && handoffStart < 0) {
            handoffStart = now();
            walkStart = -1;
            p.setSprinting(false);
        }
        if (handoffStart >= 0 && now() - handoffStart > HANDOFF) end();
    }

    private static boolean near(Vec3 a, Vec3 b, double r) {
        return a.distanceToSqr(b) < r * r;
    }

    // ---------------------------------------------------------------- geometry

    /** Unit vector out of the player's tunnel toward the field. */
    static Vec3 dir() {
        return new Vec3(side == 0 ? 1 : -1, 0, 0);
    }

    static Vec3 tunnelStart() {
        return StadiumTemplate.world(Vec3.atLowerCornerOf(center), side == 0 ? StadiumTemplate.TUNNEL_START_X0 : StadiumTemplate.TUNNEL_START_X1,
                StadiumTemplate.CY + 1, StadiumTemplate.TUNNEL_Z);
    }

    static Vec3 tunnelExit() {
        return StadiumTemplate.world(Vec3.atLowerCornerOf(center), side == 0 ? StadiumTemplate.TUNNEL_EXIT_X0 : StadiumTemplate.TUNNEL_EXIT_X1,
                StadiumTemplate.CY + 1, StadiumTemplate.TUNNEL_Z);
    }

    /** Same as ArenaManager.Slot.trainerPos for this side. */
    static Vec3 pad() {
        int dx = side == 0 ? -9 : 9;
        return new Vec3(center.getX() + dx + 0.5, center.getY() + 1, center.getZ() + 0.5);
    }

    // ---------------------------------------------------------------- the walk-out (from KeyboardInput.tick)

    /** Steers the player's input during the show: still until the walk-out, then out of the tunnel and onto their spot. */
    public static void steer(Input in) {
        if (!running()) return;
        in.up = in.down = in.left = in.right = in.jumping = in.shiftKeyDown = false;
        in.forwardImpulse = 0;
        in.leftImpulse = 0;
        LocalPlayer p = Minecraft.getInstance().player;
        double wt = walkT();
        if (p == null || wt < StadiumTimeline.WALK_DELAY || arrivedSent) return;
        Vec3 pos = p.position(), exit = tunnelExit(), pad = pad(), d = dir();
        boolean inTunnel = pos.subtract(exit).dot(d) < 0;
        Vec3 target = inTunnel ? new Vec3(exit.x + d.x * 2, pos.y, exit.z) : pad;
        double dx = target.x - pos.x, dz = target.z - pos.z;
        double distPad = Math.hypot(pad.x - pos.x, pad.z - pos.z);
        if (!inTunnel && distPad < 0.35) {
            arrivedSent = true;
            p.setSprinting(false);
            float yaw = side == 0 ? -90f : 90f;
            p.setYRot(yaw);
            p.setYHeadRot(yaw);
            if (ClientPlayNetworking.canSend(NexusPayloads.StadiumSignal.TYPE)) ClientPlayNetworking.send(new NexusPayloads.StadiumSignal("arrived"));
            return;
        }
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float cur = p.getYRot();
        float diff = net.minecraft.util.Mth.wrapDegrees(yaw - cur);
        p.setYRot(cur + Math.max(-12f, Math.min(12f, diff)));
        p.setXRot(0f);
        in.up = true;
        in.forwardImpulse = inTunnel ? 1f : distPad < 2.0 ? (float) Math.max(0.3, distPad / 2.0) : 1f;
        p.setSprinting(!inTunnel && distPad > 3.0);
    }

    // ---------------------------------------------------------------- camera (every frame, from CameraMixin)

    /** {x, y, z, yaw, pitch}, or null when the show isn't directing. */
    public static double[] frame(float partial) {
        if (!active) return null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return null;
        if (handoffStart >= 0) {
            if (handoffFrom == null) handoffFrom = lastPose == null ? null : toFrame(lastPose);
            double[] to = BattleCamera.frame();
            if (to == null || handoffFrom == null) return to;
            double e = smootherstep((now() - handoffStart) / HANDOFF);
            return new double[]{lerp(handoffFrom[0], to[0], e), lerp(handoffFrom[1], to[1], e), lerp(handoffFrom[2], to[2], e),
                    handoffFrom[3] + net.minecraft.util.Mth.wrapDegrees((float) (to[3] - handoffFrom[3])) * e,
                    lerp(handoffFrom[4], to[4], e)};
        }
        Pose pose = StadiumShots.pose(t(), walkT(), mc.player.getPosition(partial));
        if (pose == null) return null;
        lastPose = pose;
        return toFrame(pose);
    }

    static double[] toFrame(Pose p) {
        Vec3 d = p.look().subtract(p.pos());
        double yaw = Math.toDegrees(Math.atan2(-d.x, d.z));
        double pitch = -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
        return new double[]{p.pos().x, p.pos().y, p.pos().z, yaw, pitch};
    }

    static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    static double smootherstep(double x) {
        x = Math.max(0, Math.min(1, x));
        return x * x * x * (x * (x * 6 - 15) + 10);
    }
}

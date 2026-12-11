package com.battlenexus.fabric.client.cine;

import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The director camera (docs/BATTLE_CINEMATICS.md, part 1): calm framing while choosing, a quick sequence of
 * shots when something happens, cuts and arc blends between them, springs against jitter, earned shake.
 * Evaluated every frame from {@code CameraMixin}; events come from {@link BattleScene}.
 */
public final class BattleCamera {
    private BattleCamera() {}

    private static boolean toggledOff;

    /** The camera is directing right now. */
    public static boolean active() {
        return !toggledOff && CineSettings.get().battleCamera && BattleScene.inBattle();
    }

    public static void toggle() {
        toggledOff = !toggledOff;
    }

    // ---------------------------------------------------------------- shots

    private enum Type { ESTABLISH, SHOULDER, TWO_SHOT, HERO, REVERSE, IMPACT, FAINT, SEND_OUT }

    private record Pose(Vec3 pos, Vec3 look) { }

    /** A shot: what it frames ({@code mine} = my side's subject), and when it started. */
    private record Shot(Type type, boolean mine, double start) { }

    private static Shot shot, previous;
    private static double blendStart, blendLen, lastCut = -10;
    private static double shakeStart = -10, shakeAmp;
    private static double pendingImpactAt = -1;
    private static boolean pendingImpactMine;
    private static int calmIndex;
    private static final double START = System.nanoTime() / 1e9;

    private static double now() {
        return System.nanoTime() / 1e9 - START;
    }

    // ---------------------------------------------------------------- smoothed subjects

    private static final Map<Integer, Vec3> SMOOTH = new HashMap<>();
    private static double lastFrame = -1;
    private static Vec3 smoothLook;

    /** A subject's position through a critically damped follow (half-life 0.12 s): idle bobbing doesn't shake the camera. */
    private static Vec3 follow(Entity e, double dt) {
        Vec3 target = e.position();
        Vec3 cur = SMOOTH.get(e.getId());
        if (cur == null || cur.distanceToSqr(target) > 64) cur = target;
        double k = 1 - Math.exp(-dt * Math.log(2) / 0.12);
        cur = cur.add(target.subtract(cur).scale(k));
        SMOOTH.put(e.getId(), cur);
        return cur;
    }

    private static double height(Entity e) {
        return e == null ? 1.8 : Math.max(0.4, Math.min(8, e.getBbHeight()));
    }

    // ---------------------------------------------------------------- director (per frame)

    /** Camera pose for this frame: {x, y, z, yaw, pitch}, or null when not directing. */
    public static double[] frame() {
        if (!active()) {
            shot = null;
            SMOOTH.clear();
            smoothLook = null;
            return null;
        }
        double t = now();
        double dt = lastFrame < 0 ? 0.016 : Math.min(0.1, Math.max(0.0005, t - lastFrame));
        lastFrame = t;

        if (shot == null) {
            shot = new Shot(Type.ESTABLISH, true, t);
            previous = null;
            calmIndex = 0;
        }
        for (BattleScene.Event e; (e = BattleScene.poll()) != null; ) onEvent(e, t);
        if (pendingImpactAt >= 0 && t >= pendingImpactAt) {
            pendingImpactAt = -1;
            cutOrBlend(new Shot(Type.IMPACT, pendingImpactMine, t), t, 0.25);
        }
        // Back to calm after an action shot has held long enough; calm shots rotate every ~7 s.
        double held = t - shot.start();
        boolean calm = shot.type() == Type.ESTABLISH || shot.type() == Type.SHOULDER || shot.type() == Type.TWO_SHOT;
        if (!calm && pendingImpactAt < 0 && held > holdFor(shot.type())) {
            blendTo(new Shot(Type.SHOULDER, true, t), t, 1.2);
        } else if (calm && held > (shot.type() == Type.ESTABLISH ? 5.0 : 7.5)) {
            Type[] cycle = {Type.SHOULDER, Type.TWO_SHOT, Type.SHOULDER, Type.ESTABLISH};
            calmIndex = (calmIndex + 1) % cycle.length;
            blendTo(new Shot(cycle[calmIndex], true, t), t, 1.6);
        }

        Pose p = evaluate(shot, t, dt);
        if (previous != null && t - blendStart < blendLen) {
            Pose from = evaluate(previous, t, 0);
            double e = smootherstep((t - blendStart) / blendLen);
            p = arcBlend(from, p, e);
        }
        if (smoothLook == null || smoothLook.distanceToSqr(p.look()) > 400) smoothLook = p.look();
        double k = 1 - Math.exp(-dt * Math.log(2) / 0.06);
        smoothLook = smoothLook.add(p.look().subtract(smoothLook).scale(k));

        Vec3 pos = clamp(p.pos());
        Vec3 d = smoothLook.subtract(pos);
        double yaw = Math.toDegrees(Math.atan2(-d.x, d.z));
        double pitch = -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
        // Earned shake: smooth, decaying, only after a hit.
        double since = t - shakeStart;
        if (since < 0.35 && shakeAmp > 0) {
            double a = shakeAmp * Math.exp(-since * 9);
            yaw += a * Math.sin(t * 37.0);
            pitch += a * Math.sin(t * 29.0 + 1.3);
        }
        return new double[]{pos.x, pos.y, pos.z, yaw, pitch};
    }

    private static double holdFor(Type type) {
        return switch (type) {
            case FAINT -> 2.6;
            case SEND_OUT -> 2.2;
            case HERO, REVERSE -> 2.5;
            case IMPACT -> 1.3;
            default -> 4.0;
        };
    }

    private static void onEvent(BattleScene.Event e, double t) {
        switch (e.kind()) {
            case CHOOSE -> {
                Type ty = shot.type();
                if (ty != Type.SHOULDER && ty != Type.TWO_SHOT && ty != Type.ESTABLISH && t - shot.start() > 1.0) {
                    blendTo(new Shot(Type.SHOULDER, true, t), t, 1.2);
                }
            }
            case ATTACK -> {
                // Mine: a hero shot of my Pokémon. Theirs: alternate the reverse shoulder and a hero shot of theirs.
                Type ty = e.mine() ? Type.HERO : ((int) t % 2 == 0 ? Type.REVERSE : Type.HERO);
                cutOrBlend(new Shot(ty, e.mine(), t), t, 0.35);
            }
            case HIT -> {
                shakeAmp = Math.min(1.2, 0.35 + e.amount() * 2.0) * CineSettings.get().shake;
                boolean attackShot = shot.type() == Type.HERO || shot.type() == Type.REVERSE;
                double wait = attackShot ? Math.max(0, 0.6 - (t - shot.start())) : 0;
                pendingImpactMine = e.mine();
                pendingImpactAt = t + wait;
                shakeStart = t + wait;
            }
            case FAINT -> {
                pendingImpactAt = -1;
                blendTo(new Shot(Type.FAINT, e.mine(), t), t, 0.6);
            }
            case SEND_OUT -> cutOrBlend(new Shot(Type.SEND_OUT, e.mine(), t), t, 0.4);
        }
    }

    /** A cut, unless the last cut was under 0.8 s ago: then a quick blend (no strobing). */
    private static void cutOrBlend(Shot next, double t, double blend) {
        if (t - lastCut >= 0.8) {
            previous = null;
            shot = next;
            lastCut = t;
            smoothLook = null;
        } else {
            blendTo(next, t, blend);
        }
    }

    private static void blendTo(Shot next, double t, double len) {
        previous = shot;
        shot = next;
        blendStart = t;
        blendLen = len;
    }

    // ---------------------------------------------------------------- shot geometry

    private static Pose evaluate(Shot s, double t, double dt) {
        BattleScene.Field f = BattleScene.field();
        Vec3 up = new Vec3(0, 1, 0);
        Vec3 n = new Vec3(0, 0, 1); // my side of the line of action
        List<PokemonEntity> mineList = BattleScene.pokemon(true), theirList = BattleScene.pokemon(false);
        Entity me = Minecraft.getInstance().player;
        LivingEntity them = BattleScene.opponent();
        Entity myMon = mineList.isEmpty() ? null : mineList.get(0);
        Entity theirMon = theirList.isEmpty() ? null : theirList.get(0);
        Vec3 myPos = myMon != null ? follow(myMon, dt) : f.myPad().add(f.toThem().scale(3));
        Vec3 theirPos = theirMon != null ? follow(theirMon, dt) : f.theirPad().subtract(f.toThem().scale(3));
        double hm = height(myMon), ht = height(theirMon);
        double el = t - s.start();

        switch (s.type()) {
            case SHOULDER, REVERSE -> {
                boolean fromMine = s.type() == Type.SHOULDER;
                Vec3 a = fromMine ? myPos : theirPos, b = fromMine ? theirPos : myPos;
                double ha = fromMine ? hm : ht, hb = fromMine ? ht : hm;
                if ((fromMine ? myMon : theirMon) == null) return establish(f, t);
                Vec3 dir = b.subtract(a).normalize();
                double back = (2.2 + ha * 1.6) * (1 - 0.15 * smootherstep(Math.min(1, el / 4)));
                Vec3 pos = a.subtract(dir.scale(back)).add(n.scale(1.2 + ha * 0.6)).add(up.scale(0.9 + ha * 0.5));
                Vec3 look = lerp(a.add(up.scale(ha * 0.6)), b.add(up.scale(hb * 0.5)), 0.7);
                return new Pose(pos, look);
            }
            case TWO_SHOT -> {
                if (myMon == null && theirMon == null) return establish(f, t);
                Vec3 mid = lerp(myPos, theirPos, 0.5);
                double dist = myPos.distanceTo(theirPos);
                double crane = Math.min(1.5, el * 0.25);
                Vec3 pos = mid.add(n.scale(dist * 0.75 + 4 + Math.max(hm, ht))).add(up.scale(2 + crane)).subtract(f.toThem().scale(1.5));
                return new Pose(pos, mid.add(up.scale(1 + Math.max(hm, ht) * 0.3)));
            }
            case HERO -> {
                Entity subj = s.mine() ? myMon : theirMon;
                if (subj == null) return establish(f, t);
                Vec3 sp = s.mine() ? myPos : theirPos, tp = s.mine() ? theirPos : myPos;
                double h = s.mine() ? hm : ht;
                Vec3 fwd = tp.subtract(sp).normalize();
                double arc = Math.toRadians((s.mine() ? 28 : -28) + (s.mine() ? 10 : -10) * smootherstep(Math.min(1, el / 2.5)));
                Vec3 side = rotate(fwd, arc);
                // Keep to my side of the line.
                if (side.z < 0) side = new Vec3(side.x, 0, -side.z);
                Vec3 pos = sp.add(side.scale(1.8 + h * 1.8)).add(up.scale(0.35 * h + 0.2));
                return new Pose(pos, sp.add(up.scale(h * 0.55)));
            }
            case IMPACT -> {
                Entity target = s.mine() ? myMon : theirMon;
                if (target == null) return establish(f, t);
                Vec3 tp = s.mine() ? myPos : theirPos, from = s.mine() ? theirPos : myPos;
                double h = s.mine() ? hm : ht;
                Vec3 dir = from.subtract(tp).normalize();
                double push = 1 - 0.1 * smootherstep(Math.min(1, el / 0.5));
                Vec3 pos = tp.add(dir.scale((1.6 + h * 1.3) * push)).add(n.scale(1.0 + h * 0.5)).add(up.scale(0.6 + h * 0.4));
                return new Pose(pos, tp.add(up.scale(h * 0.5)));
            }
            case FAINT -> {
                Vec3 tp = s.mine() ? myPos : theirPos;
                double h = s.mine() ? hm : ht;
                double push = 1 - 0.25 * smootherstep(Math.min(1, el / 2.5));
                Vec3 pos = tp.add(n.scale((2.5 + h) * push)).add(up.scale((1.8 + h) * push)).subtract(f.toThem().scale(s.mine() ? 1 : -1));
                return new Pose(pos, tp.add(up.scale(h * 0.3)));
            }
            case SEND_OUT -> {
                Vec3 trainer = s.mine() ? me.position() : (them != null ? them.position() : f.theirPad());
                Vec3 mon = s.mine() ? myPos : theirPos;
                double h = s.mine() ? hm : ht;
                double e = smootherstep(Math.min(1, el / 2.0));
                Vec3 start = trainer.add(n.scale(1.5)).add(up.scale(1.6));
                Vec3 end = lerp(trainer, mon, 0.4).add(n.scale(2.0 + h)).add(up.scale(1.2 + h * 0.3));
                return new Pose(lerp(start, end, e), mon.add(up.scale(h * 0.5)));
            }
            default -> {
                return establish(f, t);
            }
        }
    }

    /** A slow sweep on my side of the field, 14 blocks out, 6 up. */
    private static Pose establish(BattleScene.Field f, double t) {
        double base = Math.atan2(1, 0); // +z: my side of the line
        double th = base + Math.toRadians(50) * Math.sin(t * 0.12);
        Vec3 pos = f.center().add(Math.cos(th) * 14, 6, Math.sin(th) * 14);
        return new Pose(pos, f.center().add(0, 1, 0));
    }

    // ---------------------------------------------------------------- maths

    /** Blends two poses along an arc around the look target (never through it). */
    private static Pose arcBlend(Pose a, Pose b, double e) {
        Vec3 look = lerp(a.look(), b.look(), e);
        Vec3 oa = a.pos().subtract(look), ob = b.pos().subtract(look);
        double ra = oa.length(), rb = ob.length();
        double ya = Math.atan2(oa.z, oa.x), yb = Math.atan2(ob.z, ob.x);
        double dy = Math.atan2(Math.sin(yb - ya), Math.cos(yb - ya));
        double pa = Math.asin(clamp(oa.y / Math.max(1e-6, ra))), pb = Math.asin(clamp(ob.y / Math.max(1e-6, rb)));
        double y = ya + dy * e, p = pa + (pb - pa) * e, r = ra + (rb - ra) * e;
        Vec3 off = new Vec3(Math.cos(y) * Math.cos(p) * r, Math.sin(p) * r, Math.sin(y) * Math.cos(p) * r);
        return new Pose(look.add(off), look);
    }

    private static Vec3 clamp(Vec3 v) {
        BattleScene.Field f = BattleScene.field();
        double x = Math.max(f.center().x - 22, Math.min(f.center().x + 22, v.x));
        double z = Math.max(f.center().z - 18, Math.min(f.center().z + 18, v.z));
        double y = Math.max(f.center().y + 0.4, Math.min(f.center().y + 16, v.y));
        return new Vec3(x, y, z);
    }

    private static double clamp(double v) {
        return Math.max(-1, Math.min(1, v));
    }

    private static Vec3 lerp(Vec3 a, Vec3 b, double t) {
        return a.add(b.subtract(a).scale(t));
    }

    private static Vec3 rotate(Vec3 v, double rad) {
        double c = Math.cos(rad), s = Math.sin(rad);
        return new Vec3(v.x * c - v.z * s, 0, v.x * s + v.z * c).normalize();
    }

    static double smootherstep(double x) {
        x = Math.max(0, Math.min(1, x));
        return x * x * x * (x * (x * 6 - 15) + 10);
    }
}

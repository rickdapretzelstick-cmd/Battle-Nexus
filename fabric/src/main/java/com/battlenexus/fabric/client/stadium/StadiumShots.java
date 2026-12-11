package com.battlenexus.fabric.client.stadium;

import com.battlenexus.fabric.arena.StadiumTimeline;
import com.battlenexus.fabric.arena.StadiumTimeline.Segment;
import com.battlenexus.fabric.client.stadium.StadiumClient.Pose;
import net.minecraft.world.phys.Vec3;

/**
 * The shots of the stadium show. The build is a time-lapse of jump cuts (a new angle every 1.25 s, or
 * 1.5 s in the extended show): wide views of the bowl going up and close-ups on a builder at work where
 * their blocks are appearing. Every montage change is a plain cut. The walk-out moves on smooth paths and
 * blends (smootherstep arcs) from one framing to the next.
 * Offsets are relative to the field centre {@code c}: x along the field (red end negative), z across it.
 */
final class StadiumShots {
    private StadiumShots() {}

    private static int shotId = -1, prevId = -1;
    private static double blendStart = -10;
    private static final double BLEND = 0.9;

    static Pose pose(double t, double walkT, Vec3 player) {
        Vec3 c = StadiumClient.center();
        int id;
        Pose p;
        if (walkT >= 0) {
            // Walk-out shots only ever move forward (tunnel, behind, side, reveal, hero): no flicker at the edges.
            lastWalkShot = Math.max(lastWalkShot, entranceShot(walkT, player));
            id = 100 + lastWalkShot;
            p = entrance(id - 100, walkT, player, c);
        } else {
            Segment seg = StadiumTimeline.at(StadiumClient.mode(), t);
            double u = t - StadiumTimeline.start(StadiumClient.mode(), seg);
            if (isBuild(seg)) {
                double len = shotLength();
                double bu = t - StadiumTimeline.start(StadiumClient.mode(), Segment.FOUNDATION);
                int n = (int) Math.floor(Math.max(0, bu) / len);
                id = 1000 + n;
                p = buildShot(n, (bu - n * len) / len, t, c);
            } else {
                id = seg.ordinal() * 10 + subShot(seg, u);
                p = montage(seg, id % 10, u, c);
            }
        }
        double now = StadiumClient.now();
        if (id != shotId) {
            // Montage changes are plain cuts (jumps in time); walk-out shots blend, as do the sub-shots of one segment.
            boolean bothWalk = id >= 100 && id < 1000 && shotId >= 100 && shotId < 1000;
            boolean sameSegment = id < 100 && shotId >= 0 && shotId < 100 && id / 10 == shotId / 10;
            boolean cut = !(bothWalk || sameSegment);
            if (cut) {
                cuts++;
                cutThisFrame = true;
            }
            prevId = cut ? -1 : shotId;
            shotId = id;
            blendStart = now;
            prevWalkT = walkT;
        }
        if (prevId >= 0 && now - blendStart < BLEND) {
            Pose from = prevId >= 100 ? entrance(prevId - 100, walkT, player, c)
                    : montage(Segment.values()[prevId / 10], prevId % 10, t - StadiumTimeline.start(StadiumClient.mode(), Segment.values()[prevId / 10]), c);
            double e = StadiumClient.smootherstep((now - blendStart) / BLEND);
            p = arc(from, p, e);
        }
        boolean cutNow = cutThisFrame;
        cutThisFrame = false;
        return finish(p, cutNow, walkT >= 0);
    }

    private static boolean cutThisFrame;

    private static double prevWalkT;
    private static int lockN = -1;
    private static Vec3[] lockFrame;

    /** {camera, look, drift direction} for close-up shot {@code n} starting at {@code t0}, or null (no builder). */
    private static Vec3[] closeUpFrame(int n, double t0, Vec3 c) {
        int b = (n / 2 + n % 3) % com.battlenexus.fabric.arena.StadiumTemplate.SECTIONS;
        double len = shotLength();
        Vec3 a0 = StadiumCast.builderAim(b, t0 + 0.1), a1 = StadiumCast.builderAim(b, t0 + len - 0.1);
        if (a0 == null || a1 == null) return null;
        Vec3 mid = a0.lerp(a1, 0.5);
        double spread = a0.distanceTo(a1);
        Vec3 in = new Vec3(c.x - mid.x, 0, c.z - mid.z);
        in = in.lengthSqr() < 1 ? new Vec3(1, 0, 0) : in.normalize();
        Vec3 side = new Vec3(-in.z, 0, in.x);
        double back = Math.min(40, 8 + spread * 0.9);
        Vec3 cam = mid.add(in.scale(back)).add(side.scale(2.0)).add(0, 3.0 + spread * 0.25, 0);
        return new Vec3[]{cam, mid.add(0, 1.0, 0), side};
    }
    private static int cuts;

    /** How many cuts so far (the cast moves the builders on at each one). */
    static int cuts() {
        return cuts;
    }

    private static boolean isBuild(Segment seg) {
        return seg == Segment.FOUNDATION || seg == Segment.STRUCTURE || seg == Segment.SEATING || seg == Segment.ROOF;
    }

    private static double shotLength() {
        return StadiumClient.mode() == StadiumTimeline.Mode.BUILD ? 2.0 : 2.25;
    }

    /**
     * Build shot {@code n} (0..1 through it as {@code s}): wide, close on a builder, low from the field,
     * close on another builder, round again from a new side each time. Each drifts a little.
     */
    private static Pose buildShot(int n, double s, double t, Vec3 c) {
        double a = 0.7 + n * 1.9;
        switch (n % 4) {
            case 1, 3 -> {
                // Framed once for the whole shot, around where the builder goes during it (they move fast,
                // the camera doesn't): only a slow drift while they work inside the frame.
                if (lockN != n) {
                    lockN = n;
                    lockFrame = closeUpFrame(n, t - s * shotLength(), c);
                }
                if (lockFrame != null) {
                    Vec3 drift = lockFrame[2].scale(0.8 * s);
                    return new Pose(lockFrame[0].add(drift), lockFrame[1].add(drift.scale(0.5)));
                }
                return new Pose(at(c, Math.cos(a) * 52, 30, Math.sin(a) * 40), c);
            }
            case 2 -> {
                return new Pose(at(c, Math.cos(a) * 18, 2.2 + s, Math.sin(a) * 14),
                        at(c, Math.cos(a + Math.PI) * 62, 12 + 4 * s, Math.sin(a + Math.PI) * 46));
            }
            default -> {
                double d = a + 0.12 * s;
                return new Pose(at(c, Math.cos(d) * 56, 36 - 2 * s, Math.sin(d) * 44), at(c, 0, 2, 0));
            }
        }
    }

    static void reset() {
        shotId = -1;
        prevId = -1;
        exitAt = -1;
        lockN = -1;
        lockFrame = null;
        lastWalkShot = -1;
        smPos = null;
        smLook = null;
        lastFrameAt = -1;
    }

    // ---------------------------------------------------------------- final smoothing and safety

    private static Vec3 smPos, smLook;
    private static double lastFrameAt = -1;
    private static int lastWalkShot = -1;

    /**
     * The last step of every frame: the camera is kept out of solid blocks, then follows the shot through a
     * quick critically damped smoother (so nothing small ever jitters), reset at each deliberate cut.
     */
    private static Pose finish(Pose p, boolean cutNow, boolean walking) {
        p = new Pose(outOfBlocks(p.pos(), p.look()), p.look());
        double now = StadiumClient.now();
        double dt = lastFrameAt < 0 ? 0.016 : Math.max(0.0005, Math.min(0.1, now - lastFrameAt));
        lastFrameAt = now;
        if (cutNow || smPos == null || smPos.distanceToSqr(p.pos()) > 60 * 60) {
            smPos = p.pos();
            smLook = p.look();
            return p;
        }
        double hlPos = walking ? 0.14 : 0.07, hlLook = walking ? 0.10 : 0.05;
        smPos = smPos.add(p.pos().subtract(smPos).scale(1 - Math.exp(-dt * Math.log(2) / hlPos)));
        smLook = smLook.add(p.look().subtract(smLook).scale(1 - Math.exp(-dt * Math.log(2) / hlLook)));
        return new Pose(smPos, smLook);
    }

    /** Inside a solid block (the stadium going up around it): moved toward what it looks at until it's clear. */
    private static Vec3 outOfBlocks(Vec3 pos, Vec3 look) {
        var lv = net.minecraft.client.Minecraft.getInstance().level;
        if (lv == null) return pos;
        Vec3 step = look.subtract(pos);
        double len = step.length();
        if (len < 0.01) return pos;
        step = step.scale(0.25 / len);
        Vec3 at = pos;
        for (int i = 0; i < 160 && solid(lv, at); i++) at = at.add(step);
        return at;
    }

    private static boolean solid(net.minecraft.client.multiplayer.ClientLevel lv, Vec3 v) {
        net.minecraft.core.BlockPos bp = net.minecraft.core.BlockPos.containing(v);
        return !lv.getBlockState(bp).getCollisionShape(lv, bp).isEmpty();
    }

    /** Blend along an arc: positions ease and lift a little in the middle, the look point eases. */
    private static Pose arc(Pose a, Pose b, double e) {
        Vec3 pos = a.pos().lerp(b.pos(), e);
        double lift = Math.sin(e * Math.PI) * Math.min(3, a.pos().distanceTo(b.pos()) * 0.15);
        return new Pose(pos.add(0, lift, 0), a.look().lerp(b.look(), e));
    }

    private static Vec3 at(Vec3 c, double x, double y, double z) {
        return c.add(x, y, z);
    }

    private static double ease(double x) {
        return StadiumClient.smootherstep(x);
    }

    // ---------------------------------------------------------------- the montage

    private static int subShot(Segment seg, double u) {
        return switch (seg) {
            case ARRIVAL -> u < 3.2 ? 0 : u < 5.2 ? 1 : 2;
            case FINALE -> StadiumClient.mode() == StadiumTimeline.Mode.BUILD || u >= 2.6 ? 1 : 0;
            default -> 0;
        };
    }

    private static Pose montage(Segment seg, int sub, double u, Vec3 c) {
        double len = 4.5;
        double f = Math.max(0, Math.min(1, u / len));
        Vec3 foreman = StadiumCast.foreman();
        if (foreman == null) foreman = at(c, -20, 0, 0);
        switch (seg) {
            case ARRIVAL -> {
                if (sub == 0) {
                    double g = ease(u / 3.2);
                    return new Pose(at(c, -58 + 10 * g, 24 - 6 * g, -46 + 8 * g), at(c, -30 + 8 * g, 0, 0));
                }
                if (sub == 1) {
                    double g = ease((u - 3.2) / 2.0);
                    Vec3 eye = foreman.add(0, 1.5, 0);
                    return new Pose(foreman.add(3.6 - g * 0.8, 1.7, 2.6 - g * 0.6), eye);
                }
                Vec3 pointer = StadiumCast.pointer();
                if (pointer == null) pointer = foreman;
                double g = ease((u - 5.2) / 1.8);
                return new Pose(pointer.add(-3.2, 2.0 + g, 1.2), at(c, 0, 4 + 10 * g, 0));
            }
            case FOUNDATION -> {
                double a = -2.3 + 0.35 * f;
                return new Pose(at(c, Math.cos(a) * 56, 46 - 4 * f, Math.sin(a) * 44), at(c, 0, 0, 0));
            }
            case STRUCTURE -> {
                double g = ease(f);
                return new Pose(at(c, -38 + 56 * g, 3.5, -30), at(c, -66 + 40 * g, 9, 6));
            }
            case SEATING -> {
                double a = Math.PI * (0.85 + 0.55 * ease(f));
                return new Pose(at(c, 0, 6, -4), at(c, Math.cos(a) * 60, 9, Math.sin(a) * 46));
            }
            case ROOF -> {
                double g = ease(f);
                return new Pose(at(c, -30 + 14 * g, 1.8, 26 - 5 * g), at(c, -70 + 40 * g, 28, -46));
            }
            case FINALE -> {
                if (sub == 0) {
                    // The foreman (by the red tunnel) checks the blueprints against the finished stadium.
                    Vec3 fm = foreman;
                    double g = ease(u / 2.6);
                    return new Pose(fm.add(3.2 - g * 0.6, 1.8, 2.4), fm.add(0, 1.4, 0));
                }
                // The reveal: rising and pulling back over the finished bowl.
                boolean quick = StadiumClient.mode() == com.battlenexus.fabric.arena.StadiumTimeline.Mode.BUILD;
                double g = ease(quick ? u / 1.0 : (u - 2.6) / 3.2);
                return new Pose(at(c, -10 - 36 * g, 6 + 18 * g, 18 + 18 * g), at(c, 0, 2 + 6 * g, -4 - 12 * g));
            }
            case CROWD_FEW -> {
                double g = ease(u / 3.0);
                return new Pose(at(c, -22, 3, -6 + 8 * g), at(c, -66, 12, -14 + 22 * g));
            }
            case CROWD_MORE -> {
                double g = ease(u / 3.5);
                return new Pose(at(c, 24, 4, -10 + 18 * g), at(c, 70, 12, -22 + 40 * g));
            }
            case CROWD_PACKED -> {
                double a = -Math.PI / 2 - 0.5 + 0.7 * ease(u / 3.5);
                return new Pose(at(c, Math.cos(a) * 48, 22, Math.sin(a) * 38), at(c, 0, 3, 0));
            }
            default -> {
                // ENTRANCE before the walk is seen (a moment): hold the sold-out orbit's last framing.
                return montage(Segment.CROWD_PACKED, 0, 3.5, c);
            }
        }
    }

    // ---------------------------------------------------------------- the walk-out

    /** 0 tunnel intro, 1 follow from behind, 2 side angle, 3 field reveal, 4 hero. */
    private static int entranceShot(double wt, Vec3 player) {
        Vec3 d = StadiumClient.dir();
        double pastExit = player.subtract(StadiumClient.tunnelExit()).dot(d);
        double toPad = Math.hypot(StadiumClient.pad().x - player.x, StadiumClient.pad().z - player.z);
        if (wt < 2.8 && pastExit < -4) return 0;
        if (pastExit < 1) return 1;
        if (toPad < 10) return 4;
        double since = sinceExit(wt, pastExit);
        return since < 1.8 ? 2 : 3;
    }

    private static double exitAt = -1;

    private static double sinceExit(double wt, double pastExit) {
        if (pastExit < 1) {
            exitAt = -1;
            return 0;
        }
        if (exitAt < 0) exitAt = wt;
        return wt - exitAt;
    }

    private static Pose entrance(int shot, double wt, Vec3 player, Vec3 c) {
        Vec3 d = StadiumClient.dir();
        Vec3 perp = new Vec3(0, 0, StadiumClient.side() == 0 ? 1 : -1);
        Vec3 head = player.add(0, 1.55, 0);
        switch (shot) {
            case 0 -> {
                // Inside the tunnel, near its mouth, looking back at the player walking toward the light.
                Vec3 cam = StadiumClient.tunnelExit().subtract(d.scale(2.5)).add(perp.scale(1.2)).add(0, 1.3, 0);
                return new Pose(cam, head);
            }
            case 1 -> {
                return new Pose(player.subtract(d.scale(3.4)).add(perp.scale(0.7)).add(0, 2.0, 0), player.add(d.scale(7)).add(0, 1.3, 0));
            }
            case 2 -> {
                return new Pose(player.add(perp.scale(5.5)).add(d.scale(1.2)).add(0, 1.3, 0), head.subtract(0, 0.2, 0));
            }
            case 3 -> {
                double g = ease(Math.min(1, (wt - Math.max(0, exitAt)) / 4.0 - 0.45));
                Vec3 cam = player.subtract(d.scale(5.5)).add(perp.scale(2 + 6 * g)).add(0, 3 + 11 * g, 0);
                Vec3 look = player.add(d.scale(10)).lerp(c.add(d.scale(22)), g).add(0, 1.5 + 6 * g, 0);
                return new Pose(cam, look);
            }
            default -> {
                // Hero: low and in front, the crowd and the roof behind the player.
                Vec3 pad = StadiumClient.pad();
                Vec3 anchor = player.distanceToSqr(pad) < 0.5 ? pad : player;
                return new Pose(anchor.add(d.scale(4.2)).add(perp.scale(1.6)).add(0, 0.55, 0), anchor.add(0, 1.75, 0));
            }
        }
    }
}

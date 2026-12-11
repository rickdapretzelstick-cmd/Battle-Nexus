package com.battlenexus.fabric.client.stadium;

import com.battlenexus.fabric.arena.StadiumTimeline;
import com.battlenexus.fabric.arena.StadiumTimeline.Segment;
import com.battlenexus.fabric.client.stadium.StadiumClient.Pose;
import net.minecraft.world.phys.Vec3;

/**
 * The shots of the stadium show. Montage segments are time jumps: each is its own shot, and the cut
 * between them is hidden by a dip to black ({@link StadiumHud}). Within a segment and through the
 * walk-out, the camera moves on smooth paths and blends (smootherstep arcs) from one framing to the next.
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
            id = 100 + entranceShot(walkT, player);
            p = entrance(id - 100, walkT, player, c);
        } else {
            Segment seg = StadiumTimeline.at(StadiumClient.mode(), t);
            double u = t - StadiumTimeline.start(StadiumClient.mode(), seg);
            id = seg.ordinal() * 10 + subShot(seg, u);
            p = montage(seg, id % 10, u, c);
        }
        double now = StadiumClient.now();
        if (id != shotId) {
            // Montage segment changes cut (behind the dip); everything else blends.
            boolean cut = shotId < 0 || (id < 100 && shotId < 100 && id / 10 != shotId / 10) || (id >= 100 && shotId < 100);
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
        return p;
    }

    private static double prevWalkT;

    static void reset() {
        shotId = -1;
        prevId = -1;
        exitAt = -1;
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
            case FINALE -> u < 2.6 ? 0 : 1;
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
                    double g = ease(u / 2.6);
                    return new Pose(at(c, 2.5 - g, 1.9, 15.5 - g), at(c, 0, 1.3, 6.5));
                }
                double g = ease((u - 2.6) / 3.2);
                return new Pose(at(c, 1.5 - 46 * g, 1.9 + 22 * g, 14.5 + 22 * g), at(c, 0, 1.3 + 7 * g, 6.5 - 16 * g));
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

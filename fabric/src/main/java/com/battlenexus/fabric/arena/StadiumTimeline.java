package com.battlenexus.fabric.arena;

/**
 * When each part of the stadium show happens, in seconds from its start. One table for both sides: the
 * server places blocks and moves people on it, the client cuts its shots and spawns its villagers on it.
 * The walk-out has no fixed length (the player really walks); the battle starts when they reach their spot.
 */
public final class StadiumTimeline {
    private StadiumTimeline() {}

    /** What the show plays. Chosen by the player (client config), told to the server when they join. */
    public enum Mode {
        /** Construction montage, crowd, walk-out. */
        FULL,
        /** The finished stadium fills, then the walk-out. */
        ENTRANCE,
        /** Straight onto the pad, as before. */
        OFF;

        public static Mode parse(String s) {
            for (Mode m : values()) if (m.name().equalsIgnoreCase(s)) return m;
            return OFF;
        }
    }

    /** A part of the show. */
    public enum Segment { ARRIVAL, FOUNDATION, STRUCTURE, SEATING, ROOF, FINALE, CROWD_FEW, CROWD_MORE, CROWD_PACKED, ENTRANCE }

    private static final double[] FULL_STARTS = {0, 7, 11.5, 16, 20.5, 25, 31, 34, 37.5, 41};
    private static final double[] ENTRANCE_STARTS = {-1, -1, -1, -1, -1, -1, -1, -1, 0, 3.5};

    /** When {@code s} starts in {@code mode}, or -1 when it isn't played. */
    public static double start(Mode mode, Segment s) {
        return switch (mode) {
            case FULL -> FULL_STARTS[s.ordinal()];
            case ENTRANCE -> ENTRANCE_STARTS[s.ordinal()];
            case OFF -> -1;
        };
    }

    /** The segment playing at {@code t} (the walk-out once it has started). */
    public static Segment at(Mode mode, double t) {
        Segment cur = null;
        for (Segment s : Segment.values()) {
            double st = start(mode, s);
            if (st >= 0 && t >= st) cur = s;
        }
        return cur == null ? (mode == Mode.FULL ? Segment.ARRIVAL : Segment.CROWD_PACKED) : cur;
    }

    /** When the stage's blocks go in (FULL only): {from, to} seconds. */
    public static double[] buildWindow(StadiumTemplate.Stage stage) {
        return switch (stage) {
            case FOUNDATION -> new double[]{7.6, 11.0};
            case STRUCTURE -> new double[]{12.0, 15.6};
            case SEATING -> new double[]{16.4, 20.0};
            case ROOF -> new double[]{20.9, 23.6};
            case LIGHTS -> new double[]{23.6, 24.6};
            case HIDDEN -> new double[]{31.0, 40.0};
            case SITE -> new double[]{0, 0};
        };
    }

    /** Walking speeds of the walk-out: a walk down the tunnel, a jog across the field (blocks per second). */
    public static final double TUNNEL_SPEED = 4.3, FIELD_SPEED = 5.6;
    /** The player starts walking this long after the walk-out begins (the tunnel shot settles first). */
    public static final double WALK_DELAY = 0.8;
    /** The server stops waiting for the player to arrive after this (then puts them on their spot). */
    public static final double WALK_TIMEOUT = 25;
}

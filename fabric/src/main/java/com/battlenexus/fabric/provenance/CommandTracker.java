package com.battlenexus.fabric.provenance;

/**
 * Tracks whether a command is executing on the server thread, so Pokémon that appear during
 * one (/pokegive, /givepokemon, /pokespawn, admin tools...) can be marked ADMIN_CREATED.
 * Fed by {@code CommandsMixin} around {@code Commands.performCommand}.
 *
 * Known gap: datapack functions run through a different path and are not tracked; Pokémon
 * they create fall through to UNKNOWN, which is still excluded from ranked.
 */
public final class CommandTracker {
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

    private CommandTracker() {}

    public static void enter(String command) {
        int depth = DEPTH.get();
        if (depth == 0) CURRENT.set(command.length() > 120 ? command.substring(0, 120) + "…" : command);
        DEPTH.set(depth + 1);
    }

    public static void exit() {
        int depth = DEPTH.get() - 1;
        DEPTH.set(Math.max(depth, 0));
        if (depth <= 0) CURRENT.remove();
    }

    /** The outermost command currently executing on this thread, or null. */
    public static String current() {
        return CURRENT.get();
    }
}

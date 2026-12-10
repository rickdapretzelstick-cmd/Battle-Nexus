package com.battlenexus.fabric.compat;

import com.battlenexus.core.model.Registration;
import com.battlenexus.fabric.NexusServices;
import net.fabricmc.loader.api.FabricLoader;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Optional mods that change what a battle can contain (Phase 6). Each client tells the host which of
 * them it has (packet {@code client_hello}); the host's own player is read directly.
 *
 * Mega Showdown: a team that uses its items (mega stones, Z-crystals, …) is only allowed when the host
 * and both players have it. Without it on every side, the item would not exist on a client, or would do
 * nothing in the battle.
 */
public final class Integrations {
    public static final String MEGA_SHOWDOWN = "mega_showdown";
    /** The optional mods a client reports. */
    public static final List<String> TRACKED = List.of(MEGA_SHOWDOWN);

    private static final Map<UUID, Set<String>> REPORTED = new ConcurrentHashMap<>();

    private Integrations() {}

    /** What this game itself has loaded (host side, or the client building its hello). */
    public static List<String> localMods() {
        List<String> out = new ArrayList<>();
        for (String id : TRACKED) if (FabricLoader.getInstance().isModLoaded(id)) out.add(id);
        return out;
    }

    public static void report(UUID player, List<String> mods) {
        REPORTED.put(player, Set.copyOf(mods.stream().filter(TRACKED::contains).toList()));
    }

    public static void forget(UUID player) {
        REPORTED.remove(player);
    }

    public static void clear() {
        REPORTED.clear();
    }

    public static boolean has(UUID player, String mod) {
        if (NexusServices.roster().isLocal(player)) return FabricLoader.getInstance().isModLoaded(mod);
        Set<String> s = REPORTED.get(player);
        return s != null && s.contains(mod);
    }

    /** True when this registration needs Mega Showdown: it holds one of its items or carries its aspects. */
    public static boolean usesMegaShowdown(Registration r) {
        String item = r.snapshot().profile().heldItem();
        if (item != null && item.startsWith(MEGA_SHOWDOWN + ":")) return true;
        return r.snapshot().profile().aspects().stream().anyMatch(a -> a.startsWith("mega_evolution=") && !a.equals("mega_evolution=none"));
    }

    /** Why this team cannot be used in a match between {@code players}, or null when it can. */
    public static String teamProblem(List<Registration> team, UUID... players) {
        if (team.stream().noneMatch(Integrations::usesMegaShowdown)) return null;
        if (!FabricLoader.getInstance().isModLoaded(MEGA_SHOWDOWN)) {
            return "This team uses Mega Showdown items, but this world (the host) does not have Mega Showdown.";
        }
        for (UUID p : players) {
            if (!has(p, MEGA_SHOWDOWN)) return "This team uses Mega Showdown items; both players need Mega Showdown installed.";
        }
        return null;
    }
}

package com.battlenexus.fabric.match;

import com.cobblemon.mod.common.Cobblemon;
import com.cobblemon.mod.common.battles.BattleRegistry;
import com.cobblemon.mod.common.net.serverhandling.battle.SpectateBattleHandler;
import net.minecraft.server.level.ServerPlayer;

/**
 * Watching a Nexus match (Phase 7). Uses Cobblemon's own spectator view, so the watcher sees the
 * battle interface without being moved into the arena, and leaves it the usual Cobblemon way.
 * Follows Cobblemon's {@code allowSpectating} setting.
 */
public final class SpectateService {
    private SpectateService() {}

    /** Returns a problem message, or null when the viewer is now watching. */
    public static String spectate(ServerPlayer viewer, ServerPlayer target) {
        if (!Cobblemon.config.getAllowSpectating()) return "Spectating is turned off in this world's Cobblemon config.";
        MatchService.Match m = MatchService.matchOf(target.getUUID());
        if (m == null || m.state() != MatchService.State.BATTLING || m.battleId() == null) {
            return target.getGameProfile().getName() + " is not in a Nexus battle right now.";
        }
        if (m.involves(viewer.getUUID())) return "You are playing in this match.";
        var battle = BattleRegistry.getBattle(m.battleId());
        if (battle == null) return "That battle has just ended.";
        if (battle.getSpectators().contains(viewer.getUUID())) return null;
        // Cobblemon's order is (player being watched, spectator): checked with javap against 1.8.4.
        SpectateBattleHandler.INSTANCE.spectateBattle(target, viewer);
        return battle.getSpectators().contains(viewer.getUUID()) ? null : "Cobblemon did not add you as a spectator.";
    }
}

package com.battlenexus.fabric.lockstep;

import com.battlenexus.core.match.MatchRules;
import com.battlenexus.fabric.arena.Visitors;
import com.battlenexus.fabric.match.MatchService;
import com.battlenexus.fabric.practice.PracticeService;
import com.cobblemon.mod.common.api.battles.model.actor.BattleActor;
import com.cobblemon.mod.common.battles.ShowdownActionResponse;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Lockstep battles on this game (docs/LOCKSTEP_PLAN.md): at most one per player. How the messages
 * travel is not decided here: {@link #start} takes a {@code send} function, and whatever carries the
 * other player's messages hands them to {@link #receive}.
 */
public final class LockstepService {
    private LockstepService() {}

    private static final Map<UUID, LockstepBattle> SESSIONS = new ConcurrentHashMap<>();

    /**
     * Starts this player's side of a lockstep battle with the given opponent. Returns why it can't
     * start, or null. The battle itself begins once the other game has answered the handshake.
     */
    public static String start(ServerPlayer p, UUID matchId, UUID opponent, MatchRules.GameType type, MatchRules.LevelRule levels,
                               Consumer<String> send) {
        String problem = problem(p, type);
        if (problem != null) return problem;
        List<Pokemon> team = new ArrayList<>();
        for (Pokemon pk : PlayerExtensionsKt.party(p)) {
            if (pk != null && team.size() < type.maxTeam) team.add(pk);
        }
        LockstepBattle s = new LockstepBattle(p, matchId, opponent, type, levels, team, send);
        SESSIONS.put(p.getUUID(), s);
        s.begin(p);
        return null;
    }

    /** Why this player can't start an online battle right now, or null when they can. */
    public static String problem(ServerPlayer p, MatchRules.GameType type) {
        if (Visitors.isVisitor(p)) return "You're visiting another world. Go home first.";
        if (SESSIONS.containsKey(p.getUUID())) return "You're already in an online battle.";
        if (PracticeService.sessionOf(p.getUUID()) != null) return "Finish your practice battle first.";
        if (MatchService.matchOf(p.getUUID()) != null) return "You're already in a Nexus match.";
        if (PlayerExtensionsKt.isInBattle(p)) return "You're already in a battle.";
        List<Pokemon> team = new ArrayList<>();
        for (Pokemon pk : PlayerExtensionsKt.party(p)) {
            if (pk != null && team.size() < type.maxTeam) team.add(pk);
        }
        if (team.size() < type.minTeam) return type.displayName + " needs at least " + type.minTeam + " Pokémon in your party.";
        return null;
    }

    /** A message from the other player's game for this player's battle. Any thread. */
    public static void receive(MinecraftServer server, UUID localPlayer, String message) {
        server.execute(() -> {
            LockstepBattle s = SESSIONS.get(localPlayer);
            if (s != null) s.peer.receive(message);
        });
    }

    public static LockstepBattle sessionOf(UUID player) {
        return SESSIONS.get(player);
    }

    /** Gives up this player's battle (it won't count). */
    public static void leave(UUID player, String reason) {
        LockstepBattle s = SESSIONS.get(player);
        if (s != null) s.abort(reason);
    }

    /** From the mixin: a battle actor was given its choice. Only a lockstep player's own choice matters here. */
    public static void onActionResponses(BattleActor actor, List<? extends ShowdownActionResponse> responses) {
        if (SESSIONS.isEmpty()) return;
        for (LockstepBattle s : SESSIONS.values()) {
            if (s.localActor() == actor) {
                s.onLocalChoice(responses);
                return;
            }
        }
    }

    /** What both games must have in common to play the same battle. Different fingerprints are never paired. */
    public static String fingerprint() {
        StringBuilder sb = new StringBuilder();
        for (String mod : List.of("battle_nexus", "cobblemon", "mega_showdown")) {
            FabricLoader.getInstance().getModContainer(mod)
                    .ifPresent(c -> sb.append(mod).append('=').append(c.getMetadata().getVersion().getFriendlyString()).append(';'));
        }
        return sb.toString();
    }

    static void forget(LockstepBattle s) {
        SESSIONS.remove(s.local, s);
    }

    public static void init() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (LockstepBattle s : SESSIONS.values()) s.tick();
        });
    }

    public static void onDisconnect(ServerPlayer p) {
        LockstepBattle s = SESSIONS.get(p.getUUID());
        if (s != null) {
            s.abort(p.getGameProfile().getName() + " left the game");
            s.close();
        }
    }

    public static void shutdown(MinecraftServer server) {
        for (LockstepBattle s : List.copyOf(SESSIONS.values())) {
            s.abort("the game is closing");
            s.close();
        }
    }
}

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
        return start(p, matchId, opponent, type, levels, false, send);
    }

    /** @param ranked a ladder match: the team must pass the ranked checks, not just the casual ones */
    public static String start(ServerPlayer p, UUID matchId, UUID opponent, MatchRules.GameType type, MatchRules.LevelRule levels,
                               boolean ranked, Consumer<String> send) {
        String problem = problem(p, type, ranked);
        if (problem != null) return problem;
        TeamPick pick = team(p, type, ranked);
        if (pick.problem() != null) return pick.problem();
        LockstepBattle s = new LockstepBattle(p, matchId, opponent, type, levels, ranked, pick.team(), send);
        SESSIONS.put(p.getUUID(), s);
        s.begin(p);
        return null;
    }

    /** The team for an online battle, or why there isn't one. */
    public record TeamPick(List<Pokemon> team, String problem) {}

    /**
     * The player's battle team: the registered copies of the Pokémon in their chosen team (Team tab),
     * each checked again here (owner, payload, provenance, legality). Never the live party: what goes
     * online is exactly what was registered.
     */
    public static TeamPick team(ServerPlayer p, MatchRules.GameType type, boolean ranked) {
        var regs = com.battlenexus.fabric.NexusServices.registration().registrations(p.getUUID());
        java.util.Map<String, com.battlenexus.core.model.Registration> byKey = new java.util.HashMap<>();
        for (var r : regs) byKey.put(r.key(), r);
        var book = com.battlenexus.fabric.registration.TeamBook.pruned(p.getUUID(), byKey.keySet());
        List<String> keys = book.activeTeam();
        int n = book.active() + 1;
        if (keys.isEmpty()) return new TeamPick(List.of(), "Your battle team (Team " + n + ") is empty: build one from registered Pokémon in the Team tab.");
        var strictness = ranked ? com.battlenexus.fabric.registration.TeamVerifier.Strictness.RANKED_ACCEPTS_LEGACY
                : com.battlenexus.fabric.registration.TeamVerifier.Strictness.CASUAL;
        List<Pokemon> team = new ArrayList<>();
        for (String k : keys) {
            if (team.size() >= type.maxTeam) break;
            var checked = com.battlenexus.fabric.NexusServices.teamVerifier().check(byKey.get(k), p.getUUID(), strictness, p.registryAccess());
            if (!checked.ok()) {
                String name = com.battlenexus.fabric.menu.Labels.speciesName(byKey.get(k).snapshot().profile().species());
                return new TeamPick(List.of(), name + " can't battle " + (ranked ? "on the ladder" : "online") + ": " + checked.problems().get(0) + ".");
            }
            team.add(checked.pokemon());
        }
        if (team.size() < type.minTeam) {
            return new TeamPick(List.of(), type.displayName + " needs at least " + type.minTeam + " Pokémon in your battle team (Team " + n + ").");
        }
        if (ranked) {
            List<String> rules = LockstepBattle.rankedProblems(team, type);
            if (!rules.isEmpty()) return new TeamPick(List.of(), "Your battle team breaks the ladder rules: " + rules.get(0) + ".");
        }
        return new TeamPick(team, null);
    }

    /** Why this player can't start an online battle right now, or null when they can. */
    public static String problem(ServerPlayer p, MatchRules.GameType type) {
        return problem(p, type, false);
    }

    public static String problem(ServerPlayer p, MatchRules.GameType type, boolean ranked) {
        if (Visitors.isVisitor(p)) return "You're visiting another world. Go home first.";
        LockstepBattle busy = SESSIONS.get(p.getUUID());
        if (busy != null && busy.phase() != LockstepBattle.Phase.CLOSED) return "You're already in an online battle.";
        if (PracticeService.sessionOf(p.getUUID()) != null) return "Finish your practice battle first.";
        if (MatchService.matchOf(p.getUUID()) != null) return "You're already in a Nexus match.";
        if (PlayerExtensionsKt.isInBattle(p)) return "You're already in a battle.";
        return team(p, type, ranked).problem();
    }

    /** The player's team preview pick from their screen. Server thread. */
    public static void previewPick(ServerPlayer p, String order) {
        LockstepBattle s = SESSIONS.get(p.getUUID());
        if (s != null) s.submitPreview(order);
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
        if (s != null && s.phase() != LockstepBattle.Phase.CLOSED) {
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

package com.battlenexus.fabric.practice;

import com.battlenexus.core.match.MatchRules;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.arena.ArenaManager;
import com.battlenexus.fabric.arena.ReturnPoints;
import com.battlenexus.fabric.arena.Visitors;
import com.battlenexus.fabric.match.MatchService;
import com.battlenexus.fabric.util.ServerScheduler;
import com.cobblemon.mod.common.api.battles.model.PokemonBattle;
import com.cobblemon.mod.common.api.battles.model.actor.BattleActor;
import com.cobblemon.mod.common.battles.BattleFormat;
import com.cobblemon.mod.common.battles.BattleRegistry;
import com.cobblemon.mod.common.battles.BattleSide;
import com.cobblemon.mod.common.battles.BattleStartResult;
import com.cobblemon.mod.common.battles.ErroredBattleStart;
import com.cobblemon.mod.common.battles.SuccessfulBattleStart;
import com.cobblemon.mod.common.battles.actor.PlayerBattleActor;
import com.cobblemon.mod.common.entity.npc.NPCBattleActor;
import com.cobblemon.mod.common.entity.npc.NPCEntity;
import com.cobblemon.mod.common.battles.pokemon.BattlePokemon;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import kotlin.Unit;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Practice battles against the premade AI trainers in {@link PracticeTeams}. Works with no backend
 * and nobody else online: the player fights with copies of their own party (nothing they own is
 * changed, no experience is given) in the host's arena, and goes back where they were afterwards.
 * Practice results are never reported anywhere and do not touch ratings.
 */
public final class PracticeService {
    private PracticeService() {}

    static final int RETURN_DELAY_TICKS = 20 * 4;
    private static final Random RANDOM = new Random();

    public enum Outcome { RUNNING, WON, LOST, ENDED }

    public static final class Session {
        public final UUID player;
        public final PracticeTeams.Trainer trainer;
        final ArenaManager.Slot slot;
        PokemonBattle battle;
        NPCEntity npc;
        volatile Outcome outcome = Outcome.RUNNING;

        Session(UUID player, PracticeTeams.Trainer trainer, ArenaManager.Slot slot) {
            this.player = player;
            this.trainer = trainer;
            this.slot = slot;
        }

        public PokemonBattle battle() { return battle; }
        public Outcome outcome() { return outcome; }
    }

    private static final Map<UUID, Session> SESSIONS = new ConcurrentHashMap<>();

    public static Session sessionOf(UUID player) {
        return SESSIONS.get(player);
    }

    /** "random" picks one of that difficulty's trainers. */
    public static PracticeTeams.Trainer resolve(String trainerId) {
        if (trainerId != null && trainerId.startsWith("random:")) {
            try {
                var list = PracticeTeams.of(PracticeTeams.Difficulty.valueOf(trainerId.substring(7)));
                return list.isEmpty() ? null : list.get(RANDOM.nextInt(list.size()));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return PracticeTeams.byId(trainerId);
    }

    /** Starts a practice battle. Returns null when it started, otherwise why not. */
    public static String start(ServerPlayer p, String trainerId, MatchRules.GameType type, MatchRules.LevelRule levels) {
        PracticeTeams.Trainer trainer = resolve(trainerId);
        if (trainer == null) return "Unknown practice trainer.";
        if (Visitors.isVisitor(p)) return "Practice battles are played in your own world.";
        if (SESSIONS.containsKey(p.getUUID())) return "You are already in a practice battle.";
        if (MatchService.matchOf(p.getUUID()) != null) return "Finish your Nexus match first.";
        if (PlayerExtensionsKt.isInBattle(p)) return "You are already in a battle.";

        // Your battle team (Team tab), the same registered copies online battles use; nothing you own is touched.
        var pick = com.battlenexus.fabric.lockstep.LockstepService.team(p, type, false);
        if (pick.problem() != null) return pick.problem();
        List<BattlePokemon> mine = new ArrayList<>();
        for (Pokemon pk : pick.team()) {
            if (mine.size() >= type.maxTeam) break;
            BattlePokemon copy = BattlePokemon.Companion.safeCopyOf(pk);
            copy.getEffectedPokemon().heal();
            mine.add(copy);
        }
        if (mine.size() < type.minTeam) {
            return type.displayName + " needs at least " + type.minTeam + " Pokémon in your battle team.";
        }

        List<String> problems = new ArrayList<>();
        List<BattlePokemon> theirs = new ArrayList<>();
        for (Pokemon pk : PracticeTeams.build(trainer, problems)) {
            if (theirs.size() >= type.maxTeam) continue;
            // safeCopyOf's copy starts at 0 HP: unhealed, Cobblemon thinks the AI has nobody able to
            // fight and never asks it for a move, so the battle hangs on turn 1.
            BattlePokemon copy = BattlePokemon.Companion.safeCopyOf(pk);
            copy.getEffectedPokemon().heal();
            theirs.add(copy);
        }
        if (!problems.isEmpty()) BattleNexusMod.LOG.warn("[Battle Nexus] practice team {}: {}", trainer.id(), problems);
        if (theirs.size() < type.minTeam) return trainer.name() + "'s team could not be built.";

        ArenaManager.Slot slot;
        try {
            slot = com.battlenexus.fabric.arena.StadiumShow.prepare(p);
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.error("[Battle Nexus] could not prepare the arena for practice", e);
            return "The arena could not be prepared: " + e.getMessage();
        }
        Session s = new Session(p.getUUID(), trainer, slot);
        SESSIONS.put(p.getUUID(), s);

        BattleFormat base = type == MatchRules.GameType.DOUBLES
                ? BattleFormat.Companion.getGEN_9_DOUBLES() : BattleFormat.Companion.getGEN_9_SINGLES();
        int level = levels == MatchRules.LevelRule.AS_IS ? 0 : levels.adjustLevel;
        BattleFormat format = new BattleFormat(base.getMod(), base.getBattleType(), base.getRuleSet(), base.getGen(), level);

        // The trainer stands on the opposite pad as a Cobblemon NPC: Cobblemon's own trainer battles are
        // NPC-backed, and an actor without an entity never gets its lead put in (the battle hangs on turn 1).
        NPCEntity npc = spawnTrainer(ArenaManager.level(p.server), slot, trainer);
        if (npc == null) {
            abandon(p.server, s);
            return "The practice trainer could not be placed in the arena.";
        }
        s.npc = npc;
        // The stadium show plays first (or nothing, in mode OFF: then the battle starts right here, as before).
        final MatchRules.GameType fType = type;
        final MatchRules.LevelRule fLevels = levels;
        final String[] err = {null};
        com.battlenexus.fabric.arena.StadiumShow.run(p, slot, 0, npc, () -> {
            ServerPlayer now = p.server.getPlayerList().getPlayer(s.player);
            String why = SESSIONS.get(s.player) != s ? "The practice battle was called off."
                    : now == null ? "You left before the battle started." : beginBattle(now, s, trainer, fType, fLevels, format, mine, theirs, npc);
            if (why != null) {
                err[0] = why;
                if (SESSIONS.get(s.player) == s) abandon(p.server, s);
                if (now != null) now.sendSystemMessage(Component.literal("[Battle Nexus] " + why).withStyle(ChatFormatting.RED));
            }
        });
        // Mode OFF ran it synchronously: report a failure the way start() always has.
        if (err[0] != null && !com.battlenexus.fabric.arena.StadiumShow.isRunning(p.getUUID())) return err[0];
        return null;
    }

    private static String beginBattle(ServerPlayer p, Session s, PracticeTeams.Trainer trainer, MatchRules.GameType type, MatchRules.LevelRule levels,
                                      BattleFormat format, List<BattlePokemon> mine, List<BattlePokemon> theirs, NPCEntity npc) {
        if (PlayerExtensionsKt.isInBattle(p)) return "You are already in a battle.";
        // The level rule: Cobblemon applies it only through its BattleBuilder, so the copies get it here.
        com.battlenexus.fabric.util.BattleLevels.apply(mine, format.getAdjustLevel());
        com.battlenexus.fabric.util.BattleLevels.apply(theirs, format.getAdjustLevel());
        PlayerBattleActor player = new PlayerBattleActor(p.getUUID(), mine);
        NPCBattleActor ai = new NPCBattleActor(npc, theirs, Math.max(0, trainer.difficulty().skill), trainer.difficulty().ai());
        BattleStartResult result;
        try {
            result = BattleRegistry.startBattle(format, new BattleSide(player), new BattleSide(ai), false);
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.error("[Battle Nexus] practice battle failed to start", e);
            return "The battle failed to start: " + e;
        }
        if (!(result instanceof SuccessfulBattleStart ok)) {
            return "Cobblemon refused to start the battle: "
                    + (result instanceof ErroredBattleStart err ? err.getErrors().toString() : String.valueOf(result));
        }
        s.battle = ok.getBattle();
        UUID aiId = ai.getUuid();
        s.battle.getOnEndHandlers().add(b -> {
            onEnded(p.server, s, aiId);
            return Unit.INSTANCE;
        });
        status(p, trainer.name());
        // VS intro: my partner (or my lead), and the trainer's ace (their last Pokémon) behind them.
        String myPartner = com.battlenexus.fabric.lockstep.Partners.of(p.getUUID());
        if (myPartner.isEmpty() && !mine.isEmpty()) myPartner = com.battlenexus.fabric.lockstep.Partners.of(mine.get(0).getEffectedPokemon());
        com.battlenexus.fabric.lockstep.Intro.send(p, myPartner, trainer.name(),
                com.battlenexus.fabric.lockstep.Partners.of(theirs.get(theirs.size() - 1).getEffectedPokemon()), npc, "Practice · " + trainer.difficulty().display);
        p.sendSystemMessage(Component.literal("[Battle Nexus] Practice: " + trainer.name() + " (" + trainer.difficulty().display
                + ") — " + type.displayName + ", " + levels.displayName + ". Nothing you own is changed.").withStyle(ChatFormatting.GOLD));
        return null;
    }

    private static void onEnded(MinecraftServer server, Session s, UUID aiId) {
        if (s.outcome != Outcome.RUNNING) return;
        boolean won = false, lost = false;
        for (BattleActor a : s.battle.getWinners()) {
            if (a.getUuid().equals(s.player)) won = true;
            if (a.getUuid().equals(aiId)) lost = true;
        }
        s.outcome = won ? Outcome.WON : lost ? Outcome.LOST : Outcome.ENDED;
        ServerPlayer p = server.getPlayerList().getPlayer(s.player);
        if (p != null) {
            Component msg = switch (s.outcome) {
                case WON -> Component.literal("[Battle Nexus] You beat " + s.trainer.name() + "!").withStyle(ChatFormatting.GREEN);
                case LOST -> Component.literal("[Battle Nexus] " + s.trainer.name() + " won. Try again from the Practice tab.").withStyle(ChatFormatting.YELLOW);
                default -> Component.literal("[Battle Nexus] Practice battle ended.").withStyle(ChatFormatting.GRAY);
            };
            p.sendSystemMessage(msg);
        }
        ServerScheduler.later(RETURN_DELAY_TICKS, srv -> abandon(srv, s));
    }

    /** Sends the player home and frees the stadium. */
    private static void abandon(MinecraftServer server, Session s) {
        if (!SESSIONS.remove(s.player, s)) return;
        com.battlenexus.fabric.arena.StadiumShow.cancel(s.player);
        if (s.battle != null && !s.battle.getEnded()) {
            try { s.battle.stop(); } catch (RuntimeException ignored) { }
        }
        if (s.npc != null) s.npc.discard();
        ServerPlayer p = server.getPlayerList().getPlayer(s.player);
        if (p != null) {
            ReturnPoints.get(server).returnPlayer(p);
            status(p, "");
        }
        if (s.slot != null) ArenaManager.release(server, s.slot);
    }

    public static final net.minecraft.resources.ResourceLocation NPC_CLASS =
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("battle_nexus", "practice_trainer");

    /** The AI trainer as a Cobblemon NPC on the far pad, named after the premade trainer. */
    private static NPCEntity spawnTrainer(net.minecraft.server.level.ServerLevel level, ArenaManager.Slot slot, PracticeTeams.Trainer trainer) {
        var cls = com.cobblemon.mod.common.api.npc.NPCClasses.getByIdentifier(NPC_CLASS);
        if (cls == null) return null;
        NPCEntity npc = new NPCEntity(level);
        var pos = slot.trainerPos(1);
        float yaw = slot.trainerYaw(1);
        npc.moveTo(pos.x, pos.y, pos.z, yaw, 0f);
        npc.setNpc(cls);
        npc.initialize(1);
        npc.setMovable(false);
        npc.setInvulnerable(true);
        npc.setLeashable(false);
        npc.setYHeadRot(yaw);
        npc.setCustomName(Component.literal(trainer.name()));
        if (!level.addFreshEntity(npc)) return null;
        com.battlenexus.fabric.arena.FaceForward.hold(npc, yaw);
        return npc;
    }

    private static void status(ServerPlayer p, String trainer) {
        if (net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(p, com.battlenexus.fabric.net.NexusPayloads.PracticeStatus.TYPE)) {
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(p, new com.battlenexus.fabric.net.NexusPayloads.PracticeStatus(trainer));
        }
    }

    /** Payload receivers: start and leave from the Practice tab. */
    public static void init() {
        net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.registerGlobalReceiver(com.battlenexus.fabric.net.NexusPayloads.StartPractice.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> {
                    MatchRules.GameType type = "DOUBLES".equalsIgnoreCase(payload.gameType()) ? MatchRules.GameType.DOUBLES : MatchRules.GameType.SINGLES;
                    MatchRules.LevelRule levels;
                    try {
                        levels = MatchRules.LevelRule.valueOf(payload.levelRule());
                    } catch (IllegalArgumentException e) {
                        levels = MatchRules.LevelRule.LEVEL_50;
                    }
                    String why = start(ctx.player(), payload.trainerId(), type, levels);
                    if (why != null) com.battlenexus.fabric.menu.NexusUi.notice(ctx.player(), why, true);
                }));
        net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.registerGlobalReceiver(com.battlenexus.fabric.net.NexusPayloads.LeavePractice.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> leave(ctx.server(), ctx.player().getUUID())));
    }

    /** The player gave up from the Practice tab. */
    public static boolean leave(MinecraftServer server, UUID player) {
        Session s = SESSIONS.get(player);
        if (s == null) return false;
        if (s.outcome == Outcome.RUNNING) s.outcome = Outcome.ENDED;
        abandon(server, s);
        return true;
    }

    /** A player left: their battle is stopped (Cobblemon also does this) and they go home when they come back. */
    public static void onDisconnect(MinecraftServer server, ServerPlayer p) {
        Session s = SESSIONS.get(p.getUUID());
        if (s != null) leave(server, p.getUUID());
    }

    public static void shutdown(MinecraftServer server) {
        for (Session s : List.copyOf(SESSIONS.values())) leave(server, s.player);
        SESSIONS.clear();
    }
}

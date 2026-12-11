package com.battlenexus.fabric.lockstep;

import com.battlenexus.core.lockstep.LockstepPeer;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.arena.ArenaManager;
import com.battlenexus.fabric.arena.ReturnPoints;
import com.battlenexus.fabric.match.ShowdownBridge;
import com.battlenexus.fabric.practice.PracticeService;
import com.battlenexus.fabric.util.ServerScheduler;
import com.cobblemon.mod.common.api.battles.model.PokemonBattle;
import com.cobblemon.mod.common.api.battles.model.actor.BattleActor;
import com.cobblemon.mod.common.battles.BattleFormat;
import com.cobblemon.mod.common.battles.BattleRegistry;
import com.cobblemon.mod.common.battles.BattleSide;
import com.cobblemon.mod.common.battles.ErroredBattleStart;
import com.cobblemon.mod.common.battles.ShowdownActionResponse;
import com.cobblemon.mod.common.battles.SuccessfulBattleStart;
import com.cobblemon.mod.common.battles.actor.PlayerBattleActor;
import com.cobblemon.mod.common.battles.pokemon.BattlePokemon;
import com.cobblemon.mod.common.entity.npc.NPCEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import kotlin.Unit;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One player's side of a lockstep battle (docs/LOCKSTEP_PLAN.md). The player stays in their own
 * world; the opponent is a {@link RemoteBattleActor} NPC on the other arena pad whose moves arrive as
 * messages. The other player's game runs the very same battle from the same seed.
 *
 * Everything here runs on the server thread: incoming messages are handed over with
 * {@code server.execute} by {@link LockstepService#receive}.
 */
public final class LockstepBattle implements LockstepPeer.Listener {

    public enum Phase { HANDSHAKE, INTRO, RUNNING, ENDED, ABORTED, CLOSED }

    /** Ticks to wait for the other player's commitment before revealing a move anyway. */
    static final int REVEAL_WAIT_TICKS = 60;
    static final int RETURN_DELAY_TICKS = 80;
    static final int DESYNC_GRACE_TICKS = 60;
    private int mismatchSince = -1;

    final MinecraftServer server;
    final UUID local;
    final UUID peerId;
    final UUID matchId;
    final MatchRules.GameType type;
    final MatchRules.LevelRule levels;
    final LockstepPeer peer;

    private Phase phase = Phase.HANDSHAKE;
    private final List<Pokemon> localTeam;
    private List<Pokemon> peerTeam;
    private String peerName = "Opponent";
    private String peerPartner = "";
    private ArenaManager.Slot slot;
    private NPCEntity npc;
    private PokemonBattle battle;
    private PlayerBattleActor localActor;
    private RemoteBattleActor remoteActor;
    private boolean side1;
    private final Deque<String[]> remoteChoices = new ArrayDeque<>();
    private long revealWaitStart = -1;
    private String abortReason;
    private Integer localWinnerSide, peerWinnerSide;
    private String localFinalState, peerFinalState;
    private int finalTurns;
    private Consumer<LockstepBattle> onAgreed = b -> { };
    private Consumer<LockstepBattle> onClosed = b -> { };
    /** The handshake (hellos and the seed) must finish within this; a lost message can't hang a match forever. */
    static final int HANDSHAKE_TIMEOUT_TICKS = 20 * 60;
    private final int createdTick;
    private boolean disagreed;
    private List<String> finalLog;
    private int choicesSent, choicesApplied;

    LockstepBattle(ServerPlayer player, UUID matchId, UUID peerId, MatchRules.GameType type, MatchRules.LevelRule levels,
                   List<Pokemon> team, Consumer<String> send) {
        this.server = player.server;
        this.local = player.getUUID();
        this.peerId = peerId;
        this.matchId = matchId;
        this.type = type;
        this.levels = levels;
        this.localTeam = team;
        this.peer = new LockstepPeer(matchId, local, peerId, send, this);
        this.createdTick = server.getTickCount();
    }

    void begin(ServerPlayer player) {
        List<String> teamJson = new ArrayList<>();
        for (Pokemon p : localTeam) teamJson.add(p.saveToJSON(server.registryAccess(), new JsonObject()).toString());
        peer.sendHello(player.getGameProfile().getName(), LockstepService.fingerprint(), formatId(), teamJson, Partners.of(local));
    }

    String formatId() {
        return type.name() + "/" + levels.name();
    }

    // ---- protocol events (server thread) ----

    @Override
    public void onPeerHello(LockstepPeer.Hello hello) {
        peerName = hello.name();
        peerPartner = Partners.clean(hello.partner());
        List<Pokemon> team = new ArrayList<>();
        try {
            for (String json : hello.team()) team.add(Pokemon.Companion.loadFromJSON(server.registryAccess(), JsonParser.parseString(json).getAsJsonObject()));
        } catch (RuntimeException e) {
            abort("the other player's team could not be read: " + e.getMessage());
            return;
        }
        if (team.size() < type.minTeam || team.size() > type.maxTeam) {
            abort("the other player's team has " + team.size() + " Pokémon; " + type.displayName + " allows " + type.minTeam + "–" + type.maxTeam);
            return;
        }
        peerTeam = team;
    }

    @Override
    public void onSeed(int[] seed, boolean localIsSide1) {
        if (phase != Phase.HANDSHAKE || peerTeam == null) return;
        side1 = localIsSide1;
        ServerPlayer p = player();
        if (p == null) { abort("the player left before the battle started"); return; }
        try {
            slot = com.battlenexus.fabric.arena.StadiumShow.prepare(p);
        } catch (RuntimeException e) {
            abort("the arena could not be prepared: " + e.getMessage());
            return;
        }
        int localPad = side1 ? 0 : 1;
        npc = spawnOpponent(ArenaManager.level(server), slot, 1 - localPad, peerName);
        if (npc == null) { abort("the opponent could not be placed in the arena"); return; }
        // The stadium show (construction, crowd, walk-out) plays first; the other game's choices queue meanwhile.
        phase = Phase.INTRO;
        final int[] seedCopy = seed;
        com.battlenexus.fabric.arena.StadiumShow.run(p, slot, localPad, npc, () -> startBattle(seedCopy));
    }

    /** The battle itself, once the player stands on their spot (straight after onSeed when there's no show). */
    private void startBattle(int[] seed) {
        if (phase != Phase.INTRO) return;
        ServerPlayer p = player();
        if (p == null) { abort("the player left before the battle started"); return; }

        localActor = new PlayerBattleActor(local, battleCopies(localTeam));
        remoteActor = new RemoteBattleActor(npc, battleCopies(peerTeam));
        remoteActor.onRequest(a -> applyRemoteChoice());

        BattleFormat base = type == MatchRules.GameType.DOUBLES ? BattleFormat.Companion.getGEN_9_DOUBLES() : BattleFormat.Companion.getGEN_9_SINGLES();
        BattleFormat format = new BattleFormat(base.getMod(), base.getBattleType(), base.getRuleSet(), base.getGen(), levels.adjustLevel);
        BattleActor first = side1 ? localActor : remoteActor;
        BattleActor second = side1 ? remoteActor : localActor;
        ShowdownBridge.expectSeed(Set.of(local), seed);
        Object result;
        try {
            result = BattleRegistry.startBattle(format, new BattleSide(first), new BattleSide(second), false);
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.error("[Battle Nexus] lockstep battle failed to start", e);
            result = e;
        }
        if (!(result instanceof SuccessfulBattleStart ok)) {
            ShowdownBridge.cancelSeed(Set.of(local));
            abort("the battle failed to start: " + (result instanceof ErroredBattleStart err ? err.getErrors() : result));
            return;
        }
        battle = ok.getBattle();
        battle.getOnEndHandlers().add(b -> {
            onBattleEnded();
            return Unit.INSTANCE;
        });
        phase = Phase.RUNNING;
        // No partner sent (an older game): their lead Pokémon stands behind them.
        String theirs = peerPartner.isEmpty() && !peerTeam.isEmpty() ? Partners.of(peerTeam.get(0)) : peerPartner;
        Intro.send(p, Partners.of(local), peerName, theirs, npc, type.displayName + " · " + levels.displayName);
        p.sendSystemMessage(Component.literal("[Battle Nexus] Online battle vs " + peerName + " (" + type.displayName + ", "
                + levels.displayName + "). You stay in your own world.").withStyle(ChatFormatting.GOLD));
        applyRemoteChoice();
    }

    @Override
    public void onRemoteChoice(int seq, String choice, String peerState) {
        remoteChoices.add(new String[]{choice, peerState});
        applyRemoteChoice();
    }

    @Override
    public void onPeerResult(int winnerSide, String peerState) {
        peerWinnerSide = winnerSide;
        peerFinalState = peerState;
        compareResults();
    }

    @Override
    public void onAbort(String reason, boolean byPeer) {
        if (phase == Phase.ABORTED || phase == Phase.CLOSED) return;
        phase = Phase.ABORTED;
        abortReason = reason;
        BattleNexusMod.LOG.warn("[Battle Nexus] lockstep match {} called off{}: {}", matchId, byPeer ? " by the other game" : "", reason);
        if (battle != null && !battle.getEnded()) {
            try { battle.stop(); } catch (RuntimeException ignored) { }
        }
        ServerPlayer p = player();
        if (p != null) {
            p.sendSystemMessage(Component.literal("[Battle Nexus] The online battle was called off and won't count: " + reason)
                    .withStyle(ChatFormatting.YELLOW));
        }
        ServerScheduler.later(20, srv -> close());
    }

    // ---- battle events ----

    /** From {@link com.battlenexus.fabric.mixin.BattleActorMixin}: the local player chose. */
    void onLocalChoice(List<? extends ShowdownActionResponse> responses) {
        if (phase != Phase.RUNNING) return;
        String choice;
        try {
            choice = ChoiceCodec.encode(responses, localActor);
        } catch (RuntimeException e) {
            abort(e.getMessage());
            return;
        }
        var theirs = remoteActor.getRequest();
        boolean peerChoosing = theirs != null && !theirs.getWait() && remoteActor.getMustChoose();
        peer.localChoice(choice, BattleStateHash.of(battle), peerChoosing);
        choicesSent++;
        revealWaitStart = peer.hasPendingReveal() ? server.getTickCount() : -1;
    }

    /** Hands the other player's next move to the opponent NPC once Cobblemon is asking it to choose. */
    void applyRemoteChoice() {
        if (phase != Phase.RUNNING || remoteChoices.isEmpty()) return;
        var req = remoteActor.getRequest();
        if (req == null || req.getWait() || !remoteActor.getMustChoose() || !remoteActor.getResponses().isEmpty()) return;
        String[] next = remoteChoices.peek();
        String mine = BattleStateHash.of(battle);
        if (!mine.equals(next[1])) {
            // Cobblemon can ask for a choice a moment before it has applied the rest of the turn (the turn
            // counter, for one), so a mismatch right away may just be this game catching up. A real desync
            // never settles: only one that lasts DESYNC_GRACE_TICKS calls the battle off.
            if (mismatchSince < 0) mismatchSince = server.getTickCount();
            if (server.getTickCount() - mismatchSince < DESYNC_GRACE_TICKS) return;
            BattleNexusMod.LOG.warn("[Battle Nexus] lockstep desync in match {}: here {}", matchId, BattleStateHash.describe(battle));
            abort("the two games stopped playing the same battle (desync at move " + choicesApplied + ")");
            return;
        }
        mismatchSince = -1;
        remoteChoices.poll();
        List<ShowdownActionResponse> responses;
        try {
            responses = ChoiceCodec.decode(next[0], remoteActor);
        } catch (RuntimeException e) {
            abort("the other player's move could not be used: " + e.getMessage());
            return;
        }
        choicesApplied++;
        remoteActor.setActionResponses(responses);
    }

    void tick() {
        if (phase == Phase.HANDSHAKE && server.getTickCount() - createdTick > HANDSHAKE_TIMEOUT_TICKS) {
            abort("the other game didn't finish starting the battle within a minute");
            return;
        }
        if (phase != Phase.RUNNING) return;
        applyRemoteChoice();
        if (revealWaitStart >= 0 && peer.hasPendingReveal() && server.getTickCount() - revealWaitStart > REVEAL_WAIT_TICKS) {
            peer.flushPendingReveal();
            revealWaitStart = -1;
        }
    }

    private void onBattleEnded() {
        if (phase != Phase.RUNNING) return;
        phase = Phase.ENDED;
        boolean side1Won = false, side2Won = false;
        BattleActor s1 = side1 ? localActor : remoteActor;
        for (BattleActor a : battle.getWinners()) {
            if (a == s1) side1Won = true; else side2Won = true;
        }
        localWinnerSide = side1Won == side2Won ? 0 : side1Won ? 1 : 2;
        localFinalState = BattleStateHash.of(battle);
        finalTurns = battle.getTurn();
        peer.sendResult(localWinnerSide, localFinalState);
        compareResults();
        ServerPlayer p = player();
        if (p != null) {
            boolean won = localWinnerSide == (side1 ? 1 : 2);
            p.sendSystemMessage(Component.literal(won ? "[Battle Nexus] You beat " + peerName + "!" : localWinnerSide == 0
                    ? "[Battle Nexus] The battle ended without a winner." : "[Battle Nexus] " + peerName + " won.")
                    .withStyle(won ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        }
        ServerScheduler.later(RETURN_DELAY_TICKS, srv -> close());
    }

    private void compareResults() {
        if (localWinnerSide == null || peerWinnerSide == null) return;
        if (!localWinnerSide.equals(peerWinnerSide) || !localFinalState.equals(peerFinalState)) {
            disagreed = true;
            BattleNexusMod.LOG.warn("[Battle Nexus] lockstep match {}: the two games disagree on the result (here side {} {}, there side {} {})",
                    matchId, localWinnerSide, localFinalState, peerWinnerSide, peerFinalState);
            return;
        }
        onAgreed.accept(this);
    }

    void abort(String reason) {
        peer.abort(reason);
    }

    /** Sends the player home and frees the stadium. Safe to call more than once. */
    void close() {
        if (phase == Phase.CLOSED) return;
        com.battlenexus.fabric.arena.StadiumShow.cancel(local);
        if (phase == Phase.RUNNING || phase == Phase.HANDSHAKE || phase == Phase.INTRO) {
            abort("the battle was closed");
            if (phase == Phase.CLOSED) return;
        }
        phase = Phase.CLOSED;
        if (localWinnerSide != null && peerWinnerSide == null && !disagreed) {
            // Finished here, the other game's result not in yet: keep listening for it a while (the player goes home now).
            ServerScheduler.later(20 * 30, srv -> LockstepService.forget(this));
        } else {
            LockstepService.forget(this);
        }
        try {
            onClosed.accept(this);
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] lockstep match {}: close hook failed", matchId, e);
        }
        if (battle != null) {
            if (!battle.getEnded()) {
                try { battle.stop(); } catch (RuntimeException ignored) { }
            }
            finalLog = ShowdownBridge.takeLog(battle.getBattleId());
            ShowdownBridge.takeCapture(battle.getBattleId());
        }
        if (npc != null) npc.discard();
        ServerPlayer p = player();
        if (p != null && slot != null) ReturnPoints.get(server).returnPlayer(p);
        if (slot != null) ArenaManager.release(server, slot);
    }

    // ---- helpers ----

    private ServerPlayer player() {
        return server.getPlayerList().getPlayer(local);
    }

    private static List<BattlePokemon> battleCopies(List<Pokemon> team) {
        List<BattlePokemon> out = new ArrayList<>();
        for (Pokemon p : team) {
            BattlePokemon b = BattlePokemon.Companion.safeCopyOf(p);
            b.getEffectedPokemon().heal();
            out.add(b);
        }
        return out;
    }

    private static NPCEntity spawnOpponent(ServerLevel level, ArenaManager.Slot slot, int pad, String name) {
        var cls = com.cobblemon.mod.common.api.npc.NPCClasses.getByIdentifier(PracticeService.NPC_CLASS);
        if (cls == null) return null;
        NPCEntity npc = new NPCEntity(level);
        var pos = slot.trainerPos(pad);
        float yaw = slot.trainerYaw(pad);
        npc.moveTo(pos.x, pos.y, pos.z, yaw, 0f);
        npc.setNpc(cls);
        npc.initialize(1);
        npc.setMovable(false);
        npc.setInvulnerable(true);
        npc.setLeashable(false);
        npc.setYHeadRot(yaw);
        npc.setCustomName(Component.literal(name));
        if (!level.addFreshEntity(npc)) return null;
        com.battlenexus.fabric.arena.FaceForward.hold(npc, yaw);
        OpponentSkins.apply(level.getServer(), npc, name);
        return npc;
    }

    // ---- read-only views (screens, tests) ----

    public Phase phase() { return phase; }
    public String abortReason() { return abortReason; }
    public PokemonBattle battle() { return battle; }
    public boolean disagreed() { return disagreed; }
    public List<String> finalLog() { return finalLog; }
    public Integer localWinnerSide() { return localWinnerSide; }
    public Integer peerWinnerSide() { return peerWinnerSide; }
    public boolean isSide1() { return side1; }
    public String peerName() { return peerName; }
    public int choicesSent() { return choicesSent; }
    public int choicesApplied() { return choicesApplied; }
    public String finalState() { return localFinalState; }
    public int finalTurns() { return finalTurns; }
    public String format() { return formatId(); }

    /** Called once both games reported the same winner and final state (e.g. to get the result signed). */
    public void setOnAgreed(Consumer<LockstepBattle> hook) { this.onAgreed = hook == null ? b -> { } : hook; }

    /** Called once when the session closes, whatever the reason (after onAgreed, if the games agreed). */
    public void setOnClosed(Consumer<LockstepBattle> hook) { this.onClosed = hook == null ? b -> { } : hook; }
    PlayerBattleActor localActor() { return localActor; }
}

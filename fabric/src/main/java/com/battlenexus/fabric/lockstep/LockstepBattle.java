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

    public enum Phase { HANDSHAKE, INTRO, PREVIEW, RUNNING, ENDED, ABORTED, CLOSED }

    /** Ticks to wait for the other player's commitment before revealing a move anyway. */
    static final int REVEAL_WAIT_TICKS = 60;
    static final int RETURN_DELAY_TICKS = 80;
    static final int DESYNC_GRACE_TICKS = 60;
    private int mismatchSince = -1;

    // ---- competitive timers (Showdown / VGC style) ----
    /** Team preview: seconds to pick your lead (and, in doubles, the four you bring). */
    public static int PREVIEW_SECONDS = 90;
    /** Seconds per decision; when it runs out the game picks for you ("default"). */
    public static int TURN_SECONDS = 60;
    /** Your total thinking time for the battle; when it runs out you lose. */
    public static int YOUR_TIME_SECONDS = 7 * 60;
    /** How long the other game may stay silent, while it's their move and yours is in, before the battle is called off. */
    static final int PEER_SILENT_SECONDS = 150;
    /** GameTests: the team preview pick for a player who has no screen (mock players). */
    public static final java.util.Map<UUID, String> TEST_PICKS = new java.util.concurrent.ConcurrentHashMap<>();

    final MinecraftServer server;
    final UUID local;
    final UUID peerId;
    final UUID matchId;
    final MatchRules.GameType type;
    final MatchRules.LevelRule levels;
    final boolean ranked;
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

    // team preview
    private int[] seedForBattle;
    private int[] localOrder, peerOrder;
    private int previewStart = -1;
    // timers
    private int choosingSince = -1, yourTimeTicks, remoteSilentSince = -1;

    LockstepBattle(ServerPlayer player, UUID matchId, UUID peerId, MatchRules.GameType type, MatchRules.LevelRule levels,
                   boolean ranked, List<Pokemon> team, Consumer<String> send) {
        this.server = player.server;
        this.local = player.getUUID();
        this.peerId = peerId;
        this.matchId = matchId;
        this.type = type;
        this.levels = levels;
        this.ranked = ranked;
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
        if (ranked) {
            List<String> rules = rankedProblems(team, type);
            if (!rules.isEmpty()) {
                abort("the other player's team breaks the ladder rules (" + rules.get(0) + ")");
                return;
            }
        }
        peerTeam = team;
    }

    /** The ranked online rules (Species, Item in doubles, OHKO, evasion, Moody, no Mythical/restricted) for a team. */
    static List<String> rankedProblems(List<Pokemon> team, MatchRules.GameType type) {
        List<com.battlenexus.core.model.BattleProfile> profiles = new ArrayList<>();
        for (Pokemon p : team) profiles.add(com.battlenexus.fabric.cobblemon.ProfileExtractor.extract(p));
        return com.battlenexus.core.match.FormatClauses.rankedProblems(profiles, type == MatchRules.GameType.DOUBLES, id -> {
            var sp = com.battlenexus.fabric.menu.Labels.species(id);
            return sp == null ? Set.of() : Set.copyOf(sp.getLabels());
        });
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
        com.battlenexus.fabric.arena.StadiumShow.run(p, slot, localPad, npc, () -> beginPreview(seedCopy));
    }

    // ---- team preview ----

    /** How many Pokémon each player brings: all of them in singles, four in doubles (VGC: bring 6, pick 4). */
    static int pickCount(MatchRules.GameType type, int teamSize) {
        return type == MatchRules.GameType.DOUBLES ? Math.min(4, teamSize) : teamSize;
    }

    /** Both teams on show; each player picks in secret (committed like a move, revealed once both have picked). */
    private void beginPreview(int[] seed) {
        if (phase != Phase.INTRO) return;
        phase = Phase.PREVIEW;
        seedForBattle = seed;
        previewStart = server.getTickCount();
        if (peerOrder != null) {
            // Already picked over there: nothing to do but pick here.
        }
        ServerPlayer p = player();
        if (p == null || !net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(p, com.battlenexus.fabric.net.NexusPayloads.TeamPreview.TYPE)) {
            submitPreview(TEST_PICKS.remove(local)); // no screen to pick on: team order as built (or a test's pick)
            return;
        }
        sendPreview(p, "pick");
    }

    private void sendPreview(ServerPlayer p, String stage) {
        if (p == null || !net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(p, com.battlenexus.fabric.net.NexusPayloads.TeamPreview.TYPE)) return;
        JsonObject o = new JsonObject();
        o.addProperty("phase", stage);
        if (stage.equals("pick")) {
            o.addProperty("seconds", PREVIEW_SECONDS);
            o.addProperty("pick", pickCount(type, localTeam.size()));
            o.addProperty("format", type.displayName + " · " + levels.displayName + (ranked ? " · Ranked" : ""));
            o.addProperty("theirName", peerName);
            com.google.gson.JsonArray mine = new com.google.gson.JsonArray(), theirs = new com.google.gson.JsonArray();
            for (Pokemon m : localTeam) mine.add(previewJson(m, true));
            for (Pokemon t : peerTeam) theirs.add(previewJson(t, false));
            o.add("mine", mine);
            o.add("theirs", theirs);
        }
        net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(p, new com.battlenexus.fabric.net.NexusPayloads.TeamPreview(o.toString()));
    }

    /** What team preview shows of a Pokémon: species, form, level, gender, shiny; your own also item and moves. */
    private static JsonObject previewJson(Pokemon m, boolean full) {
        JsonObject o = new JsonObject();
        o.addProperty("species", m.getSpecies().getResourceIdentifier().toString());
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        m.getAspects().forEach(a::add);
        o.add("aspects", a);
        o.addProperty("level", m.getLevel());
        o.addProperty("shiny", m.getShiny());
        o.addProperty("gender", m.getGender().name());
        if (full) {
            o.addProperty("name", m.getDisplayName(false).getString());
            var item = m.heldItem();
            o.addProperty("item", item.isEmpty() ? "" : item.getHoverName().getString());
            com.google.gson.JsonArray mv = new com.google.gson.JsonArray();
            for (var move : m.getMoveSet().getMoves()) mv.add(move.getDisplayName().getString());
            o.add("moves", mv);
        }
        return o;
    }

    /** The player's pick ("2,0,1" = team slots in battle order), or null for the team as built. Server thread. */
    void submitPreview(String order) {
        if (phase != Phase.PREVIEW || localOrder != null) return;
        int[] o = parseOrder(order, localTeam.size(), pickCount(type, localTeam.size()));
        if (o == null) o = defaultOrder(localTeam.size(), pickCount(type, localTeam.size()));
        localOrder = o;
        JsonObject c = new JsonObject();
        com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
        for (int i : o) arr.add(i);
        c.add("preview", arr);
        // Committed now, revealed only once the other player has committed theirs: neither sees the other's pick first.
        peer.localChoice(c.toString(), "preview", true);
        if (peerOrder == null) sendPreview(player(), "wait");
        maybeStartAfterPreview();
    }

    static int[] defaultOrder(int size, int pick) {
        int[] o = new int[pick];
        for (int i = 0; i < pick; i++) o[i] = i;
        return o;
    }

    /** A valid pick: exactly {@code pick} distinct team slots; null otherwise. */
    static int[] parseOrder(String order, int size, int pick) {
        if (order == null || order.isBlank()) return null;
        String[] parts = order.split(",");
        if (parts.length != pick) return null;
        int[] o = new int[pick];
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        try {
            for (int i = 0; i < pick; i++) {
                o[i] = Integer.parseInt(parts[i].trim());
                if (o[i] < 0 || o[i] >= size || !seen.add(o[i])) return null;
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return o;
    }

    private void maybeStartAfterPreview() {
        if (phase != Phase.PREVIEW || localOrder == null || peerOrder == null) return;
        sendPreview(player(), "close");
        startBattle(seedForBattle);
    }

    private static List<Pokemon> ordered(List<Pokemon> team, int[] order) {
        List<Pokemon> out = new ArrayList<>();
        for (int i : order) out.add(team.get(i));
        return out;
    }

    /** The battle itself, once both players have picked at team preview. */
    private void startBattle(int[] seed) {
        if (phase != Phase.PREVIEW) return;
        ServerPlayer p = player();
        if (p == null) { abort("the player left before the battle started"); return; }

        // The level rule is applied here, to both teams' battle copies, the same way in both games.
        localActor = new PlayerBattleActor(local, com.battlenexus.fabric.util.BattleLevels.apply(battleCopies(ordered(localTeam, localOrder)), levels.adjustLevel));
        remoteActor = new RemoteBattleActor(npc, com.battlenexus.fabric.util.BattleLevels.apply(battleCopies(ordered(peerTeam, peerOrder)), levels.adjustLevel));
        remoteActor.onRequest(a -> applyRemoteChoice());

        BattleFormat base = type == MatchRules.GameType.DOUBLES ? BattleFormat.Companion.getGEN_9_DOUBLES() : BattleFormat.Companion.getGEN_9_SINGLES();
        // Every online battle plays under the standard in-battle rules (Sleep Clause Mod, Endless Battle Clause).
        Set<String> rules = new java.util.LinkedHashSet<>(base.getRuleSet());
        rules.addAll(com.battlenexus.core.match.FormatClauses.ONLINE_BATTLE_RULES);
        BattleFormat format = new BattleFormat(base.getMod(), base.getBattleType(), rules, base.getGen(), levels.adjustLevel);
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
        String theirs = peerPartner.isEmpty() && !peerTeam.isEmpty() ? Partners.of(peerTeam.get(peerOrder[0])) : peerPartner;
        Intro.send(p, Partners.of(local), peerName, theirs, npc, type.displayName + " · " + levels.displayName);
        p.sendSystemMessage(Component.literal("[Battle Nexus] Online battle vs " + peerName + " (" + type.displayName + ", "
                + levels.displayName + "). You stay in your own world.").withStyle(ChatFormatting.GOLD));
        applyRemoteChoice();
    }

    @Override
    public void onRemoteChoice(int seq, String choice, String peerState) {
        if (peerOrder == null) {
            // The first thing the other player commits is their team preview pick.
            int[] o = null;
            try {
                JsonObject j = JsonParser.parseString(choice).getAsJsonObject();
                if ("preview".equals(peerState) && j.has("preview")) {
                    StringBuilder sb = new StringBuilder();
                    for (var e : j.getAsJsonArray("preview")) sb.append(sb.length() > 0 ? "," : "").append(e.getAsInt());
                    o = peerTeam == null ? null : parseOrder(sb.toString(), peerTeam.size(), pickCount(type, peerTeam.size()));
                }
            } catch (RuntimeException ignored) {
            }
            if (o == null) {
                abort("the other player's team preview pick could not be used");
                return;
            }
            peerOrder = o;
            maybeStartAfterPreview();
            return;
        }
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
        if (!localActor.getMustChoose()) return; // a late answer to a turn already decided (e.g. the timer chose)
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
        if (phase == Phase.PREVIEW) {
            int waited = server.getTickCount() - previewStart;
            if (localOrder == null && waited > PREVIEW_SECONDS * 20) {
                ServerPlayer p = player();
                if (p != null) p.sendSystemMessage(Component.literal("[Battle Nexus] Team preview time is up: your team goes in the order it was built.")
                        .withStyle(ChatFormatting.YELLOW));
                submitPreview(null);
            } else if (localOrder != null && peerOrder == null && waited > (PREVIEW_SECONDS + 60) * 20) {
                abort("the other player never finished team preview");
            }
            return;
        }
        if (phase != Phase.RUNNING) return;
        applyRemoteChoice();
        tickTimers();
        if (revealWaitStart >= 0 && peer.hasPendingReveal() && server.getTickCount() - revealWaitStart > REVEAL_WAIT_TICKS) {
            peer.flushPendingReveal();
            revealWaitStart = -1;
        }
    }

    /** Turn timer, your-time clock and a silent opponent. The timer's moves go through the normal choice path, so both games see them. */
    private void tickTimers() {
        var req = localActor.getRequest();
        boolean mine = req != null && !req.getWait() && localActor.getMustChoose() && localActor.getResponses().isEmpty();
        ServerPlayer p = player();
        if (mine) {
            if (choosingSince < 0) choosingSince = server.getTickCount();
            yourTimeTicks++;
            int turnLeft = TURN_SECONDS - (server.getTickCount() - choosingSince) / 20;
            int yourLeft = YOUR_TIME_SECONDS - yourTimeTicks / 20;
            if (yourLeft <= 0) {
                if (p != null) p.sendSystemMessage(Component.literal("[Battle Nexus] Your time ran out: you lose this battle.").withStyle(ChatFormatting.RED));
                choosingSince = -1;
                localActor.setActionResponses(responses(req, new ForfeitActionResponseFactory()));
                return;
            }
            if (turnLeft <= 0) {
                if (p != null) p.sendSystemMessage(Component.literal("[Battle Nexus] Time's up for this turn: a move was picked for you.").withStyle(ChatFormatting.YELLOW));
                choosingSince = -1;
                localActor.setActionResponses(responses(req, null));
                return;
            }
            if (p != null && server.getTickCount() % 20 == 0 && (turnLeft <= 20 || yourLeft <= 60)) {
                p.displayClientMessage(Component.literal("⏱ " + Math.min(turnLeft, yourLeft) + " s to choose · your time " + (yourLeft / 60) + ":"
                        + String.format("%02d", yourLeft % 60)).withStyle(turnLeft <= 10 || yourLeft <= 30 ? ChatFormatting.RED : ChatFormatting.YELLOW), true);
            }
        } else {
            choosingSince = -1;
        }
        // The other player: their move is due, ours is in, nothing arrives.
        var theirs = remoteActor.getRequest();
        boolean waitingOnThem = !mine && theirs != null && !theirs.getWait() && remoteActor.getMustChoose() && remoteChoices.isEmpty();
        if (waitingOnThem) {
            if (remoteSilentSince < 0) remoteSilentSince = server.getTickCount();
            if (server.getTickCount() - remoteSilentSince > PEER_SILENT_SECONDS * 20) abort("the other player stopped responding");
        } else {
            remoteSilentSince = -1;
        }
    }

    /** Marker: build forfeit answers instead of "default" ones. */
    private static final class ForfeitActionResponseFactory { }

    /** One answer per Pokémon that has to act: "default" (Showdown picks the first legal option) or a forfeit. */
    private static List<ShowdownActionResponse> responses(com.cobblemon.mod.common.battles.ShowdownActionRequest req, ForfeitActionResponseFactory forfeit) {
        int n;
        if (req.getForceSwitch() != null && !req.getForceSwitch().isEmpty()) {
            n = (int) req.getForceSwitch().stream().filter(Boolean::booleanValue).count();
        } else {
            n = req.getActive() == null ? 1 : req.getActive().size();
        }
        List<ShowdownActionResponse> out = new ArrayList<>();
        for (int i = 0; i < Math.max(1, n); i++) {
            out.add(forfeit != null ? new com.cobblemon.mod.common.battles.ForfeitActionResponse() : new com.cobblemon.mod.common.battles.DefaultActionResponse());
        }
        return out;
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
        if (seedForBattle != null) sendPreview(player(), "close"); // a preview still open goes away
        if (phase == Phase.RUNNING || phase == Phase.HANDSHAKE || phase == Phase.INTRO || phase == Phase.PREVIEW) {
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
    public int[] localOrder() { return localOrder; }
    public int[] peerOrder() { return peerOrder; }

    /** Called once both games reported the same winner and final state (e.g. to get the result signed). */
    public void setOnAgreed(Consumer<LockstepBattle> hook) { this.onAgreed = hook == null ? b -> { } : hook; }

    /** Called once when the session closes, whatever the reason (after onAgreed, if the games agreed). */
    public void setOnClosed(Consumer<LockstepBattle> hook) { this.onClosed = hook == null ? b -> { } : hook; }
    PlayerBattleActor localActor() { return localActor; }
}

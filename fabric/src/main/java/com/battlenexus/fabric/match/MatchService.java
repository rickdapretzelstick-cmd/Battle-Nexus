package com.battlenexus.fabric.match;

import com.battlenexus.core.json.MatchJson;
import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.match.SeedProtocol;
import com.battlenexus.core.model.Registration;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.arena.ArenaManager;
import com.battlenexus.fabric.arena.ReturnPoints;
import com.battlenexus.fabric.net.NexusPayloads;
import com.battlenexus.fabric.provenance.WorldIdentity;
import com.battlenexus.fabric.registration.TeamVerifier;
import com.battlenexus.fabric.util.ServerScheduler;
import com.cobblemon.mod.common.api.battles.model.PokemonBattle;
import com.cobblemon.mod.common.api.battles.model.BattleEndResult;
import com.cobblemon.mod.common.api.battles.model.actor.BattleActor;
import com.cobblemon.mod.common.api.storage.party.PartyStore;
import com.cobblemon.mod.common.battles.BattleBuilder;
import com.cobblemon.mod.common.battles.BattleFormat;
import com.cobblemon.mod.common.battles.BattleStartResult;
import com.cobblemon.mod.common.battles.ErroredBattleStart;
import com.cobblemon.mod.common.battles.SuccessfulBattleStart;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import kotlin.Unit;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runs Nexus matches on whoever hosts the world: team check → commit–reveal seed → arena →
 * a real Cobblemon battle on copies of the registered Pokémon → verified record → everyone home.
 *
 * The players' own Pokémon are never in the battle: the battle uses copies decoded from the
 * registered snapshots, so nothing that happens in a Nexus match changes anyone's world.
 */
public final class MatchService {
    public static final int NONCE_WAIT_TICKS = 100;   // 5 s for clients to answer the commitment
    public static final int CAPTURE_WAIT_TICKS = 40;  // 2 s for the replay capture after the battle closes
    public static final int RETURN_DELAY_TICKS = 60;  // 3 s on the pad to read the result
    /** Each player has 90 s to pick a team; then the match is called off and whoever did not pick is named. */
    public static final int PICK_TICKS = 20 * 90;

    public enum State { PICKING, SEEDING, BATTLING, FINISHING, DONE }

    public static final class Match {
        public final UUID id;
        public final MatchRules rules;
        public final TeamVerifier.Strictness strictness;
        final UUID[] players;
        final String[] names;
        @SuppressWarnings("unchecked")
        final List<Registration>[] teams = new List[2];
        State state = State.PICKING;
        String serverNonce;
        String commitment;
        final Map<UUID, String> clientNonces = new LinkedHashMap<>();
        final Set<UUID> expectingNonce = ConcurrentHashMap.newKeySet();
        long seedDeadline;
        int[] seed;
        ArenaManager.Slot slot;
        UUID battleId;
        Instant startedAt;
        UUID disconnected;
        long finishDeadline;
        PokemonBattle battle;
        MatchRecord record;
        long pickDeadline;
        /** The one player who ran out of time picking a team (null if both did, or nobody). */
        UUID noPick;

        Match(UUID id, MatchRules rules, TeamVerifier.Strictness strictness, ServerPlayer a, ServerPlayer b) {
            this.id = id;
            this.rules = rules;
            this.strictness = strictness;
            this.players = new UUID[]{a.getUUID(), b.getUUID()};
            this.names = new String[]{a.getGameProfile().getName(), b.getGameProfile().getName()};
        }

        public State state() { return state; }
        public UUID player(int side) { return players[side]; }
        public String name(int side) { return names[side]; }
        public MatchRecord record() { return record; }
        public UUID battleId() { return battleId; }
        /** Ranked matches use the competitive clauses (species, item, sleep). */
        public boolean ranked() {
            return strictness == TeamVerifier.Strictness.RANKED || strictness == TeamVerifier.Strictness.RANKED_ACCEPTS_LEGACY;
        }
        public boolean involves(UUID p) { return players[0].equals(p) || players[1].equals(p); }
        public int sideOf(UUID p) { return players[0].equals(p) ? 0 : players[1].equals(p) ? 1 : -1; }
        public boolean hasTeam(UUID p) { int s = sideOf(p); return s >= 0 && teams[s] != null; }
        public UUID opponentOf(UUID p) { return players[0].equals(p) ? players[1] : players[0]; }
        public UUID noPick() { return noPick; }
        /** Seconds left to pick a team (0 once teams are locked). */
        public int pickSecondsLeft() {
            return state != State.PICKING ? 0 : (int) Math.max(0, (pickDeadline - ServerScheduler.now()) / 20);
        }
    }

    private static final Map<UUID, Match> MATCHES = new ConcurrentHashMap<>();

    private MatchService() {}

    public static Collection<Match> active() {
        return List.copyOf(MATCHES.values());
    }

    public static Match get(UUID matchId) {
        return MATCHES.get(matchId);
    }

    public static Match matchOf(UUID player) {
        for (Match m : MATCHES.values()) if (m.involves(player) && m.state != State.DONE) return m;
        return null;
    }

    /** Creates a match in the team-picking stage. Both players must be free. */
    public static Match create(ServerPlayer a, ServerPlayer b, MatchRules rules, TeamVerifier.Strictness strictness) {
        return create(UUID.randomUUID(), a, b, rules, strictness);
    }

    /** As above, with the id the Nexus backend issued (so both players' reports name the same match). */
    public static Match create(UUID id, ServerPlayer a, ServerPlayer b, MatchRules rules, TeamVerifier.Strictness strictness) {
        if (a.getUUID().equals(b.getUUID())) throw new IllegalArgumentException("cannot battle yourself");
        String busy = busyReason(a);
        if (busy == null) busy = busyReason(b);
        if (busy != null) throw new IllegalStateException(busy);
        if (MATCHES.containsKey(id)) throw new IllegalStateException("that match id is already in use");
        Match m = new Match(id, rules, strictness, a, b);
        m.pickDeadline = ServerScheduler.now() + PICK_TICKS;
        MATCHES.put(m.id, m);
        return m;
    }

    /** Null when the player can start a match, otherwise why not. */
    public static String busyReason(ServerPlayer p) {
        if (matchOf(p.getUUID()) != null) return p.getGameProfile().getName() + " is already in a Nexus match";
        if (PlayerExtensionsKt.isInBattle(p)) return p.getGameProfile().getName() + " is already in a battle";
        return null;
    }

    /**
     * Sets a player's team (registrations in battle order). Returns problems; empty means accepted.
     * When both teams are in, the seed exchange starts.
     */
    public static List<String> setTeam(MinecraftServer server, Match m, UUID player, List<Registration> team) {
        int side = m.sideOf(player);
        if (side < 0) return List.of("you are not in this match");
        if (m.state != State.PICKING) return List.of("teams are already locked in");
        List<String> problems = new ArrayList<>();
        String size = m.rules.teamSizeProblem(team.size());
        if (size != null) problems.add(size);
        Set<UUID> seen = new java.util.HashSet<>();
        for (Registration r : team) {
            if (!seen.add(r.snapshot().pokemonUuid())) problems.add("the same Pokémon is in the team twice");
            TeamVerifier.Checked c = NexusServices.teamVerifier().check(r, player, m.strictness, server.registryAccess());
            for (String p : c.problems()) problems.add(speciesOf(r) + ": " + p);
        }
        String integration = com.battlenexus.fabric.compat.Integrations.teamProblem(team, m.players[0], m.players[1]);
        if (integration != null) problems.add(integration);
        if (m.ranked()) {
            problems.addAll(com.battlenexus.core.match.FormatClauses.teamProblems(team.stream().map(r -> r.snapshot().profile()).toList()));
        }
        if (!problems.isEmpty()) return problems;
        m.teams[side] = List.copyOf(team);
        if (m.teams[0] != null && m.teams[1] != null) beginSeeding(server, m);
        return List.of();
    }

    private static void beginSeeding(MinecraftServer server, Match m) {
        m.state = State.SEEDING;
        com.battlenexus.fabric.menu.NexusUi.closeTeamPicker(server, m, false);
        m.serverNonce = SeedProtocol.newNonce();
        m.commitment = SeedProtocol.commitment(m.serverNonce);
        for (UUID id : m.players) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null && ServerPlayNetworking.canSend(p, NexusPayloads.MatchCommit.TYPE)) {
                m.expectingNonce.add(id);
                ServerPlayNetworking.send(p, new NexusPayloads.MatchCommit(m.id, m.commitment));
            }
        }
        m.seedDeadline = ServerScheduler.now() + NONCE_WAIT_TICKS;
        notify(server, m, Component.literal("[Battle Nexus] Both teams are in. Agreeing on a fair random seed…").withStyle(ChatFormatting.GRAY));
        if (m.expectingNonce.isEmpty()) launch(server, m);
    }

    /** A client's nonce. Only accepted after the commitment was sent and before the battle starts. */
    public static void onNonce(MinecraftServer server, ServerPlayer from, UUID matchId, String nonce) {
        Match m = MATCHES.get(matchId);
        if (m == null || m.state != State.SEEDING || !m.expectingNonce.contains(from.getUUID())) return;
        if (!nonce.matches("[0-9a-f]{64}")) return;
        m.clientNonces.put(from.getUUID(), nonce);
        m.expectingNonce.remove(from.getUUID());
        if (m.expectingNonce.isEmpty()) launch(server, m);
    }

    /** Called every server tick. */
    public static void tick(MinecraftServer server) {
        long now = ServerScheduler.now();
        for (Match m : MATCHES.values()) {
            if (m.state == State.PICKING && now >= m.pickDeadline) {
                boolean a = m.teams[0] == null, b = m.teams[1] == null;
                m.noPick = a && !b ? m.players[0] : b && !a ? m.players[1] : null;
                cancel(server, m, (a && b ? "Neither player" : m.names[a ? 0 : 1]) + " picked a team in time.");
            } else if (m.state == State.SEEDING && now >= m.seedDeadline) {
                // A client that never answers cannot stall the match; the seed is then fixed by the others.
                m.expectingNonce.clear();
                launch(server, m);
            } else if (m.state == State.FINISHING && (ShowdownBridge.hasCapture(m.battleId) || now >= m.finishDeadline)) {
                finish(server, m);
            }
        }
    }

    private static void launch(MinecraftServer server, Match m) {
        if (m.state != State.SEEDING) return;
        ServerPlayer[] ps = new ServerPlayer[2];
        for (int i = 0; i < 2; i++) {
            ps[i] = server.getPlayerList().getPlayer(m.players[i]);
            if (ps[i] == null) {
                cancel(server, m, m.names[i] + " left before the battle started.");
                return;
            }
        }
        m.seed = SeedProtocol.deriveSeed(m.id, m.serverNonce, m.clientNonces);

        // Decode fresh copies; the host re-checks them right before battle.
        Map<UUID, PartyStore> parties = new HashMap<>();
        UUID[] leads = new UUID[2];
        for (int i = 0; i < 2; i++) {
            PartyStore party = new PartyStore(UUID.randomUUID());
            int slot = 0;
            for (Registration r : m.teams[i]) {
                TeamVerifier.Checked c = NexusServices.teamVerifier().check(r, m.players[i], m.strictness, server.registryAccess());
                if (!c.ok()) {
                    cancel(server, m, m.names[i] + "'s " + speciesOf(r) + " failed the host check: " + String.join("; ", c.problems()));
                    return;
                }
                Pokemon pk = c.pokemon();
                pk.heal();
                party.set(slot++, pk);
                if (leads[i] == null) leads[i] = pk.getUuid();
            }
            parties.put(m.players[i], party);
        }

        try {
            m.slot = ArenaManager.allocate(server);
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.error("[Battle Nexus] could not prepare the arena", e);
            cancel(server, m, "The arena could not be prepared: " + e.getMessage());
            return;
        }
        for (int i = 0; i < 2; i++) ArenaManager.bringIn(ps[i], m.slot, i);

        BattleFormat base = m.rules.gameType() == MatchRules.GameType.DOUBLES
                ? BattleFormat.Companion.getGEN_9_DOUBLES() : BattleFormat.Companion.getGEN_9_SINGLES();
        BattleFormat format = new BattleFormat(base.getMod(), base.getBattleType(),
                com.battlenexus.core.match.FormatClauses.showdownRules(base.getRuleSet(), m.ranked()),
                base.getGen(), m.rules.levelRule().adjustLevel);

        Set<UUID> key = Set.of(m.players[0], m.players[1]);
        ShowdownBridge.expectSeed(key, m.seed);
        BattleStartResult result;
        try {
            result = BattleBuilder.INSTANCE.pvp1v1(ps[0], ps[1], leads[0], leads[1], format, true, true, p -> parties.get(p.getUUID()));
        } catch (RuntimeException e) {
            ShowdownBridge.cancelSeed(key);
            BattleNexusMod.LOG.error("[Battle Nexus] battle failed to start", e);
            cancel(server, m, "The battle failed to start: " + e);
            return;
        }
        if (result instanceof SuccessfulBattleStart ok) {
            PokemonBattle battle = ok.getBattle();
            m.battle = battle;
            m.battleId = battle.getBattleId();
            m.startedAt = Instant.now();
            m.state = State.BATTLING;
            battle.getOnEndHandlers().add(b -> {
                onBattleClosed(m);
                return Unit.INSTANCE;
            });
            notify(server, m, Component.literal("[Battle Nexus] " + m.names[0] + " vs " + m.names[1] + " — " + m.rules.displayName()
                    + ". Seed commitment " + m.commitment.substring(0, 12) + "…").withStyle(ChatFormatting.GOLD));
        } else {
            ShowdownBridge.cancelSeed(key);
            String why = result instanceof ErroredBattleStart err ? describe(err) : String.valueOf(result);
            cancel(server, m, "Cobblemon refused to start the battle: " + why);
        }
    }

    private static void onBattleClosed(Match m) {
        if (m.state != State.BATTLING) return;
        m.state = State.FINISHING;
        // Showdown's endBattle (where the input log is captured) runs right after the end handlers.
        m.finishDeadline = ServerScheduler.now() + CAPTURE_WAIT_TICKS;
    }

    private static void finish(MinecraftServer server, Match m) {
        PokemonBattle b = m.battle;
        MatchRecord.Replay replay = ShowdownBridge.takeCapture(m.battleId);
        if (replay == null) {
            replay = new MatchRecord.Replay(MatchRecord.ReplayStatus.UNAVAILABLE,
                    "Showdown did not report the end of the battle in time", null, List.of());
        }

        UUID winner = null;
        MatchRecord.EndReason reason;
        if (m.disconnected != null) {
            reason = MatchRecord.EndReason.DISCONNECT;
            winner = m.opponentOf(m.disconnected);
        } else {
            for (BattleActor a : b.getWinners()) {
                if (m.involves(a.getUuid())) winner = a.getUuid();
            }
            BattleEndResult end = b.getEndResult();
            if (b.getForfeitedBy() != null || end == BattleEndResult.FORFEIT) {
                reason = MatchRecord.EndReason.FORFEIT;
                if (winner == null && b.getForfeitedBy() != null) winner = m.opponentOf(b.getForfeitedBy().getUuid());
            } else if (end == BattleEndResult.STOPPED) {
                reason = MatchRecord.EndReason.STOPPED;
            } else if (winner == null) {
                reason = MatchRecord.EndReason.TIE;
            } else {
                reason = MatchRecord.EndReason.VICTORY;
            }
        }

        List<MatchRecord.Participant> participants = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            participants.add(new MatchRecord.Participant(m.players[i], m.names[i], "p" + (i + 1),
                    m.teams[i].stream().map(r -> r.snapshot().snapshotHash()).toList(),
                    m.teams[i].stream().map(MatchService::speciesOf).toList()));
        }
        m.record = new MatchRecord(m.id, WorldIdentity.get(server).origin(server).originId(), m.startedAt, Instant.now(),
                m.rules, participants, winner, reason, b.getTurn(),
                new MatchRecord.SeedInfo(m.commitment, m.serverNonce, m.clientNonces, m.seed), replay);
        m.state = State.DONE;
        deliver(server, m.record);

        String outcome = winner == null ? "No winner" : (winner.equals(m.players[0]) ? m.names[0] : m.names[1]) + " wins";
        notify(server, m, Component.literal("[Battle Nexus] " + outcome + " (" + reason.name().toLowerCase() + ", "
                + m.record.turns() + " turns). Replay check: " + replay.status() + ".")
                .withStyle(replay.status() == MatchRecord.ReplayStatus.VERIFIED ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        if (replay.status() != MatchRecord.ReplayStatus.VERIFIED) {
            notify(server, m, Component.literal("  " + replay.detail()).withStyle(ChatFormatting.GRAY));
        }

        ArenaManager.Slot slot = m.slot;
        ServerScheduler.later(RETURN_DELAY_TICKS, s -> {
            for (UUID id : m.players) {
                ServerPlayer p = s.getPlayerList().getPlayer(id);
                if (p != null) ReturnPoints.get(s).returnPlayer(p);
            }
            if (slot != null) ArenaManager.release(s, slot);
            MATCHES.remove(m.id);
        });
    }

    /** Stores the record for each player: locally for the host's own player, on their own computer for everyone else. */
    static void deliver(MinecraftServer server, MatchRecord record) {
        String json = MatchJson.record(record).toString();
        com.battlenexus.fabric.history.HistoryAccess.rememberForSession(record);
        for (MatchRecord.Participant part : record.participants()) {
            if (NexusServices.roster().isLocal(part.uuid())) {
                NexusServices.history().add(part.uuid(), record);
            }
            // Every player's own client also gets the record, the host's included: it checks the seed
            // and, when logged in to the Nexus backend, reports the result from its own side.
            ServerPlayer p = server.getPlayerList().getPlayer(part.uuid());
            if (p != null && ServerPlayNetworking.canSend(p, NexusPayloads.MatchResult.TYPE)) {
                ServerPlayNetworking.send(p, new NexusPayloads.MatchResult(json));
            }
        }
    }

    /** A player left. Before the battle the match is called off; during it, the other player wins. */
    public static void onDisconnect(MinecraftServer server, ServerPlayer p) {
        Match m = matchOf(p.getUUID());
        if (m == null) return;
        switch (m.state) {
            case PICKING, SEEDING -> cancel(server, m, p.getGameProfile().getName() + " left.");
            case BATTLING -> {
                m.disconnected = p.getUUID();
                int otherSide = 1 - m.sideOf(p.getUUID());
                try {
                    m.battle.writeShowdownAction(">forcewin p" + (otherSide + 1));
                } catch (RuntimeException e) {
                    BattleNexusMod.LOG.warn("[Battle Nexus] forcewin failed; Cobblemon will close the battle", e);
                }
            }
            case FINISHING -> {
                // Cobblemon's own disconnect handling may have stopped the battle first. A battle that
                // closed without a winner because someone left is still that player's loss.
                if (m.battle != null && m.battle.getWinners().isEmpty()) m.disconnected = p.getUUID();
            }
            default -> { }
        }
    }

    /** Ends a match that never reached a result and sends everyone back. */
    public static void cancel(MinecraftServer server, Match m, String reason) {
        com.battlenexus.fabric.menu.NexusUi.closeTeamPicker(server, m, true);
        m.state = State.DONE;
        notify(server, m, Component.literal("[Battle Nexus] Match cancelled: " + reason).withStyle(ChatFormatting.RED));
        if (m.battle != null && !m.battle.getEnded()) {
            try { m.battle.stop(); } catch (RuntimeException ignored) { }
        }
        for (UUID id : m.players) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) ReturnPoints.get(server).returnPlayer(p);
        }
        if (m.slot != null) ArenaManager.release(server, m.slot);
        MATCHES.remove(m.id);
    }

    /** Server stopping: nobody stays in the arena. */
    public static void shutdown(MinecraftServer server) {
        for (Match m : List.copyOf(MATCHES.values())) {
            for (UUID id : m.players) {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p != null) ReturnPoints.get(server).returnPlayer(p);
            }
        }
        MATCHES.clear();
    }

    private static void notify(MinecraftServer server, Match m, Component text) {
        for (UUID id : m.players) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) p.sendSystemMessage(text);
        }
    }

    static String speciesOf(Registration r) {
        String s = r.snapshot().profile().species();
        int colon = s.indexOf(':');
        String name = colon >= 0 ? s.substring(colon + 1) : s;
        return name.isEmpty() ? s : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static String describe(ErroredBattleStart err) {
        List<String> parts = new ArrayList<>();
        err.getErrors().forEach(e -> parts.add(e.getClass().getSimpleName()));
        return parts.isEmpty() ? "unknown reason" : String.join(", ", parts);
    }
}

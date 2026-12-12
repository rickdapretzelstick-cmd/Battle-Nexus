package com.battlenexus.fabric.gametest;

import com.battlenexus.fabric.arena.ArenaManager;
import com.battlenexus.fabric.lockstep.RemoteBattleActor;
import com.battlenexus.fabric.match.ShowdownBridge;
import com.battlenexus.fabric.practice.PracticeService;
import com.cobblemon.mod.common.api.battles.model.PokemonBattle;
import com.cobblemon.mod.common.api.battles.model.actor.BattleActor;
import com.cobblemon.mod.common.api.battles.model.ai.BattleAI;
import com.cobblemon.mod.common.api.moves.Moves;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.battles.ActiveBattlePokemon;
import com.cobblemon.mod.common.battles.BattleFormat;
import com.cobblemon.mod.common.battles.BattleRegistry;
import com.cobblemon.mod.common.battles.BattleSide;
import com.cobblemon.mod.common.battles.InBattleMove;
import com.cobblemon.mod.common.battles.MoveActionResponse;
import com.cobblemon.mod.common.battles.ShowdownActionResponse;
import com.cobblemon.mod.common.battles.ShowdownMoveset;
import com.cobblemon.mod.common.battles.SuccessfulBattleStart;
import com.cobblemon.mod.common.battles.SwitchActionResponse;
import com.cobblemon.mod.common.battles.actor.PlayerBattleActor;
import com.cobblemon.mod.common.battles.pokemon.BattlePokemon;
import com.cobblemon.mod.common.entity.npc.NPCBattleActor;
import com.cobblemon.mod.common.entity.npc.NPCEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.gson.JsonObject;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.UnaryOperator;

/**
 * Phase 0 of docs/LOCKSTEP_PLAN.md: can two separate worlds play "the same" battle?
 *
 * World A: player A (team Alpha, the real Pokémon) against an NPC standing in for B (team Bravo,
 * rebuilt from JSON as if it arrived over the network). World B is the mirror image: an NPC with
 * Alpha rebuilt from JSON on side 1, player B with the real Bravo on side 2. Both get the same seed
 * and the same choices each turn. If Showdown's logs match line for line, lockstep is possible.
 * A third battle with another seed must differ, or the comparison proves nothing.
 */
public final class LockstepGameTests implements FabricGameTest {

    private static final int[] SEED = {1234, 5678, 9012, 3456};
    private static final int[] OTHER_SEED = {4321, 8765, 2109, 6543};

    private static void check(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(message);
    }

    // ---- teams: moves with accuracy rolls, crits, side-effect chances and damage rolls, plus items ----

    private static List<Pokemon> alpha() {
        return List.of(
                mon("garchomp level=50", "life_orb", "earthquake", "dragonclaw", "stoneedge", "firefang"),
                mon("lucario level=50", "focus_sash", "closecombat", "aurasphere", "flashcannon", "crunch"));
    }

    private static List<Pokemon> bravo() {
        return List.of(
                mon("tyranitar level=50", "leftovers", "crunch", "stoneedge", "earthquake", "icebeam"),
                mon("gengar level=50", "kings_rock", "shadowball", "sludgebomb", "thunderbolt", "focusblast"));
    }

    private static Pokemon mon(String props, String item, String... moves) {
        Pokemon p = PokemonProperties.Companion.parse(props).create();
        p.getMoveSet().clear();
        for (int i = 0; i < moves.length; i++) p.getMoveSet().setMove(i, Moves.INSTANCE.getByName(moves[i]).create());
        var id = ResourceLocation.fromNamespaceAndPath("cobblemon", item);
        check(BuiltInRegistries.ITEM.containsKey(id), "no item " + id);
        p.swapHeldItem(new ItemStack(BuiltInRegistries.ITEM.get(id)), false, false);
        return p;
    }

    /** What the opponent's world gets: the Pokémon written to JSON and read back, like a network message. */
    private static List<Pokemon> overTheWire(List<Pokemon> team, RegistryAccess access) {
        List<Pokemon> out = new ArrayList<>();
        for (Pokemon p : team) {
            String json = p.saveToJSON(access, new JsonObject()).toString();
            out.add(Pokemon.Companion.loadFromJSON(access, com.google.gson.JsonParser.parseString(json).getAsJsonObject()));
        }
        return out;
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

    // ---- the same choice on every machine: a fixed function of the turn and the team ----

    private static ShowdownActionResponse choose(int turn, int salt, ShowdownMoveset moveset, ActiveBattlePokemon user) {
        List<InBattleMove> usable = new ArrayList<>();
        for (InBattleMove m : moveset.getMoves()) if (m.canBeUsed()) usable.add(m);
        if (usable.isEmpty()) return new MoveActionResponse("struggle", null, null);
        InBattleMove move = usable.get(Math.floorMod(turn * 7 + salt, usable.size()));
        // Single-target moves must name their target (as Cobblemon's own AI does); spread moves name none.
        var targets = move.getTargets(user);
        String target = targets == null || targets.isEmpty() ? null : targets.get(0).getPNX();
        return new MoveActionResponse(move.getId(), target, null);
    }

    /** First Pokémon in team order that can still fight: the same answer in both worlds. */
    private static SwitchActionResponse switchIn(BattleActor actor) {
        for (BattlePokemon b : actor.getPokemonList()) {
            boolean active = false;
            for (ActiveBattlePokemon a : actor.getActivePokemon()) active |= a.getBattlePokemon() == b;
            if (b.getHealth() > 0 && !active) return new SwitchActionResponse(b.getUuid());
        }
        throw new IllegalStateException("nobody left to switch in");
    }

    /** Answers whenever this side is asked: the player's client in one world, the network in the other. */
    private static void drive(PokemonBattle battle, BattleActor pa, int salt, int round) {
        com.battlenexus.fabric.util.ServerScheduler.later(5, srv -> {
            if (round > 4000 || battle.getEnded()) return;
            var req = pa.getRequest();
            if (pa.getMustChoose() && req != null && !req.getWait() && pa.getResponses().isEmpty()) {
                if (req.getForceSwitch() != null && req.getForceSwitch().contains(Boolean.TRUE)) {
                    pa.setActionResponses(List.of(switchIn(pa)));
                } else if (req.getActive() != null && !req.getActive().isEmpty()) {
                    pa.setActionResponses(List.of(choose(battle.getTurn(), salt, req.getActive().get(0), pa.getActivePokemon().get(0))));
                }
            }
            drive(battle, pa, salt, round + 1);
        });
    }

    /** An NPC on one pad of an arena stadium, facing the other pad (as practice trainers stand). */
    private static NPCEntity npc(ArenaManager.Slot slot, int side, ServerLevel level, String name) {
        NPCEntity npc = new NPCEntity(level);
        var pos = slot.trainerPos(side);
        npc.moveTo(pos.x, pos.y, pos.z, slot.trainerYaw(side), 0f);
        npc.setNpc(com.cobblemon.mod.common.api.npc.NPCClasses.getByIdentifier(PracticeService.NPC_CLASS));
        npc.initialize(1);
        npc.setMovable(false);
        npc.setInvulnerable(true);
        npc.setCustomName(Component.literal(name));
        check(level.addFreshEntity(npc), "could not spawn " + name);
        return npc;
    }

    private static BattleFormat format() {
        BattleFormat base = BattleFormat.Companion.getGEN_9_SINGLES();
        return new BattleFormat(base.getMod(), base.getBattleType(), base.getRuleSet(), base.getGen(), 50);
    }

    private static PokemonBattle start(BattleActor side1, BattleActor side2) {
        var result = BattleRegistry.startBattle(format(), new BattleSide(side1), new BattleSide(side2), false);
        check(result instanceof SuccessfulBattleStart, "battle did not start: " + result);
        return ((SuccessfulBattleStart) result).getBattle();
    }

    // ---- log comparison ----

    private static final Pattern UUID_RE = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    /**
     * Removes what may legitimately differ between the two worlds: who is a player and who an NPC
     * (the |player| lines and display names), and Pokémon UUIDs, numbered by first appearance instead
     * (a lockstep choice names a Pokémon by its slot, so only the order has to match).
     */
    private static List<String> normalise(List<String> log, Map<String, String> names) {
        Map<String, String> ids = new LinkedHashMap<>();
        List<String> out = new ArrayList<>();
        for (String line : log) {
            if (line.startsWith("|player|") || line.startsWith("|j|") || line.startsWith("|J|") || line.isBlank()) continue;
            for (var e : names.entrySet()) line = line.replace(e.getKey(), e.getValue());
            Matcher m = UUID_RE.matcher(line);
            StringBuilder sb = new StringBuilder();
            while (m.find()) m.appendReplacement(sb, ids.computeIfAbsent(m.group(), k -> "mon" + ids.size()));
            m.appendTail(sb);
            out.add(sb.toString());
        }
        return out;
    }

    private static String firstDifference(List<String> a, List<String> b) {
        int n = Math.min(a.size(), b.size());
        for (int i = 0; i < n; i++) {
            if (!a.get(i).equals(b.get(i))) {
                return "line " + i + ": A='" + a.get(i) + "' B='" + b.get(i) + "' (context A: " + a.subList(Math.max(0, i - 3), i) + ")";
            }
        }
        return a.size() == b.size() ? null : "lengths " + a.size() + " vs " + b.size();
    }

    private static String state(PokemonBattle b) {
        StringBuilder sb = new StringBuilder();
        for (BattleActor a : b.getActors()) {
            sb.append(a.getClass().getSimpleName()).append(" req=").append(a.getRequest() != null)
                    .append(a.getRequest() != null ? " wait=" + a.getRequest().getWait() + " force=" + a.getRequest().getForceSwitch()
                            + " active=" + (a.getRequest().getActive() == null ? "null" : a.getRequest().getActive().size()) : "")
                    .append(" must=").append(a.getMustChoose()).append(" resp=").append(a.getResponses());
            for (ActiveBattlePokemon ap : a.getActivePokemon()) {
                sb.append(" [").append(ap.getBattlePokemon() == null ? "no mon" : ap.getBattlePokemon().getHealth() + "hp").append("]");
            }
            sb.append("; ");
        }
        sb.append("showdown=").append(ShowdownBridge.debugState(b.getBattleId()));
        return sb.toString();
    }

    private static long turnLines(List<String> log) {
        return log.stream().filter(l -> l.startsWith("|turn|")).count();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 12000)
    public void sameSeedAndChoicesGiveTheSameBattleInTwoWorlds(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerLevel level = ArenaManager.level(server);
        RegistryAccess access = level.registryAccess();
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        ServerPlayer c = helper.makeMockServerPlayerInLevel();

        List<Pokemon> alphaReal = alpha();
        List<Pokemon> bravoReal = bravo();
        List<Pokemon> alphaWire = overTheWire(alphaReal, access);
        List<Pokemon> bravoWire = overTheWire(bravoReal, access);
        for (int i = 0; i < alphaReal.size(); i++) {
            check(alphaWire.get(i).getUuid().equals(alphaReal.get(i).getUuid()), "JSON copy changed a Pokémon's UUID");
            // Everything Cobblemon saves (IVs, EVs, nature, ability, moves, item, friendship...) survives the trip.
            String before = alphaReal.get(i).saveToJSON(access, new JsonObject()).toString();
            String after = alphaWire.get(i).saveToJSON(access, new JsonObject()).toString();
            check(before.equals(after), "JSON copy differs: " + before + " vs " + after);
        }

        // Each "world" gets its own stadium. Alpha stands on pad 0 and is side 1 in both worlds.
        ArenaManager.Slot slotA = ArenaManager.allocate(server), slotB = ArenaManager.allocate(server), slotC = ArenaManager.allocate(server);
        ArenaManager.bringIn(a, slotA, 0);
        ArenaManager.bringIn(b, slotB, 1);
        ArenaManager.bringIn(c, slotC, 0);

        // World A: player A (Alpha) vs NPC (Bravo, from the wire).
        NPCEntity npcB = npc(slotA, 1, level, "Bravo");
        PlayerBattleActor pA = new PlayerBattleActor(a.getUUID(), battleCopies(alphaReal));
        ShowdownBridge.expectSeed(Set.of(a.getUUID()), SEED);
        RemoteBattleActor rB = new RemoteBattleActor(npcB, battleCopies(bravoWire));
        PokemonBattle worldA = start(pA, rB);

        // World B: NPC (Alpha, from the wire) vs player B (Bravo).
        NPCEntity npcA = npc(slotB, 0, level, "Alpha");
        PlayerBattleActor pB = new PlayerBattleActor(b.getUUID(), battleCopies(bravoReal));
        ShowdownBridge.expectSeed(Set.of(b.getUUID()), SEED);
        RemoteBattleActor rA = new RemoteBattleActor(npcA, battleCopies(alphaWire));
        PokemonBattle worldB = start(rA, pB);

        // Control: world A's shape again, but another seed. Must play out differently.
        NPCEntity npcB2 = npc(slotC, 1, level, "Bravo");
        PlayerBattleActor pC = new PlayerBattleActor(c.getUUID(), battleCopies(overTheWire(alphaReal, access)));
        ShowdownBridge.expectSeed(Set.of(c.getUUID()), OTHER_SEED);
        RemoteBattleActor rB2 = new RemoteBattleActor(npcB2, battleCopies(overTheWire(bravoReal, access)));
        PokemonBattle control = start(pC, rB2);

        // Alpha's side always uses salt 0 and Bravo's salt 1, whoever holds it locally.
        drive(worldA, pA, 0, 0);
        drive(worldA, rB, 1, 0);
        drive(worldB, rA, 0, 0);
        drive(worldB, pB, 1, 0);
        drive(control, pC, 0, 0);
        drive(control, rB2, 1, 0);

        String aName = a.getName().getString(), bName = b.getName().getString(), cName = c.getName().getString();
        List<List<String>> logs = new ArrayList<>(List.of(List.of(), List.of(), List.of()));
        helper.succeedWhen(() -> {
            check(worldA.getEnded() && worldB.getEnded() && control.getEnded(),
                    "still running: A turn " + worldA.getTurn() + ", B turn " + worldB.getTurn() + ", control turn " + control.getTurn()
                            + " | B: " + state(worldB));
            if (logs.get(0).isEmpty()) {
                List<String> la = ShowdownBridge.takeLog(worldA.getBattleId());
                List<String> lb = ShowdownBridge.takeLog(worldB.getBattleId());
                List<String> lc = ShowdownBridge.takeLog(control.getBattleId());
                check(la != null && lb != null && lc != null, "a seeded battle's log was not captured (seed not applied?) A="
                        + (la != null) + " B=" + (lb != null) + " control=" + (lc != null));
                logs.set(0, normalise(la, Map.of(aName, "ALPHA", "Bravo", "BRAVO")));
                logs.set(1, normalise(lb, Map.of("Alpha", "ALPHA", bName, "BRAVO")));
                logs.set(2, normalise(lc, Map.of(cName, "ALPHA", "Bravo", "BRAVO")));
                npcA.discard();
                npcB.discard();
                npcB2.discard();
                for (var p : List.of(a, b, c)) com.battlenexus.fabric.arena.ReturnPoints.get(server).returnPlayer(p);
                ArenaManager.release(server, slotA);
                ArenaManager.release(server, slotB);
                ArenaManager.release(server, slotC);
                StringBuilder dump = new StringBuilder();
                for (String l : logs.get(0)) dump.append(l).append('\n');
                com.battlenexus.fabric.BattleNexusMod.LOG.info("[Battle Nexus] lockstep spike, world A log ({} turns):\n{}", turnLines(logs.get(0)), dump);
            }
            check(turnLines(logs.get(0)) >= 2, "battle too short to prove anything: " + logs.get(0));
            String diff = firstDifference(logs.get(0), logs.get(1));
            check(diff == null, "the two worlds played different battles: " + diff);
            check(firstDifference(logs.get(0), logs.get(2)) != null, "another seed gave the identical battle: the comparison proves nothing");
        });
    }
    // ======== phase 1: two lockstep sessions that only talk through messages ========

    /** Messages from one player's game to the other's, one tick later, optionally altered on the way. */
    private static java.util.function.Consumer<String> link(ServerPlayer to, UnaryOperator<String> tamper) {
        return msg -> com.battlenexus.fabric.util.ServerScheduler.later(1,
                srv -> com.battlenexus.fabric.lockstep.LockstepService.receive(srv, to.getUUID(), tamper.apply(msg)));
    }

    static void giveTeam(ServerPlayer p, List<Pokemon> team) {
        var party = com.cobblemon.mod.common.util.PlayerExtensionsKt.party(p);
        party.clearParty();
        List<String> keys = new java.util.ArrayList<>();
        for (Pokemon mon : team) {
            // Caught by this player: the capture is in its provenance, as the tracker writes it in play.
            com.battlenexus.fabric.provenance.ProvenanceStore.write(mon, com.battlenexus.core.provenance.ProvenanceChain.empty().append(
                    com.battlenexus.core.provenance.ProvenanceEntry.Type.ACQUIRE, com.battlenexus.core.provenance.AcquisitionMethod.CAPTURE,
                    mon.getUuid(), p.getUUID(), "sp:test", 1, mon.getSpecies().getResourceIdentifier().toString(), mon.getLevel(),
                    "ball=cobblemon:poke_ball"));
            check(party.add(mon), "party add failed");
        }
        // Registered and made the battle team, as a player does in the Team tab: online battles use only that.
        // A mock player has no game of its own to keep registrations in: they're registered into a scratch
        // store and handed to the roster as that player's, as the other registration tests do.
        var regs = new java.util.ArrayList<com.battlenexus.core.model.Registration>();
        for (Pokemon mon : team) regs.add(registerFor(p, mon));
        for (var r : regs) keys.add(r.key());
        com.battlenexus.fabric.NexusServices.roster().injectRemote(p.getUUID(), regs);
        com.battlenexus.fabric.registration.TeamBook.setTeam(p.getUUID(), 0, keys);
        com.battlenexus.fabric.registration.TeamBook.setActive(p.getUUID(), 0);
    }

    /** Registers {@code mon} for {@code p} into a scratch store; null when refused (with the reason thrown). */
    private static com.battlenexus.core.model.Registration registerFor(ServerPlayer p, Pokemon mon) {
        try {
            var service = new com.battlenexus.fabric.registration.RegistrationService(
                    new com.battlenexus.fabric.backend.LocalFileBackend(java.nio.file.Files.createTempDirectory("bn-lockstep-test")),
                    new com.battlenexus.fabric.cobblemon.CobblemonSpeciesData());
            var res = service.register(p.server, p.getUUID(), mon);
            if (res instanceof com.battlenexus.fabric.registration.RegistrationService.Accepted ok) return ok.registration();
            throw new AssertionError("registration refused: " + res);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** Plays the local player's side, as their client would: same scripted choices as phase 0. */
    private static void playLocal(ServerPlayer p, int salt, int round) {
        com.battlenexus.fabric.util.ServerScheduler.later(5, srv -> {
            var s = com.battlenexus.fabric.lockstep.LockstepService.sessionOf(p.getUUID());
            if (round > 4000 || s == null) return;
            if (s.battle() != null && !s.battle().getEnded()) {
                for (BattleActor actor : s.battle().getActors()) {
                    if (actor instanceof PlayerBattleActor pa && pa.getUuid().equals(p.getUUID())) {
                        var req = pa.getRequest();
                        if (pa.getMustChoose() && req != null && !req.getWait() && pa.getResponses().isEmpty()) {
                            if (req.getForceSwitch() != null && req.getForceSwitch().contains(Boolean.TRUE)) {
                                pa.setActionResponses(List.of(switchIn(pa)));
                            } else if (req.getActive() != null && !req.getActive().isEmpty()) {
                                pa.setActionResponses(List.of(choose(s.battle().getTurn(), salt, req.getActive().get(0), pa.getActivePokemon().get(0))));
                            }
                        }
                    }
                }
            }
            playLocal(p, salt, round + 1);
        });
    }

    private record Duel(ServerPlayer a, ServerPlayer b,
                        com.battlenexus.fabric.lockstep.LockstepBattle sa, com.battlenexus.fabric.lockstep.LockstepBattle sb) { }

    private static Duel duel(GameTestHelper helper, UnaryOperator<String> tamperAtoB) {
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        giveTeam(a, alpha());
        giveTeam(b, bravo());
        java.util.UUID match = java.util.UUID.randomUUID();
        var singles = com.battlenexus.core.match.MatchRules.GameType.SINGLES;
        var lv50 = com.battlenexus.core.match.MatchRules.LevelRule.LEVEL_50;
        String whyA = com.battlenexus.fabric.lockstep.LockstepService.start(a, match, b.getUUID(), singles, lv50, link(b, tamperAtoB));
        String whyB = com.battlenexus.fabric.lockstep.LockstepService.start(b, match, a.getUUID(), singles, lv50, link(a, UnaryOperator.identity()));
        check(whyA == null && whyB == null, "lockstep refused: " + whyA + " / " + whyB);
        var sa = com.battlenexus.fabric.lockstep.LockstepService.sessionOf(a.getUUID());
        var sb = com.battlenexus.fabric.lockstep.LockstepService.sessionOf(b.getUUID());
        playLocal(a, 0, 0);
        playLocal(b, 1, 0);
        return new Duel(a, b, sa, sb);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 12000)
    public void teamPreviewLeadIsHiddenUntilBothPickAndBothGamesUseIt(GameTestHelper helper) {
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        giveTeam(a, alpha());
        giveTeam(b, bravo());
        int last = alpha().size() - 1;
        StringBuilder order = new StringBuilder().append(last);
        for (int i = 0; i < last; i++) order.append(',').append(i);
        com.battlenexus.fabric.lockstep.LockstepBattle.TEST_PICKS.put(a.getUUID(), order.toString()); // A leads with its last Pokémon
        java.util.UUID match = java.util.UUID.randomUUID();
        var singles = com.battlenexus.core.match.MatchRules.GameType.SINGLES;
        var lv50 = com.battlenexus.core.match.MatchRules.LevelRule.LEVEL_50;
        check(com.battlenexus.fabric.lockstep.LockstepService.start(a, match, b.getUUID(), singles, lv50, link(b, UnaryOperator.identity())) == null, "A refused");
        check(com.battlenexus.fabric.lockstep.LockstepService.start(b, match, a.getUUID(), singles, lv50, link(a, UnaryOperator.identity())) == null, "B refused");
        var sa = com.battlenexus.fabric.lockstep.LockstepService.sessionOf(a.getUUID());
        var sb = com.battlenexus.fabric.lockstep.LockstepService.sessionOf(b.getUUID());
        playLocal(a, 0, 0);
        playLocal(b, 1, 0);
        String leadSpecies = alpha().get(last).getSpecies().getName();
        Duel d = new Duel(a, b, sa, sb);
        var home = a.position();
        boolean[] leadSeen = {false};
        helper.succeedWhen(() -> {
            if (!leadSeen[0]) {
                check(sa.battle() != null && sb.battle() != null, "battle not started yet (" + sa.phase() + " / " + sb.phase() + ")");
                check(sa.localOrder()[0] == last && sb.peerOrder()[0] == last, "B's game did not get A's lead pick");
                check(sb.peerOrder().length == alpha().size(), "singles must bring the whole team");
                // In B's world, A's side (the opponent stand-in) sends out the picked lead.
                var opp = sb.battle().getActors();
                boolean found = false;
                for (BattleActor actor : opp) {
                    if (!(actor instanceof PlayerBattleActor)) {
                        check(actor.getPokemonList().get(0).getEffectedPokemon().getSpecies().getName().equals(leadSpecies),
                                "B's game sees A lead with " + actor.getPokemonList().get(0).getEffectedPokemon().getSpecies().getName());
                        found = true;
                    }
                }
                check(found, "no opponent side in B's game");
                leadSeen[0] = true;
            }
            checkFinishedBattle(d, home);
        });
    }

    private static final com.battlenexus.fabric.lockstep.LockstepBattle.Phase CLOSED = com.battlenexus.fabric.lockstep.LockstepBattle.Phase.CLOSED;

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 12000)
    public void lockstepBattleIsPlayedThroughMessagesOnly(GameTestHelper helper) {
        Duel d = duel(helper, UnaryOperator.identity());
        var home = d.a().position();
        helper.succeedWhen(() -> checkFinishedBattle(d, home));
    }

    private static void checkFinishedBattle(Duel d, net.minecraft.world.phys.Vec3 home) {
        {
            check(d.sa().abortReason() == null && d.sb().abortReason() == null,
                    "called off: A '" + d.sa().abortReason() + "', B '" + d.sb().abortReason() + "'");
            check(d.sa().phase() == CLOSED && d.sb().phase() == CLOSED, "phases " + d.sa().phase() + " / " + d.sb().phase()
                    + (d.sa().battle() != null ? " A turn " + d.sa().battle().getTurn() : "") + (d.sb().battle() != null ? " B turn " + d.sb().battle().getTurn() : "")
                    + " sent/applied A " + d.sa().choicesSent() + "/" + d.sa().choicesApplied() + " B " + d.sb().choicesSent() + "/" + d.sb().choicesApplied());
            check(d.sa().isSide1() != d.sb().isSide1(), "both games took the same side");
            check(d.sa().localWinnerSide() != null && d.sa().localWinnerSide() != 0, "no winner");
            check(d.sa().localWinnerSide().equals(d.sb().localWinnerSide()), "the games disagree on the winner");
            check(!d.sa().disagreed() && !d.sb().disagreed(), "the games disagree on the final state");
            check(d.sa().choicesSent() == d.sb().choicesApplied() && d.sb().choicesSent() == d.sa().choicesApplied(),
                    "moves lost on the way: A sent " + d.sa().choicesSent() + ", B used " + d.sb().choicesApplied()
                            + "; B sent " + d.sb().choicesSent() + ", A used " + d.sa().choicesApplied());
            check(d.sa().finalLog() != null && d.sb().finalLog() != null, "battle logs not captured");
            List<String> la = normalise(d.sa().finalLog(), Map.of()), lb = normalise(d.sb().finalLog(), Map.of());
            check(turnLines(la) >= 2, "battle too short: " + la);
            String diff = firstDifference(la, lb);
            check(diff == null, "the two worlds played different battles: " + diff);
            check(!ArenaManager.isInArena(d.a()) && !ArenaManager.isInArena(d.b()), "a player was left in the arena");
            check(d.a().position().distanceTo(home) < 0.01, "player A was not returned home");
            check(com.battlenexus.fabric.lockstep.LockstepService.sessionOf(d.a().getUUID()) == null, "session not cleaned up");
        }
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4000)
    public void aMoveChangedOnTheWayVoidsTheBattle(GameTestHelper helper) {
        Duel d = duel(helper, msg -> {
            JsonObject o = com.google.gson.JsonParser.parseString(msg).getAsJsonObject();
            if (o.get("t").getAsString().equals("reveal")) o.addProperty("choice", "[{\"a\":\"forfeit\"}]");
            return o.toString();
        });
        helper.succeedWhen(() -> {
            check(d.sb().abortReason() != null && d.sb().abortReason().contains("does not match"), "B accepted a changed move: " + d.sb().abortReason());
            check(d.sa().abortReason() != null, "A was not told the battle is void");
            check(d.sa().phase() == CLOSED && d.sb().phase() == CLOSED, "not closed: " + d.sa().phase() + " / " + d.sb().phase());
            check(!ArenaManager.isInArena(d.a()) && !ArenaManager.isInArena(d.b()), "a player was left in the arena");
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 4000)
    public void aTeamThatDiffersBetweenTheGamesIsCaughtAsADesync(GameTestHelper helper) {
        // B's game is shown A's team in another order: it simulates a different battle from the first decision.
        Duel d = duel(helper, msg -> {
            JsonObject o = com.google.gson.JsonParser.parseString(msg).getAsJsonObject();
            if (!o.get("t").getAsString().equals("hello")) return msg;
            com.google.gson.JsonArray team = o.getAsJsonArray("team"), reversed = new com.google.gson.JsonArray();
            for (int i = team.size() - 1; i >= 0; i--) reversed.add(team.get(i));
            o.add("team", reversed);
            return o.toString();
        });
        helper.succeedWhen(() -> {
            String why = d.sa().abortReason() != null ? d.sa().abortReason() : d.sb().abortReason();
            check(why != null && why.contains("desync"), "the different team was not caught: A '" + d.sa().abortReason() + "' B '" + d.sb().abortReason() + "'");
            check(d.sa().localWinnerSide() == null && d.sb().localWinnerSide() == null, "a result was recorded for a desynced battle");
            check(d.sa().phase() == CLOSED && d.sb().phase() == CLOSED, "not closed");
        });
    }

    // ======== serverless phase 3: the same battle, every message over real UDP ========

    private record UdpDuel(Duel duel, com.battlenexus.core.net.PeerConnection ca, com.battlenexus.core.net.PeerConnection cb,
                           com.battlenexus.core.net.RelayNode relay, List<AutoCloseable> cleanup) {
        void close() {
            for (AutoCloseable c : cleanup) {
                try { c.close(); } catch (Exception ignored) { }
            }
        }
    }

    /**
     * Two players' games, each with its own UDP socket, connected by {@code PeerConnection} (hole punch,
     * encryption, reliability) with a volunteer relay on a third socket. With {@code blockDirect}, a
     * firewall drops everything between the two players' sockets, so only the relay can carry the battle.
     */
    private static UdpDuel duelOverUdp(GameTestHelper helper, boolean blockDirect) {
        try {
            var lo = java.net.InetAddress.getLoopbackAddress();
            var sa = new com.battlenexus.core.net.SocketDatagrams(new java.net.InetSocketAddress(lo, 0));
            var sb = new com.battlenexus.core.net.SocketDatagrams(new java.net.InetSocketAddress(lo, 0));
            var sr = new com.battlenexus.core.net.SocketDatagrams(new java.net.InetSocketAddress(lo, 0));
            var relay = new com.battlenexus.core.net.RelayNode();
            var mr = new com.battlenexus.core.net.PeerMux(sr);
            mr.serveRelay(relay);
            com.battlenexus.core.net.Datagrams aIo = blockDirect
                    ? com.battlenexus.core.net.Datagrams.blocking(sa, x -> x.equals(sb.localAddress()), () -> true) : sa;
            var ma = new com.battlenexus.core.net.PeerMux(aIo);
            var mb = new com.battlenexus.core.net.PeerMux(sb);

            ServerPlayer a = helper.makeMockServerPlayerInLevel();
            ServerPlayer b = helper.makeMockServerPlayerInLevel();
            giveTeam(a, alpha());
            giveTeam(b, bravo());
            var server = helper.getLevel().getServer();
            java.util.UUID match = java.util.UUID.randomUUID();
            byte[] pair = com.battlenexus.core.net.PeerMux.pairId(match.toString());
            var opts = com.battlenexus.core.net.PeerConnection.Options.DEFAULT;
            var ca = ma.connect(pair, sb.localAddress(), sr.localAddress(), opts,
                    msg -> com.battlenexus.fabric.lockstep.LockstepService.receive(server, a.getUUID(), msg));
            var cb = mb.connect(pair, sa.localAddress(), sr.localAddress(), opts,
                    msg -> com.battlenexus.fabric.lockstep.LockstepService.receive(server, b.getUUID(), msg));

            var singles = com.battlenexus.core.match.MatchRules.GameType.SINGLES;
            var lv50 = com.battlenexus.core.match.MatchRules.LevelRule.LEVEL_50;
            String whyA = com.battlenexus.fabric.lockstep.LockstepService.start(a, match, b.getUUID(), singles, lv50, ca::send);
            String whyB = com.battlenexus.fabric.lockstep.LockstepService.start(b, match, a.getUUID(), singles, lv50, cb::send);
            check(whyA == null && whyB == null, "lockstep refused: " + whyA + " / " + whyB);
            var sessA = com.battlenexus.fabric.lockstep.LockstepService.sessionOf(a.getUUID());
            var sessB = com.battlenexus.fabric.lockstep.LockstepService.sessionOf(b.getUUID());
            playLocal(a, 0, 0);
            playLocal(b, 1, 0);
            return new UdpDuel(new Duel(a, b, sessA, sessB), ca, cb, relay, List.of(ma, mb, mr, sa, sb, sr));
        } catch (java.io.IOException e) {
            throw new AssertionError("could not open UDP sockets: " + e);
        }
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 12000)
    public void lockstepBattleIsPlayedOverUdp(GameTestHelper helper) {
        UdpDuel u = duelOverUdp(helper, false);
        var home = u.duel().a().position();
        helper.succeedWhen(() -> {
            checkFinishedBattle(u.duel(), home);
            check(u.ca().path() == com.battlenexus.core.net.PeerConnection.Path.DIRECT
                    && u.cb().path() == com.battlenexus.core.net.PeerConnection.Path.DIRECT,
                    "expected a direct path, got " + u.ca().path() + " / " + u.cb().path());
            check(u.relay().forwardedPackets() == 0, "the relay carried traffic on an open path");
            u.close();
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 12000)
    public void lockstepBattleMovesToTheRelayWhenThereIsNoDirectPath(GameTestHelper helper) {
        UdpDuel u = duelOverUdp(helper, true);
        var home = u.duel().a().position();
        helper.succeedWhen(() -> {
            checkFinishedBattle(u.duel(), home);
            check(u.ca().path() == com.battlenexus.core.net.PeerConnection.Path.RELAY
                    && u.cb().path() == com.battlenexus.core.net.PeerConnection.Path.RELAY,
                    "expected the relay, got " + u.ca().path() + " / " + u.cb().path());
            check(u.relay().forwardedPackets() > 10, "the relay forwarded only " + u.relay().forwardedPackets() + " packets");
            u.close();
        });
    }

    // ======== serverless phase 4: accounts, signed results, records ========

    /** Stands in for Mojang: mock players have no real Mojang certificates. Signs exactly as Mojang does. */
    private static final class TestAuthority {
        final java.security.KeyPair key = rsa();

        static java.security.KeyPair rsa() {
            try {
                var g = java.security.KeyPairGenerator.getInstance("RSA");
                g.initialize(2048);
                return g.generateKeyPair();
            } catch (java.security.GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }

        com.battlenexus.core.identity.MojangTrust trust() {
            return com.battlenexus.core.identity.MojangTrust.ofKeys(List.of(key.getPublic()));
        }

        com.battlenexus.core.identity.LocalIdentity identity(ServerPlayer p) {
            var kp = rsa();
            long expires = System.currentTimeMillis() + 48 * 3600_000L;
            var unsigned = new com.battlenexus.core.identity.PlayerCertificate(p.getUUID(), expires, kp.getPublic().getEncoded(), new byte[0]);
            try {
                var s = java.security.Signature.getInstance("SHA1withRSA");
                s.initSign(key.getPrivate());
                s.update(unsigned.signedPayload());
                var cert = new com.battlenexus.core.identity.PlayerCertificate(p.getUUID(), expires, kp.getPublic().getEncoded(), s.sign());
                return new com.battlenexus.core.identity.LocalIdentity(p.getUUID(), p.getGameProfile().getName(), cert, kp.getPrivate());
            } catch (java.security.GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }

        /**
         * As on a LAN or dedicated server: the key is on the player's computer, so every signature arrives
         * later (here after 300 ms on another thread), and is handed back on the server thread.
         */
        com.battlenexus.core.identity.LocalIdentity remoteIdentity(ServerPlayer p, net.minecraft.server.MinecraftServer server,
                                                                   java.util.concurrent.atomic.AtomicInteger asked) {
            var local = identity(p);
            return new com.battlenexus.core.identity.LocalIdentity(local.uuid(), local.name(), local.certificate(), data -> {
                if (!com.battlenexus.core.identity.LocalIdentity.signable(data)) {
                    return java.util.concurrent.CompletableFuture.failedFuture(new IllegalArgumentException("refused"));
                }
                asked.incrementAndGet();
                var f = new java.util.concurrent.CompletableFuture<byte[]>();
                java.util.concurrent.CompletableFuture.delayedExecutor(300, java.util.concurrent.TimeUnit.MILLISECONDS)
                        .execute(() -> server.execute(() -> f.complete(local.sign(data))));
                return f;
            });
        }
    }

    /** Progress of the background script, read by the GameTest's success check. */
    private static final class Script {
        volatile String step = "starting";
        volatile String error;
        volatile boolean finished;
        volatile com.battlenexus.fabric.p2p.NetMatch ma, mb;
        volatile com.battlenexus.core.receipt.MatchReceipt ra, rb;
        volatile com.battlenexus.core.receipt.RatingReplay.Result fromDht, fromReceipts;
        volatile int recordReceipts = -1;
    }

    private static void await(String what, java.util.function.BooleanSupplier done, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!done.getAsBoolean()) {
            if (System.currentTimeMillis() > end) throw new AssertionError("timed out waiting for " + what);
            Thread.sleep(50);
        }
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200000)
    public void twoGamesMeetProveAccountsBattleAndPublishASignedResult(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var lo = java.net.InetAddress.getLoopbackAddress();
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        giveTeam(a, alpha());
        giveTeam(b, bravo());
        var home = a.position();
        TestAuthority mojang = new TestAuthority();
        var idA = mojang.identity(a);
        var idB = mojang.identity(b);
        var installA = com.battlenexus.core.crypto.Ed25519.generate();
        var installB = com.battlenexus.core.crypto.Ed25519.generate();
        Script s = new Script();

        Thread script = new Thread(() -> {
            List<AutoCloseable> cleanup = new java.util.ArrayList<>();
            try {
                s.step = "building a private DHT";
                var nodes = new java.util.ArrayList<com.battlenexus.core.dht.DhtClient>();
                var first = new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, false, List.of());
                nodes.add(first);
                var seed = List.of(new java.net.InetSocketAddress(lo, first.localPort()));
                for (int i = 0; i < 15; i++) nodes.add(new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, false, seed));
                cleanup.addAll(nodes);
                for (int round = 0; round < 2; round++)
                    for (var n : nodes) n.getPeers(com.battlenexus.core.dht.Rendezvous.sha1(java.util.UUID.randomUUID().toString()), java.time.Duration.ofSeconds(2));

                // Each player's game: one read-only DHT client whose socket also carries the match.
                var da = new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, true, seed);
                var db = new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, true, seed);
                var muxA = new com.battlenexus.core.net.PeerMux(da.datagrams());
                var muxB = new com.battlenexus.core.net.PeerMux(db.datagrams());
                var relaySocket = new com.battlenexus.core.net.SocketDatagrams(new java.net.InetSocketAddress(lo, 0));
                var relayMux = new com.battlenexus.core.net.PeerMux(relaySocket);
                relayMux.serveRelay(new com.battlenexus.core.net.RelayNode());
                cleanup.addAll(List.of(muxA, muxB, relayMux, relaySocket, da, db));

                s.step = "finding each other in the queue";
                long window = com.battlenexus.core.dht.Rendezvous.window(System.currentTimeMillis());
                byte[] queue = com.battlenexus.core.dht.Rendezvous.queueKey("SINGLES/LEVEL_50", com.battlenexus.fabric.lockstep.LockstepService.fingerprint(), window);
                java.time.Duration t = java.time.Duration.ofSeconds(5);
                check(da.announce(queue, t).stored() > 0 && db.announce(queue, t).stored() > 0, "announce failed");
                java.net.InetSocketAddress aSeesB = da.getPeers(queue, t).peers().stream().filter(x -> !da.isSelf(x)).findFirst().orElse(null);
                java.net.InetSocketAddress bSeesA = db.getPeers(queue, t).peers().stream().filter(x -> !db.isSelf(x)).findFirst().orElse(null);
                check(aSeesB != null && bSeesA != null, "the players did not find each other: " + aSeesB + " / " + bSeesA);
                check(aSeesB.equals(da.externalAddress()) == false && bSeesA.equals(db.externalAddress()) == false, "found themselves");
                // Both derive the same match id from the two public addresses, with no one to coordinate.
                java.util.function.BiFunction<java.net.InetSocketAddress, java.net.InetSocketAddress, java.util.UUID> matchIdOf = (x, y) -> {
                    String lowHigh = x.toString().compareTo(y.toString()) < 0 ? x + "|" + y : y + "|" + x;
                    return java.util.UUID.nameUUIDFromBytes((lowHigh + "|" + window).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                };
                java.util.UUID matchA = matchIdOf.apply(da.externalAddress(), aSeesB), matchB = matchIdOf.apply(db.externalAddress(), bSeesA);
                check(matchA.equals(matchB), "the two games picked different match ids");

                s.step = "connecting, proving accounts, battling";
                var singles = com.battlenexus.core.match.MatchRules.GameType.SINGLES;
                var lv50 = com.battlenexus.core.match.MatchRules.LevelRule.LEVEL_50;
                var opts = com.battlenexus.core.net.PeerConnection.Options.DEFAULT;
                var relayAddr = relaySocket.localAddress();
                server.submit(() -> {
                    s.ma = com.battlenexus.fabric.p2p.NetMatch.start(server, a, matchA, null, singles, lv50, idA,
                            com.battlenexus.core.crypto.Ed25519.encodePublic(installA.getPublic()), mojang.trust(), muxA, aSeesB, relayAddr, opts, r -> s.ra = r);
                    s.mb = com.battlenexus.fabric.p2p.NetMatch.start(server, b, matchB, null, singles, lv50, idB,
                            com.battlenexus.core.crypto.Ed25519.encodePublic(installB.getPublic()), mojang.trust(), muxB, bSeesA, relayAddr, opts, r -> s.rb = r);
                    playLocal(a, 0, 0);
                    playLocal(b, 1, 0);
                }).join();
                var done = com.battlenexus.fabric.p2p.NetMatch.Stage.DONE;
                var failed = com.battlenexus.fabric.p2p.NetMatch.Stage.FAILED;
                await("both games to finish", () -> s.ma.stage() == done && s.mb.stage() == done
                        || s.ma.stage() == failed || s.mb.stage() == failed, 400_000);
                check(s.ma.stage() == done && s.mb.stage() == done, "match failed: A '" + s.ma.failure() + "', B '" + s.mb.failure() + "'");

                s.step = "publishing records and receipts";
                var recA = new com.battlenexus.core.dht.NexusRecords(da, t);
                var recB = new com.battlenexus.core.dht.NexusRecords(db, t);
                String idOnA = recA.putReceipt(s.ra), idOnB = recB.putReceipt(s.rb);
                check(idOnA.equals(idOnB), "the two signed receipts differ");
                check(recA.putRecord(installA, a.getUUID(), List.of(idOnA), 1) > 0, "A's record was not stored");
                check(recB.putRecord(installB, b.getUUID(), List.of(idOnB), 1) > 0, "B's record was not stored");

                s.step = "a third party recomputes the ratings from the DHT";
                var crawler = new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, true, seed);
                cleanup.add(crawler);
                var them = new com.battlenexus.core.dht.NexusRecords(crawler, t);
                String bInstall = s.ra.p1().uuid().equals(b.getUUID()) ? s.ra.p1().installKey() : s.ra.p2().installKey();
                var bRecord = them.getRecord(bInstall);
                check(bRecord != null && bRecord.uuid().equals(b.getUUID()), "B's record could not be found from the receipt");
                s.recordReceipts = bRecord.receiptIds().size();
                var fetched = new java.util.ArrayList<com.battlenexus.core.receipt.MatchReceipt>();
                for (String id : bRecord.receiptIds()) fetched.add(them.getReceipt(id));
                check(!fetched.contains(null), "a receipt could not be fetched");
                s.fromDht = com.battlenexus.core.receipt.RatingReplay.replay(fetched, "SINGLES/LEVEL_50", mojang.trust());
                s.fromReceipts = com.battlenexus.core.receipt.RatingReplay.replay(List.of(s.ra), "SINGLES/LEVEL_50", mojang.trust());
                s.step = "done";
            } catch (Throwable e) {
                s.error = s.step + ": " + e;
            } finally {
                for (AutoCloseable c : cleanup) {
                    try { c.close(); } catch (Exception ignored) { }
                }
                s.finished = true;
            }
        }, "p2p-gametest-script");
        script.setDaemon(true);
        script.start();

        helper.succeedWhen(() -> {
            check(s.error == null, s.error);
            check(s.finished, "still " + s.step + (s.ma != null ? " (A " + s.ma.stage() + ", B " + s.mb.stage() + ")" : "") + diag(a) + diag(b));
            var r = s.ra;
            check(r.problem(mojang.trust()) == null, "the receipt does not verify: " + r.problem(mojang.trust()));
            check(r.toJson().equals(s.rb.toJson()), "the players hold different receipts");
            var la = com.battlenexus.fabric.lockstep.LockstepService.sessionOf(a.getUUID());
            check(la == null, "lockstep session not cleaned up");
            check(s.ma.peer().uuid().equals(b.getUUID()) && s.mb.peer().uuid().equals(a.getUUID()), "wrong accounts were proven");
            check(r.winner() != null, "no winner on the receipt");
            check(s.recordReceipts == 1, "record lists " + s.recordReceipts + " receipts");
            check(s.fromDht.counted() == 1 && s.fromDht.standings().equals(s.fromReceipts.standings()),
                    "ratings rebuilt from the DHT differ from the players' own");
            var winner = s.fromDht.of(r.winner());
            check(winner.wins() == 1 && winner.rating().rating() > 1500, "the winner's rating did not go up: " + winner);
            check(!ArenaManager.isInArena(a) && !ArenaManager.isInArena(b), "a player was left in the arena");
            check(a.position().distanceTo(home) < 0.01, "player A was not returned home");
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 1200)
    public void aForgedAccountNeverGetsABattle(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var lo = java.net.InetAddress.getLoopbackAddress();
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        giveTeam(a, alpha());
        giveTeam(b, bravo());
        TestAuthority mojang = new TestAuthority(), forger = new TestAuthority();
        try {
            var sa = new com.battlenexus.core.net.SocketDatagrams(new java.net.InetSocketAddress(lo, 0));
            var sb = new com.battlenexus.core.net.SocketDatagrams(new java.net.InetSocketAddress(lo, 0));
            var ma = new com.battlenexus.core.net.PeerMux(sa);
            var mb = new com.battlenexus.core.net.PeerMux(sb);
            java.util.UUID match = java.util.UUID.randomUUID();
            var singles = com.battlenexus.core.match.MatchRules.GameType.SINGLES;
            var lv50 = com.battlenexus.core.match.MatchRules.LevelRule.LEVEL_50;
            var opts = com.battlenexus.core.net.PeerConnection.Options.DEFAULT;
            String key = com.battlenexus.core.crypto.Ed25519.encodePublic(com.battlenexus.core.crypto.Ed25519.generate().getPublic());
            var na = com.battlenexus.fabric.p2p.NetMatch.start(server, a, match, null, singles, lv50, mojang.identity(a), key,
                    mojang.trust(), ma, sb.localAddress(), null, opts, r -> { });
            // B's "certificate" was issued by someone other than Mojang. B's own game trusts it (B is the cheater).
            var nb = com.battlenexus.fabric.p2p.NetMatch.start(server, b, match, null, singles, lv50, forger.identity(b), key,
                    forger.trust(), mb, sa.localAddress(), null, opts, r -> { });
            var failed = com.battlenexus.fabric.p2p.NetMatch.Stage.FAILED;
            helper.succeedWhen(() -> {
                check(na.stage() == failed, "A accepted a forged account: " + na.stage());
                check(na.failure().contains("Mojang did not sign"), "wrong reason: " + na.failure());
                check(nb.stage() == failed, "B was not turned away: " + nb.stage());
                check(com.battlenexus.fabric.lockstep.LockstepService.sessionOf(a.getUUID()) == null, "A started a battle anyway");
                check(!ArenaManager.isInArena(a) && !ArenaManager.isInArena(b), "someone was put in the arena");
                for (AutoCloseable c : List.<AutoCloseable>of(ma, mb, sa, sb)) {
                    try { c.close(); } catch (Exception ignored) { }
                }
            });
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    // ======== Friends: online status, invite, accept, battle (nothing hosted) ========

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200000)
    public void friendsSeeEachOtherOnlineInviteAcceptAndBattle(GameTestHelper helper) {
        friendsScenario(helper, 0);
    }

    /** The default in real games: online status and invites are live messages on the brokers. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200000)
    public void friendsOverMessageBrokersInviteAcceptBattleAndGoOffline(GameTestHelper helper) {
        friendsScenario(helper, 1);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200000)
    public void friendsOverTheRealPublicBrokers(GameTestHelper helper) {
        if (!REAL_BROKERS) {
            com.battlenexus.fabric.BattleNexusMod.LOG.info("[Battle Nexus] SKIPPED real-broker friends test (run with -PrealBrokers=true)");
            helper.succeed();
            return;
        }
        friendsScenario(helper, 2);
    }

    /** Both press Invite at the same moment: one invite stands, the other player sees it and accepts. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200000)
    public void friendsWhoInviteEachOtherAtOnceStillGetABattle(GameTestHelper helper) {
        friendsScenario(helper, 1, true);
    }

    private void friendsScenario(GameTestHelper helper, int via) {
        friendsScenario(helper, via, false);
    }

    /** @param via 0 straight over UDP, 1 in-memory brokers, 2 the real public brokers */
    private void friendsScenario(GameTestHelper helper, int via, boolean crossed) {
        var testBus = via == 1 ? new TestBrokers() : null;
        String salt = java.util.UUID.randomUUID().toString();
        var inviteAt = new long[2];
        var acceptor = new int[1];
        var server = helper.getLevel().getServer();
        var lo = java.net.InetAddress.getLoopbackAddress();
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        ServerPlayer c = helper.makeMockServerPlayerInLevel();
        giveTeam(a, alpha());
        giveTeam(b, bravo());
        TestAuthority mojang = new TestAuthority();
        Script s = new Script();
        var ff = new com.battlenexus.fabric.p2p.Friends[3];
        var saved = new java.util.concurrent.atomic.AtomicReference<List<com.battlenexus.fabric.p2p.Friends.Friend>>(List.of());
        var strangerSeen = new java.util.concurrent.atomic.AtomicBoolean();

        Thread script = new Thread(() -> {
            List<AutoCloseable> cleanup = new java.util.ArrayList<>();
            try {
                s.step = "building a private DHT";
                var first = new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, false, List.of());
                cleanup.add(first);
                var seed = List.of(new java.net.InetSocketAddress(lo, first.localPort()));
                var nodes = new java.util.ArrayList<com.battlenexus.core.dht.DhtClient>();
                for (int i = 0; i < 12; i++) nodes.add(new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, false, seed));
                cleanup.addAll(nodes);
                for (var n : nodes) n.getPeers(com.battlenexus.core.dht.Rendezvous.sha1(java.util.UUID.randomUUID().toString()), java.time.Duration.ofSeconds(2));

                var settings = new com.battlenexus.fabric.p2p.Friends.Settings(java.time.Duration.ofSeconds(2), 500,
                        new com.battlenexus.core.net.PeerConnection.Options(3000, 30_000, 1000, 4000, 20_000), 60_000,
                        com.battlenexus.core.net.PeerConnection.Options.DEFAULT);
                ServerPlayer[] players = {a, b, c};
                for (int i = 0; i < 3; i++) {
                    var dht = new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, true, seed);
                    com.battlenexus.core.net.MessageBus bus = testBus;
                    if (via == 2) {
                        var real = new com.battlenexus.core.net.BrokerSet(com.battlenexus.core.net.BrokerSet.PUBLIC);
                        cleanup.add(real);
                        long until = System.currentTimeMillis() + 15_000;
                        while (!real.connected() && System.currentTimeMillis() < until) Thread.sleep(100);
                        check(real.connected(), "couldn't reach any public broker");
                        bus = real;
                    }
                    var node = via == 0 ? new com.battlenexus.fabric.p2p.NexusNode(dht)
                            : new com.battlenexus.fabric.p2p.NexusNode(dht, java.util.function.UnaryOperator.identity(), null, bus);
                    cleanup.add(node);
                    var who = mojang.identity(players[i]);
                    final int me = i;
                    ff[i] = new com.battlenexus.fabric.p2p.Friends(server, node, who, players[i].getUUID(), com.battlenexus.core.crypto.Ed25519.generate(),
                            mojang.trust(), List.of(), list -> { if (me == 0) saved.set(list); }, settings);
                    ff[i].topicSalt = salt;
                }
                s.step = "adding each other";
                check(ff[0].add(b.getUUID(), b.getGameProfile().getName()) == null, "A could not add B");
                check(ff[1].add(a.getUUID(), a.getGameProfile().getName()) == null, "B could not add A");
                check(ff[0].add(a.getUUID(), "me") != null, "A could add itself");
                check(saved.get().size() == 1, "A's list wasn't handed back to be kept");
                check(ff[2].add(a.getUUID(), a.getGameProfile().getName()) == null, "C could not add A");
                for (var f : ff) f.start();

                s.step = "seeing each other online";
                await("A and B to see each other online", () -> ff[0].online(b.getUUID()) && ff[1].online(a.getUUID()), 60_000);
                await("C to see A online", () -> ff[2].online(a.getUUID()), 60_000);

                s.step = "a stranger (C, not on A's list) invites A";
                check(ff[2].invite(a.getUUID(), com.battlenexus.core.match.MatchRules.GameType.SINGLES,
                        com.battlenexus.core.match.MatchRules.LevelRule.LEVEL_50) == null, "C's invite refused locally: " + ff[2].status());

                s.step = crossed ? "A and B invite each other at the same moment" : "A invites B";
                inviteAt[0] = System.currentTimeMillis();
                if (crossed) {
                    var both = new java.util.concurrent.CountDownLatch(1);
                    String[] why2 = new String[2];
                    Thread other = new Thread(() -> {
                        try { both.await(); } catch (InterruptedException ignored) { }
                        why2[1] = ff[1].invite(a.getUUID(), com.battlenexus.core.match.MatchRules.GameType.SINGLES, com.battlenexus.core.match.MatchRules.LevelRule.LEVEL_100);
                    });
                    other.start();
                    both.countDown();
                    why2[0] = ff[0].invite(b.getUUID(), com.battlenexus.core.match.MatchRules.GameType.SINGLES, com.battlenexus.core.match.MatchRules.LevelRule.LEVEL_50);
                    other.join();
                    check(why2[0] == null && why2[1] == null, "invites refused: " + why2[0] + " / " + why2[1]);
                    await("one of them to see the other's invite", () -> ready(ff[0], b.getUUID()) || ready(ff[1], a.getUUID()), 60_000);
                    Thread.sleep(2000);
                    check(!(ready(ff[0], b.getUUID()) && ready(ff[1], a.getUUID())), "both see an invite to answer");
                    acceptor[0] = ready(ff[0], b.getUUID()) ? 0 : 1;
                } else {
                    check(ff[0].invite(b.getUUID(), com.battlenexus.core.match.MatchRules.GameType.SINGLES,
                            com.battlenexus.core.match.MatchRules.LevelRule.LEVEL_50) == null, "A's invite refused: " + ff[0].status());
                    await("B to see A's invite", () -> ready(ff[1], a.getUUID()), 60_000);
                    check(ff[1].invite(a.getUUID()).format().equals("SINGLES/LEVEL_50"), "format " + ff[1].invite(a.getUUID()).format());
                    acceptor[0] = 1;
                }
                inviteAt[1] = System.currentTimeMillis();
                Thread.sleep(3000);
                strangerSeen.set(ff[0].invite(c.getUUID()) != null);
                s.step = "C's invite reaches A as a friend request";
                await("A to get a friend request from C", () -> ff[0].requests().containsKey(c.getUUID()), 30_000);
                check(!ff[0].requests().containsKey(b.getUUID()) && !ff[1].requests().containsKey(a.getUUID()),
                        "friends who already added each other were asked again");

                s.step = "the invited one accepts";
                String why = ff[acceptor[0]].accept((acceptor[0] == 1 ? a : b).getUUID());
                check(why == null, "accept refused: " + why);
                var battle = com.battlenexus.fabric.p2p.NetMatch.Stage.BATTLE;
                var failed = com.battlenexus.fabric.p2p.NetMatch.Stage.FAILED;
                await("both battles to start", () -> ff[0].match() != null && ff[1].match() != null
                        && ff[0].match().stage() == battle && ff[1].match().stage() == battle
                        || ff[0].match() != null && ff[0].match().stage() == failed
                        || ff[1].match() != null && ff[1].match().stage() == failed, 90_000);
                check(ff[0].match().stage() == battle, "A: " + ff[0].match().failure());
                check(ff[1].match().stage() == battle, "B: " + ff[1].match().failure());
                check(ff[0].match().peer().uuid().equals(b.getUUID()) && ff[1].match().peer().uuid().equals(a.getUUID()), "wrong opponents");

                s.step = "leaving the battle";
                server.submit(() -> {
                    com.battlenexus.fabric.lockstep.LockstepService.leave(a.getUUID(), "test over");
                    com.battlenexus.fabric.lockstep.LockstepService.leave(b.getUUID(), "test over");
                }).join();
                if (via != 0) {
                    s.step = "B closes the game: A sees them go offline";
                    ff[1].stop();
                    long closed = System.currentTimeMillis();
                    await("A to see B offline", () -> !ff[0].online(b.getUUID()), 20_000);
                    com.battlenexus.fabric.BattleNexusMod.LOG.info("[Battle Nexus] test: invite arrived in {} ms, offline seen after {} ms", inviteAt[1] - inviteAt[0],
                            System.currentTimeMillis() - closed);
                    check(inviteAt[1] - inviteAt[0] < 15_000, "the invite took " + (inviteAt[1] - inviteAt[0]) + " ms");
                }
                s.step = "done";
            } catch (Throwable e) {
                s.error = s.step + ": " + e;
                com.battlenexus.fabric.BattleNexusMod.LOG.warn("[Battle Nexus] friends test (via {}) failed at {}", via, s.error, e);
            } finally {
                if (strangerSeen.get()) com.battlenexus.fabric.BattleNexusMod.LOG.warn("[Battle Nexus] friends test (via {}): a stranger's invite was shown", via);
                for (var f : ff) if (f != null) f.stop();
                for (AutoCloseable x : cleanup) {
                    try { x.close(); } catch (Exception ignored) { }
                }
                s.finished = true;
            }
        }, "friends-gametest-script");
        script.setDaemon(true);
        script.start();

        helper.succeedWhen(() -> {
            check(s.error == null, s.error);
            check(s.finished, "still " + s.step);
            check(!strangerSeen.get(), "an invite from someone not on the list was shown");
        });
    }

    // ======== Find Match: the matchmaker queues on the DHT, pairs, plays, publishes ========

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200000)
    public void twoPlayersPressFindMatchMeetPlayAndPublish(GameTestHelper helper) {
        findMatchDuel(helper, false);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200000)
    public void findMatchGoesThroughAVolunteerRelayWhenPlayersCantReachEachOther(GameTestHelper helper) {
        findMatchDuel(helper, true);
    }

    /**
     * The default in real games: matches travel over message brokers. Here every direct packet between the
     * players is dropped and no relay exists, as with two strict routers, and the match still runs.
     */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200000)
    public void findMatchWorksThroughMessageBrokersWhenRoutersBlockEverythingDirect(GameTestHelper helper) {
        findMatchDuel(helper, true, false, true);
    }

    /**
     * In real games the DHT often shows one player to the other seconds before the reverse. Here B never
     * sees A in the queue at all: A's note over the brokers alone must bring B in.
     */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200000)
    public void findMatchPairsWhenOnlyOnePlayerSeesTheOtherInTheQueue(GameTestHelper helper) {
        findMatchDuel(helper, true, false, true, true);
    }

    // ======== Battle teams: only registered, legitimate Pokémon go online ========

    /** A full party isn't enough: online battles need a battle team built from registered Pokémon. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void onlineBattlesNeedARegisteredBattleTeamNotJustAParty(GameTestHelper helper) {
        ServerPlayer p = helper.makeMockServerPlayerInLevel();
        var party = com.cobblemon.mod.common.util.PlayerExtensionsKt.party(p);
        party.clearParty();
        for (Pokemon mon : alpha()) party.add(mon);
        var singles = com.battlenexus.core.match.MatchRules.GameType.SINGLES;
        String why = com.battlenexus.fabric.lockstep.LockstepService.problem(p, singles, false);
        check(why != null && why.contains("Team tab"), "an unregistered party was let online: " + why);

        giveTeam(p, alpha());
        check(com.battlenexus.fabric.lockstep.LockstepService.problem(p, singles, true) == null,
                "a registered, caught team was refused: " + com.battlenexus.fabric.lockstep.LockstepService.problem(p, singles, true));
        var pick = com.battlenexus.fabric.lockstep.LockstepService.team(p, singles, true);
        check(pick.team().size() == alpha().size(), "battle team size " + pick.team().size());
        helper.succeed();
    }

    /** An admin-spawned Pokémon stays out of online battles even when it is registered. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void anAdminSpawnedPokemonCantJoinAnOnlineBattle(GameTestHelper helper) {
        ServerPlayer p = helper.makeMockServerPlayerInLevel();
        giveTeam(p, alpha());
        Pokemon spawned = PokemonProperties.Companion.parse("mewtwo level=50").create();
        com.battlenexus.fabric.provenance.ProvenanceStore.write(spawned, com.battlenexus.core.provenance.ProvenanceChain.empty().append(
                com.battlenexus.core.provenance.ProvenanceEntry.Type.ACQUIRE, com.battlenexus.core.provenance.AcquisitionMethod.ADMIN_CREATED,
                spawned.getUuid(), p.getUUID(), "sp:test", 1, "cobblemon:mewtwo", 50, "/pokegive"));
        com.cobblemon.mod.common.util.PlayerExtensionsKt.party(p).add(spawned);
        com.battlenexus.core.model.Registration reg = null;
        try { reg = registerFor(p, spawned); } catch (AssertionError refused) { /* refused outright: also kept out */ }
        if (reg != null) {
            var all = new java.util.ArrayList<>(com.battlenexus.fabric.NexusServices.registration().registrations(p.getUUID()));
            all.add(reg);
            com.battlenexus.fabric.NexusServices.roster().injectRemote(p.getUUID(), all);
            var keys = new java.util.ArrayList<>(com.battlenexus.fabric.registration.TeamBook.get(p.getUUID()).activeTeam());
            keys.set(0, reg.key());
            com.battlenexus.fabric.registration.TeamBook.setTeam(p.getUUID(), 0, keys);
            for (boolean ranked : new boolean[]{false, true}) {
                String why = com.battlenexus.fabric.lockstep.LockstepService.problem(p, com.battlenexus.core.match.MatchRules.GameType.SINGLES, ranked);
                check(why != null && why.contains("Mewtwo"), (ranked ? "ranked" : "casual") + " let an admin-spawned Pokémon in: " + why);
            }
        }
        // (A refused registration keeps it out too.)
        helper.succeed();
    }

    // ======== VS intro partner ========

    /** The partner defaults to the battle team's first, can be set to another registered Pokémon, and only to your own. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void partnerDefaultsToTheLeadAndOnlyYourOwnRegisteredCanBeChosen(GameTestHelper helper) {
        ServerPlayer p = helper.makeMockServerPlayerInLevel();
        List<Pokemon> team = alpha();
        giveTeam(p, team);
        var book = com.battlenexus.fabric.registration.TeamBook.get(p.getUUID());
        String lead = team.get(0).getSpecies().getResourceIdentifier().toString();
        String second = team.get(1).getSpecies().getResourceIdentifier().toString();
        check(com.battlenexus.fabric.lockstep.Partners.of(p.getUUID()).contains(lead), "default partner isn't the lead: " + com.battlenexus.fabric.lockstep.Partners.of(p.getUUID()));
        com.battlenexus.fabric.menu.NexusUi.editTeams(p, "{\"op\":\"partner\",\"key\":\"" + book.activeTeam().get(1) + "\"}");
        check(com.battlenexus.fabric.lockstep.Partners.of(p.getUUID()).contains(second), "chosen partner not used: " + com.battlenexus.fabric.lockstep.Partners.of(p.getUUID()));
        com.battlenexus.fabric.menu.NexusUi.editTeams(p, "{\"op\":\"partner\",\"key\":\"someone-elses-key\"}");
        check(com.battlenexus.fabric.lockstep.Partners.of(p.getUUID()).contains(second), "a key that isn't yours replaced the partner");
        check(com.battlenexus.fabric.lockstep.Partners.clean("{\"species\":\"../../evil\"}").isEmpty(), "a bad species from another game got through");
        com.battlenexus.fabric.menu.NexusUi.editTeams(p, "{\"op\":\"partner\",\"key\":\"\"}");
        check(com.battlenexus.fabric.lockstep.Partners.of(p.getUUID()).contains(lead), "unsetting didn't fall back to the lead");
        helper.succeed();
    }

    // ======== No free loot: battle Pokémon that faint drop nothing ========

    /**
     * Battle copies belong to nobody, so Cobblemon counted a fainted one as wild and dropped its loot,
     * held item and experience. In the arena nothing drops; outside it the same Pokémon does (the control,
     * so this test can tell).
     */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400)
    public void pokemonThatFaintInTheArenaDropNothing(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var arena = ArenaManager.level(server);
        ServerPlayer killer = helper.makeMockServerPlayerInLevel();
        var inArenaAt = new net.minecraft.core.BlockPos(4000, 120, 4000);
        var outsideAt = helper.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1));
        killWildHolder(arena, inArenaAt, killer);
        killWildHolder(helper.getLevel(), outsideAt, killer);
        // Count at once and again after the death animation (Cobblemon finishes a death over ~20 ticks).
        int[] first = {drops(arena, inArenaAt), drops(helper.getLevel(), outsideAt)};
        helper.runAfterDelay(60, () -> {
            int inArena = Math.max(first[0], drops(arena, inArenaAt));
            int outside = Math.max(first[1], drops(helper.getLevel(), outsideAt));
            check(outside > 0, "control: a wild Pokémon holding a diamond, beaten by a player, dropped nothing outside the arena either");
            check(inArena == 0, inArena + " drops from a Pokémon that fainted in the arena");
            helper.succeed();
        });
    }

    /** A wild Pokémon holding a diamond, beaten by {@code killer} at {@code at}. */
    private static void killWildHolder(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos at, ServerPlayer killer) {
        level.getChunk(at.getX() >> 4, at.getZ() >> 4);
        // Kept ticking, so the faint animation finishes and Cobblemon's after-animation drops run, as in a real battle.
        level.setChunkForced(at.getX() >> 4, at.getZ() >> 4, true);
        Pokemon p = PokemonProperties.Companion.parse("pikachu level=30").create();
        p.swapHeldItem(new ItemStack(net.minecraft.world.item.Items.DIAMOND), false, false);
        var e = new com.cobblemon.mod.common.entity.pokemon.PokemonEntity(level, p, com.cobblemon.mod.common.CobblemonEntities.POKEMON);
        e.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
        level.addFreshEntity(e);
        e.setHealth(0f);
        e.die(level.damageSources().playerAttack(killer));
    }

    private static int drops(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos at) {
        var box = new net.minecraft.world.phys.AABB(at).inflate(6);
        return level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box).size()
                + level.getEntitiesOfClass(net.minecraft.world.entity.ExperienceOrb.class, box).size();
    }

    /** Where a player's lockstep battle stands, for failure messages. */
    static String diag(ServerPlayer p) {
        var s = com.battlenexus.fabric.lockstep.LockstepService.sessionOf(p.getUUID());
        if (s == null) return " [no session]";
        StringBuilder b = new StringBuilder(" [" + s.phase() + " sent " + s.choicesSent() + " applied " + s.choicesApplied());
        var battle = s.battle();
        if (battle != null) {
            b.append(" turn ").append(battle.getTurn()).append(battle.getEnded() ? " ended" : "");
            for (BattleActor actor : battle.getActors()) {
                var req = actor.getRequest();
                b.append(" | ").append(actor.getClass().getSimpleName()).append(" must=").append(actor.getMustChoose())
                        .append(" resp=").append(actor.getResponses().size())
                        .append(req == null ? " req=null" : " wait=" + req.getWait() + " force=" + req.getForceSwitch());
            }
        }
        if (s.abortReason() != null) b.append(" abort=").append(s.abortReason());
        return b.append("]").toString();
    }

    private static boolean ready(com.battlenexus.fabric.p2p.Friends f, java.util.UUID from) {
        var i = f.invite(from);
        return i != null && i.incoming && i.ready();
    }

    /** Topics in memory, every message delivered twice after a short random delay: like two public brokers. */
    static final class TestBrokers implements com.battlenexus.core.net.MessageBus {
        final java.util.Map<String, List<java.util.function.Consumer<byte[]>>> subs = new java.util.concurrent.ConcurrentHashMap<>();
        final java.util.concurrent.ScheduledExecutorService pool = java.util.concurrent.Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "test-brokers");
            t.setDaemon(true);
            return t;
        });
        final java.util.concurrent.atomic.AtomicInteger published = new java.util.concurrent.atomic.AtomicInteger();

        @Override
        public void publish(String topic, byte[] payload) {
            published.incrementAndGet();
            for (var h : subs.getOrDefault(topic, List.of())) {
                for (int copy = 0; copy < 2; copy++) {
                    pool.schedule(() -> h.accept(payload.clone()), 5 + java.util.concurrent.ThreadLocalRandom.current().nextInt(40),
                            java.util.concurrent.TimeUnit.MILLISECONDS);
                }
            }
        }

        @Override
        public void subscribe(String topic, java.util.function.Consumer<byte[]> handler) {
            subs.computeIfAbsent(topic, t -> new java.util.concurrent.CopyOnWriteArrayList<>()).add(handler);
        }

        @Override
        public void unsubscribe(String topic, java.util.function.Consumer<byte[]> handler) {
            var l = subs.get(topic);
            if (l != null) l.remove(handler);
        }

        @Override
        public boolean connected() { return true; }
    }

    /** As from a LAN or dedicated server: both accounts sign on their own computers, with a delay. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200000)
    public void findMatchWorksWhenTheAccountKeysSignFromThePlayersComputers(GameTestHelper helper) {
        findMatchDuel(helper, false, true);
    }

    private void findMatchDuel(GameTestHelper helper, boolean blockDirect) {
        findMatchDuel(helper, blockDirect, false);
    }

    private void findMatchDuel(GameTestHelper helper, boolean blockDirect, boolean remoteSign) {
        findMatchDuel(helper, blockDirect, remoteSign, false);
    }

    private void findMatchDuel(GameTestHelper helper, boolean blockDirect, boolean remoteSign, boolean viaBrokers) {
        findMatchDuel(helper, blockDirect, remoteSign, viaBrokers, false);
    }

    private void findMatchDuel(GameTestHelper helper, boolean blockDirect, boolean remoteSign, boolean viaBrokers, boolean oneSided) {
        findMatchDuel(helper, blockDirect, remoteSign, viaBrokers, oneSided, false, false);
    }

    /** A stale queue entry (a game that searched and left) must not be tried when brokers are up. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200000)
    public void findMatchIgnoresLeftoverQueueEntriesAndPairsFast(GameTestHelper helper) {
        findMatchDuel(helper, true, false, true, false, true, false);
    }

    static final boolean REAL_BROKERS = Boolean.getBoolean("nexus.realBrokers");

    /** Over the real public brokers (needs internet; run with -PrealBrokers=true), B never sees A in the DHT. */
    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 200000)
    public void findMatchOverTheRealPublicBrokersOneSidedWithALeftoverEntry(GameTestHelper helper) {
        if (!REAL_BROKERS) {
            com.battlenexus.fabric.BattleNexusMod.LOG.info("[Battle Nexus] SKIPPED real-broker Find Match test (run with -PrealBrokers=true)");
            helper.succeed();
            return;
        }
        findMatchDuel(helper, true, false, true, true, true, true);
    }

    private void findMatchDuel(GameTestHelper helper, boolean blockDirect, boolean remoteSign, boolean viaBrokers, boolean oneSided,
                               boolean ghost, boolean realBrokers) {
        var testBus = viaBrokers && !realBrokers ? new TestBrokers() : null;
        var realBuses = new com.battlenexus.core.net.BrokerSet[2];
        String salt = java.util.UUID.randomUUID().toString();
        var asked = new java.util.concurrent.atomic.AtomicInteger();
        var server = helper.getLevel().getServer();
        var lo = java.net.InetAddress.getLoopbackAddress();
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        giveTeam(a, alpha());
        giveTeam(b, bravo());
        TestAuthority mojang = new TestAuthority();
        Script s = new Script();
        var mm = new com.battlenexus.fabric.p2p.Matchmaker[2];
        var keys = new java.security.KeyPair[]{com.battlenexus.core.crypto.Ed25519.generate(), com.battlenexus.core.crypto.Ed25519.generate()};
        var listed = new java.util.concurrent.atomic.AtomicReference<java.util.Set<String>>();
        var relayNode = new java.util.concurrent.atomic.AtomicReference<com.battlenexus.core.net.RelayNode>();
        var paths = new com.battlenexus.core.net.PeerConnection.Path[2];

        Thread script = new Thread(() -> {
            List<AutoCloseable> cleanup = new java.util.ArrayList<>();
            try {
                s.step = "building a private DHT";
                var first = new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, false, List.of());
                cleanup.add(first);
                var seed = List.of(new java.net.InetSocketAddress(lo, first.localPort()));
                var nodes = new java.util.ArrayList<com.battlenexus.core.dht.DhtClient>(List.of(first));
                for (int i = 0; i < 15; i++) nodes.add(new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, false, seed));
                cleanup.addAll(nodes);
                for (int round = 0; round < 2; round++)
                    for (var n : nodes) n.getPeers(com.battlenexus.core.dht.Rendezvous.sha1(java.util.UUID.randomUUID().toString()), java.time.Duration.ofSeconds(2));

                var settings = new com.battlenexus.fabric.p2p.Matchmaker.Settings(java.time.Duration.ofSeconds(3), 500, 5_000,
                        com.battlenexus.core.net.PeerConnection.Options.DEFAULT);
                java.nio.file.Path books = java.nio.file.Files.createTempDirectory("nexus-books");
                ServerPlayer[] players = {a, b};
                if (blockDirect && !viaBrokers) {
                    // A third player's game whose port is open: it lists itself as a relay on the DHT.
                    s.step = "a volunteer relay lists itself";
                    var vdht = new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, false, seed);
                    var volunteer = new com.battlenexus.fabric.p2p.NexusNode(vdht, java.util.function.UnaryOperator.identity(),
                            new com.battlenexus.core.net.RelayNode(com.battlenexus.fabric.p2p.NexusNode.RELAY_LIMITS));
                    cleanup.add(volunteer);
                    relayNode.set(volunteer.relay);
                    check(com.battlenexus.core.dht.Relays.announce(vdht, java.time.Duration.ofSeconds(3)) > 0, "relay not listed");
                }
                if (ghost) {
                    // A game that queued for this format and closed: its DHT entry stays behind.
                    s.step = "a leftover queue entry";
                    var gone = new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, true, seed);
                    long w = com.battlenexus.core.dht.Rendezvous.window(System.currentTimeMillis());
                    gone.announce(com.battlenexus.core.dht.Rendezvous.queueKey("SINGLES/LEVEL_50", com.battlenexus.fabric.lockstep.LockstepService.fingerprint(), w),
                            java.time.Duration.ofSeconds(3));
                    gone.close();
                }
                if (realBrokers) {
                    s.step = "connecting to the public brokers";
                    for (int i = 0; i < 2; i++) {
                        realBuses[i] = new com.battlenexus.core.net.BrokerSet(com.battlenexus.core.net.BrokerSet.PUBLIC);
                        realBuses[i].setLog(msg -> com.battlenexus.fabric.BattleNexusMod.LOG.info("[Battle Nexus] test broker: {}", msg));
                        cleanup.add(realBuses[i]);
                    }
                    long until = System.currentTimeMillis() + 15_000;
                    while ((!realBuses[0].connected() || !realBuses[1].connected()) && System.currentTimeMillis() < until) Thread.sleep(100);
                    check(realBuses[0].connected() && realBuses[1].connected(), "couldn't reach any public broker");
                    com.battlenexus.fabric.BattleNexusMod.LOG.info("[Battle Nexus] test brokers up: {} and {} of {}", realBuses[0].connectedCount(),
                            realBuses[1].connectedCount(), com.battlenexus.core.net.BrokerSet.PUBLIC.size());
                }
                var dhts = new com.battlenexus.core.dht.DhtClient[2];
                for (int i = 0; i < 2; i++) dhts[i] = new com.battlenexus.core.dht.DhtClient(
                        new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, true, seed);
                for (int i = 0; i < 2; i++) {
                    int otherPort = dhts[1 - i].localPort();
                    // With blockDirect the players' routers drop each other's packets (DHT traffic still flows).
                    java.util.function.UnaryOperator<com.battlenexus.core.net.Datagrams> wrap = blockDirect
                            ? d -> com.battlenexus.core.net.Datagrams.blocking(d, addr -> addr.getPort() == otherPort, () -> true)
                            : java.util.function.UnaryOperator.identity();
                    var node = new com.battlenexus.fabric.p2p.NexusNode(dhts[i], wrap, null, realBrokers ? realBuses[i] : testBus);
                    cleanup.add(node);
                    var who = remoteSign ? mojang.remoteIdentity(players[i], server, asked) : mojang.identity(players[i]);
                    mm[i] = new com.battlenexus.fabric.p2p.Matchmaker(server, node, who, keys[i], mojang.trust(),
                            com.battlenexus.fabric.p2p.ReceiptBook.forAccount(books, players[i].getUUID()), settings);
                }
                if (oneSided) mm[1].ignorePeers = x -> true;
                for (var m : mm) m.topicSalt = salt;

                s.step = "both press Find a match";
                String[] why = new String[2];
                server.submit(() -> {
                    for (int i = 0; i < 2; i++) why[i] = mm[i].search(players[i], com.battlenexus.core.match.MatchRules.GameType.SINGLES,
                            com.battlenexus.core.match.MatchRules.LevelRule.LEVEL_50);
                }).join();
                check(why[0] == null && why[1] == null, "search refused: " + why[0] + " / " + why[1]);

                s.step = "searching and pairing";
                var playingState = com.battlenexus.fabric.p2p.Matchmaker.State.PLAYING;
                await("a battle to start", () -> mm[0].state() == playingState && mm[1].state() == playingState
                        || mm[0].state() == com.battlenexus.fabric.p2p.Matchmaker.State.FAILED
                        || mm[1].state() == com.battlenexus.fabric.p2p.Matchmaker.State.FAILED, 120_000);
                check(mm[0].state() == com.battlenexus.fabric.p2p.Matchmaker.State.PLAYING && mm[1].state() == com.battlenexus.fabric.p2p.Matchmaker.State.PLAYING,
                        "not playing: " + mm[0].state() + " '" + mm[0].status() + "' / " + mm[1].state() + " '" + mm[1].status() + "'");
                server.submit(() -> {
                    playLocal(a, 0, 0);
                    playLocal(b, 1, 0);
                }).join();

                s.step = "battling and signing";
                var done = com.battlenexus.fabric.p2p.Matchmaker.State.DONE;
                await("both results to be published", () -> mm[0].state() == done && mm[1].state() == done && mm[0].published() && mm[1].published()
                        || mm[0].state() == com.battlenexus.fabric.p2p.Matchmaker.State.FAILED
                        || mm[1].state() == com.battlenexus.fabric.p2p.Matchmaker.State.FAILED, 400_000);
                check(mm[0].published() && mm[1].published(), "not published: '" + mm[0].status() + "' / '" + mm[1].status() + "'");
                for (int i = 0; i < 2; i++) paths[i] = mm[i].match().connection().path();

                s.step = "the crawler's view";
                var reader = new com.battlenexus.core.dht.DhtClient(new java.net.DatagramSocket(new java.net.InetSocketAddress(lo, 0)), null, true, seed);
                cleanup.add(reader);
                listed.set(new com.battlenexus.core.dht.PlayerIndex(reader, java.time.Duration.ofSeconds(3)).all());
                java.nio.file.Path site = java.nio.file.Files.createTempDirectory("nexus-site");
                var summary = new com.battlenexus.core.crawler.Crawler(reader, mojang.trust(), java.time.Duration.ofSeconds(3), 100)
                        .run(site.resolve("data"), site);
                check(summary.receipts() == 1 && summary.players() == 2, "crawler saw " + summary);
                var board = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(site.resolve("leaderboard")
                        .resolve("SINGLES_LEVEL_50.json"))).getAsJsonObject();
                check(board.getAsJsonArray("players").size() == 2, "ladder: " + board);
                s.step = "done";
            } catch (Throwable e) {
                s.error = s.step + ": " + e;
            } finally {
                for (AutoCloseable c : cleanup) {
                    try { c.close(); } catch (Exception ignored) { }
                }
                s.finished = true;
            }
        }, "find-match-gametest-script");
        script.setDaemon(true);
        script.start();

        helper.succeedWhen(() -> {
            check(s.error == null, s.error);
            check(s.finished, "still " + s.step + (mm[0] != null && mm[1] != null ? " (A " + mm[0].state() + " '" + mm[0].status() + "', B "
                    + mm[1].state() + " '" + mm[1].status() + "')" : "") + diag(a) + diag(b));
            var ra = mm[0].lastReceipt();
            check(ra != null && ra.toJson().equals(mm[1].lastReceipt().toJson()), "the players hold different receipts");
            check(mm[0].book().all().size() == 1 && mm[1].book().all().size() == 1, "receipt books");
            // Each side signs its account proof and the result: at least four signatures, all "from the computers".
            check(!remoteSign || asked.get() >= 4, "only " + asked.get() + " signatures were asked for remotely");
            for (var k : keys) check(listed.get().contains(com.battlenexus.core.crypto.Ed25519.encodePublic(k.getPublic())), "a player is missing from the index");
            check(!ArenaManager.isInArena(a) && !ArenaManager.isInArena(b), "a player was left in the arena");
            // Over brokers the connection's only path is the broker one (reported as DIRECT).
            var expected = blockDirect && !viaBrokers ? com.battlenexus.core.net.PeerConnection.Path.RELAY : com.battlenexus.core.net.PeerConnection.Path.DIRECT;
            check(paths[0] == expected && paths[1] == expected, "paths " + paths[0] + "/" + paths[1] + ", expected " + expected);
            if (blockDirect && !viaBrokers) check(relayNode.get().forwardedPackets() > 0, "the relay forwarded nothing");
            if (testBus != null) check(testBus.published.get() > 20, "only " + testBus.published.get() + " broker messages: the match didn't go through them");
            if (viaBrokers) {
                long took = Math.max(mm[0].pairedAt, mm[1].pairedAt) - Math.min(mm[0].searchStartedAt, mm[1].searchStartedAt);
                com.battlenexus.fabric.BattleNexusMod.LOG.info("[Battle Nexus] test paired in {} ms{}{}", took, oneSided ? " (one-sided)" : "", realBrokers ? " over the public brokers" : "");
                check(took < 20_000, "pairing took " + took + " ms");
            }
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void pairingIsTheSameFromEverySide(GameTestHelper helper) {
        var addrs = new java.util.ArrayList<java.net.InetSocketAddress>();
        for (int i = 0; i < 7; i++) addrs.add(new java.net.InetSocketAddress("10.0.0." + (i + 1), 40000 + i));
        long window = 123;
        java.util.Map<java.net.InetSocketAddress, java.net.InetSocketAddress> picks = new java.util.HashMap<>();
        for (var self : addrs) {
            var others = new java.util.ArrayList<>(addrs);
            others.remove(self);
            picks.put(self, com.battlenexus.fabric.p2p.Matchmaker.pickForTest(self, others, window));
        }
        int unpaired = 0;
        for (var e : picks.entrySet()) {
            if (e.getValue() == null) { unpaired++; continue; }
            check(e.getKey().equals(picks.get(e.getValue())), e.getKey() + " picked " + e.getValue() + " who picked " + picks.get(e.getValue()));
            check(com.battlenexus.fabric.p2p.Matchmaker.matchIdForTest(e.getKey(), e.getValue(), window)
                    .equals(com.battlenexus.fabric.p2p.Matchmaker.matchIdForTest(e.getValue(), e.getKey(), window)), "match ids differ");
        }
        check(unpaired == 1, "7 players: exactly one waits, got " + unpaired);
        helper.succeed();
    }
}
package com.battlenexus.fabric.gametest;

import com.battlenexus.core.match.MatchRules;
import com.battlenexus.fabric.arena.ArenaManager;
import com.battlenexus.fabric.practice.PracticeService;
import com.battlenexus.fabric.practice.PracticeTeams;
import com.cobblemon.mod.common.api.moves.Moves;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;

/** Offline practice battles against the premade AI trainers. */
public final class PracticeGameTests implements FabricGameTest {

    private static void check(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(message);
    }

    private static Pokemon give(ServerPlayer player, String props, String... moves) {
        Pokemon p = PokemonProperties.Companion.parse(props).create();
        p.getMoveSet().clear();
        for (int i = 0; i < moves.length; i++) p.getMoveSet().setMove(i, Moves.INSTANCE.getByName(moves[i]).create());
        check(PlayerExtensionsKt.party(player).add(p), "party add failed");
        return p;
    }

    /** Practice uses the battle team (registered copies), as online battles do: register the party and make it the team. */
    private static void asBattleTeam(ServerPlayer p) {
        List<Pokemon> mons = new ArrayList<>();
        for (Pokemon mon : PlayerExtensionsKt.party(p)) if (mon != null) mons.add(mon);
        LockstepGameTests.giveTeam(p, mons);
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void everyPracticeTeamBuilds(GameTestHelper helper) {
        check(PracticeTeams.TRAINERS.size() == 12, "expected 12 trainers, got " + PracticeTeams.TRAINERS.size());
        for (PracticeTeams.Difficulty d : PracticeTeams.Difficulty.values()) {
            check(PracticeTeams.of(d).size() == 3, d + " should have 3 trainers");
        }
        List<String> problems = new ArrayList<>();
        for (PracticeTeams.Trainer t : PracticeTeams.TRAINERS) {
            List<Pokemon> team = PracticeTeams.build(t, problems);
            check(team.size() == t.team().size(), t.id() + " built " + team.size() + " of " + t.team().size());
            for (int i = 0; i < team.size(); i++) {
                Pokemon p = team.get(i);
                String want = t.team().get(i).species();
                // An unknown species would silently become something else: catch typos here.
                check(p.getSpecies().getResourceIdentifier().getPath().equals(want),
                        t.id() + ": wanted " + want + ", got " + p.getSpecies().getResourceIdentifier());
                check(p.getMoveSet().getMoves().size() == 4, t.id() + "'s " + want + " has " + p.getMoveSet().getMoves().size() + " moves");
                check(p.getLevel() == t.difficulty().level, t.id() + "'s " + want + " is level " + p.getLevel());
                check((t.team().get(i).item() == null) == p.heldItem().isEmpty(), t.id() + "'s " + want + " item mismatch");
            }
        }
        check(problems.isEmpty(), "team problems: " + problems);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 20000)
    public void practiceBattleIsPlayedAndPlayerGoesHome(GameTestHelper helper) {
        ServerPlayer p = helper.makeMockServerPlayerInLevel();
        Pokemon chomp = give(p, "garchomp level=100", "earthquake");
        var home = p.position();
        int hp = chomp.getCurrentHealth();
        int exp = chomp.getExperience();

        asBattleTeam(p);
        String why = PracticeService.start(p, "rookie_rowan", MatchRules.GameType.SINGLES, MatchRules.LevelRule.AS_IS);
        check(why == null, "practice refused: " + why);
        PracticeService.Session s = PracticeService.sessionOf(p.getUUID());
        check(s != null && s.battle() != null, "no practice session");
        check(ArenaManager.isInArena(p), "player was not brought to the arena");
        check(PlayerExtensionsKt.isInBattle(p), "Cobblemon battle not running");
        boolean hasAi = false;
        for (var a : s.battle().getActors()) hasAi |= a instanceof com.cobblemon.mod.common.entity.npc.NPCBattleActor;
        check(hasAi, "no AI trainer in the battle");
        var trainerNpc = s.battle().getActors().iterator().hasNext() ? findNpc(s) : null;
        check(trainerNpc != null && trainerNpc.isAlive(), "the trainer NPC is not standing in the arena");
        check(PracticeService.start(p, "rookie_mae", MatchRules.GameType.SINGLES, MatchRules.LevelRule.AS_IS) != null,
                "a second practice battle was allowed");

        drive(s, 0);
        helper.succeedWhen(() -> {
            check(s.outcome() == PracticeService.Outcome.WON, "outcome " + s.outcome() + " (turn " + s.battle().getTurn() + ") " + debug(s));
            check(PracticeService.sessionOf(p.getUUID()) == null, "session not cleaned up");
            check(!ArenaManager.isInArena(p), "player still in the arena");
            check(p.position().distanceTo(home) < 0.01, "player not returned to where they were");
            check(trainerNpc.isRemoved(), "the trainer NPC was left in the arena");
            // The battle used a copy: the real Pokémon is untouched.
            check(chomp.getCurrentHealth() == hp && chomp.getExperience() == exp, "the player's own Pokémon was changed");
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 6000)
    public void championAiPlaysTurnsWithItems(GameTestHelper helper) {
        ServerPlayer p = helper.makeMockServerPlayerInLevel();
        give(p, "garchomp level=100", "earthquake");
        asBattleTeam(p);
        String why = PracticeService.start(p, "champion_aurelia", MatchRules.GameType.SINGLES, MatchRules.LevelRule.LEVEL_50);
        check(why == null, "practice refused: " + why);
        PracticeService.Session s = PracticeService.sessionOf(p.getUUID());
        // Level 50 means level 50 on both sides: the player's level-100 Garchomp and the champion's team alike.
        for (var a : s.battle().getActors()) {
            for (var bp : a.getPokemonList()) {
                check(bp.getEffectedPokemon().getLevel() == 50, a.getName().getString() + "'s " + bp.getEffectedPokemon().getSpecies().getName()
                        + " battles at level " + bp.getEffectedPokemon().getLevel() + " in a Level 50 battle");
            }
        }
        drive(s, 0);
        helper.succeedWhen(() -> {
            // Either three turns went by with the strongest AI choosing every turn, or the battle is already decided.
            check(s.battle().getTurn() >= 3 || s.outcome() != PracticeService.Outcome.RUNNING,
                    "champion battle stuck at turn " + s.battle().getTurn() + " " + debug(s));
            PracticeService.leave(helper.getLevel().getServer(), p.getUUID());
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 2000)
    public void championDoublesStartsAndGivingUpSendsHome(GameTestHelper helper) {
        ServerPlayer p = helper.makeMockServerPlayerInLevel();
        give(p, "garchomp level=100", "earthquake");
        asBattleTeam(p);
        check(PracticeService.start(p, "champion_kael", MatchRules.GameType.DOUBLES, MatchRules.LevelRule.LEVEL_50) != null,
                "doubles allowed with one Pokémon");
        give(p, "lucario level=100", "aurasphere");
        asBattleTeam(p);
        String why = PracticeService.start(p, "random:CHAMPION", MatchRules.GameType.DOUBLES, MatchRules.LevelRule.LEVEL_50);
        check(why == null, "practice refused: " + why);
        PracticeService.Session s = PracticeService.sessionOf(p.getUUID());
        check(s != null && s.trainer.difficulty() == PracticeTeams.Difficulty.CHAMPION, "random champion not picked");
        // Let the strongest AI make its first choices with held items in play, then give up.
        boolean[] stillRunning = {false};
        com.battlenexus.fabric.util.ServerScheduler.later(40, srv -> {
            stillRunning[0] = !s.battle().getEnded();
            PracticeService.leave(srv, p.getUUID());
        });
        helper.succeedWhen(() -> {
            check(stillRunning[0], "battle had ended by itself before giving up");
            check(PracticeService.sessionOf(p.getUUID()) == null, "session still open");
            check(!ArenaManager.isInArena(p), "player still in the arena");
            check(s.battle().getEnded(), "battle still running");
        });
    }

    private static com.cobblemon.mod.common.entity.npc.NPCEntity findNpc(PracticeService.Session s) {
        for (var a : s.battle().getActors()) {
            if (a instanceof com.cobblemon.mod.common.entity.npc.NPCBattleActor n) return n.getNpc();
        }
        return null;
    }

    private static final List<String> TRACE = java.util.Collections.synchronizedList(new ArrayList<>());

    private static String debug(PracticeService.Session s) {
        var b = s.battle();
        StringBuilder sb = new StringBuilder("trace=" + TRACE + " ");
        sb.append("dispatches=" + b.getDispatches().size() + " canProceed=" + b.getDispatchResult().canProceed());
        for (var a : b.getActors()) {
            for (var ap : a.getActivePokemon()) {
                var bp = ap.getBattlePokemon();
                var e = bp == null ? null : bp.getEntity();
                sb.append(" [").append(a.getClass().getSimpleName()).append(" bp=").append(bp == null ? "null" : bp.getHealth() + "/" + bp.getMaxHealth()
                        + " eff=" + bp.getEffectedPokemon().getCurrentHealth() + " orig=" + bp.getOriginalPokemon().getCurrentHealth())
                        .append(" alive=").append(ap.isAlive()).append(" entity=")
                        .append(e == null ? "none" : e.isAlive() + "@" + e.level().dimension().location()).append("]");
            }
            sb.append(" | ").append(a.getClass().getSimpleName()).append(" req=").append(a.getRequest() != null)
                    .append(a.getRequest() != null ? " wait=" + a.getRequest().getWait() : "")
                    .append(" must=").append(a.getMustChoose()).append(" resp=").append(a.getResponses());
        }
        sb.append(" | battle log: ");
        var log = b.getBattleLog();
        for (String line : log) {
            if (line.contains("|request|")) line = line.substring(0, Math.min(line.length(), 60)) + "…";
            sb.append(line.replace('\n', ' ')).append(" / ");
        }
        return sb.toString();
    }

    /**
     * A mock player has no client: answer each move request through Cobblemon's actor, exactly as
     * the client's "select actions" packet does, so the AI's answer is dispatched with it.
     */
    private static void drive(PracticeService.Session s, int round) {
        com.battlenexus.fabric.util.ServerScheduler.later(5, srv -> {
            if (round > 3000 || s.battle() == null || s.battle().getEnded()) return;
            for (var a : s.battle().getActors()) {
                String st = a.getClass().getSimpleName().substring(0, 4) + "[t" + s.battle().getTurn() + " req=" + (a.getRequest() != null)
                        + " must=" + a.getMustChoose() + "]";
                if (!TRACE.contains(st) && TRACE.size() < 40) TRACE.add(st);
                if (a instanceof com.cobblemon.mod.common.battles.actor.PlayerBattleActor pa
                        && pa.getMustChoose() && pa.getRequest() != null && pa.getResponses().isEmpty()) {
                    pa.setActionResponses(List.of(new com.cobblemon.mod.common.battles.MoveActionResponse("earthquake", null, null)));
                }
            }
            drive(s, round + 1);
        });
    }
}

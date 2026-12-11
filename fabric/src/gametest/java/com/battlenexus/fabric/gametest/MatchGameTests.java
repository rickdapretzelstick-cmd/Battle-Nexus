package com.battlenexus.fabric.gametest;

import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.provenance.AcquisitionMethod;
import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.provenance.ProvenanceEntry;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.arena.ArenaManager;
import com.battlenexus.fabric.arena.ReturnPoints;
import com.battlenexus.fabric.backend.LocalFileBackend;
import com.battlenexus.fabric.cobblemon.CobblemonSpeciesData;
import com.battlenexus.fabric.match.MatchService;
import com.battlenexus.fabric.provenance.CommandTracker;
import com.battlenexus.fabric.provenance.ProvenanceStore;
import com.battlenexus.fabric.registration.RegistrationService;
import com.battlenexus.fabric.registration.TeamVerifier;
import com.cobblemon.mod.common.api.moves.Moves;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

/** Phase 2: arena dimension, host team checks and full matches between mock players. */
public final class MatchGameTests implements FabricGameTest {

    private static void check(boolean condition, String message) {
        if (!condition) throw new net.minecraft.gametest.framework.GameTestAssertException(message);
    }

    /** A Pokémon "caught" by the player and registered with the real registration pipeline. */
    static Registration registerFor(GameTestHelper helper, ServerPlayer player, String props, String... moves) {
        Pokemon p = PokemonProperties.Companion.parse(props).create();
        if (moves.length > 0) {
            p.getMoveSet().clear();
            for (int i = 0; i < moves.length; i++) {
                var template = Moves.INSTANCE.getByName(moves[i]);
                check(template != null, "unknown move " + moves[i]);
                p.getMoveSet().setMove(i, template.create());
            }
        }
        ProvenanceStore.write(p, ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.CAPTURE,
                p.getUuid(), player.getUUID(), "sp:gametest", System.currentTimeMillis(), p.getSpecies().getResourceIdentifier().toString(),
                p.getLevel(), "gametest capture"));
        check(PlayerExtensionsKt.party(player).add(p), "party add failed");
        return register(helper, player, p);
    }

    private static Registration register(GameTestHelper helper, ServerPlayer player, Pokemon p) {
        try {
            RegistrationService service = new RegistrationService(
                    new LocalFileBackend(Files.createTempDirectory("bn-match-test")), new CobblemonSpeciesData());
            RegistrationService.Result r = service.register(helper.getLevel().getServer(), player.getUUID(), p);
            check(r instanceof RegistrationService.Accepted, "registration rejected: " + r);
            return ((RegistrationService.Accepted) r).registration();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    // ---- Arena ----

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void arenaIsItsOwnDimensionAndPlayersGoHome(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerLevel arena = server.getLevel(ArenaManager.ARENA);
        check(arena != null, "arena dimension is not loaded");
        check(arena != server.overworld(), "arena is the overworld");

        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        player.setGameMode(GameType.SURVIVAL);
        var before = player.position();
        var dimBefore = player.level().dimension();

        ArenaManager.Slot slot = ArenaManager.allocate(server);
        try {
            var c = slot.center();
            // The stadium (bundled build) stands on the slot: finished, both battle spots on solid field with room above.
            check(com.battlenexus.fabric.arena.StadiumBuilder.looksBuilt(arena, c), "stadium not built");
            for (int side = 0; side < 2; side++) {
                var pad = net.minecraft.core.BlockPos.containing(slot.trainerPos(side));
                check(!arena.getBlockState(pad.below()).isAir(), "no field under battle spot " + side);
                check(arena.getBlockState(pad).isAir() && arena.getBlockState(pad.above()).isAir(), "battle spot " + side + " is blocked");
            }
            check(!arena.getBlockState(c.offset(13, 3, 0)).is(Blocks.BARRIER), "the old pad's wall is still there");

            ArenaManager.bringIn(player, slot, 0);
            check(player.level().dimension().equals(ArenaManager.ARENA), "player was not moved to the arena");
            check(player.gameMode.getGameModeForPlayer() == GameType.ADVENTURE, "player not in adventure mode in the arena");
            check(ReturnPoints.get(server).has(player.getUUID()), "return point not saved");

            // Re-entering never overwrites the original return point.
            ArenaManager.bringIn(player, slot, 1);
            check(ReturnPoints.get(server).returnPlayer(player), "no return point");
            check(player.level().dimension().equals(dimBefore), "not returned to the original dimension");
            check(player.position().distanceTo(before) < 0.01, "not returned to the original position: " + player.position() + " vs " + before);
            check(player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL, "game mode not restored");
            check(!ReturnPoints.get(server).has(player.getUUID()), "return point not cleared");
        } finally {
            ArenaManager.release(server, slot);
        }
        helper.succeed();
    }

    // ---- Stadium ----

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 60)
    public void stadiumTemplateReadsTheBundledBuild(GameTestHelper helper) {
        var t = com.battlenexus.fabric.arena.StadiumTemplate.get();
        check(t.width == 169 && t.height == 65 && t.length == 129, "unexpected size " + t.width + "x" + t.height + "x" + t.length);
        int total = 0;
        for (var st : com.battlenexus.fabric.arena.StadiumTemplate.Stage.values()) {
            int n = t.stage(st).length;
            check(n > 0, "stage " + st + " is empty");
            total += n;
        }
        check(total > 200_000, "only " + total + " blocks");
        check(t.seats.length > 1000, "only " + t.seats.length + " seats");
        // Concrete stairs (newer Minecraft) come in as vanilla stairs with their facing kept.
        check(t.state(10, 7, 64).getBlock() instanceof net.minecraft.world.level.block.StairBlock
                || java.util.Arrays.stream(t.seats).anyMatch(p -> t.state(p).is(Blocks.RED_NETHER_BRICK_STAIRS)), "red seats missing");
        check(java.util.Arrays.stream(t.seats).anyMatch(p -> t.state(p).is(Blocks.WARPED_STAIRS)), "teal seats missing");
        check(t.state(com.battlenexus.fabric.arena.StadiumTemplate.MARKER_X, com.battlenexus.fabric.arena.StadiumTemplate.MARKER_Y,
                com.battlenexus.fabric.arena.StadiumTemplate.MARKER_Z).is(Blocks.BLACK_CONCRETE), "screen marker is not the screen");
        // The walk-out: floor under, two blocks of air over, from each tunnel to its battle spot.
        for (int x = 10; x <= 158; x++) {
            if (x > 75 && x < 93) continue; // between the two battle spots
            check(!t.state(x, 4, 64).isAir(), "no floor on the walk-out at x " + x);
            check(t.state(x, 5, 64).isAir() && t.state(x, 6, 64).isAir(), "the walk-out is blocked at x " + x);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 400)
    public void montageSiteBuildsStageByStageAndIsClearedAfter(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerLevel arena = ArenaManager.level(server);
        var t = com.battlenexus.fabric.arena.StadiumTemplate.get();
        ArenaManager.Slot slot = ArenaManager.allocateBare(server);
        var c = slot.center();
        com.battlenexus.fabric.arena.StadiumBuilder.emptySite(arena, c);
        check(!com.battlenexus.fabric.arena.StadiumBuilder.looksBuilt(arena, c), "an empty site looks built");
        check(arena.getBlockState(c).isAir(), "field surface already there on an empty site");
        check(!arena.getBlockState(c.below()).isAir(), "no ground under the empty site");
        for (var st : com.battlenexus.fabric.arena.StadiumTemplate.Stage.values()) {
            int len = t.stage(st).length;
            // In two halves, as the montage does it over time.
            com.battlenexus.fabric.arena.StadiumBuilder.place(arena, c, t, st, 0, len / 2);
            com.battlenexus.fabric.arena.StadiumBuilder.place(arena, c, t, st, len / 2, len);
        }
        check(com.battlenexus.fabric.arena.StadiumBuilder.looksBuilt(arena, c), "stadium not finished after every stage");
        check(!arena.getBlockState(c).isAir(), "no field after the foundation");
        ArenaManager.markMontage(slot);
        ArenaManager.release(server, slot);
        helper.succeedWhen(() -> {
            check(arena.getBlockState(c).isAir() && !com.battlenexus.fabric.arena.StadiumBuilder.looksBuilt(arena, c), "not cleared yet");
            check(!arena.getBlockState(c.below()).isAir(), "the ground was cleared too");
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void playersWithoutTheShowStartStraightAway(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        player.setGameMode(GameType.SURVIVAL);
        check(com.battlenexus.fabric.arena.StadiumShow.modeFor(player) == com.battlenexus.fabric.arena.StadiumTimeline.Mode.OFF,
                "a player whose game can't play the show gets it anyway");
        ArenaManager.Slot slot = com.battlenexus.fabric.arena.StadiumShow.prepare(player);
        try {
            check(com.battlenexus.fabric.arena.StadiumBuilder.looksBuilt(ArenaManager.level(server), slot.center()), "no finished stadium without the show");
            boolean[] ran = {false};
            com.battlenexus.fabric.arena.StadiumShow.run(player, slot, 1, null, () -> ran[0] = true);
            check(ran[0], "the battle didn't start in the same tick");
            check(!com.battlenexus.fabric.arena.StadiumShow.isRunning(player.getUUID()), "a show is running");
            check(player.position().distanceTo(slot.trainerPos(1)) < 0.01, "not on the battle spot: " + player.position());
            check(player.gameMode.getGameModeForPlayer() == GameType.ADVENTURE, "not in adventure mode");
        } finally {
            ReturnPoints.get(server).returnPlayer(player);
            ArenaManager.release(server, slot);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 20)
    public void stadiumTimelineRunsInOrder(GameTestHelper helper) {
        for (var mode : new com.battlenexus.fabric.arena.StadiumTimeline.Mode[]{com.battlenexus.fabric.arena.StadiumTimeline.Mode.FULL,
                com.battlenexus.fabric.arena.StadiumTimeline.Mode.BUILD}) {
            double last = -1;
            for (var s : com.battlenexus.fabric.arena.StadiumTimeline.Segment.values()) {
                double st = com.battlenexus.fabric.arena.StadiumTimeline.start(mode, s);
                if (st < 0) continue;
                check(st > last, mode + ": " + s + " starts before the segment ahead of it");
                last = st;
                check(com.battlenexus.fabric.arena.StadiumTimeline.at(mode, st + 0.01) == s, mode + ": at() disagrees at the start of " + s);
            }
            // Each stage's blocks go in during its own segment (lights with the roof; the hidden insides before the walk-out).
            String[][] pairs = {{"FOUNDATION", "FOUNDATION"}, {"STRUCTURE", "STRUCTURE"}, {"SEATING", "SEATING"}, {"ROOF", "ROOF"}, {"LIGHTS", "ROOF"}};
            for (String[] p : pairs) {
                double[] w = com.battlenexus.fabric.arena.StadiumTimeline.buildWindow(mode, com.battlenexus.fabric.arena.StadiumTemplate.Stage.valueOf(p[0]));
                var seg = com.battlenexus.fabric.arena.StadiumTimeline.Segment.valueOf(p[1]);
                check(com.battlenexus.fabric.arena.StadiumTimeline.at(mode, w[0]) == seg && com.battlenexus.fabric.arena.StadiumTimeline.at(mode, w[1] - 0.01) == seg,
                        mode + ": " + p[0] + " is built outside its segment");
            }
            double[] hidden = com.battlenexus.fabric.arena.StadiumTimeline.buildWindow(mode, com.battlenexus.fabric.arena.StadiumTemplate.Stage.HIDDEN);
            check(hidden[1] <= com.battlenexus.fabric.arena.StadiumTimeline.start(mode, com.battlenexus.fabric.arena.StadiumTimeline.Segment.ENTRANCE),
                    mode + ": the stands' insides are still going in at the walk-out");
        }
        // The default build is the 10-second one.
        var build = com.battlenexus.fabric.arena.StadiumTimeline.Mode.BUILD;
        check(com.battlenexus.fabric.arena.StadiumTimeline.start(build, com.battlenexus.fabric.arena.StadiumTimeline.Segment.CROWD_PACKED) <= 10.0,
                "the build takes longer than 10 s");
        check(com.battlenexus.fabric.arena.StadiumTimeline.start(build, com.battlenexus.fabric.arena.StadiumTimeline.Segment.ARRIVAL) < 0, "the default show has the arrival");
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 40)
    public void eachBuilderHasASectionThatGoesUpInStep(GameTestHelper helper) {
        var t = com.battlenexus.fabric.arena.StadiumTemplate.get();
        int n = com.battlenexus.fabric.arena.StadiumTemplate.SECTIONS;
        for (var st : new com.battlenexus.fabric.arena.StadiumTemplate.Stage[]{com.battlenexus.fabric.arena.StadiumTemplate.Stage.FOUNDATION,
                com.battlenexus.fabric.arena.StadiumTemplate.Stage.STRUCTURE, com.battlenexus.fabric.arena.StadiumTemplate.Stage.SEATING,
                com.battlenexus.fabric.arena.StadiumTemplate.Stage.ROOF}) {
            int[] all = t.stage(st);
            java.util.Map<Integer, Integer> sectionOf = new java.util.HashMap<>();
            int total = 0;
            for (int k = 0; k < n; k++) {
                int[] sec = t.section(st, k);
                check(sec.length > 0, st + ": builder " + k + " has nothing to build");
                total += sec.length;
                for (int p : sec) sectionOf.put(p, k);
                // A section is built as one sweep: consecutive blocks stay close (no jumping across the bowl).
                for (int i = 1; i < sec.length; i++) {
                    int dx = com.battlenexus.fabric.arena.StadiumTemplate.x(sec[i]) - com.battlenexus.fabric.arena.StadiumTemplate.x(sec[i - 1]);
                    int dz = com.battlenexus.fabric.arena.StadiumTemplate.z(sec[i]) - com.battlenexus.fabric.arena.StadiumTemplate.z(sec[i - 1]);
                    check(Math.abs(dx) + Math.abs(dz) < 160, st + ": builder " + k + "'s section jumps at block " + i);
                }
            }
            check(total == all.length && sectionOf.size() == all.length, st + ": sections don't cover the stage exactly");
            // Halfway through the stage, every builder's section is about half done.
            int[] done = new int[n];
            for (int i = 0; i < all.length / 2; i++) done[sectionOf.get(all[i])]++;
            for (int k = 0; k < n; k++) {
                double f = (double) done[k] / t.section(st, k).length;
                check(Math.abs(f - 0.5) < 0.02, st + ": builder " + k + "'s section is " + Math.round(f * 100) + "% done halfway through");
            }
        }
        helper.succeed();
    }

    // ---- Host team check ----

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 60)
    public void hostChecksEveryTeamMember(GameTestHelper helper) {
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        Registration caught = registerFor(helper, a, "gible level=20");

        Pokemon given = PokemonProperties.Companion.parse("mewtwo level=70").create();
        CommandTracker.enter("pokegive mewtwo level=70");
        try {
            check(PlayerExtensionsKt.party(a).add(given), "party add failed");
        } finally {
            CommandTracker.exit();
        }
        helper.runAfterDelay(3, () -> {
            Registration admin = register(helper, a, given);
            TeamVerifier v = NexusServices.teamVerifier();
            var reg = helper.getLevel().registryAccess();

            check(v.check(caught, a.getUUID(), TeamVerifier.Strictness.RANKED, reg).ok(), "caught Pokémon rejected for ranked");
            check(!v.check(caught, b.getUUID(), TeamVerifier.Strictness.PRIVATE, reg).ok(), "someone else's registration accepted");
            check(v.check(admin, a.getUUID(), TeamVerifier.Strictness.PRIVATE, reg).ok(), "admin-created rejected in a private match");
            check(!v.check(admin, a.getUUID(), TeamVerifier.Strictness.CASUAL, reg).ok(), "admin-created accepted in casual");
            check(!v.check(admin, a.getUUID(), TeamVerifier.Strictness.RANKED, reg).ok(), "admin-created accepted in ranked");
            helper.succeed();
        });
    }

    // ---- Full matches ----

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 30000)
    public void fullMatchIsPlayedRecordedAndVerified(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        Registration chomp = registerFor(helper, a, "garchomp level=100", "earthquake");
        Registration karp = registerFor(helper, b, "magikarp level=1", "splash");
        NexusServices.roster().injectRemote(a.getUUID(), List.of(chomp));
        NexusServices.roster().injectRemote(b.getUUID(), List.of(karp));
        var aHome = a.position();
        int karpLevelBefore = karp.snapshot().profile().level();

        MatchService.Match m = MatchService.create(a, b, new MatchRules(MatchRules.GameType.SINGLES, MatchRules.LevelRule.AS_IS),
                TeamVerifier.Strictness.PRIVATE);
        var problemsA = MatchService.setTeam(server, m, a.getUUID(), List.of(chomp)); check(problemsA.isEmpty(), "team A rejected: " + problemsA);
        var problemsB = MatchService.setTeam(server, m, b.getUUID(), List.of(karp)); check(problemsB.isEmpty(), "team B rejected: " + problemsB);
        // Mock players have no client mod, so no nonces are expected and the battle starts at once.
        check(m.state() == MatchService.State.BATTLING, "battle did not start, state " + m.state());
        check(ArenaManager.isInArena(a) && ArenaManager.isInArena(b), "players were not brought to the arena");
        check(PlayerExtensionsKt.isInBattle(a) && PlayerExtensionsKt.isInBattle(b), "Cobblemon battle not running");

        // A third player can watch through Cobblemon's spectator view; players cannot spectate themselves.
        ServerPlayer watcher = helper.makeMockServerPlayerInLevel();
        String spec = com.battlenexus.fabric.match.SpectateService.spectate(watcher, a);
        check(spec == null, "spectating refused: " + spec);
        check(com.cobblemon.mod.common.battles.BattleRegistry.getBattle(m.battleId()).getSpectators().contains(watcher.getUUID()), "watcher not a spectator");
        check(com.battlenexus.fabric.match.SpectateService.spectate(b, a) != null, "a player was allowed to spectate their own match");
        check(!ArenaManager.isInArena(watcher), "the watcher was moved into the arena");

        driveChoices(helper, m, 0);

        helper.succeedWhen(() -> {
            MatchRecord r = m.record();
            check(r != null, "no record yet: " + describe(m));
            check(r.endReason() == MatchRecord.EndReason.VICTORY, "end reason " + r.endReason());
            check(a.getUUID().equals(r.winner()), "Garchomp should win, winner=" + r.winner());
            check(r.replay().status() == MatchRecord.ReplayStatus.VERIFIED, "replay " + r.replay().status() + ": " + r.replay().detail());
            check(r.seed().seed().length == 4, "seed missing");
            check(r.replay().inputLog().stream().anyMatch(l -> l.startsWith(">start ") && l.contains("\"seed\"")), "seed not in input log");
            check(r.participants().get(0).teamSnapshotHashes().get(0).equals(chomp.snapshot().snapshotHash()), "team hash not recorded");
            // Everyone goes home a few seconds after the result.
            check(!ArenaManager.isInArena(a) && !ArenaManager.isInArena(b), "players still in the arena");
            check(a.position().distanceTo(aHome) < 0.01, "player A not returned to where they were");
            check(MatchService.get(m.id) == null, "match not cleaned up");
            // The registered snapshot is untouched by the battle.
            check(karp.snapshot().profile().level() == karpLevelBefore, "registration changed");
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 30000)
    public void rankedMatchUsesClausesAndShowdownAcceptsThem(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        Registration chomp = registerFor(helper, a, "garchomp level=100", "earthquake");
        Registration chomp2 = registerFor(helper, a, "garchomp level=100", "earthquake");
        Registration karp = registerFor(helper, b, "magikarp level=1", "splash");
        NexusServices.roster().injectRemote(a.getUUID(), List.of(chomp, chomp2));
        NexusServices.roster().injectRemote(b.getUUID(), List.of(karp));

        MatchService.Match m = MatchService.create(a, b, new MatchRules(MatchRules.GameType.SINGLES, MatchRules.LevelRule.AS_IS),
                TeamVerifier.Strictness.RANKED);
        var clash = MatchService.setTeam(server, m, a.getUUID(), List.of(chomp, chomp2));
        check(clash.stream().anyMatch(p -> p.startsWith("Species Clause")), "two Garchomp accepted in ranked: " + clash);
        var problemsA = MatchService.setTeam(server, m, a.getUUID(), List.of(chomp)); check(problemsA.isEmpty(), "team A rejected: " + problemsA);
        var problemsB = MatchService.setTeam(server, m, b.getUUID(), List.of(karp)); check(problemsB.isEmpty(), "team B rejected: " + problemsB);
        check(m.state() == MatchService.State.BATTLING, "ranked battle did not start, state " + m.state());
        driveChoices(helper, m, 0);

        helper.succeedWhen(() -> {
            MatchRecord r = m.record();
            check(r != null, "no record yet: " + describe(m));
            check(r.endReason() == MatchRecord.EndReason.VICTORY && a.getUUID().equals(r.winner()), "unexpected result " + r.endReason() + " " + r.winner());
            check(r.replay().status() == MatchRecord.ReplayStatus.VERIFIED, "replay " + r.replay().status() + ": " + r.replay().detail());
            check(r.replay().inputLog().stream().anyMatch(l -> l.startsWith(">start ") && l.contains("Sleep Clause Mod")),
                    "Sleep Clause Mod not sent to Showdown: " + r.replay().inputLog().get(0));
            check(MatchService.get(m.id) == null, "match not cleaned up");
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 30000)
    public void leavingMidBattleForfeits(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        Registration ra = registerFor(helper, a, "dragonite level=60");
        Registration rb = registerFor(helper, b, "tyranitar level=60");
        NexusServices.roster().injectRemote(a.getUUID(), List.of(ra));
        NexusServices.roster().injectRemote(b.getUUID(), List.of(rb));

        MatchService.Match m = MatchService.create(a, b, MatchRules.DEFAULT, TeamVerifier.Strictness.PRIVATE);
        var problemsA = MatchService.setTeam(server, m, a.getUUID(), List.of(ra)); check(problemsA.isEmpty(), "team A rejected: " + problemsA);
        var problemsB = MatchService.setTeam(server, m, b.getUUID(), List.of(rb)); check(problemsB.isEmpty(), "team B rejected: " + problemsB);
        check(m.state() == MatchService.State.BATTLING, "battle did not start, state " + m.state());
        UUID leaver = b.getUUID();

        com.battlenexus.fabric.util.ServerScheduler.later(20, srv -> b.connection.disconnect(Component.literal("test leaves")));
        helper.succeedWhen(() -> {
            MatchRecord r = m.record();
            check(r != null, "no record yet: " + describe(m));
            check(r.endReason() == MatchRecord.EndReason.DISCONNECT, "end reason " + r.endReason());
            check(a.getUUID().equals(r.winner()), "the player who stayed should win");
            check(!leaver.equals(r.winner()), "leaver won");
            check(!ArenaManager.isInArena(a), "remaining player still in the arena");
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 60)
    public void cannotStartWithAnIllegalTeamSize(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        Registration one = registerFor(helper, a, "gible level=20");
        MatchService.Match m = MatchService.create(a, b, new MatchRules(MatchRules.GameType.DOUBLES, MatchRules.LevelRule.LEVEL_50),
                TeamVerifier.Strictness.PRIVATE);
        try {
            check(!MatchService.setTeam(server, m, a.getUUID(), List.of(one)).isEmpty(), "doubles accepted a 1-Pokémon team");
            check(!MatchService.setTeam(server, m, a.getUUID(), List.of(one, one)).isEmpty(), "duplicate Pokémon accepted");
            check(m.state() == MatchService.State.PICKING, "match moved on with a bad team");
        } finally {
            MatchService.cancel(server, m, "test over");
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 60)
    public void originServerSignsItsOwnEntriesAndRegistrationCarriesThem(GameTestHelper helper) {
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        var server = helper.getLevel().getServer();
        String here = com.battlenexus.fabric.provenance.WorldIdentity.get(server).originId(server);
        java.security.KeyPair kp = com.battlenexus.core.crypto.Ed25519.generate();
        String pub = com.battlenexus.core.crypto.Ed25519.encodePublic(kp.getPublic());
        com.battlenexus.fabric.provenance.OriginSigner.activateForTest(here, kp);
        try {
            Pokemon p = PokemonProperties.Companion.parse("gible level=20").create();
            ProvenanceChain chain = ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.CAPTURE,
                    p.getUuid(), a.getUUID(), here, System.currentTimeMillis(), "cobblemon:gible", 20, "caught here");
            ProvenanceStore.write(p, chain);
            var atts = com.battlenexus.fabric.provenance.OriginSigner.read(p);
            check(atts.size() == 1 && atts.get(0).verifies(chain.entries().get(0), pub), "capture on this server was not signed: " + atts);

            // An entry from another world is not vouched for; writing again does not sign twice.
            ProvenanceChain more = chain.append(ProvenanceEntry.Type.EVOLVE, null, p.getUuid(), a.getUUID(), "sp:elsewhere",
                    System.currentTimeMillis(), "cobblemon:gabite", 24, "");
            ProvenanceStore.write(p, more);
            ProvenanceStore.write(p, more);
            check(com.battlenexus.fabric.provenance.OriginSigner.read(p).size() == 1, "signed a foreign entry or signed twice");

            check(PlayerExtensionsKt.party(a).add(p), "party add failed");
            Registration r = register(helper, a, p);
            check(r.originAttestations().size() == 1, "registration lost the ORIGIN signature");
        } finally {
            com.battlenexus.fabric.provenance.OriginSigner.activateForTest(null, null);
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 60)
    public void megaShowdownItemsNeedTheModEverywhere(GameTestHelper helper) {
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        Registration plain = registerFor(helper, a, "garchomp level=50");
        var s = plain.snapshot();
        var pr = s.profile();
        var withStone = new com.battlenexus.core.model.BattleProfile(pr.species(), pr.form(), pr.level(), pr.nature(), pr.ability(),
                pr.ivs(), pr.evs(), pr.moves(), "mega_showdown:garchompite", pr.aspects(), pr.shiny());
        Registration mega = new Registration(com.battlenexus.core.model.PokemonSnapshot.create(s.pokemonUuid(), s.ownerUuid(), s.origin(),
                s.cobblemonVersion(), s.payload(), withStone, s.provenance(), s.exportedAt()), plain.verdict(), List.of(), plain.registeredAt());

        check(com.battlenexus.fabric.compat.Integrations.teamProblem(List.of(plain), a.getUUID(), b.getUUID()) == null, "plain team refused");
        check(com.battlenexus.fabric.compat.Integrations.usesMegaShowdown(mega), "mega stone not detected");
        boolean hostHasIt = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("mega_showdown");
        String problem = com.battlenexus.fabric.compat.Integrations.teamProblem(List.of(mega), a.getUUID(), b.getUUID());
        check(problem != null, "Mega Showdown item allowed although " + (hostHasIt ? "the players did not report it" : "the host lacks the mod"));
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 60)
    public void onlineMatchNeedsBothPlayersToAgree(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        ServerPlayer c = helper.makeMockServerPlayerInLevel();
        NexusServices.roster().injectRemote(a.getUUID(), List.of(registerFor(helper, a, "gible level=20")));
        NexusServices.roster().injectRemote(b.getUUID(), List.of(registerFor(helper, b, "riolu level=20")));
        NexusServices.roster().injectRemote(c.getUUID(), List.of(registerFor(helper, c, "eevee level=20")));
        java.util.UUID id = java.util.UUID.randomUUID();

        // One side asking is not enough.
        check(com.battlenexus.fabric.match.OnlineMatchService.request(server, a, id, b.getUUID(), "singles-50", true) == null, "first request refused");
        check(MatchService.get(id) == null, "match started with only one player agreeing");
        // A third player cannot complete someone else's match, and details must agree.
        check(com.battlenexus.fabric.match.OnlineMatchService.request(server, c, id, a.getUUID(), "singles-50", true) != null, "outsider joined the match");
        check(com.battlenexus.fabric.match.OnlineMatchService.request(server, b, id, a.getUUID(), "doubles-50", true) != null, "mismatched format accepted");
        check(MatchService.get(id) == null, "match started on bad agreement");

        // Fresh agreement: both name each other with the same id and format.
        java.util.UUID id2 = java.util.UUID.randomUUID();
        com.battlenexus.fabric.match.OnlineMatchService.request(server, a, id2, b.getUUID(), "singles-50", true);
        check(com.battlenexus.fabric.match.OnlineMatchService.request(server, b, id2, a.getUUID(), "singles-50", true) == null, "agreed request refused");
        MatchService.Match m = MatchService.get(id2);
        try {
            check(m != null, "agreed match did not start");
            check(m.id.equals(id2), "match does not carry the backend's id");
            check(m.strictness == TeamVerifier.Strictness.RANKED, "ranked match is not using ranked checks: " + m.strictness);
            check(m.involves(a.getUUID()) && m.involves(b.getUUID()), "wrong players");
        } finally {
            if (m != null) MatchService.cancel(server, m, "test over");
            com.battlenexus.fabric.match.OnlineMatchService.clear();
        }
        helper.succeed();
    }

    /**
     * Mock players have no client to answer Showdown's move requests, so the test picks move 1 for
     * both sides every few ticks until the battle ends, as a player clicking would.
     */
    private static void driveChoices(GameTestHelper helper, MatchService.Match m, int round) {
        com.battlenexus.fabric.util.ServerScheduler.later(10, srv -> {
            var battle = com.cobblemon.mod.common.battles.BattleRegistry.getBattle(m.battleId());
            if (m.state() != MatchService.State.BATTLING || round > 2000) return;
            if (battle == null || battle.getEnded()) return;
            battle.writeShowdownAction(">p1 move 1");
            battle.writeShowdownAction(">p2 move 1");
            driveChoices(helper, m, round + 1);
        });
    }

    private static String describe(MatchService.Match m) {
        var battle = m.battleId() == null ? null : com.cobblemon.mod.common.battles.BattleRegistry.getBattle(m.battleId());
        if (battle == null) return "state " + m.state() + ", battle not in registry";
        String dispatch;
        try {
            var f = battle.getClass().getDeclaredField("dispatchResult");
            f.setAccessible(true);
            Object d = f.get(battle);
            StringBuilder sb = new StringBuilder(d.getClass().getName()).append('{');
            for (var df : d.getClass().getDeclaredFields()) {
                df.setAccessible(true);
                sb.append(df.getName()).append('=').append(df.get(d)).append(' ');
            }
            var q = battle.getClass().getDeclaredField("dispatches");
            q.setAccessible(true);
            dispatch = sb.append("} queued=").append(((java.util.Collection<?>) q.get(battle)).size()).toString();
        } catch (ReflectiveOperationException e) {
            dispatch = e.toString();
        }
        return "dispatch " + dispatch + "; " + describe2(m, battle);
    }

    private static String describe2(MatchService.Match m, com.cobblemon.mod.common.api.battles.model.PokemonBattle battle) {
        List<String> msgs = battle.getShowdownMessages();
        return "state " + m.state() + ", started=" + battle.getStarted() + ", ended=" + battle.getEnded() + ", turn=" + battle.getTurn()
                + ", showdown state=" + com.battlenexus.fabric.match.ShowdownBridge.debugState(m.battleId());
    }

    @SuppressWarnings("unused")
    private static boolean inOverworld(ServerPlayer p) {
        return p.level().dimension().equals(Level.OVERWORLD);
    }
}


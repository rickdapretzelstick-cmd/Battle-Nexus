package com.battlenexus.fabric.gametest;

import com.battlenexus.core.match.MatchRules;
import com.battlenexus.fabric.arena.ArenaManager;
import com.battlenexus.fabric.arena.Visitors;
import com.battlenexus.fabric.backend.LocalFileBackend;
import com.battlenexus.fabric.cobblemon.CobblemonSpeciesData;
import com.battlenexus.fabric.match.MatchService;
import com.battlenexus.fabric.match.OnlineMatchService;
import com.battlenexus.fabric.menu.NexusUi;
import com.battlenexus.fabric.registration.RegistrationService;
import com.battlenexus.fabric.registration.TeamVerifier;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.api.events.starter.StarterChosenEvent;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

/** The online flow's server side: visitors cannot touch the host's world, and matches start by themselves. */
public final class OnlineFlowGameTests implements FabricGameTest {

    private static void check(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(message);
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void visitorCannotChangeTheHostsWorld(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer visitor = helper.makeMockServerPlayerInLevel();
        ServerPlayer owner = helper.makeMockServerPlayerInLevel();
        visitor.setGameMode(GameType.SURVIVAL);
        Visitors.TEST_VISITORS.add(visitor.getUUID());
        try {
            check(Visitors.isVisitor(visitor), "test visitor not recognised");
            check(!Visitors.isVisitor(owner), "an ordinary player was treated as a visitor");

            BlockPos pos = helper.absolutePos(new BlockPos(1, 1, 1));
            var state = helper.getLevel().getBlockState(pos);
            check(!PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(helper.getLevel(), visitor, pos, state, null),
                    "a visitor may break blocks");
            check(PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(helper.getLevel(), owner, pos, state, null),
                    "the owner may not break blocks");
            BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
            check(UseBlockCallback.EVENT.invoker().interact(visitor, helper.getLevel(), InteractionHand.MAIN_HAND, hit) == InteractionResult.FAIL,
                    "a visitor may use blocks (chests, doors, buttons)");
            check(UseItemCallback.EVENT.invoker().interact(visitor, helper.getLevel(), InteractionHand.MAIN_HAND).getResult() == InteractionResult.FAIL,
                    "a visitor may use items");

            // No starter for a visitor.
            Pokemon starter = PokemonProperties.Companion.parse("bulbasaur level=5").create();
            StarterChosenEvent e = new StarterChosenEvent(visitor, PokemonProperties.Companion.parse("bulbasaur"), starter);
            CobblemonEvents.STARTER_CHOSEN.emit(e);
            check(e.isCanceled(), "a visitor could choose a starter in the host's world");
            StarterChosenEvent ownerPick = new StarterChosenEvent(owner, PokemonProperties.Companion.parse("bulbasaur"),
                    PokemonProperties.Companion.parse("bulbasaur level=5").create());
            CobblemonEvents.STARTER_CHOSEN.emit(ownerPick);
            check(!ownerPick.isCanceled(), "the owner's starter was refused");

            // No registering in someone else's world.
            Pokemon mine = PokemonProperties.Companion.parse("gible level=20").create();
            check(PlayerExtensionsKt.party(visitor).add(mine), "party add failed");
            RegistrationService service = new RegistrationService(
                    new LocalFileBackend(Files.createTempDirectory("bn-visitor-test")), new CobblemonSpeciesData());
            RegistrationService.Result r = service.register(server, visitor.getUUID(), mine);
            check(r instanceof RegistrationService.Rejected no && no.reason().contains("visiting"),
                    "a visitor could register a Pokémon in the host's world: " + r);
        } catch (java.io.IOException ex) {
            throw new AssertionError(ex);
        } finally {
            Visitors.TEST_VISITORS.remove(visitor.getUUID());
        }
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 120)
    public void visitorIsKeptInTheArenaLobby(GameTestHelper helper) {
        ServerPlayer visitor = helper.makeMockServerPlayerInLevel();
        visitor.setGameMode(GameType.SURVIVAL);
        Visitors.TEST_VISITORS.add(visitor.getUUID());
        // Within a couple of seconds the visitor is moved out of the host's world into the lobby.
        helper.runAfterDelay(45, () -> {
            try {
                var srv = helper.getLevel().getServer();
                check(ArenaManager.isInArena(visitor), "visitor left in the host's world: dim=" + visitor.level().dimension().location()
                        + " visitor=" + Visitors.isVisitor(visitor) + " listed=" + srv.getPlayerList().getPlayers().contains(visitor)
                        + " removed=" + visitor.isRemoved() + " match=" + MatchService.matchOf(visitor.getUUID())
                        + " published=" + srv.isPublished());
                check(visitor.blockPosition().closerThan(ArenaManager.LOBBY, 8), "visitor not in the lobby: " + visitor.blockPosition());
                check(visitor.gameMode.getGameModeForPlayer() == GameType.ADVENTURE, "visitor not in adventure mode");
                var level = ArenaManager.level(helper.getLevel().getServer());
                check(level.getBlockState(ArenaManager.LOBBY).is(net.minecraft.world.level.block.Blocks.SMOOTH_QUARTZ), "lobby floor missing");
            } finally {
                Visitors.TEST_VISITORS.remove(visitor.getUUID());
                visitor.teleportTo(helper.getLevel(), visitor.getX(), 70, visitor.getZ(), 0, 0);
            }
            helper.succeed();
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = MatchService.PICK_TICKS + 200)
    public void playerWhoDoesNotPickInTimeIsNamed(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        var ra = MatchGameTests.registerFor(helper, a, "gible level=20");
        com.battlenexus.fabric.NexusServices.roster().injectRemote(a.getUUID(), List.of(ra));
        com.battlenexus.fabric.NexusServices.roster().injectRemote(b.getUUID(), List.of(MatchGameTests.registerFor(helper, b, "riolu level=20")));
        UUID id = UUID.randomUUID();
        OnlineMatchService.request(server, a, id, b.getUUID(), "singles-50", true);
        OnlineMatchService.request(server, b, id, a.getUUID(), "singles-50", true);
        MatchService.Match m = MatchService.get(id);
        try {
            check(m != null, "match did not start");
            check(m.pickSecondsLeft() > 80, "picker should start with about 90 s: " + m.pickSecondsLeft());
            check(MatchService.setTeam(server, m, a.getUUID(), List.of(ra)).isEmpty(), "valid team refused");
        } finally {
            OnlineMatchService.clear();
        }
        helper.runAfterDelay(MatchService.PICK_TICKS + 40, () -> {
            check(MatchService.get(id) == null, "match still waiting after the pick time ran out");
            check(b.getUUID().equals(m.noPick()), "the player who did not pick was not named: " + m.noPick());
            helper.succeed();
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 100)
    public void onlineMatchWaitsForTheOpponentThenStarts(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        ServerPlayer a = helper.makeMockServerPlayerInLevel();
        ServerPlayer b = helper.makeMockServerPlayerInLevel();
        UUID id = UUID.randomUUID();
        UUID absent = UUID.randomUUID();
        try {
            // Without rosters the host keeps waiting for them; give both players one Pokémon.
            com.battlenexus.fabric.NexusServices.roster().injectRemote(a.getUUID(), List.of(MatchGameTests.registerFor(helper, a, "gible level=20")));
            com.battlenexus.fabric.NexusServices.roster().injectRemote(b.getUUID(), List.of(MatchGameTests.registerFor(helper, b, "riolu level=20")));
            // Asking before the opponent is here is not an error: the request waits.
            check(OnlineMatchService.request(server, a, UUID.randomUUID(), absent, "singles-50", false) == null,
                    "request for an opponent who has not arrived yet was refused");
            check(OnlineMatchService.request(server, a, id, b.getUUID(), "singles-50", false) == null, "first request refused");
            check(MatchService.get(id) == null, "match started with one player");
            check(OnlineMatchService.request(server, b, id, a.getUUID(), "singles-50", false) == null, "second request refused");
            MatchService.Match m = MatchService.get(id);
            check(m != null, "match did not start once both asked");
            check(m.strictness == TeamVerifier.Strictness.CASUAL, "friendly match not casual");
            check(m.rules.equals(new MatchRules(MatchRules.GameType.SINGLES, MatchRules.LevelRule.LEVEL_50)), "wrong rules");

            // The client screen's team pick goes through the host's checks.
            List<String> empty = NexusUi.pickTeam(server, a, id, "");
            check(!empty.isEmpty() && empty.get(0).contains("at least"), "empty team accepted: " + empty);
            List<String> gone = NexusUi.pickTeam(server, a, UUID.randomUUID(), "x");
            check(gone.equals(List.of("That match is over.")), "pick for an unknown match: " + gone);

            // Asking again while picking reopens the picker instead of failing.
            check(OnlineMatchService.request(server, a, id, b.getUUID(), "singles-50", false) == null, "reopening the picker failed");
            MatchService.cancel(server, m, "test over");
        } finally {
            OnlineMatchService.clear();
        }
        helper.succeed();
    }

    /** "default" or a missing entry uses the backend built into the jar; "" is offline; a URL overrides it. */
    @GameTest(template = EMPTY_STRUCTURE)
    public void configUsesTheBuiltInBackendByDefault(GameTestHelper helper) {
        String builtIn = com.battlenexus.fabric.config.NexusConfig.builtInBackend();
        check(!builtIn.startsWith("$"), "build property was not expanded: " + builtIn);
        check(com.battlenexus.fabric.config.NexusConfig.resolve("default").equals(builtIn), "\"default\" did not use the built-in backend");
        check(com.battlenexus.fabric.config.NexusConfig.resolve(null).equals(builtIn), "a missing entry did not use the built-in backend");
        check(com.battlenexus.fabric.config.NexusConfig.resolve("").isEmpty(), "\"\" should mean offline");
        check(com.battlenexus.fabric.config.NexusConfig.resolve(" http://127.0.0.1:8787 ").equals("http://127.0.0.1:8787"), "a URL should override");
        helper.succeed();
    }
}

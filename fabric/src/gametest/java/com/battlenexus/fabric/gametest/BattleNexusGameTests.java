package com.battlenexus.fabric.gametest;

import com.battlenexus.core.legality.LegalityChecker;
import com.battlenexus.core.model.BattleProfile;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.provenance.AcquisitionMethod;
import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.provenance.ProvenanceEntry;
import com.battlenexus.core.provenance.Verdict;
import com.battlenexus.core.provenance.VerdictEngine;
import com.battlenexus.fabric.backend.LocalFileBackend;
import com.battlenexus.fabric.cobblemon.CobblemonSpeciesData;
import com.battlenexus.fabric.cobblemon.PokemonCodec;
import com.battlenexus.fabric.cobblemon.ProfileExtractor;
import com.battlenexus.fabric.provenance.CommandTracker;
import com.battlenexus.fabric.provenance.ProvenanceStore;
import com.battlenexus.fabric.registration.RegistrationService;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import com.battlenexus.fabric.menu.NexusChestMenu;
import com.battlenexus.fabric.registrar.RegistrarNpc;
import com.cobblemon.mod.common.entity.npc.NPCEntity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * In-game tests on a real headless server with Cobblemon 1.8.4 loaded.
 * Run: gradlew :fabric:runGametest
 */
public final class BattleNexusGameTests implements FabricGameTest {

    private static Pokemon create(String props) {
        return PokemonProperties.Companion.parse(props).create();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    // ---- Codec ----

    @GameTest(template = EMPTY_STRUCTURE)
    public void codecRoundTripPreservesPokemon(GameTestHelper helper) {
        Pokemon original = create("garchomp level=50 nature=jolly ability=roughskin hp_iv=31 attack_iv=31 speed_iv=31 attack_ev=252 speed_ev=252 hp_ev=4 shiny=yes");
        var registries = helper.getLevel().registryAccess();

        byte[] payload = PokemonCodec.encode(original, registries);
        Pokemon decoded = PokemonCodec.decode(payload, registries);

        check(decoded.getUuid().equals(original.getUuid()), "UUID changed");
        BattleProfile a = ProfileExtractor.extract(original);
        BattleProfile b = ProfileExtractor.extract(decoded);
        check(a.equals(b), "profile changed:\n" + a.canonical() + "\n" + b.canonical());
        check(a.ivs().attack() == 31 && a.evs().attack() == 252 && a.shiny(), "properties not applied: " + a.canonical());
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void provenanceTravelsInsideThePayload(GameTestHelper helper) {
        Pokemon p = create("gible level=10");
        ProvenanceChain chain = ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.CAPTURE,
                p.getUuid(), java.util.UUID.randomUUID(), "sp:test", 1, "cobblemon:gible", 10, "ball=cobblemon:poke_ball");
        ProvenanceStore.write(p, chain);
        var registries = helper.getLevel().registryAccess();

        Pokemon decoded = PokemonCodec.decode(PokemonCodec.encode(p, registries), registries);
        check(ProvenanceStore.read(decoded).equals(chain), "chain did not survive Cobblemon serialization");
        helper.succeed();
    }

    // ---- Provenance hooks ----

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 40)
    public void pokemonGainedWithNoSourceIsUnknown(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        Pokemon p = create("eevee level=5");
        check(PlayerExtensionsKt.party(player).add(p), "party add failed");

        helper.runAfterDelay(5, () -> {
            Verdict v = VerdictEngine.evaluate(ProvenanceStore.read(p), p.getUuid(), player.getUUID());
            check(v.status() == Verdict.Status.UNKNOWN, "expected UNKNOWN, got " + v);
            helper.succeed();
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 40)
    public void pokemonGainedDuringACommandIsAdminCreated(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        Pokemon p = create("mewtwo level=70");
        CommandTracker.enter("pokegive mewtwo level=70");
        try {
            check(PlayerExtensionsKt.party(player).add(p), "party add failed");
        } finally {
            CommandTracker.exit();
        }

        helper.runAfterDelay(5, () -> {
            ProvenanceChain chain = ProvenanceStore.read(p);
            Verdict v = VerdictEngine.evaluate(chain, p.getUuid(), player.getUUID());
            check(v.status() == Verdict.Status.ADMIN_CREATED, "expected ADMIN_CREATED, got " + v);
            check(chain.entries().get(0).detail().contains("pokegive"), "command not recorded: " + chain);
            helper.succeed();
        });
    }

    // ---- Legality with real Cobblemon data ----

    @GameTest(template = EMPTY_STRUCTURE)
    public void cobblemonSpeciesDataDrivesLegality(GameTestHelper helper) {
        CobblemonSpeciesData data = new CobblemonSpeciesData();
        LegalityChecker checker = new LegalityChecker(data);

        Pokemon garchomp = create("garchomp level=60 ability=roughskin");
        BattleProfile profile = ProfileExtractor.extract(garchomp);
        check(data.form(profile.species(), profile.form()).isPresent(), "form not found: " + profile.species() + "/" + profile.form());
        List<String> problems = checker.check(profile);
        check(problems.isEmpty(), "a freshly generated Garchomp should be legal: " + problems + " / " + profile.canonical());

        List<String> moves = new ArrayList<>(profile.moves());
        moves.set(0, "spore");
        BattleProfile hacked = new BattleProfile(profile.species(), profile.form(), profile.level(), profile.nature(),
                profile.ability(), profile.ivs(), profile.evs(), moves, profile.heldItem(), profile.aspects(), profile.shiny());
        check(checker.check(hacked).stream().anyMatch(s -> s.contains("spore")), "Spore on Garchomp was not rejected");

        check(data.itemExists("cobblemon:life_orb"), "cobblemon:life_orb should exist");
        check(!data.itemExists("cobblemon:definitely_not_an_item"), "fake item reported as existing");
        helper.succeed();
    }

    // ---- Registration end to end ----

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 60)
    public void registrationStoresAVerifiedCopyAndLeavesTheOriginalAlone(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        Pokemon p = create("garchomp level=50 ability=roughskin");
        ProvenanceStore.write(p, ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.CAPTURE,
                p.getUuid(), player.getUUID(), "sp:test", System.currentTimeMillis(), "cobblemon:garchomp", 50, "test capture"));
        check(PlayerExtensionsKt.party(player).add(p), "party add failed");
        BattleProfile before = ProfileExtractor.extract(p);

        helper.runAfterDelay(5, () -> {
            Path dir = tempDir();
            LocalFileBackend backend = new LocalFileBackend(dir);
            RegistrationService service = new RegistrationService(backend, new CobblemonSpeciesData());

            RegistrationService.Result result = service.register(helper.getLevel().getServer(), player.getUUID(), p);
            check(result instanceof RegistrationService.Accepted, "registration rejected: " + result);
            Registration r = ((RegistrationService.Accepted) result).registration();
            check(r.verdict().status() == Verdict.Status.LEGITIMATE, "expected LEGITIMATE, got " + r.verdict());

            // Original untouched.
            check(ProfileExtractor.extract(p).equals(before), "registration changed the original Pokémon");

            // Survives a reload from disk, byte for byte.
            backend.clearCache();
            List<Registration> reloaded = backend.registrations(player.getUUID());
            check(reloaded.size() == 1, "expected 1 stored registration, got " + reloaded.size());
            check(reloaded.get(0).snapshot().snapshotHash().equals(r.snapshot().snapshotHash()), "snapshot hash changed on reload");

            // The stored payload rebuilds the same Pokémon.
            Pokemon rebuilt = PokemonCodec.decode(reloaded.get(0).snapshot().payload(), helper.getLevel().registryAccess());
            check(ProfileExtractor.extract(rebuilt).equals(before), "stored payload does not rebuild the same Pokémon");

            // Re-registering replaces instead of duplicating.
            RegistrationService.Result again = service.register(helper.getLevel().getServer(), player.getUUID(), p);
            check(again instanceof RegistrationService.Accepted a && a.replacedExisting(), "re-register should replace: " + again);
            check(backend.registrations(player.getUUID()).size() == 1, "re-register created a duplicate");
            helper.succeed();
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 60)
    public void tamperedHistoryIsRejected(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        Pokemon p = create("gible level=20");
        ProvenanceStore.write(p, ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.ADMIN_CREATED,
                p.getUuid(), player.getUUID(), "sp:test", System.currentTimeMillis(), "cobblemon:gible", 20, "pokegive"));
        check(PlayerExtensionsKt.party(player).add(p), "party add failed");

        // Simulate an NBT editor rewriting "ADMIN_CREATED" to "CAPTURE" without fixing the hash.
        String key = "BattleNexusProvenance";
        String edited = p.getPersistentData().getString(key).replace("ADMIN_CREATED", "CAPTURE");
        p.getPersistentData().putString(key, edited);

        helper.runAfterDelay(5, () -> {
            RegistrationService service = new RegistrationService(new LocalFileBackend(tempDir()), new CobblemonSpeciesData());
            RegistrationService.Result result = service.register(helper.getLevel().getServer(), player.getUUID(), p);
            check(result instanceof RegistrationService.Rejected rj && rj.reason().contains("tampered"),
                    "tampered history was not rejected: " + result);
            helper.succeed();
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void cannotRegisterSomeoneElsesPokemon(GameTestHelper helper) {
        ServerPlayer owner = helper.makeMockServerPlayerInLevel();
        ServerPlayer other = helper.makeMockServerPlayerInLevel();
        Pokemon p = create("gible level=20");
        check(PlayerExtensionsKt.party(owner).add(p), "party add failed");

        RegistrationService service = new RegistrationService(new LocalFileBackend(tempDir()), new CobblemonSpeciesData());
        RegistrationService.Result result = service.register(helper.getLevel().getServer(), other.getUUID(), p);
        check(result instanceof RegistrationService.Rejected, "registered a Pokémon the player does not own");
        helper.succeed();
    }

    // ---- Registrar NPC ----

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 40)
    public void rightClickingTheRegistrarOpensTheMenu(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Vec3 pos = helper.absoluteVec(new Vec3(1.5, 1, 1.5));
        check(RegistrarNpc.spawn(level, pos, 0f), "Registrar NPC class not loaded from the datapack");
        NPCEntity npc = level.getEntitiesOfClass(NPCEntity.class, new AABB(pos, pos).inflate(1)).stream()
                .filter(RegistrarNpc::isRegistrar).findFirst().orElseThrow(() -> new AssertionError("Registrar not found"));
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        check(!(player.containerMenu instanceof NexusChestMenu), "menu open before interacting");

        // What a real right-click sends: an "interact at" (with a hit position).
        EntityHitResult hit = new EntityHitResult(npc, npc.position().add(0, 1, 0));
        InteractionResult r = UseEntityCallback.EVENT.invoker().interact(player, level, InteractionHand.MAIN_HAND, npc, hit);
        check(r == InteractionResult.SUCCESS, "interaction not consumed: " + r);
        check(player.containerMenu instanceof NexusChestMenu, "right-click did not open the Registrar menu");
        int menuId = player.containerMenu.containerId;

        // The follow-up plain "interact" in the same tick must not open a second menu.
        UseEntityCallback.EVENT.invoker().interact(player, level, InteractionHand.MAIN_HAND, npc, null);
        check(player.containerMenu.containerId == menuId, "one right-click opened the menu twice");

        // Off-hand events never open it.
        player.closeContainer();
        helper.runAfterDelay(3, () -> {
            UseEntityCallback.EVENT.invoker().interact(player, level, InteractionHand.OFF_HAND, npc, hit);
            check(!(player.containerMenu instanceof NexusChestMenu), "off-hand interaction opened the menu");
            npc.discard();
            helper.succeed();
        });
    }

    private static Path tempDir() {
        try {
            return Objects.requireNonNull(Files.createTempDirectory("battle-nexus-gametest"));
        } catch (IOException e) {
            throw new AssertionError("could not create temp dir", e);
        }
    }
}

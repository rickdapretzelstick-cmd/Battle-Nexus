package com.battlenexus.fabric.registration;

import com.battlenexus.core.backend.NexusBackend;
import com.battlenexus.core.legality.LegalityChecker;
import com.battlenexus.core.legality.SpeciesData;
import com.battlenexus.core.model.BattleProfile;
import com.battlenexus.core.model.PokemonSnapshot;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.provenance.Verdict;
import com.battlenexus.core.provenance.VerdictEngine;
import com.battlenexus.fabric.cobblemon.PokemonCodec;
import com.battlenexus.fabric.cobblemon.ProfileExtractor;
import com.battlenexus.fabric.provenance.ProvenanceStore;
import com.battlenexus.fabric.provenance.WorldIdentity;
import com.cobblemon.mod.common.Cobblemon;
import com.cobblemon.mod.common.pokemon.Pokemon;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.MinecraftServer;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Turns a Pokémon the player owns into a registered snapshot.
 *
 * Pipeline: ownership check → serialize with Cobblemon's own NBT → decode the bytes back and
 * re-extract the profile (proves the payload really reproduces this Pokémon) → provenance
 * verdict → legality check → store. Nothing is written to the Pokémon itself.
 */
public final class RegistrationService {
    private final NexusBackend backend;
    private final LegalityChecker legality;

    public RegistrationService(NexusBackend backend, SpeciesData speciesData) {
        this.backend = backend;
        this.legality = new LegalityChecker(speciesData);
    }

    public sealed interface Result permits Accepted, Rejected {}
    public record Accepted(Registration registration, boolean replacedExisting) implements Result {}
    public record Rejected(String reason, List<String> details) implements Result {}

    private static BattleProfile withoutAspects(BattleProfile p) {
        return new BattleProfile(p.species(), p.form(), p.level(), p.nature(), p.ability(), p.ivs(), p.evs(),
                p.moves(), p.heldItem(), java.util.Set.of(), p.shiny());
    }

    public Result register(MinecraftServer server, UUID playerId, Pokemon pokemon) {
        if (pokemon.isBattleClone()) {
            return new Rejected("Battle copies cannot be registered.", List.of());
        }
        if (!playerId.equals(pokemon.getOwnerUUID())) {
            return new Rejected("You can only register Pokémon you own.", List.of());
        }
        var visitor = server.getPlayerList().getPlayer(playerId);
        if (visitor != null && com.battlenexus.fabric.arena.Visitors.isVisitor(visitor)) {
            return new Rejected("You are visiting this world for a battle. Register Pokémon in your own world.", List.of());
        }

        RegistryAccess registries = server.registryAccess();
        BattleProfile profile = ProfileExtractor.extract(pokemon);
        byte[] payload = PokemonCodec.encode(pokemon, registries);

        BattleProfile decodedProfile;
        try {
            decodedProfile = ProfileExtractor.extract(PokemonCodec.decode(payload, registries));
        } catch (RuntimeException e) {
            return new Rejected("This Pokémon could not be serialized safely.", List.of(e.toString()));
        }
        // Aspects are looks (alpha marks, patterns) that some mods compute when a Pokémon loads rather than
        // save with it: a difference there alone doesn't change the battle, so it doesn't block registering.
        if (!withoutAspects(decodedProfile).equals(withoutAspects(profile))) {
            return new Rejected("Serialization round-trip changed this Pokémon; not registering it.",
                    List.of("before: " + profile.canonical(), "after:  " + decodedProfile.canonical()));
        }

        ProvenanceChain chain = ProvenanceStore.read(pokemon);
        Verdict verdict = VerdictEngine.evaluate(chain, pokemon.getUuid(), playerId);
        if (verdict.status() == Verdict.Status.TAMPERED) {
            return new Rejected("This Pokémon's history has been tampered with.", verdict.reasons());
        }

        List<String> problems = legality.check(profile);
        if (!problems.isEmpty()) {
            return new Rejected("This Pokémon is not legal.", problems);
        }

        PokemonSnapshot snapshot = PokemonSnapshot.create(pokemon.getUuid(), playerId,
                WorldIdentity.get(server).origin(server), Cobblemon.VERSION, payload, profile, chain, Instant.now());
        Registration registration = new Registration(snapshot, verdict, problems, Instant.now(),
                com.battlenexus.fabric.provenance.OriginSigner.read(pokemon));

        boolean replaced = backend.registrations(playerId).stream().anyMatch(r -> r.key().equals(registration.key()));
        try {
            backend.putRegistration(playerId, registration);
        } catch (IllegalStateException e) {
            return new Rejected("Could not register: " + e.getMessage(), List.of());
        }
        return new Accepted(registration, replaced);
    }

    public List<Registration> registrations(UUID playerId) {
        return backend.registrations(playerId);
    }

    public boolean unregister(UUID playerId, String key) {
        return backend.removeRegistration(playerId, key);
    }
}

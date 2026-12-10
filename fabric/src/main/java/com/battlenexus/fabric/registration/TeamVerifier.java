package com.battlenexus.fabric.registration;

import com.battlenexus.core.legality.LegalityChecker;
import com.battlenexus.core.legality.SpeciesData;
import com.battlenexus.core.model.BattleProfile;
import com.battlenexus.core.model.PokemonSnapshot;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.provenance.Verdict;
import com.battlenexus.core.provenance.VerdictEngine;
import com.battlenexus.fabric.cobblemon.PokemonCodec;
import com.battlenexus.fabric.cobblemon.ProfileExtractor;
import com.cobblemon.mod.common.pokemon.Pokemon;
import net.minecraft.core.RegistryAccess;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The host's own check of every Pokémon brought to a match. Stored verdicts are never trusted:
 * a registration may come from another player's computer, so the host re-derives everything
 * from the snapshot itself.
 *
 * Integrity of the JSON (payload hash) is already enforced when it is parsed by NexusJson.
 */
public final class TeamVerifier {
    public enum Strictness {
        /** A match the players set up themselves: everything except TAMPERED. */
        PRIVATE,
        /** Unranked queues: no admin-created Pokémon. */
        CASUAL,
        /** Ranked ladder: LEGITIMATE only (LEGACY when the format accepts it). */
        RANKED,
        RANKED_ACCEPTS_LEGACY
    }

    /** A checked Pokémon ready to battle, or the reasons it may not. */
    public record Checked(Registration registration, Pokemon pokemon, Verdict verdict, List<String> problems) {
        public boolean ok() { return problems.isEmpty(); }
    }

    private final LegalityChecker legality;

    public TeamVerifier(SpeciesData speciesData) {
        this.legality = new LegalityChecker(speciesData);
    }

    public Checked check(Registration r, UUID expectedOwner, Strictness strictness, RegistryAccess registries) {
        List<String> problems = new ArrayList<>();
        PokemonSnapshot s = r.snapshot();
        if (!expectedOwner.equals(s.ownerUuid())) problems.add("registered to a different player");
        if (!PokemonSnapshot.FORMAT_COBBLEMON_NBT_V1.equals(s.payloadFormat())) {
            problems.add("unknown payload format " + s.payloadFormat());
            return new Checked(r, null, null, problems);
        }

        Pokemon pokemon;
        try {
            pokemon = PokemonCodec.decode(s.payload(), registries);
        } catch (RuntimeException e) {
            problems.add("payload does not decode: " + e.getMessage());
            return new Checked(r, null, null, problems);
        }
        BattleProfile decoded = ProfileExtractor.extract(pokemon);
        if (!decoded.equals(s.profile())) problems.add("payload does not match its declared profile");
        if (!s.pokemonUuid().equals(pokemon.getUuid())) problems.add("payload is a different Pokémon");

        Verdict verdict = VerdictEngine.evaluate(s.provenance(), s.pokemonUuid(), s.ownerUuid());
        boolean allowed = switch (strictness) {
            case PRIVATE -> verdict.allowedInPrivate();
            case CASUAL -> verdict.allowedInCasual();
            case RANKED -> verdict.allowedInRanked(false);
            case RANKED_ACCEPTS_LEGACY -> verdict.allowedInRanked(true);
        };
        if (!allowed) problems.add("provenance " + verdict.status() + " is not allowed here");

        legality.check(decoded).forEach(p -> problems.add("illegal: " + p));
        return new Checked(r, pokemon, verdict, problems);
    }
}

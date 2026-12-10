package com.battlenexus.core.model;

import com.battlenexus.core.provenance.OriginAttestation;
import com.battlenexus.core.provenance.Verdict;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * A snapshot accepted into a player's Battle Nexus roster, with the verdicts computed at
 * registration time. Battles never trust these stored verdicts alone: host and guest
 * re-check the snapshot at match start.
 *
 * {@code originAttestations} are signatures by ORIGIN servers on entries of the provenance chain
 * (see {@link OriginAttestation}); empty for Pokémon from singleplayer or ordinary servers.
 */
public record Registration(PokemonSnapshot snapshot, Verdict verdict, List<String> legalityProblems, Instant registeredAt,
                           List<OriginAttestation> originAttestations) {
    public Registration {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(verdict, "verdict");
        Objects.requireNonNull(registeredAt, "registeredAt");
        legalityProblems = List.copyOf(legalityProblems);
        originAttestations = originAttestations == null ? List.of() : List.copyOf(originAttestations);
    }

    public Registration(PokemonSnapshot snapshot, Verdict verdict, List<String> legalityProblems, Instant registeredAt) {
        this(snapshot, verdict, legalityProblems, registeredAt, List.of());
    }

    public boolean isLegal() {
        return legalityProblems.isEmpty();
    }

    /** Key that makes a registration unique: one live registration per Pokémon per origin. */
    public String key() {
        return snapshot.origin().originId() + "/" + snapshot.pokemonUuid();
    }
}

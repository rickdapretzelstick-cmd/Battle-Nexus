package com.battlenexus.core.provenance;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Decides whether a Pokémon was legitimately obtained, from its provenance chain alone.
 * Stats are deliberately not considered (owner decision: maxed or bred stats are fair game).
 */
public final class VerdictEngine {
    private VerdictEngine() {}

    public static Verdict evaluate(ProvenanceChain chain, UUID pokemonUuid, UUID currentOwner) {
        Optional<String> integrity = chain.integrityError();
        if (integrity.isPresent()) {
            return tampered(integrity.get());
        }
        if (chain.isEmpty()) {
            return new Verdict(Verdict.Status.UNKNOWN, AcquisitionMethod.UNKNOWN, List.of("no provenance recorded"));
        }

        List<ProvenanceEntry> entries = chain.entries();
        ProvenanceEntry first = entries.get(0);
        if (first.type() != ProvenanceEntry.Type.ACQUIRE) {
            return tampered("chain does not start with an acquisition");
        }

        UUID owner = null;
        long lastTs = Long.MIN_VALUE;
        boolean tainted = false;
        List<String> reasons = new ArrayList<>();

        for (int i = 0; i < entries.size(); i++) {
            ProvenanceEntry e = entries.get(i);
            if (!e.pokemonUuid().equals(pokemonUuid)) {
                return tampered("entry " + i + " belongs to a different Pokémon");
            }
            if (e.timestampMillis() < lastTs) {
                return tampered("entry " + i + " is older than the entry before it");
            }
            lastTs = e.timestampMillis();

            switch (e.type()) {
                case ACQUIRE -> {
                    if (i != 0) {
                        return tampered("second acquisition at entry " + i);
                    }
                    owner = e.ownerUuid();
                    if (e.method() == AcquisitionMethod.ADMIN_CREATED) {
                        tainted = true;
                        reasons.add("created by command/admin: " + e.detail());
                    }
                }
                case TRADE -> owner = e.ownerUuid();
                case EVOLVE -> {
                    if (!e.ownerUuid().equals(owner)) {
                        return tampered("evolution at entry " + i + " recorded for a different owner");
                    }
                }
                case TAINT -> {
                    tainted = true;
                    reasons.add("tainted: " + e.detail());
                }
            }
        }

        if (!currentOwner.equals(owner)) {
            return tampered("chain ends with a different owner than the registering player");
        }

        AcquisitionMethod method = first.method();
        if (tainted) {
            return new Verdict(Verdict.Status.ADMIN_CREATED, method, reasons);
        }
        return switch (method) {
            case LEGACY -> new Verdict(Verdict.Status.LEGACY, method, List.of("obtained before Battle Nexus was installed"));
            case UNKNOWN -> new Verdict(Verdict.Status.UNKNOWN, method, List.of("acquired from an unrecognised source"));
            case ADMIN_CREATED -> throw new IllegalStateException("handled by taint above");
            default -> new Verdict(Verdict.Status.LEGITIMATE, method, List.of());
        };
    }

    private static Verdict tampered(String reason) {
        return new Verdict(Verdict.Status.TAMPERED, null, List.of(reason));
    }
}

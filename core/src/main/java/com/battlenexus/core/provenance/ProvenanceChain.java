package com.battlenexus.core.provenance;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Immutable, hash-linked history of one Pokémon. Appending returns a new chain. */
public record ProvenanceChain(List<ProvenanceEntry> entries) {

    public ProvenanceChain {
        entries = List.copyOf(entries);
    }

    public static ProvenanceChain empty() {
        return new ProvenanceChain(List.of());
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** Hash of the last entry, or {@link ProvenanceEntry#GENESIS} for an empty chain. */
    public String headHash() {
        return entries.isEmpty() ? ProvenanceEntry.GENESIS : entries.get(entries.size() - 1).hash();
    }

    public ProvenanceChain append(ProvenanceEntry.Type type, AcquisitionMethod method, UUID pokemonUuid,
                                  UUID ownerUuid, String originId, long timestampMillis, String species,
                                  int level, String detail) {
        List<ProvenanceEntry> next = new ArrayList<>(entries);
        next.add(ProvenanceEntry.create(type, method, pokemonUuid, ownerUuid, originId, timestampMillis,
                species, level, detail, headHash()));
        return new ProvenanceChain(next);
    }

    /** Checks hash links only. Returns the first problem found, or empty if the chain is intact. */
    public Optional<String> integrityError() {
        String prev = ProvenanceEntry.GENESIS;
        for (int i = 0; i < entries.size(); i++) {
            ProvenanceEntry e = entries.get(i);
            if (!e.prevHash().equals(prev)) {
                return Optional.of("entry " + i + " does not link to the previous entry");
            }
            if (!e.hash().equals(e.expectedHash())) {
                return Optional.of("entry " + i + " was modified (hash mismatch)");
            }
            prev = e.hash();
        }
        return Optional.empty();
    }
}

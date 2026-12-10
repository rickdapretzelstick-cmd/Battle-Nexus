package com.battlenexus.core.provenance;

import java.util.List;

/**
 * Result of evaluating a provenance chain.
 *
 * @param method the acquisition method, when the chain is readable; null for TAMPERED/empty chains
 */
public record Verdict(Status status, AcquisitionMethod method, List<String> reasons) {

    public enum Status {
        /** Caught, starter, hatched or revived, with an intact chain matching the current owner. */
        LEGITIMATE,
        /** Pre-mod Pokémon with matching original-trainer data. Accepted in ranked only if the format allows it. */
        LEGACY,
        /** No known source. */
        UNKNOWN,
        /** Created or touched by a command/admin tool. Private matches only. */
        ADMIN_CREATED,
        /** Chain edited, reordered, or does not belong to this Pokémon/owner. Rejected everywhere. */
        TAMPERED
    }

    public Verdict {
        reasons = List.copyOf(reasons);
    }

    /** Whether this verdict may enter the verified ranked ladder. */
    public boolean allowedInRanked(boolean formatAcceptsLegacy) {
        return status == Status.LEGITIMATE || (formatAcceptsLegacy && status == Status.LEGACY);
    }

    /** Whether this verdict may be used in casual or friend battles. */
    public boolean allowedInCasual() {
        return status != Status.TAMPERED && status != Status.ADMIN_CREATED;
    }

    /** Whether this verdict may be used in a private match the players set up themselves. */
    public boolean allowedInPrivate() {
        return status != Status.TAMPERED;
    }
}

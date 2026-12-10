package com.battlenexus.core.provenance;

import com.battlenexus.core.util.Hashing;

import java.util.Objects;
import java.util.UUID;

/**
 * One link in a Pokémon's provenance chain. Each entry's hash covers its own fields and
 * the previous entry's hash, so editing, removing or reordering entries breaks the chain.
 *
 * @param type     what happened
 * @param method   how it was acquired; required for {@link Type#ACQUIRE}, null otherwise
 * @param ownerUuid owner after this event (the receiver, for {@link Type#TRADE})
 * @param detail   free text, e.g. ball id, trade partner, taint reason, breeding mod id
 */
public record ProvenanceEntry(
        Type type,
        AcquisitionMethod method,
        UUID pokemonUuid,
        UUID ownerUuid,
        String originId,
        long timestampMillis,
        String species,
        int level,
        String detail,
        String prevHash,
        String hash
) {
    public enum Type { ACQUIRE, EVOLVE, TRADE, TAINT }

    public static final String GENESIS = "genesis";

    public ProvenanceEntry {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(pokemonUuid, "pokemonUuid");
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        Objects.requireNonNull(originId, "originId");
        Objects.requireNonNull(species, "species");
        Objects.requireNonNull(prevHash, "prevHash");
        Objects.requireNonNull(hash, "hash");
        detail = detail == null ? "" : detail;
        if (type == Type.ACQUIRE && method == null) {
            throw new IllegalArgumentException("ACQUIRE entries need a method");
        }
        if (type != Type.ACQUIRE && method != null) {
            throw new IllegalArgumentException("only ACQUIRE entries carry a method");
        }
    }

    /** Builds an entry linked to {@code prevHash} and computes its hash. */
    public static ProvenanceEntry create(Type type, AcquisitionMethod method, UUID pokemonUuid, UUID ownerUuid,
                                         String originId, long timestampMillis, String species, int level,
                                         String detail, String prevHash) {
        String d = detail == null ? "" : detail;
        String h = computeHash(type, method, pokemonUuid, ownerUuid, originId, timestampMillis, species, level, d, prevHash);
        return new ProvenanceEntry(type, method, pokemonUuid, ownerUuid, originId, timestampMillis, species, level, d, prevHash, h);
    }

    /** Recomputes this entry's hash from its fields. */
    public String expectedHash() {
        return computeHash(type, method, pokemonUuid, ownerUuid, originId, timestampMillis, species, level, detail, prevHash);
    }

    private static String computeHash(Type type, AcquisitionMethod method, UUID pokemonUuid, UUID ownerUuid,
                                      String originId, long ts, String species, int level, String detail,
                                      String prevHash) {
        // Length-prefixed fields so no field value can be crafted to collide with another layout.
        StringBuilder sb = new StringBuilder("bn-prov-v1");
        for (String f : new String[]{type.name(), method == null ? "" : method.name(), pokemonUuid.toString(),
                ownerUuid.toString(), originId, Long.toString(ts), species, Integer.toString(level), detail, prevHash}) {
            sb.append('\n').append(f.length()).append(':').append(f);
        }
        return Hashing.sha256Hex(sb.toString());
    }
}

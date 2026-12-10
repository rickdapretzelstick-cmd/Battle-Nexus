package com.battlenexus.core.model;

import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.util.Hashing;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A registered, immutable copy of one Pokémon. It is a reference copy, not a transfer:
 * the original stays in its world, and battle results are never written back.
 *
 * {@code payload} is Cobblemon's own serialized form (NBT bytes, {@code payloadFormat}
 * says which), kept byte-for-byte so data from Cobblemon, Mega Showdown and other
 * mods survives untouched. {@code profile} is the extracted view used for rules.
 */
public record PokemonSnapshot(
        UUID pokemonUuid,
        UUID ownerUuid,
        Origin origin,
        String cobblemonVersion,
        String payloadFormat,
        byte[] payload,
        BattleProfile profile,
        ProvenanceChain provenance,
        Instant exportedAt,
        String payloadSha256
) {
    public static final String FORMAT_COBBLEMON_NBT_V1 = "cobblemon-nbt-v1";

    public PokemonSnapshot {
        Objects.requireNonNull(pokemonUuid, "pokemonUuid");
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(cobblemonVersion, "cobblemonVersion");
        Objects.requireNonNull(payloadFormat, "payloadFormat");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(provenance, "provenance");
        Objects.requireNonNull(exportedAt, "exportedAt");
        payload = payload.clone();
        if (!Hashing.sha256Hex(payload).equals(payloadSha256)) {
            throw new IllegalArgumentException("payloadSha256 does not match payload");
        }
    }

    /** Creates a snapshot and computes the payload hash. */
    public static PokemonSnapshot create(UUID pokemonUuid, UUID ownerUuid, Origin origin, String cobblemonVersion,
                                         byte[] payload, BattleProfile profile, ProvenanceChain provenance,
                                         Instant exportedAt) {
        return new PokemonSnapshot(pokemonUuid, ownerUuid, origin, cobblemonVersion, FORMAT_COBBLEMON_NBT_V1,
                payload, profile, provenance, exportedAt, Hashing.sha256Hex(payload));
    }

    @Override
    public byte[] payload() {
        return payload.clone();
    }

    /**
     * Identity hash of the whole snapshot. Match tickets reference teams by this hash,
     * so neither host nor guest can swap in different Pokémon unnoticed.
     */
    public String snapshotHash() {
        return Hashing.sha256Hex(String.join("\n",
                pokemonUuid.toString(), ownerUuid.toString(),
                origin.type().name(), origin.originId(),
                cobblemonVersion, payloadFormat, payloadSha256,
                profile.canonical(), provenance.headHash(),
                Long.toString(exportedAt.toEpochMilli())));
    }
}

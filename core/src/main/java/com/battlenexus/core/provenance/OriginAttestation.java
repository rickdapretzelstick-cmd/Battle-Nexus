package com.battlenexus.core.provenance;

import com.battlenexus.core.crypto.Ed25519;

import java.security.PrivateKey;
import java.util.Objects;

/**
 * An ORIGIN server's signature on one provenance entry: "this event happened on my server".
 * A singleplayer world cannot prove its own history (the player controls the save and any key in
 * it), but a dedicated server run by someone else can vouch for what happened there. The backend
 * keeps the list of server keys it trusts.
 *
 * The signature covers the entry's hash, which already covers the Pokémon, owner, origin, time and
 * everything before it in the chain.
 */
public record OriginAttestation(String entryHash, String keyId, String signature) {
    public OriginAttestation {
        Objects.requireNonNull(entryHash, "entryHash");
        Objects.requireNonNull(keyId, "keyId");
        Objects.requireNonNull(signature, "signature");
    }

    public static String signedText(ProvenanceEntry e) {
        return String.join("\n", "battle-nexus-origin-v1", e.hash(), e.pokemonUuid().toString(), e.ownerUuid().toString(), e.originId());
    }

    public static OriginAttestation sign(ProvenanceEntry e, String publicKeyB64, PrivateKey privateKey) {
        return new OriginAttestation(e.hash(), Ed25519.keyId(publicKeyB64), Ed25519.sign(privateKey, signedText(e)));
    }

    /** True when this attestation is by {@code publicKeyB64} and signs exactly {@code e}. */
    public boolean verifies(ProvenanceEntry e, String publicKeyB64) {
        return e.hash().equals(entryHash) && e.hash().equals(e.expectedHash())
                && Ed25519.keyId(publicKeyB64).equals(keyId) && Ed25519.verify(publicKeyB64, signedText(e), signature);
    }
}

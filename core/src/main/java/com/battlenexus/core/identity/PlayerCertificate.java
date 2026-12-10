package com.battlenexus.core.identity;

import com.google.gson.JsonObject;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

/**
 * A Minecraft player certificate: the RSA "profile key" Mojang issues to every account (the game uses it
 * to sign chat). Mojang signs {@code uuid + expiry + public key}, so anyone holding Mojang's public keys can
 * check, offline and at any later time, that this key belonged to this account until {@link #expiresAt}.
 *
 * <p>Battle Nexus signs handshakes and match receipts with the matching private key, which ties them to
 * real Minecraft accounts with no server of its own and no call to Mojang during a match.
 *
 * @param expiresAt epoch milliseconds
 * @param publicKey the RSA public key, X.509 DER
 * @param mojangSignature Mojang's SHA1withRSA signature over {@link #signedPayload()}
 */
public record PlayerCertificate(UUID uuid, long expiresAt, byte[] publicKey, byte[] mojangSignature) {

    public PlayerCertificate {
        Objects.requireNonNull(uuid);
        publicKey = publicKey.clone();
        mojangSignature = mojangSignature.clone();
    }

    /** Exactly what Mojang signs (Minecraft's {@code ProfilePublicKey.Data#signedPayload}). */
    public byte[] signedPayload() {
        ByteBuffer b = ByteBuffer.allocate(24 + publicKey.length).order(ByteOrder.BIG_ENDIAN);
        b.putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits()).putLong(expiresAt).put(publicKey);
        return b.array();
    }

    @Override
    public byte[] publicKey() { return publicKey.clone(); }

    @Override
    public byte[] mojangSignature() { return mojangSignature.clone(); }

    public PublicKey rsaKey() throws GeneralSecurityException {
        return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(publicKey));
    }

    /** True if {@code signature} is this key's SHA256withRSA signature of {@code data} (as Minecraft chat signs). */
    public boolean verifies(byte[] data, byte[] signature) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initVerify(rsaKey());
            s.update(data);
            return s.verify(signature);
        } catch (GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Why this certificate can't vouch for {@code claimed} at {@code atMillis}, or null if it can.
     */
    public String problem(UUID claimed, long atMillis, MojangTrust trust) {
        if (!uuid.equals(claimed)) return "the certificate is for another account";
        if (atMillis >= expiresAt) return "the certificate had expired";
        if (!trust.vouches(signedPayload(), mojangSignature)) return "Mojang did not sign this certificate";
        return null;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("uuid", uuid.toString());
        o.addProperty("expires", expiresAt);
        o.addProperty("key", Base64.getEncoder().encodeToString(publicKey));
        o.addProperty("sig", Base64.getEncoder().encodeToString(mojangSignature));
        return o;
    }

    public static PlayerCertificate fromJson(JsonObject o) {
        return new PlayerCertificate(UUID.fromString(o.get("uuid").getAsString()), o.get("expires").getAsLong(),
                Base64.getDecoder().decode(o.get("key").getAsString()), Base64.getDecoder().decode(o.get("sig").getAsString()));
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof PlayerCertificate c && uuid.equals(c.uuid) && expiresAt == c.expiresAt
                && Arrays.equals(publicKey, c.publicKey) && Arrays.equals(mojangSignature, c.mojangSignature);
    }

    @Override
    public int hashCode() {
        return Objects.hash(uuid, expiresAt, Arrays.hashCode(publicKey));
    }

    @Override
    public String toString() {
        return "PlayerCertificate[" + uuid + ", expires " + expiresAt + "]";
    }
}

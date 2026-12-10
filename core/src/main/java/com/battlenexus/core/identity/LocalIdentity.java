package com.battlenexus.core.identity;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * This player: their account, their Mojang certificate, and whatever signs with the certificate's private key.
 *
 * <p>In single-player the key is right here ({@link #LocalIdentity(UUID, String, PlayerCertificate, PrivateKey)}).
 * On a server it stays on the player's own computer: the server's {@link Signer} asks the player's game to sign,
 * and the answer arrives later. So signing is asynchronous; a local key answers at once.
 */
public record LocalIdentity(UUID uuid, String name, PlayerCertificate certificate, Signer signer) {

    /** Signs with the certificate's key (SHA256withRSA, as Minecraft signs chat with the same key). */
    @FunctionalInterface
    public interface Signer {
        CompletableFuture<byte[]> sign(byte[] data);
    }

    /** What a player's game agrees to sign with their account key: Battle Nexus proofs and results, nothing else. */
    public static final String[] SIGNABLE_PREFIXES = {"battle-nexus/v1/bind\n", "battle-nexus/v1/receipt\n"};

    public static boolean signable(byte[] data) {
        String s = new String(data, StandardCharsets.UTF_8);
        for (String p : SIGNABLE_PREFIXES) if (s.startsWith(p)) return true;
        return false;
    }

    public LocalIdentity {
        if (!certificate.uuid().equals(uuid)) throw new IllegalArgumentException("certificate is for another account");
    }

    /** With the private key on this computer. */
    public LocalIdentity(UUID uuid, String name, PlayerCertificate certificate, PrivateKey key) {
        this(uuid, name, certificate, data -> CompletableFuture.completedFuture(signNow(key, data)));
    }

    public static byte[] signNow(PrivateKey key, byte[] data) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(key);
            s.update(data);
            return s.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public CompletableFuture<byte[]> signAsync(byte[] data) {
        return signer.sign(data);
    }

    /** Waits for the signature (tests, and local keys, which answer at once). */
    public byte[] sign(byte[] data) {
        return signer.sign(data).join();
    }
}

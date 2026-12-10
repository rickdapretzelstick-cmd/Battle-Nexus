package com.battlenexus.core.identity;

import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.UUID;

/**
 * This player: their account, their Mojang certificate and its private key (which never leaves the game).
 */
public record LocalIdentity(UUID uuid, String name, PlayerCertificate certificate, PrivateKey privateKey) {

    public LocalIdentity {
        if (!certificate.uuid().equals(uuid)) throw new IllegalArgumentException("certificate is for another account");
    }

    /** SHA256withRSA, as Minecraft signs chat with the same key. */
    public byte[] sign(byte[] data) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(privateKey);
            s.update(data);
            return s.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}

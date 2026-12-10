package com.battlenexus.core.identity;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.List;
import java.util.UUID;

/**
 * A stand-in for Mojang in tests: its own RSA key issues player certificates exactly as Mojang does
 * (SHA1withRSA over uuid + expiry + key). Test accounts have no real Mojang certificates, so this is the
 * only way to exercise the checks; the checking code under test is the same that checks real ones.
 */
public final class TestMojang {
    private final KeyPair authority;

    public TestMojang() {
        authority = rsa();
    }

    public MojangTrust trust() {
        return MojangTrust.ofKeys(List.of(authority.getPublic()));
    }

    public LocalIdentity player(String name) {
        return player(UUID.randomUUID(), name, System.currentTimeMillis() + 48 * 3600_000L);
    }

    public LocalIdentity player(UUID uuid, String name, long expiresAt) {
        KeyPair kp = rsa();
        return new LocalIdentity(uuid, name, issue(uuid, expiresAt, kp), kp.getPrivate());
    }

    public PlayerCertificate issue(UUID uuid, long expiresAt, KeyPair player) {
        PlayerCertificate unsigned = new PlayerCertificate(uuid, expiresAt, player.getPublic().getEncoded(), new byte[0]);
        try {
            Signature s = Signature.getInstance("SHA1withRSA");
            s.initSign(authority.getPrivate());
            s.update(unsigned.signedPayload());
            return new PlayerCertificate(uuid, expiresAt, player.getPublic().getEncoded(), s.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static KeyPair rsa() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}

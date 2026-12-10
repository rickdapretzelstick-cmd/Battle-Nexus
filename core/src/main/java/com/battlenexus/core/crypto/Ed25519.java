package com.battlenexus.core.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/** Ed25519 signing with keys as Base64 strings (X.509 public, PKCS#8 private), using only the JDK. */
public final class Ed25519 {
    private Ed25519() {}

    public static KeyPair generate() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String encodePublic(PublicKey k) { return Base64.getEncoder().encodeToString(k.getEncoded()); }
    public static String encodePrivate(PrivateKey k) { return Base64.getEncoder().encodeToString(k.getEncoded()); }

    public static KeyPair decode(String publicB64, String privateB64) {
        try {
            KeyFactory kf = KeyFactory.getInstance("Ed25519");
            return new KeyPair(kf.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(publicB64.trim()))),
                    kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateB64.trim()))));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalArgumentException("not an Ed25519 key pair", e);
        }
    }

    public static String sign(PrivateKey key, String text) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(key);
            s.update(text.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** False for a bad key, bad signature encoding or wrong signature; never throws. */
    public static boolean verify(String publicB64, String text, String signatureB64) {
        try {
            PublicKey key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(publicB64.trim())));
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(key);
            s.update(text.getBytes(StandardCharsets.UTF_8));
            return s.verify(Base64.getDecoder().decode(signatureB64));
        } catch (GeneralSecurityException | IllegalArgumentException | NullPointerException e) {
            return false;
        }
    }

    /** Short stable id for a public key: the first 16 hex chars of its SHA-256. */
    public static String keyId(String publicB64) {
        return com.battlenexus.core.util.Hashing.sha256Hex(publicB64.trim()).substring(0, 16);
    }
}

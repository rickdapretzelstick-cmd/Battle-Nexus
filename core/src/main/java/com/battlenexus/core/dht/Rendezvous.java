package com.battlenexus.core.dht;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * The DHT keys games meet under. A key is a SHA-1 of a readable name, so every copy of the mod
 * computes the same 20 bytes without talking to anyone first.
 *
 * <p>Queue keys roll over every {@link #WINDOW_MS}: a game announces under the current window and
 * looks in both the current and the previous one, so nobody is missed at the boundary and stale
 * announcements age out with the window.
 */
public final class Rendezvous {
    private Rendezvous() {}

    public static final long WINDOW_MS = 10 * 60_000L;

    public static long window(long nowMs) {
        return Math.floorDiv(nowMs, WINDOW_MS);
    }

    /** Players with the same format and the same mod/game versions (fingerprint) share a queue. */
    public static byte[] queueKey(String format, String fingerprint, long window) {
        return sha1("battle-nexus/v1/queue/" + format + "/" + fingerprint + "/" + window);
    }

    public static byte[] sha1(String s) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

package com.battlenexus.core.match;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Commit–reveal derivation of a battle's Showdown PRNG seed, so the host cannot pick a seed
 * that favours them.
 *
 * <ol>
 *   <li>The host server makes a secret nonce and sends both players only its commitment.</li>
 *   <li>Each player's client sends its own random nonce.</li>
 *   <li>The seed is derived from all three. The host reveals its nonce in the match record,
 *       and each client checks it against the commitment it received before it sent its nonce.</li>
 * </ol>
 *
 * The seed is Showdown's format: four integers in [0, 65535].
 */
public final class SeedProtocol {
    private static final SecureRandom RANDOM = new SecureRandom();

    private SeedProtocol() {}

    public static String newNonce() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    public static String commitment(String nonce) {
        return HexFormat.of().formatHex(sha256("bn-commit-v1\n" + nonce));
    }

    /** Client nonces are ordered by player UUID so the result does not depend on arrival order. */
    public static int[] deriveSeed(UUID matchId, String serverNonce, Map<UUID, String> clientNonces) {
        StringBuilder sb = new StringBuilder("bn-seed-v1\n").append(matchId).append('\n').append(serverNonce);
        for (Map.Entry<UUID, String> e : new TreeMap<>(clientNonces).entrySet()) {
            sb.append('\n').append(e.getKey()).append('=').append(e.getValue());
        }
        byte[] h = sha256(sb.toString());
        int[] seed = new int[4];
        for (int i = 0; i < 4; i++) {
            seed[i] = ((h[2 * i] & 0xff) << 8) | (h[2 * i + 1] & 0xff);
        }
        return seed;
    }

    /** What a client checks once the match record arrives. Empty list = verified. */
    public static List<String> verify(UUID matchId, String commitmentSeenBeforeNonce, String revealedServerNonce,
                                      Map<UUID, String> clientNonces, UUID me, String myNonce, int[] recordedSeed) {
        java.util.ArrayList<String> problems = new java.util.ArrayList<>();
        if (!commitment(revealedServerNonce).equals(commitmentSeenBeforeNonce)) {
            problems.add("the host's revealed nonce does not match the commitment it sent before the match");
        }
        if (!myNonce.equals(clientNonces.get(me))) {
            problems.add("the host did not use the nonce this client sent");
        }
        if (!java.util.Arrays.equals(deriveSeed(matchId, revealedServerNonce, clientNonces), recordedSeed)) {
            problems.add("the recorded seed is not the one derived from the nonces");
        }
        return problems;
    }

    public static String seedString(int[] seed) {
        return seed[0] + "," + seed[1] + "," + seed[2] + "," + seed[3];
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

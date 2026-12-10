package com.battlenexus.core.dht;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.NamedParameterSpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * A public list of who has published a record, so the leaderboard crawler can find players nobody it
 * knows has played yet.
 *
 * <p>The DHT can't list items, so the index is {@link #SLOTS} BEP 44 mutable items whose signing key is
 * public (derived from a fixed seed, built into every copy of the mod). Anyone can write a slot. That is
 * deliberate and safe: an entry is only a pointer (an install key) to a record its owner signed, and
 * ratings only come from receipts both Mojang accounts signed. A vandal can erase entries, never add a
 * result. Erased players are still found through their opponents' receipts, and the crawler keeps every
 * install key it has ever seen.
 */
public final class PlayerIndex {
    public static final int SLOTS = 64;
    /** 32-byte keys bencode to 35 bytes each; 27 of them stay well under the 1000-byte item limit. */
    public static final int PER_SLOT = 27;
    static final String SALT_PREFIX = "battle-nexus/v1/index/";

    private static final KeyPair SHARED = sharedKey();

    private final DhtClient dht;
    private final Duration budget;

    public PlayerIndex(DhtClient dht, Duration budget) {
        this.dht = dht;
        this.budget = budget;
    }

    /** The public, shared write key (same in every copy of the mod). */
    public static KeyPair sharedKey() {
        try {
            byte[] seed = MessageDigest.getInstance("SHA-256").digest("battle-nexus/v1/index-key".getBytes(StandardCharsets.US_ASCII));
            KeyPairGenerator g = KeyPairGenerator.getInstance("Ed25519");
            g.initialize(NamedParameterSpec.ED25519, new FixedRandom(seed));
            return g.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static int slotOf(byte[] rawInstallKey) {
        return (DhtClient.sha1(rawInstallKey)[0] & 0xFF) % SLOTS;
    }

    static byte[] salt(int slot) {
        return (SALT_PREFIX + slot).getBytes(StandardCharsets.US_ASCII);
    }

    /**
     * Adds (or refreshes) an install key in its slot: read, merge, write with a higher sequence number,
     * then read back. Retries when someone else wrote the slot at the same moment.
     *
     * @return true when the slot was read back with the key in it
     */
    public boolean add(String installKeyB64) {
        byte[] raw = raw(installKeyB64);
        int slot = slotOf(raw);
        byte[] rawShared = DhtClient.rawEd25519(SHARED.getPublic());
        for (int attempt = 0; attempt < 3; attempt++) {
            DhtClient.MutableItem item = dht.getMutable(rawShared, salt(slot), budget);
            List<byte[]> keys = item == null ? new ArrayList<>() : keysOf(item.value());
            keys.removeIf(k -> Arrays.equals(k, raw));
            keys.add(raw);
            while (keys.size() > PER_SLOT) keys.remove(0);
            long seq = item == null ? 1 : item.seq() + 1;
            if (dht.putMutable(SHARED, salt(slot), seq, new ArrayList<Object>(keys), budget) == 0) continue;
            DhtClient.MutableItem back = dht.getMutable(rawShared, salt(slot), budget);
            if (back != null && keysOf(back.value()).stream().anyMatch(k -> Arrays.equals(k, raw))) return true;
        }
        return false;
    }

    /** Every install key in every slot, as Base64 X.509 (the form receipts carry). Reads slots in parallel. */
    public Set<String> all() {
        byte[] rawShared = DhtClient.rawEd25519(SHARED.getPublic());
        Set<String> out = new LinkedHashSet<>();
        ExecutorService pool = Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "nexus-index-read");
            t.setDaemon(true);
            return t;
        });
        try {
            List<Future<DhtClient.MutableItem>> reads = new ArrayList<>();
            for (int s = 0; s < SLOTS; s++) {
                int slot = s;
                reads.add(pool.submit(() -> dht.getMutable(rawShared, salt(slot), budget)));
            }
            for (Future<DhtClient.MutableItem> f : reads) {
                try {
                    DhtClient.MutableItem item = f.get();
                    if (item != null) for (byte[] k : keysOf(item.value())) out.add(toB64(k));
                } catch (Exception ignored) {
                    // an unreadable slot only hides players the crawler can still reach through receipts
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return out;
    }

    private static List<byte[]> keysOf(Object value) {
        List<byte[]> keys = new ArrayList<>();
        if (value instanceof List<?> list) for (Object o : list) if (o instanceof byte[] b && b.length == 32) keys.add(b);
        return keys;
    }

    private static final byte[] X509_PREFIX = HexFormat.of().parseHex("302a300506032b6570032100");

    /** Raw 32-byte Ed25519 key from Base64 X.509. */
    public static byte[] raw(String installKeyB64) {
        byte[] enc = Base64.getDecoder().decode(installKeyB64);
        if (enc.length != 44) throw new IllegalArgumentException("not an Ed25519 public key");
        return Arrays.copyOfRange(enc, 12, 44);
    }

    /** Base64 X.509 from a raw 32-byte Ed25519 key. */
    public static String toB64(byte[] raw) {
        byte[] enc = Arrays.copyOf(X509_PREFIX, 44);
        System.arraycopy(raw, 0, enc, 12, 32);
        return Base64.getEncoder().encodeToString(enc);
    }

    /** Feeds a fixed seed to the key generator, so every copy of the mod derives the same shared key. */
    private static final class FixedRandom extends SecureRandom {
        private final byte[] seed;

        FixedRandom(byte[] seed) {
            this.seed = seed.clone();
        }

        @Override
        public void nextBytes(byte[] bytes) {
            for (int i = 0; i < bytes.length; i++) bytes[i] = seed[i % seed.length];
        }
    }
}

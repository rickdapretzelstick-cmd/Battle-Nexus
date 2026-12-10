package com.battlenexus.core.dht;

import com.battlenexus.core.receipt.MatchReceipt;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What players publish in the DHT so ratings need no server.
 *
 * <ul>
 * <li><b>Blobs</b>: any data, split into immutable items of at most 900 bytes plus a manifest listing their
 *     hashes. A blob's id is the manifest's address, so whoever fetches it can't be handed different data.
 *     A receipt (two Mojang certificates and signatures, ~3 KB) is a blob.</li>
 * <li><b>Records</b>: one mutable item per player, signed with their install key (Ed25519, as the DHT
 *     requires) under a fixed salt: their account plus the ids of their recent receipt blobs, newest first.
 *     Receipts carry both players' install keys, so from any receipt you can reach both records.</li>
 * </ul>
 *
 * DHT items expire after about two hours, so a running game republishes its record and receipts.
 */
public final class NexusRecords {
    public static final byte[] RECORD_SALT = "battle-nexus/v1/record".getBytes(StandardCharsets.US_ASCII);
    static final int CHUNK = 900, MAX_CHUNKS = 40, MAX_RECEIPTS_IN_RECORD = 30;

    private final DhtClient dht;
    private final Duration budget;

    public NexusRecords(DhtClient dht, Duration budget) {
        this.dht = dht;
        this.budget = budget;
    }

    /** A player's published record. */
    public record PlayerRecord(UUID uuid, List<String> receiptIds, long seq) {}

    // ---- blobs ----

    public String putBlob(byte[] data) {
        int chunks = Math.max(1, (data.length + CHUNK - 1) / CHUNK);
        if (chunks > MAX_CHUNKS) throw new IllegalArgumentException("blob too large");
        ByteArrayOutputStream hashes = new ByteArrayOutputStream();
        for (int i = 0; i < chunks; i++) {
            byte[] part = Arrays.copyOfRange(data, i * CHUNK, Math.min(data.length, (i + 1) * CHUNK));
            hashes.writeBytes(dht.putImmutable(part, budget));
        }
        byte[] manifest = ByteBuffer.allocate(4 + hashes.size()).putInt(data.length).put(hashes.toByteArray()).array();
        return HexFormat.of().formatHex(dht.putImmutable(Map.of("blob", manifest), budget));
    }

    /** The blob's bytes, or null if any part can't be found. Every part is checked against its address. */
    public byte[] getBlob(String id) {
        Object m = dht.getImmutable(HexFormat.of().parseHex(id), budget);
        if (!(m instanceof Map<?, ?> map) || !(map.get("blob") instanceof byte[] manifest) || manifest.length < 4
                || (manifest.length - 4) % 20 != 0) return null;
        int length = ByteBuffer.wrap(manifest, 0, 4).getInt();
        int chunks = (manifest.length - 4) / 20;
        if (chunks > MAX_CHUNKS || length < 0 || length > chunks * CHUNK) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < chunks; i++) {
            Object part = dht.getImmutable(Arrays.copyOfRange(manifest, 4 + i * 20, 24 + i * 20), budget);
            if (!(part instanceof byte[] b)) return null;
            out.writeBytes(b);
        }
        return out.size() == length ? out.toByteArray() : null;
    }

    public String putReceipt(MatchReceipt r) {
        return putBlob(r.toJson().toString().getBytes(StandardCharsets.UTF_8));
    }

    public MatchReceipt getReceipt(String blobId) {
        byte[] b = getBlob(blobId);
        if (b == null) return null;
        try {
            return MatchReceipt.fromJson(JsonParser.parseString(new String(b, StandardCharsets.UTF_8)).getAsJsonObject());
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---- records ----

    /** Publishes (or updates, with a higher seq) this player's record. Returns how many nodes stored it. */
    public int putRecord(KeyPair installKey, UUID uuid, List<String> receiptIds, long seq) {
        List<Object> ids = new ArrayList<>();
        for (String id : receiptIds.subList(0, Math.min(receiptIds.size(), MAX_RECEIPTS_IN_RECORD))) ids.add(HexFormat.of().parseHex(id));
        byte[] u = ByteBuffer.allocate(16).putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits()).array();
        return dht.putMutable(installKey, RECORD_SALT, seq, Map.of("u", u, "r", ids), budget);
    }

    /** Fetches a player's record by their install key (Base64 X.509 Ed25519, as receipts carry it). */
    public PlayerRecord getRecord(String installKeyB64) {
        byte[] raw;
        try {
            byte[] enc = java.util.Base64.getDecoder().decode(installKeyB64);
            raw = Arrays.copyOfRange(enc, enc.length - 32, enc.length);
        } catch (RuntimeException e) {
            return null;
        }
        DhtClient.MutableItem item = dht.getMutable(raw, RECORD_SALT, budget);
        if (item == null || !(item.value() instanceof Map<?, ?> v) || !(v.get("u") instanceof byte[] u) || u.length != 16
                || !(v.get("r") instanceof List<?> list)) return null;
        ByteBuffer b = ByteBuffer.wrap(u);
        List<String> ids = new ArrayList<>();
        for (Object o : list) if (o instanceof byte[] id && id.length == 20) ids.add(HexFormat.of().formatHex(id));
        return new PlayerRecord(new UUID(b.getLong(), b.getLong()), List.copyOf(ids), item.seq());
    }
}

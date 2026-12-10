package com.battlenexus.fabric.provenance;

import com.battlenexus.core.crypto.Ed25519;
import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.provenance.OriginAttestation;
import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.provenance.ProvenanceEntry;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.config.NexusConfig;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * ORIGIN mode (Phase 5). On a dedicated server with {@code "originMode": true}, the server signs each
 * provenance entry that happened on it (catches, starters, hatches, trades, evolutions) with its own
 * key. The signatures travel with the Pokémon and are copied into its registration. They only mean
 * something once a backend admin trusts this server's public key ({@code /nexus origin} shows it).
 *
 * A singleplayer world never signs: the player controls that save and any key in it.
 */
public final class OriginSigner {
    static final String ATTESTATIONS_KEY = "BattleNexusOrigin";
    private static volatile OriginSigner active;

    private final String originId;
    private final String publicKey;
    private final KeyPair keys;

    private OriginSigner(String originId, KeyPair keys) {
        this.originId = originId;
        this.keys = keys;
        this.publicKey = Ed25519.encodePublic(keys.getPublic());
    }

    public static OriginSigner active() {
        return active;
    }

    public String publicKey() { return publicKey; }
    public String keyId() { return Ed25519.keyId(publicKey); }
    public String originId() { return originId; }

    /** Server started: turn ORIGIN signing on if configured and this is a dedicated server. */
    public static void start(MinecraftServer server) {
        active = null;
        if (!NexusConfig.get().originMode()) return;
        if (!server.isDedicatedServer()) {
            BattleNexusMod.LOG.warn("[Battle Nexus] originMode is set but this is not a dedicated server; ORIGIN signing stays off");
            return;
        }
        try {
            KeyPair kp = loadOrCreate(FabricLoader.getInstance().getConfigDir().resolve("battle_nexus_origin_key.json"));
            active = new OriginSigner(WorldIdentity.get(server).originId(server), kp);
            BattleNexusMod.LOG.info("[Battle Nexus] ORIGIN mode on. Key id {}. Public key (give it to the backend admin): {}",
                    active.keyId(), active.publicKey());
        } catch (Exception e) {
            BattleNexusMod.LOG.error("[Battle Nexus] ORIGIN key could not be loaded; signing stays off", e);
        }
    }

    public static void stop() {
        active = null;
    }

    /** For GameTests, which do not run as a dedicated server. */
    public static void activateForTest(String originId, KeyPair keys) {
        active = keys == null ? null : new OriginSigner(originId, keys);
    }

    private static KeyPair loadOrCreate(Path file) throws Exception {
        if (Files.exists(file)) {
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            return Ed25519.decode(o.get("publicKey").getAsString(), o.get("privateKey").getAsString());
        }
        KeyPair kp = Ed25519.generate();
        JsonObject o = new JsonObject();
        o.addProperty("note", "Battle Nexus ORIGIN signing key. Keep the private key secret; anyone holding it can vouch as this server.");
        o.addProperty("publicKey", Ed25519.encodePublic(kp.getPublic()));
        o.addProperty("privateKey", Ed25519.encodePrivate(kp.getPrivate()));
        Files.createDirectories(file.getParent());
        Files.writeString(file, o.toString(), StandardCharsets.UTF_8);
        return kp;
    }

    /** Called whenever a chain is written: signs this server's entries that are not signed yet. */
    static void signNewEntries(Pokemon pokemon, ProvenanceChain chain) {
        OriginSigner s = active;
        if (s == null) return;
        List<OriginAttestation> existing = read(pokemon);
        Set<String> signed = new HashSet<>();
        for (OriginAttestation a : existing) if (a.keyId().equals(s.keyId())) signed.add(a.entryHash());
        List<OriginAttestation> all = new ArrayList<>(existing);
        for (ProvenanceEntry e : chain.entries()) {
            if (e.originId().equals(s.originId) && !signed.contains(e.hash())) {
                all.add(OriginAttestation.sign(e, s.publicKey, s.keys.getPrivate()));
            }
        }
        if (all.size() == existing.size()) return;
        JsonArray arr = new JsonArray();
        for (OriginAttestation a : all) {
            JsonObject j = new JsonObject();
            j.addProperty("entryHash", a.entryHash());
            j.addProperty("keyId", a.keyId());
            j.addProperty("signature", a.signature());
            arr.add(j);
        }
        pokemon.getPersistentData().putString(ATTESTATIONS_KEY, arr.toString());
    }

    /** The ORIGIN signatures this Pokémon carries (from any server). */
    public static List<OriginAttestation> read(Pokemon pokemon) {
        CompoundTag data = pokemon.getPersistentData();
        if (!data.contains(ATTESTATIONS_KEY)) return List.of();
        try {
            return NexusJson.attestations(JsonParser.parseString(data.getString(ATTESTATIONS_KEY)).getAsJsonArray());
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] unreadable ORIGIN signatures on Pokémon {}: {}", pokemon.getUuid(), e.toString());
            return List.of();
        }
    }
}

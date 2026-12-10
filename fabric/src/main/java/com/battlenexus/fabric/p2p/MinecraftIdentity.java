package com.battlenexus.fabric.p2p;

import com.battlenexus.core.crypto.Ed25519;
import com.battlenexus.core.identity.LocalIdentity;
import com.battlenexus.core.identity.MojangTrust;
import com.battlenexus.fabric.BattleNexusMod;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.SignatureValidator;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Where a player's identity comes from in the real game.
 *
 * <ul>
 * <li>{@link #fetchLocal()} (client only): the logged-in player's Mojang profile key (the chat-signing key), from the client.
 *     Accounts without one (offline mode, no Microsoft login) can't play rated online matches.</li>
 * <li>{@link #trust(MinecraftServer)}: Mojang's certificate keys, as Minecraft already loaded them.</li>
 * <li>{@link #installKey(java.util.UUID)}: this account's Ed25519 key on this install, which its published DHT record is signed with.</li>
 * </ul>
 */
public final class MinecraftIdentity {
    private MinecraftIdentity() {}

    private static volatile MojangTrust fetched;

    /** Client only (see {@link ClientIdentity}): the player's account and Mojang certificate. */
    public static CompletableFuture<Optional<LocalIdentity>> fetchLocal() {
        return ClientIdentity.fetch();
    }

    /**
     * Checks certificates with the Mojang keys the game loaded at startup. If the game has none (it
     * couldn't reach Mojang, or runs without validation), fetches Mojang's published keys instead; it never
     * falls back to accepting everything.
     */
    public static MojangTrust trust(MinecraftServer server) {
        SignatureValidator v = server.getProfileKeySignatureValidator();
        if (v != null && v != SignatureValidator.NO_VALIDATION) return v::validate;
        return (payload, signature) -> {
            MojangTrust t = fetched;
            if (t == null) {
                try {
                    t = MojangTrust.ofKeys(MojangTrust.fetchMojangKeys());
                    fetched = t;
                } catch (Exception e) {
                    BattleNexusMod.LOG.warn("[Battle Nexus] could not load Mojang's keys; accounts can't be checked: {}", e.toString());
                    return false;
                }
            }
            return t.vouches(payload, signature);
        };
    }

    /**
     * This account's Ed25519 key on this install, made once and kept in the config folder. One per
     * account, so two people sharing a computer keep separate published records.
     */
    public static synchronized KeyPair installKey(java.util.UUID account) {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("battle_nexus").resolve("install_key_" + account + ".json");
        try {
            if (Files.exists(file)) {
                JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
                return Ed25519.decode(o.get("publicKey").getAsString(), o.get("privateKey").getAsString());
            }
            KeyPair kp = Ed25519.generate();
            JsonObject o = new JsonObject();
            o.addProperty("note", "Battle Nexus install key: signs this install's published match record. Keep it private.");
            o.addProperty("publicKey", Ed25519.encodePublic(kp.getPublic()));
            o.addProperty("privateKey", Ed25519.encodePrivate(kp.getPrivate()));
            Files.createDirectories(file.getParent());
            Files.writeString(file, o.toString(), StandardCharsets.UTF_8);
            return kp;
        } catch (Exception e) {
            throw new IllegalStateException("install key could not be loaded or created", e);
        }
    }
}

package com.battlenexus.fabric.config;

import com.battlenexus.fabric.BattleNexusMod;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * {@code config/battle_nexus.json}. Written with defaults on first start.
 *
 * <ul>
 *   <li>{@code backendUrl}: the Nexus backend for friends, cross-world challenges and ranked.
 *       {@code "default"} (written on first start, also used when the key is missing) means the public
 *       backend built into this jar, so a fresh install is online with no setup. Empty means offline:
 *       everything stays on this computer and online features say so. Any URL overrides it.</li>
 *   <li>{@code devOffline}: development only. Lets an offline-mode dev account log in to a backend that
 *       was started with {@code --dev-offline}. A real backend still refuses it.</li>
 *   <li>{@code uploadRegistrations}: also keep a copy of your registrations on the backend (needed for
 *       friends to see your roster).</li>
 *   <li>{@code relayForOthers} (default true): while Find Match is in use, relay encrypted battle packets for
 *       players who can't reach each other, if strangers can reach this game. See {@code NexusNode}.</li>
 *   <li>{@code originMode}: dedicated servers only. Sign provenance entries that happen on this server
 *       (see {@code OriginSigner}).</li>
 * </ul>
 */
public record NexusConfig(String backendUrl, boolean devOffline, boolean uploadRegistrations, boolean originMode) {
    private static NexusConfig current;

    public static synchronized NexusConfig get() {
        if (current == null) current = load(FabricLoader.getInstance().getConfigDir().resolve("battle_nexus.json"));
        return current;
    }

    public boolean online() {
        return backendUrl != null && !backendUrl.isBlank();
    }

    /** Written to the config on first start: use the public backend built into this jar. */
    public static final String DEFAULT = "default";

    /** The public backend built into the jar ({@code nexus_backend_url} at build time), or "" if none. */
    public static String builtInBackend() {
        try (var in = NexusConfig.class.getResourceAsStream("/battle_nexus_build.properties")) {
            if (in == null) return "";
            var p = new java.util.Properties();
            p.load(in);
            String url = p.getProperty("defaultBackendUrl", "").trim();
            return url.startsWith("$") ? "" : url;
        } catch (IOException e) {
            return "";
        }
    }

    /** "default" or no entry → the built-in backend; "" → offline; anything else → that backend. */
    public static String resolve(String configured) {
        if (configured == null || configured.equalsIgnoreCase(DEFAULT)) return builtInBackend();
        return configured.trim();
    }

    static NexusConfig load(Path file) {
        NexusConfig defaults = new NexusConfig(DEFAULT, false, true, false);
        try {
            if (!Files.exists(file)) {
                save(file, defaults);
                return withResolvedUrl(defaults);
            }
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            return new NexusConfig(
                    resolve(o.has("backendUrl") ? o.get("backendUrl").getAsString() : null),
                    o.has("devOffline") && o.get("devOffline").getAsBoolean(),
                    !o.has("uploadRegistrations") || o.get("uploadRegistrations").getAsBoolean(),
                    o.has("originMode") && o.get("originMode").getAsBoolean());
        } catch (IOException | RuntimeException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] could not read {}: {} (using the defaults)", file, e.toString());
            return withResolvedUrl(defaults);
        }
    }

    private static NexusConfig withResolvedUrl(NexusConfig c) {
        return new NexusConfig(resolve(c.backendUrl()), c.devOffline(), c.uploadRegistrations(), c.originMode());
    }

    static void save(Path file, NexusConfig c) throws IOException {
        JsonObject o = new JsonObject();
        o.addProperty("backendUrl", c.backendUrl());
        o.addProperty("devOffline", c.devOffline());
        o.addProperty("uploadRegistrations", c.uploadRegistrations());
        o.addProperty("originMode", c.originMode());
        // Read by NexusNode: forward encrypted battle packets for players who can't reach each other,
        // only when strangers can reach this game. A few kilobytes per battle.
        o.addProperty("relayForOthers", true);
        Files.createDirectories(file.getParent());
        Files.writeString(file, new GsonBuilder().setPrettyPrinting().create().toJson(o), StandardCharsets.UTF_8);
    }
}

package com.battlenexus.fabric.backend;

import com.battlenexus.core.backend.NexusBackend;
import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.model.Registration;
import com.battlenexus.fabric.BattleNexusMod;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 🧪 LOCAL STAND-IN for the Nexus Backend (Phase 1–2). Stores registrations as one JSON file
 * per player under {@code <game dir>/battle_nexus/local-backend/}. It lives outside any world
 * save on purpose: registrations belong to the player, so Pokémon registered from different
 * singleplayer worlds end up in the same roster, as they will with the real backend.
 *
 * It provides NO cross-machine sharing and NO server-side verification; it exists so the
 * registration flow can be built and tested before the real backend (Phase 3).
 */
public final class LocalFileBackend implements NexusBackend {
    private final Path dir;
    private final Map<UUID, Map<String, Registration>> cache = new LinkedHashMap<>();

    public LocalFileBackend(Path gameDir) {
        this.dir = gameDir.resolve("battle_nexus").resolve("local-backend");
    }

    @Override
    public String describe() {
        com.battlenexus.fabric.config.NexusConfig cfg = com.battlenexus.fabric.config.NexusConfig.get();
        if (!cfg.online()) return "Saved on this computer (online backend not configured)";
        return cfg.uploadRegistrations()
                ? "Saved on this computer; copied to the Nexus backend while you are logged in"
                : "Saved on this computer only (uploads turned off)";
    }

    @Override
    public synchronized void putRegistration(UUID owner, Registration registration) {
        Map<String, Registration> map = load(owner);
        if (!map.containsKey(registration.key()) && map.size() >= maxRegistrations()) {
            throw new IllegalStateException("roster is full (" + maxRegistrations() + ")");
        }
        map.put(registration.key(), registration);
        save(owner, map);
    }

    @Override
    public synchronized List<Registration> registrations(UUID owner) {
        return List.copyOf(load(owner).values());
    }

    @Override
    public synchronized boolean removeRegistration(UUID owner, String registrationKey) {
        Map<String, Registration> map = load(owner);
        if (map.remove(registrationKey) == null) return false;
        save(owner, map);
        return true;
    }

    private Map<String, Registration> load(UUID owner) {
        return cache.computeIfAbsent(owner, o -> {
            Map<String, Registration> map = new LinkedHashMap<>();
            Path file = file(o);
            if (!Files.exists(file)) return map;
            try {
                JsonArray arr = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                        .getAsJsonObject().getAsJsonArray("registrations");
                for (JsonElement el : arr) {
                    try {
                        Registration r = NexusJson.registration(el.getAsJsonObject());
                        map.put(r.key(), r);
                    } catch (RuntimeException e) {
                        // A record that fails its integrity checks is dropped, never "repaired".
                        BattleNexusMod.LOG.warn("[Battle Nexus] dropping unreadable registration for {}: {}", o, e.toString());
                    }
                }
            } catch (IOException | RuntimeException e) {
                BattleNexusMod.LOG.error("[Battle Nexus] could not read {}", file, e);
            }
            return map;
        });
    }

    private void save(UUID owner, Map<String, Registration> map) {
        JsonArray arr = new JsonArray();
        map.values().forEach(r -> arr.add(NexusJson.registration(r)));
        JsonObject root = new JsonObject();
        root.addProperty("owner", owner.toString());
        root.add("registrations", arr);
        Path file = file(owner);
        try {
            Files.createDirectories(dir);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, new GsonBuilder().setPrettyPrinting().create().toJson(root), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("could not save registrations for " + owner, e);
        }
    }

    private Path file(UUID owner) {
        return dir.resolve(owner + ".json");
    }

    /** Test hook: forget cached state so the next read comes from disk. */
    public synchronized void clearCache() {
        cache.clear();
    }

    public Path directory() {
        return dir;
    }
}

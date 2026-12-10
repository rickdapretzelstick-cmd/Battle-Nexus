package com.battlenexus.fabric.backend;

import com.battlenexus.core.json.MatchJson;
import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.fabric.BattleNexusMod;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 🧪 LOCAL STAND-IN for match history (until the Nexus Backend, Phase 3). One file per player,
 * {@code <game dir>/battle_nexus/local-backend/history-<uuid>.json}, newest first, deduplicated by
 * match id (in host mode the host's server and the host's client both record the same match).
 */
public final class LocalHistoryStore {
    public static final int MAX_RECORDS = 200;

    private final Path dir;
    private final Map<UUID, LinkedHashMap<UUID, MatchRecord>> cache = new HashMap<>();

    public LocalHistoryStore(Path gameDir) {
        this.dir = gameDir.resolve("battle_nexus").resolve("local-backend");
    }

    /** Adds a record; returns false if this match was already recorded for this player. */
    public synchronized boolean add(UUID player, MatchRecord record) {
        LinkedHashMap<UUID, MatchRecord> map = load(player);
        if (map.containsKey(record.matchId())) return false;
        map.put(record.matchId(), record);
        save(player, map);
        return true;
    }

    /** Newest first. */
    public synchronized List<MatchRecord> history(UUID player) {
        List<MatchRecord> list = new ArrayList<>(load(player).values());
        list.sort(Comparator.comparing(MatchRecord::endedAt).reversed());
        return list;
    }

    private LinkedHashMap<UUID, MatchRecord> load(UUID player) {
        return cache.computeIfAbsent(player, p -> {
            LinkedHashMap<UUID, MatchRecord> map = new LinkedHashMap<>();
            Path file = file(p);
            if (!Files.exists(file)) return map;
            try {
                JsonArray arr = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                        .getAsJsonObject().getAsJsonArray("matches");
                for (JsonElement el : arr) {
                    try {
                        MatchRecord r = MatchJson.record(el.getAsJsonObject());
                        map.put(r.matchId(), r);
                    } catch (RuntimeException e) {
                        BattleNexusMod.LOG.warn("[Battle Nexus] dropping unreadable match record for {}: {}", p, e.toString());
                    }
                }
            } catch (IOException | RuntimeException e) {
                BattleNexusMod.LOG.error("[Battle Nexus] could not read {}", file, e);
            }
            return map;
        });
    }

    private void save(UUID player, LinkedHashMap<UUID, MatchRecord> map) {
        List<MatchRecord> list = new ArrayList<>(map.values());
        list.sort(Comparator.comparing(MatchRecord::endedAt).reversed());
        if (list.size() > MAX_RECORDS) {
            list = list.subList(0, MAX_RECORDS);
            map.clear();
            list.forEach(r -> map.put(r.matchId(), r));
        }
        JsonArray arr = new JsonArray();
        list.forEach(r -> arr.add(MatchJson.record(r)));
        JsonObject root = new JsonObject();
        root.addProperty("player", player.toString());
        root.add("matches", arr);
        Path file = file(player);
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
            BattleNexusMod.LOG.error("[Battle Nexus] could not save match history for {}", player, e);
        }
    }

    private Path file(UUID player) {
        return dir.resolve("history-" + player + ".json");
    }

    public synchronized void clearCache() {
        cache.clear();
    }
}

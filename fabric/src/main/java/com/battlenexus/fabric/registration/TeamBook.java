package com.battlenexus.fabric.registration;

import com.battlenexus.fabric.BattleNexusMod;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Each player's premade teams: up to {@link #TEAMS} teams of up to {@link #SIZE} registered Pokémon
 * (by registration key), and which one goes into online battles. Online battles use the registered
 * copies of that team, never the live party, so nothing unregistered (or changed since) gets in.
 */
public final class TeamBook {
    private TeamBook() {}

    public static final int TEAMS = 6, SIZE = 6;

    /** A player's teams (always {@link #TEAMS} lists) and the index of the one used for battles. */
    public record Book(List<List<String>> teams, int active) {
        public List<String> activeTeam() { return teams.get(active); }
    }

    private static final Map<UUID, Book> CACHE = new ConcurrentHashMap<>();
    private static volatile Path dirOverride;

    /** Tests: keep teams somewhere else. */
    public static void useDirectory(Path dir) {
        dirOverride = dir;
        CACHE.clear();
    }

    private static Path file(UUID player) {
        Path dir = dirOverride != null ? dirOverride : FabricLoader.getInstance().getGameDir().resolve("battle_nexus").resolve("teams");
        return dir.resolve(player + ".json");
    }

    public static synchronized Book get(UUID player) {
        return CACHE.computeIfAbsent(player, TeamBook::load);
    }

    /**
     * The book with keys that are no longer registrations taken out (a registration removed, or
     * replaced by Register again, which gives it a new key).
     */
    public static synchronized Book pruned(UUID player, Collection<String> registeredKeys) {
        Book b = get(player);
        List<List<String>> teams = new ArrayList<>();
        boolean changed = false;
        for (List<String> t : b.teams()) {
            List<String> kept = t.stream().filter(registeredKeys::contains).toList();
            changed |= kept.size() != t.size();
            teams.add(kept);
        }
        if (!changed) return b;
        Book n = new Book(List.copyOf(teams), b.active());
        save(player, n);
        return n;
    }

    /** Replaces team {@code index} with {@code keys} (duplicates dropped, at most {@link #SIZE}). */
    public static synchronized Book setTeam(UUID player, int index, List<String> keys) {
        if (index < 0 || index >= TEAMS) throw new IllegalArgumentException("no team " + index);
        Book b = get(player);
        List<String> clean = new ArrayList<>(new LinkedHashSet<>(keys));
        if (clean.size() > SIZE) clean = clean.subList(0, SIZE);
        List<List<String>> teams = new ArrayList<>(b.teams());
        teams.set(index, List.copyOf(clean));
        Book n = new Book(List.copyOf(teams), b.active());
        save(player, n);
        return n;
    }

    public static synchronized Book setActive(UUID player, int index) {
        if (index < 0 || index >= TEAMS) throw new IllegalArgumentException("no team " + index);
        Book b = get(player);
        Book n = new Book(b.teams(), index);
        save(player, n);
        return n;
    }

    public static JsonObject toJson(Book b) {
        JsonObject o = new JsonObject();
        o.addProperty("active", b.active());
        JsonArray teams = new JsonArray();
        for (List<String> t : b.teams()) {
            JsonArray a = new JsonArray();
            t.forEach(a::add);
            teams.add(a);
        }
        o.add("teams", teams);
        return o;
    }

    public static Book fromJson(JsonObject o) {
        List<List<String>> teams = new ArrayList<>();
        JsonArray a = o.has("teams") ? o.getAsJsonArray("teams") : new JsonArray();
        for (int i = 0; i < TEAMS; i++) {
            List<String> t = new ArrayList<>();
            if (i < a.size()) for (var k : a.get(i).getAsJsonArray()) if (t.size() < SIZE && !t.contains(k.getAsString())) t.add(k.getAsString());
            teams.add(List.copyOf(t));
        }
        int active = o.has("active") ? o.get("active").getAsInt() : 0;
        return new Book(List.copyOf(teams), active < 0 || active >= TEAMS ? 0 : active);
    }

    private static Book load(UUID player) {
        try {
            Path f = file(player);
            if (Files.exists(f)) return fromJson(JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject());
        } catch (Exception e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] couldn't read {}'s teams: {}", player, e.toString());
        }
        return fromJson(new JsonObject());
    }

    private static void save(UUID player, Book b) {
        CACHE.put(player, b);
        try {
            Path f = file(player);
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            Files.writeString(tmp, toJson(b).toString(), StandardCharsets.UTF_8);
            Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] couldn't save {}'s teams: {}", player, e.toString());
        }
    }
}
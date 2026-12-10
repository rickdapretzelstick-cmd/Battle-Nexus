package com.battlenexus.backend;

import com.battlenexus.core.rating.Glicko2;
import com.google.gson.Gson;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Durable backend state in one JSON file, rewritten atomically on every change. Right for a small
 * community backend; the interface is narrow so a SQL database can replace it without touching
 * {@link BackendService}. A null path keeps everything in memory (tests).
 */
public final class BackendStore {
    /** {@code lastPlayed} may be null for ratings stored before it was recorded. */
    public record StoredRating(Glicko2.Rating rating, int games, Instant lastPlayed) {}
    public record MatchEntry(String matchId, String status, String reason, Map<String, String> reports, String receipt, Instant updated) {}
    public record RankedTicket(String matchId, UUID host, UUID guest, String format, Instant issued, boolean used) {}

    private final Path file;
    private final Map<UUID, String> names = new LinkedHashMap<>();
    private final Map<UUID, Map<String, String>> registrations = new LinkedHashMap<>();
    private final Set<String> friendships = new LinkedHashSet<>(); // "a|b" with a < b
    private final Set<String> requests = new LinkedHashSet<>();    // "from>to"
    private final Map<String, Map<UUID, StoredRating>> ratings = new LinkedHashMap<>();
    private final Map<String, MatchEntry> matches = new LinkedHashMap<>();
    private final Map<String, RankedTicket> tickets = new LinkedHashMap<>();
    /** Small JSON documents by key ("tournaments/<id>", "anchors/<uuid>", "seasons/<n>", …) for features with little state. */
    private final Map<String, JsonObject> docs = new LinkedHashMap<>();
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();

    public BackendStore(Path file) {
        this.file = file;
        if (file != null && Files.exists(file)) load();
    }

    // ---- accounts
    public synchronized void setName(UUID u, String name) {
        if (!name.equals(names.put(u, name))) save();
    }

    public synchronized String name(UUID u) { return names.getOrDefault(u, u.toString()); }

    public synchronized Optional<UUID> findByName(String name) {
        return names.entrySet().stream().filter(e -> e.getValue().equalsIgnoreCase(name)).map(Map.Entry::getKey).findFirst();
    }

    // ---- registrations (key → registration JSON)
    public synchronized Map<String, String> registrations(UUID owner) {
        return new LinkedHashMap<>(registrations.getOrDefault(owner, Map.of()));
    }

    public synchronized void putRegistration(UUID owner, String key, String json) {
        registrations.computeIfAbsent(owner, o -> new LinkedHashMap<>()).put(key, json);
        save();
    }

    public synchronized boolean removeRegistration(UUID owner, String key) {
        Map<String, String> m = registrations.get(owner);
        boolean removed = m != null && m.remove(key) != null;
        if (removed) save();
        return removed;
    }

    // ---- friends
    private static String pair(UUID a, UUID b) {
        return a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a;
    }

    public synchronized boolean areFriends(UUID a, UUID b) { return friendships.contains(pair(a, b)); }
    public synchronized void addFriends(UUID a, UUID b) { if (friendships.add(pair(a, b))) save(); }
    public synchronized void removeFriends(UUID a, UUID b) { if (friendships.remove(pair(a, b))) save(); }
    public synchronized boolean hasRequest(UUID from, UUID to) { return requests.contains(from + ">" + to); }
    public synchronized void addRequest(UUID from, UUID to) { if (requests.add(from + ">" + to)) save(); }
    public synchronized void removeRequest(UUID from, UUID to) { if (requests.remove(from + ">" + to)) save(); }

    public synchronized List<UUID> friendsOf(UUID u) {
        List<UUID> out = new ArrayList<>();
        for (String p : friendships) {
            String[] ab = p.split("\\|");
            if (ab[0].equals(u.toString())) out.add(UUID.fromString(ab[1]));
            else if (ab[1].equals(u.toString())) out.add(UUID.fromString(ab[0]));
        }
        return out;
    }

    public synchronized List<UUID> incomingRequests(UUID u) {
        return requests.stream().filter(r -> r.endsWith(">" + u)).map(r -> UUID.fromString(r.substring(0, r.indexOf('>')))).toList();
    }

    public synchronized List<UUID> outgoingRequests(UUID u) {
        return requests.stream().filter(r -> r.startsWith(u + ">")).map(r -> UUID.fromString(r.substring(r.indexOf('>') + 1))).toList();
    }

    // ---- ratings
    public synchronized Optional<StoredRating> rating(UUID u, String format) {
        return Optional.ofNullable(ratings.getOrDefault(format, Map.of()).get(u));
    }

    /** Stores the rating after a game (counts the game, sets last played). */
    public synchronized void putRating(UUID u, String format, Glicko2.Rating r, Instant playedAt) {
        Map<UUID, StoredRating> ladder = ratings.computeIfAbsent(format, f -> new LinkedHashMap<>());
        StoredRating old = ladder.get(u);
        ladder.put(u, new StoredRating(r, old == null ? 1 : old.games() + 1, playedAt));
        save();
    }

    /** Replaces a whole ladder (season reset). */
    public synchronized void replaceLadder(String format, Map<UUID, StoredRating> ladder) {
        ratings.put(format, new LinkedHashMap<>(ladder));
        save();
    }

    public synchronized Set<String> formats() {
        return new LinkedHashSet<>(ratings.keySet());
    }

    // ---- documents
    public synchronized JsonObject doc(String key) {
        JsonObject o = docs.get(key);
        return o == null ? null : o.deepCopy();
    }

    public synchronized void putDoc(String key, JsonObject value) {
        docs.put(key, value.deepCopy());
        save();
    }

    public synchronized List<String> docKeys(String prefix) {
        return docs.keySet().stream().filter(k -> k.startsWith(prefix)).toList();
    }

    public synchronized Map<UUID, StoredRating> ladder(String format) {
        return new LinkedHashMap<>(ratings.getOrDefault(format, Map.of()));
    }

    public synchronized Map<String, StoredRating> ratingsOf(UUID u) {
        Map<String, StoredRating> out = new LinkedHashMap<>();
        ratings.forEach((f, ladder) -> { if (ladder.containsKey(u)) out.put(f, ladder.get(u)); });
        return out;
    }

    // ---- matches & ranked tickets
    public synchronized MatchEntry match(String id) { return matches.get(id); }
    public synchronized void putMatch(MatchEntry e) { matches.put(e.matchId(), e); save(); }
    public synchronized RankedTicket rankedTicket(String id) { return tickets.get(id); }

    public synchronized List<MatchEntry> matchesReportedBy(String uuid) {
        List<MatchEntry> out = new ArrayList<>(matches.values().stream().filter(m -> m.reports().containsKey(uuid)).toList());
        java.util.Collections.reverse(out);
        return out;
    }

    public synchronized List<MatchEntry> matchesWithStatus(String status) {
        return matches.values().stream().filter(m -> m.status().equals(status)).toList();
    }

    public synchronized void issueRankedTicket(String id, UUID host, UUID guest, String format, Instant now) {
        tickets.put(id, new RankedTicket(id, host, guest, format, now, false));
        save();
    }

    public synchronized void useTicket(String id) {
        RankedTicket t = tickets.get(id);
        if (t != null) {
            tickets.put(id, new RankedTicket(t.matchId(), t.host(), t.guest(), t.format(), t.issued(), true));
            save();
        }
    }

    // ---- persistence
    private void save() {
        if (file == null) return;
        JsonObject root = new JsonObject();
        root.addProperty("formatVersion", 1);
        JsonObject n = new JsonObject();
        names.forEach((u, s) -> n.addProperty(u.toString(), s));
        root.add("names", n);
        JsonObject regs = new JsonObject();
        registrations.forEach((u, m) -> {
            JsonObject per = new JsonObject();
            m.forEach((k, json) -> per.add(k, JsonParser.parseString(json)));
            regs.add(u.toString(), per);
        });
        root.add("registrations", regs);
        root.add("friendships", gson.toJsonTree(friendships));
        root.add("requests", gson.toJsonTree(requests));
        JsonObject rt = new JsonObject();
        ratings.forEach((f, ladder) -> {
            JsonObject l = new JsonObject();
            ladder.forEach((u, r) -> {
                JsonObject j = new JsonObject();
                j.addProperty("r", r.rating().rating());
                j.addProperty("rd", r.rating().deviation());
                j.addProperty("vol", r.rating().volatility());
                j.addProperty("games", r.games());
                if (r.lastPlayed() != null) j.addProperty("lastPlayed", r.lastPlayed().toString());
                l.add(u.toString(), j);
            });
            rt.add(f, l);
        });
        root.add("ratings", rt);
        JsonArray ms = new JsonArray();
        matches.values().forEach(m -> {
            JsonObject j = new JsonObject();
            j.addProperty("matchId", m.matchId());
            j.addProperty("status", m.status());
            if (m.reason() != null) j.addProperty("reason", m.reason());
            j.add("reports", gson.toJsonTree(m.reports()));
            if (m.receipt() != null) j.addProperty("receipt", m.receipt());
            j.addProperty("updated", m.updated().toString());
            ms.add(j);
        });
        root.add("matches", ms);
        JsonArray ts = new JsonArray();
        tickets.values().forEach(t -> {
            JsonObject j = new JsonObject();
            j.addProperty("matchId", t.matchId());
            j.addProperty("host", t.host().toString());
            j.addProperty("guest", t.guest().toString());
            j.addProperty("format", t.format());
            j.addProperty("issued", t.issued().toString());
            j.addProperty("used", t.used());
            ts.add(j);
        });
        root.add("tickets", ts);
        JsonObject d = new JsonObject();
        docs.forEach(d::add);
        root.add("docs", d);
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, gson.toJson(root), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("could not save backend state", e);
        }
    }

    private void load() {
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            root.getAsJsonObject("names").entrySet().forEach(e -> names.put(UUID.fromString(e.getKey()), e.getValue().getAsString()));
            root.getAsJsonObject("registrations").entrySet().forEach(e -> {
                Map<String, String> m = new LinkedHashMap<>();
                e.getValue().getAsJsonObject().entrySet().forEach(r -> m.put(r.getKey(), r.getValue().toString()));
                registrations.put(UUID.fromString(e.getKey()), m);
            });
            root.getAsJsonArray("friendships").forEach(e -> friendships.add(e.getAsString()));
            root.getAsJsonArray("requests").forEach(e -> requests.add(e.getAsString()));
            root.getAsJsonObject("ratings").entrySet().forEach(f -> {
                Map<UUID, StoredRating> ladder = new LinkedHashMap<>();
                f.getValue().getAsJsonObject().entrySet().forEach(u -> {
                    JsonObject j = u.getValue().getAsJsonObject();
                    ladder.put(UUID.fromString(u.getKey()), new StoredRating(new Glicko2.Rating(j.get("r").getAsDouble(),
                            j.get("rd").getAsDouble(), j.get("vol").getAsDouble()), j.get("games").getAsInt(),
                            j.has("lastPlayed") ? Instant.parse(j.get("lastPlayed").getAsString()) : null));
                });
                ratings.put(f.getKey(), ladder);
            });
            for (JsonElement el : root.getAsJsonArray("matches")) {
                JsonObject j = el.getAsJsonObject();
                Map<String, String> reports = new LinkedHashMap<>();
                j.getAsJsonObject("reports").entrySet().forEach(r -> reports.put(r.getKey(), r.getValue().getAsString()));
                matches.put(j.get("matchId").getAsString(), new MatchEntry(j.get("matchId").getAsString(), j.get("status").getAsString(),
                        j.has("reason") ? j.get("reason").getAsString() : null, reports,
                        j.has("receipt") ? j.get("receipt").getAsString() : null, Instant.parse(j.get("updated").getAsString())));
            }
            for (JsonElement el : root.getAsJsonArray("tickets")) {
                JsonObject j = el.getAsJsonObject();
                tickets.put(j.get("matchId").getAsString(), new RankedTicket(j.get("matchId").getAsString(),
                        UUID.fromString(j.get("host").getAsString()), UUID.fromString(j.get("guest").getAsString()),
                        j.get("format").getAsString(), Instant.parse(j.get("issued").getAsString()), j.get("used").getAsBoolean()));
            }
            if (root.has("docs")) root.getAsJsonObject("docs").entrySet().forEach(e -> docs.put(e.getKey(), e.getValue().getAsJsonObject()));
        } catch (IOException e) {
            throw new UncheckedIOException("could not read backend state " + file, e);
        }
    }
}

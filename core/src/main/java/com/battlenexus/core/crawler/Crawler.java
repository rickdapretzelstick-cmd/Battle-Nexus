package com.battlenexus.core.crawler;

import com.battlenexus.core.dht.DhtClient;
import com.battlenexus.core.dht.NexusRecords;
import com.battlenexus.core.dht.PlayerIndex;
import com.battlenexus.core.identity.MojangTrust;
import com.battlenexus.core.receipt.MatchReceipt;
import com.battlenexus.core.receipt.RatingReplay;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Builds the public leaderboard from the DHT, with nothing hosted: run on a schedule by GitHub Actions
 * ({@code .github/workflows/leaderboard.yml}), output served by GitHub Pages.
 *
 * <ol>
 * <li>Starts from every install key it has ever seen (the archive) plus the {@link PlayerIndex}.</li>
 * <li>Reads each player's signed record, fetches the receipts it lists, and keeps those both Mojang
 *     accounts signed. Each receipt names both players' install keys, so it walks on to opponents.</li>
 * <li>Archives every verified receipt. DHT items expire, so the archive is how a player who stopped
 *     playing keeps their history, and how a receipt someone hid from their own record still counts
 *     (the opponent's record has it too).</li>
 * <li>Replays ratings per format ({@link RatingReplay}, the same code every client runs) and writes one
 *     JSON file per format plus an index.</li>
 * </ol>
 */
public final class Crawler {
    /** Flag a player when this share (or more) of at least {@link #COLLUSION_MIN_GAMES} games were against one opponent. */
    static final double COLLUSION_SHARE = 0.6;
    static final int COLLUSION_MIN_GAMES = 10;

    /** players: records read this run. */
    public record Summary(int players, int receipts, int newReceipts, int rejected, Map<String, Integer> formats) {}

    private final DhtClient dht;
    private final MojangTrust trust;
    private final Duration budget;
    private final int maxPlayers;
    private Consumer<String> log = s -> {};

    public Crawler(DhtClient dht, MojangTrust trust, Duration budget, int maxPlayers) {
        this.dht = dht;
        this.trust = trust;
        this.budget = budget;
        this.maxPlayers = maxPlayers;
    }

    public Crawler log(Consumer<String> log) {
        this.log = log;
        return this;
    }

    /**
     * One crawl.
     *
     * @param stateDir where the archive lives between runs ({@code archive.json})
     * @param outDir   where the published files go ({@code leaderboard/index.json}, {@code leaderboard/<format>.json})
     */
    public Summary run(Path stateDir, Path outDir) throws IOException {
        Archive archive = Archive.load(stateDir.resolve("archive.json"));
        int before = archive.receipts.size();
        int rejected = 0, found = 0;

        Set<String> start = new LinkedHashSet<>(archive.keys);
        Set<String> indexed = new PlayerIndex(dht, budget).all();
        log.accept("index lists " + indexed.size() + " players, archive knows " + archive.keys.size());
        start.addAll(indexed);

        NexusRecords records = new NexusRecords(dht, budget);
        Deque<String> queue = new ArrayDeque<>(start);
        Set<String> visited = new LinkedHashSet<>();
        while (!queue.isEmpty() && visited.size() < maxPlayers) {
            String key = queue.poll();
            if (!visited.add(key)) continue;
            NexusRecords.PlayerRecord rec = records.getRecord(key);
            if (rec == null) continue;
            found++;
            for (String id : rec.receiptIds()) {
                // Records list blob ids (content hashes, checked when fetched); the archive maps them to receipts.
                String known = archive.blobs.get(id);
                MatchReceipt r = known == null ? null : archive.receipts.get(known);
                if (r == null) {
                    if (archive.refused.contains(id)) continue;
                    r = records.getReceipt(id);
                    if (r == null) continue;
                    String problem = r.problem(trust);
                    if (problem != null) {
                        rejected++;
                        archive.refused.add(id);
                        log.accept("rejected receipt " + id + ": " + problem);
                        continue;
                    }
                    archive.receipts.put(r.id(), r);
                    archive.blobs.put(id, r.id());
                }
                for (String k : List.of(r.p1().installKey(), r.p2().installKey())) {
                    archive.keys.add(k);
                    if (!visited.contains(k)) queue.add(k);
                }
            }
        }
        archive.save(stateDir.resolve("archive.json"));

        Map<String, Integer> formats = publish(archive, outDir);
        log.accept("read " + found + " of " + visited.size() + " records; " + archive.receipts.size() + " receipts (" + (archive.receipts.size() - before) + " new)");
        return new Summary(found, archive.receipts.size(), archive.receipts.size() - before, rejected, formats);
    }

    /** Writes the leaderboard files from the archive. Returns format → players ranked. */
    Map<String, Integer> publish(Archive archive, Path outDir) throws IOException {
        Path dir = outDir.resolve("leaderboard");
        Files.createDirectories(dir);
        Map<String, List<MatchReceipt>> byFormat = new TreeMap<>();
        for (MatchReceipt r : archive.receipts.values()) byFormat.computeIfAbsent(r.format(), f -> new ArrayList<>()).add(r);

        String now = Instant.now().toString();
        JsonObject index = new JsonObject();
        index.addProperty("updated", now);
        index.addProperty("receipts", archive.receipts.size());
        JsonArray formatList = new JsonArray();
        Map<String, Integer> counts = new TreeMap<>();
        for (var e : byFormat.entrySet()) {
            RatingReplay.Result result = RatingReplay.replay(e.getValue(), e.getKey(), trust);
            Set<UUID> flagged = collusion(e.getValue());
            List<RatingReplay.Standing> table = new ArrayList<>(result.standings().values());
            table.sort(Comparator.comparingDouble((RatingReplay.Standing s) -> -s.rating().rating()).thenComparing(s -> s.uuid().toString()));

            JsonObject board = new JsonObject();
            board.addProperty("format", e.getKey());
            board.addProperty("updated", now);
            board.addProperty("matches", result.counted());
            JsonArray players = new JsonArray();
            int rank = 0;
            for (RatingReplay.Standing s : table) {
                JsonObject p = new JsonObject();
                p.addProperty("rank", ++rank);
                p.addProperty("uuid", s.uuid().toString());
                p.addProperty("name", s.name());
                p.addProperty("rating", Math.round(s.rating().rating()));
                p.addProperty("deviation", Math.round(s.rating().deviation()));
                p.addProperty("games", s.games());
                p.addProperty("wins", s.wins());
                p.addProperty("losses", s.losses());
                if (flagged.contains(s.uuid())) p.addProperty("flag", "most games against one opponent");
                players.add(p);
            }
            board.add("players", players);
            String file = fileName(e.getKey());
            write(dir.resolve(file), board);
            JsonObject f = new JsonObject();
            f.addProperty("format", e.getKey());
            f.addProperty("file", file);
            f.addProperty("players", table.size());
            f.addProperty("matches", result.counted());
            formatList.add(f);
            counts.put(e.getKey(), table.size());
        }
        index.add("formats", formatList);
        write(dir.resolve("index.json"), index);
        copyPage(outDir);
        return counts;
    }

    /** "SINGLES/LEVEL_50" → "SINGLES_LEVEL_50.json". */
    public static String fileName(String format) {
        return format.replaceAll("[^A-Za-z0-9]+", "_") + ".json";
    }

    /** Players who played most of their (many) games against one opponent: possible win trading. */
    static Set<UUID> collusion(List<MatchReceipt> receipts) {
        Map<UUID, Map<UUID, Integer>> vs = new HashMap<>();
        for (MatchReceipt r : receipts) {
            vs.computeIfAbsent(r.p1().uuid(), u -> new HashMap<>()).merge(r.p2().uuid(), 1, Integer::sum);
            vs.computeIfAbsent(r.p2().uuid(), u -> new HashMap<>()).merge(r.p1().uuid(), 1, Integer::sum);
        }
        Set<UUID> flagged = new TreeSet<>();
        for (var e : vs.entrySet()) {
            int total = e.getValue().values().stream().mapToInt(Integer::intValue).sum();
            int most = e.getValue().values().stream().mapToInt(Integer::intValue).max().orElse(0);
            if (total >= COLLUSION_MIN_GAMES && most >= COLLUSION_SHARE * total) flagged.add(e.getKey());
        }
        return flagged;
    }

    private static void copyPage(Path outDir) throws IOException {
        try (InputStream in = Crawler.class.getResourceAsStream("/leaderboard/index.html")) {
            if (in != null) Files.write(outDir.resolve("index.html"), in.readAllBytes());
        }
    }

    private static void write(Path file, JsonElement json) throws IOException {
        Files.writeString(file, new GsonBuilder().setPrettyPrinting().create().toJson(json), StandardCharsets.UTF_8);
    }

    /** Every verified receipt and every install key seen, kept between runs. */
    static final class Archive {
        final Map<String, MatchReceipt> receipts = new TreeMap<>();
        final Set<String> keys = new TreeSet<>();
        final Map<String, String> blobs = new TreeMap<>();
        /** Blobs that failed verification: not fetched again (content-addressed, so they can't change). */
        final Set<String> refused = new TreeSet<>();

        static Archive load(Path file) throws IOException {
            Archive a = new Archive();
            if (!Files.exists(file)) return a;
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            for (JsonElement k : o.getAsJsonArray("keys")) a.keys.add(k.getAsString());
            if (o.has("blobs")) for (var e : o.getAsJsonObject("blobs").entrySet()) a.blobs.put(e.getKey(), e.getValue().getAsString());
            if (o.has("refused")) for (JsonElement k : o.getAsJsonArray("refused")) a.refused.add(k.getAsString());
            for (JsonElement r : o.getAsJsonArray("receipts")) {
                MatchReceipt receipt = MatchReceipt.fromJson(r.getAsJsonObject());
                a.receipts.put(receipt.id(), receipt);
            }
            return a;
        }

        void save(Path file) throws IOException {
            Files.createDirectories(file.getParent());
            JsonObject o = new JsonObject();
            JsonArray k = new JsonArray();
            keys.forEach(k::add);
            JsonArray r = new JsonArray();
            receipts.values().forEach(x -> r.add(x.toJson()));
            o.add("keys", k);
            JsonObject b = new JsonObject();
            blobs.forEach(b::addProperty);
            o.add("blobs", b);
            JsonArray f = new JsonArray();
            refused.forEach(f::add);
            o.add("refused", f);
            o.add("receipts", r);
            write(file, o);
        }
    }

    /**
     * {@code --state DIR --out DIR [--max-players N] [--budget-seconds N]}. Uses the public DHT and
     * Mojang's published certificate keys.
     */
    public static void main(String[] args) throws Exception {
        Map<String, String> a = new HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) a.put(args[i], args[i + 1]);
        Path state = Path.of(a.getOrDefault("--state", "site/data"));
        Path out = Path.of(a.getOrDefault("--out", "site"));
        int max = Integer.parseInt(a.getOrDefault("--max-players", "20000"));
        Duration budget = Duration.ofSeconds(Long.parseLong(a.getOrDefault("--budget-seconds", "8")));
        MojangTrust trust = MojangTrust.ofKeys(MojangTrust.fetchMojangKeys());
        try (DhtClient dht = DhtClient.open()) {
            dht.getPeers(DhtClient.sha1(new byte[]{1}), Duration.ofSeconds(5)); // warm up the routing table
            Summary s = new Crawler(dht, trust, budget, max).log(System.out::println).run(state, out);
            System.out.println("done: " + s);
        }
    }
}

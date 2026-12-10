package com.battlenexus.backend;

import com.battlenexus.core.api.NexusApi;
import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.rating.Glicko2;
import com.battlenexus.core.tournament.Bracket;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Phase 7: tournaments and seasons.
 *
 * A tournament is a single-elimination bracket. When it starts, each playable pairing becomes an
 * accepted backend match (the better seed hosts), which the players start exactly like a friend
 * challenge. When both players' reports confirm a result, the winner moves on and the next pairing
 * is arranged. Tournament matches do not change ratings.
 *
 * A season ends when an admin rolls it: every ladder is archived as it stood, then ratings are softly
 * reset (halfway back to 1500, with wider deviation) so the new season starts open.
 */
public final class CompetitionService {
    public static final int MAX_OPEN_TOURNAMENTS_PER_ORGANIZER = 3;

    private final BackendService core;

    public CompetitionService(BackendService core) {
        this.core = core;
        core.onConfirmed(this::onConfirmed);
        synchronized (core) {
            // Arranged matches live in memory; after a restart, offer every playable pairing again.
            for (String key : store().docKeys("tournaments/")) {
                JsonObject t = store().doc(key);
                if ("RUNNING".equals(t.get("state").getAsString())) {
                    t.add("matches", new JsonObject());
                    arrangeReady(t, bracket(t));
                    store().putDoc(key, t);
                }
            }
        }
    }

    private BackendStore store() { return core.store(); }

    // ------------------------------------------------------------------ tournaments

    public JsonObject create(BackendService.Caller c, JsonObject body) {
        String name = str(body, "name");
        if (name.length() > 48) throw ApiException.badRequest("name is too long");
        String format = body.has("format") ? body.get("format").getAsString() : "singles-50";
        try {
            NexusApi.parseFormatKey(format);
        } catch (RuntimeException e) {
            throw ApiException.badRequest("unknown format " + format);
        }
        int max = body.has("maxPlayers") ? body.get("maxPlayers").getAsInt() : 8;
        if (max < Bracket.MIN_PLAYERS || max > Bracket.MAX_PLAYERS) throw ApiException.badRequest("maxPlayers must be 2–64");
        synchronized (core) {
            long open = store().docKeys("tournaments/").stream().map(store()::doc)
                    .filter(t -> t.get("organizer").getAsString().equals(c.uuid().toString()) && !"DONE".equals(t.get("state").getAsString())).count();
            if (open >= MAX_OPEN_TOURNAMENTS_PER_ORGANIZER) throw ApiException.conflict("you already run " + open + " tournaments");
            JsonObject t = new JsonObject();
            String id = UUID.randomUUID().toString().substring(0, 8);
            t.addProperty("id", id);
            t.addProperty("name", name);
            t.addProperty("format", format);
            t.addProperty("maxPlayers", max);
            t.addProperty("organizer", c.uuid().toString());
            t.addProperty("state", "OPEN");
            t.addProperty("created", core.clockNow().toString());
            t.add("players", new JsonArray());
            store().putDoc("tournaments/" + id, t);
            return view(t);
        }
    }

    public JsonObject join(BackendService.Caller c, JsonObject body) {
        synchronized (core) {
            JsonObject t = load(str(body, "id"));
            if (!"OPEN".equals(t.get("state").getAsString())) throw ApiException.conflict("the tournament has already started");
            JsonArray players = t.getAsJsonArray("players");
            for (JsonElement p : players) if (p.getAsString().equals(c.uuid().toString())) return view(t);
            if (players.size() >= t.get("maxPlayers").getAsInt()) throw ApiException.conflict("the tournament is full");
            players.add(c.uuid().toString());
            save(t);
            return view(t);
        }
    }

    public JsonObject leave(BackendService.Caller c, JsonObject body) {
        synchronized (core) {
            JsonObject t = load(str(body, "id"));
            if (!"OPEN".equals(t.get("state").getAsString())) throw ApiException.conflict("you cannot leave once it has started");
            JsonArray kept = new JsonArray();
            for (JsonElement p : t.getAsJsonArray("players")) if (!p.getAsString().equals(c.uuid().toString())) kept.add(p);
            t.add("players", kept);
            save(t);
            return view(t);
        }
    }

    /** Organizer only: seeds by current rating in the tournament's format and arranges the first pairings. */
    public JsonObject start(BackendService.Caller c, JsonObject body) {
        synchronized (core) {
            JsonObject t = load(str(body, "id"));
            if (!t.get("organizer").getAsString().equals(c.uuid().toString())) throw ApiException.forbidden("only the organizer can start it");
            if (!"OPEN".equals(t.get("state").getAsString())) throw ApiException.conflict("already started");
            List<UUID> players = new ArrayList<>();
            t.getAsJsonArray("players").forEach(p -> players.add(UUID.fromString(p.getAsString())));
            if (players.size() < Bracket.MIN_PLAYERS) throw ApiException.conflict("at least 2 players are needed");
            String format = t.get("format").getAsString();
            players.sort(Comparator.comparingDouble((UUID u) -> -store().rating(u, format).map(core::effective)
                    .map(BackendStore.StoredRating::rating).orElse(Glicko2.Rating.initial()).rating()));
            JsonArray seeded = new JsonArray();
            players.forEach(u -> seeded.add(u.toString()));
            t.add("seeded", seeded);
            t.addProperty("state", "RUNNING");
            t.add("matches", new JsonObject());
            Bracket b = new Bracket(players);
            arrangeReady(t, b);
            writeBracket(t, b);
            save(t);
            return view(t);
        }
    }

    public JsonObject get(String id) {
        synchronized (core) {
            return view(load(id));
        }
    }

    public JsonObject list() {
        synchronized (core) {
            JsonArray arr = new JsonArray();
            for (String key : store().docKeys("tournaments/")) {
                JsonObject t = store().doc(key);
                JsonObject s = new JsonObject();
                for (String f : List.of("id", "name", "format", "state", "maxPlayers")) s.add(f, t.get(f));
                s.addProperty("players", t.getAsJsonArray("players").size());
                arr.add(s);
            }
            JsonObject o = new JsonObject();
            o.add("tournaments", arr);
            return o;
        }
    }

    /** A confirmed result: if it was a tournament pairing, record it and arrange what became playable. Runs under the core lock. */
    private void onConfirmed(MatchRecord r) {
        String matchId = r.matchId().toString();
        for (String key : store().docKeys("tournaments/")) {
            JsonObject t = store().doc(key);
            if (!"RUNNING".equals(t.get("state").getAsString())) continue;
            JsonObject matches = t.getAsJsonObject("matches");
            if (!matches.has(matchId)) continue;
            JsonArray slot = matches.getAsJsonArray(matchId);
            matches.remove(matchId);
            int round = slot.get(0).getAsInt(), index = slot.get(1).getAsInt();
            Bracket b = bracket(t);
            Bracket.Match m = b.match(round, index);
            if (r.winner() == null || !m.ready() || !m.involves(r.winner())) {
                // A draw (or a result that does not fit the pairing): the pairing is played again.
                if (m.ready()) matches.add(core.arrangeMatch(m.a(), m.b(), NexusApi.parseFormatKey(t.get("format").getAsString()),
                        t.get("id").getAsString()), slot);
            } else {
                b.recordWinner(round, index, r.winner());
                arrangeReady(t, b);
                writeBracket(t, b);
                b.champion().ifPresent(champ -> {
                    t.addProperty("state", "DONE");
                    t.addProperty("champion", champ.toString());
                    t.addProperty("ended", core.clockNow().toString());
                });
            }
            save(t);
            return;
        }
    }

    private void arrangeReady(JsonObject t, Bracket b) {
        JsonObject matches = t.getAsJsonObject("matches");
        MatchRules rules = NexusApi.parseFormatKey(t.get("format").getAsString());
        for (Bracket.Match m : b.ready()) {
            boolean arranged = false;
            for (Map.Entry<String, JsonElement> e : matches.entrySet()) {
                JsonArray s = e.getValue().getAsJsonArray();
                if (s.get(0).getAsInt() == m.round && s.get(1).getAsInt() == m.index) arranged = true;
            }
            if (arranged) continue;
            JsonArray slot = new JsonArray();
            slot.add(m.round);
            slot.add(m.index);
            matches.add(core.arrangeMatch(m.a(), m.b(), rules, t.get("id").getAsString()), slot);
        }
    }

    private Bracket bracket(JsonObject t) {
        List<UUID> seeded = new ArrayList<>();
        t.getAsJsonArray("seeded").forEach(e -> seeded.add(UUID.fromString(e.getAsString())));
        List<List<UUID>> winners = new ArrayList<>();
        if (t.has("winners")) {
            for (JsonElement round : t.getAsJsonArray("winners")) {
                List<UUID> w = new ArrayList<>();
                round.getAsJsonArray().forEach(e -> w.add(e.isJsonNull() ? null : UUID.fromString(e.getAsString())));
                winners.add(w);
            }
        }
        return Bracket.restore(seeded, winners);
    }

    private static void writeBracket(JsonObject t, Bracket b) {
        JsonArray rounds = new JsonArray();
        for (List<UUID> round : b.winners()) {
            JsonArray r = new JsonArray();
            round.forEach(u -> r.add(u == null ? JsonNull.INSTANCE : new com.google.gson.JsonPrimitive(u.toString())));
            rounds.add(r);
        }
        t.add("winners", rounds);
    }

    private JsonObject view(JsonObject t) {
        JsonObject o = t.deepCopy();
        JsonArray names = new JsonArray();
        t.getAsJsonArray("players").forEach(p -> {
            JsonObject j = new JsonObject();
            j.addProperty("uuid", p.getAsString());
            j.addProperty("name", store().name(UUID.fromString(p.getAsString())));
            names.add(j);
        });
        o.add("players", names);
        if (t.has("seeded") && "RUNNING".equals(t.get("state").getAsString()) || "DONE".equals(t.get("state").getAsString())) {
            Bracket b = bracket(t);
            JsonArray rounds = new JsonArray();
            for (int r = 0; r < b.roundCount(); r++) {
                JsonArray round = new JsonArray();
                for (Bracket.Match m : b.round(r)) {
                    JsonObject mj = new JsonObject();
                    mj.addProperty("a", m.a() == null ? null : store().name(m.a()));
                    mj.addProperty("b", m.b() == null ? null : store().name(m.b()));
                    mj.addProperty("winner", m.winner() == null ? null : store().name(m.winner()));
                    mj.addProperty("bye", m.bye());
                    round.add(mj);
                }
                rounds.add(round);
            }
            o.add("bracket", rounds);
        }
        return o;
    }

    private JsonObject load(String id) {
        JsonObject t = store().doc("tournaments/" + id);
        if (t == null) throw ApiException.notFound("no tournament " + id);
        return t;
    }

    private void save(JsonObject t) {
        store().putDoc("tournaments/" + t.get("id").getAsString(), t);
    }

    // ------------------------------------------------------------------ seasons

    /** Admin: archives every ladder and softly resets ratings for the next season. */
    public JsonObject rollSeason(JsonObject body) {
        synchronized (core) {
            JsonObject cfg = store().doc("config/season");
            int current = cfg == null ? 1 : cfg.get("current").getAsInt();
            JsonObject archive = new JsonObject();
            archive.addProperty("season", current);
            archive.addProperty("started", cfg == null ? null : cfg.get("started").getAsString());
            archive.addProperty("ended", core.clockNow().toString());
            JsonObject ladders = new JsonObject();
            for (String format : store().formats()) {
                Map<UUID, BackendStore.StoredRating> ladder = store().ladder(format);
                List<Map.Entry<UUID, BackendStore.StoredRating>> sorted = new ArrayList<>();
                ladder.forEach((u, r) -> sorted.add(Map.entry(u, core.effective(r))));
                sorted.sort(Comparator.comparingDouble(e -> -BackendService.conservative(e.getValue().rating())));
                JsonArray arr = new JsonArray();
                Map<UUID, BackendStore.StoredRating> reset = new LinkedHashMap<>();
                List<UUID> order = new ArrayList<>();
                List<Glicko2.Rating> after = new ArrayList<>();
                for (var e : sorted) {
                    JsonObject j = new JsonObject();
                    j.addProperty("uuid", e.getKey().toString());
                    j.addProperty("name", store().name(e.getKey()));
                    j.addProperty("rating", Math.round(e.getValue().rating().rating() * 10) / 10.0);
                    j.addProperty("deviation", Math.round(e.getValue().rating().deviation() * 10) / 10.0);
                    j.addProperty("games", e.getValue().games());
                    arr.add(j);
                    Glicko2.Rating g = e.getValue().rating();
                    Glicko2.Rating soft = new Glicko2.Rating(1500 + (g.rating() - 1500) / 2, Math.max(g.deviation(), 200), g.volatility());
                    reset.put(e.getKey(), new BackendStore.StoredRating(soft, 0, null));
                    order.add(e.getKey());
                    after.add(soft);
                }
                // Badges (best rank, Nether Star for the top places), then ranks follow the reset ratings.
                core.ranks().seasonEnded(current, format, order, after);
                ladders.add(format, arr);
                store().replaceLadder(format, reset);
            }
            archive.add("ladders", ladders);
            store().putDoc("seasons/" + current, archive);
            JsonObject next = new JsonObject();
            next.addProperty("current", current + 1);
            next.addProperty("started", core.clockNow().toString());
            store().putDoc("config/season", next);
            JsonObject o = new JsonObject();
            o.addProperty("archived", current);
            o.addProperty("current", current + 1);
            return o;
        }
    }

    public JsonObject seasons() {
        synchronized (core) {
            JsonObject cfg = store().doc("config/season");
            JsonObject o = new JsonObject();
            o.addProperty("current", cfg == null ? 1 : cfg.get("current").getAsInt());
            JsonArray past = new JsonArray();
            store().docKeys("seasons/").forEach(k -> past.add(Integer.parseInt(k.substring("seasons/".length()))));
            o.add("past", past);
            return o;
        }
    }

    public JsonObject season(int n) {
        synchronized (core) {
            JsonObject s = store().doc("seasons/" + n);
            if (s == null) throw ApiException.notFound("no archived season " + n);
            return s;
        }
    }

    private static String str(JsonObject body, String key) {
        JsonElement e = body == null ? null : body.get(key);
        if (e == null || e.isJsonNull() || e.getAsString().isBlank()) throw ApiException.badRequest("missing " + key);
        return e.getAsString();
    }
}

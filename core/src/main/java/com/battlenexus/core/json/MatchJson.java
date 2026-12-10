package com.battlenexus.core.json;

import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.match.MatchRules;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Explicit, versioned JSON mapping for match records (see {@link NexusJson} for why it is hand-written). */
public final class MatchJson {
    public static final int FORMAT_VERSION = 1;

    private MatchJson() {}

    public static JsonObject record(MatchRecord r) {
        JsonObject o = new JsonObject();
        o.addProperty("formatVersion", FORMAT_VERSION);
        o.addProperty("matchId", r.matchId().toString());
        o.addProperty("hostOriginId", r.hostOriginId());
        o.addProperty("startedAt", r.startedAt().toEpochMilli());
        o.addProperty("endedAt", r.endedAt().toEpochMilli());
        o.add("rules", rules(r.rules()));
        JsonArray parts = new JsonArray();
        for (MatchRecord.Participant p : r.participants()) {
            JsonObject po = new JsonObject();
            po.addProperty("uuid", p.uuid().toString());
            po.addProperty("name", p.name());
            po.addProperty("side", p.side());
            po.add("team", strings(p.teamSnapshotHashes()));
            po.add("species", strings(p.teamSpecies()));
            parts.add(po);
        }
        o.add("participants", parts);
        if (r.winner() != null) o.addProperty("winner", r.winner().toString());
        o.addProperty("endReason", r.endReason().name());
        o.addProperty("turns", r.turns());
        o.add("seed", seed(r.seed()));
        JsonObject rp = new JsonObject();
        rp.addProperty("status", r.replay().status().name());
        rp.addProperty("detail", r.replay().detail());
        rp.addProperty("battleLogSha256", r.replay().battleLogSha256());
        rp.add("inputLog", strings(r.replay().inputLog()));
        o.add("replay", rp);
        return o;
    }

    public static MatchRecord record(JsonObject o) {
        int version = o.get("formatVersion").getAsInt();
        if (version != FORMAT_VERSION) throw new IllegalArgumentException("unsupported match format " + version);
        List<MatchRecord.Participant> parts = new ArrayList<>();
        for (JsonElement el : o.getAsJsonArray("participants")) {
            JsonObject po = el.getAsJsonObject();
            parts.add(new MatchRecord.Participant(UUID.fromString(po.get("uuid").getAsString()),
                    po.get("name").getAsString(), po.get("side").getAsString(),
                    strings(po.getAsJsonArray("team")), strings(po.getAsJsonArray("species"))));
        }
        JsonElement winner = o.get("winner");
        JsonObject rp = o.getAsJsonObject("replay");
        return new MatchRecord(
                UUID.fromString(o.get("matchId").getAsString()),
                o.get("hostOriginId").getAsString(),
                Instant.ofEpochMilli(o.get("startedAt").getAsLong()),
                Instant.ofEpochMilli(o.get("endedAt").getAsLong()),
                rules(o.getAsJsonObject("rules")),
                parts,
                winner == null || winner.isJsonNull() ? null : UUID.fromString(winner.getAsString()),
                MatchRecord.EndReason.valueOf(o.get("endReason").getAsString()),
                o.get("turns").getAsInt(),
                seed(o.getAsJsonObject("seed")),
                new MatchRecord.Replay(MatchRecord.ReplayStatus.valueOf(rp.get("status").getAsString()),
                        rp.get("detail").getAsString(), rp.get("battleLogSha256").getAsString(),
                        strings(rp.getAsJsonArray("inputLog"))));
    }

    public static JsonObject rules(MatchRules r) {
        JsonObject o = new JsonObject();
        o.addProperty("gameType", r.gameType().name());
        o.addProperty("levelRule", r.levelRule().name());
        return o;
    }

    public static MatchRules rules(JsonObject o) {
        return new MatchRules(MatchRules.GameType.valueOf(o.get("gameType").getAsString()),
                MatchRules.LevelRule.valueOf(o.get("levelRule").getAsString()));
    }

    private static JsonObject seed(MatchRecord.SeedInfo s) {
        JsonObject o = new JsonObject();
        o.addProperty("serverCommitment", s.serverCommitment());
        o.addProperty("serverNonce", s.serverNonce());
        JsonObject nonces = new JsonObject();
        s.clientNonces().forEach((k, v) -> nonces.addProperty(k.toString(), v));
        o.add("clientNonces", nonces);
        JsonArray seed = new JsonArray();
        for (int i : s.seed()) seed.add(i);
        o.add("seed", seed);
        return o;
    }

    private static MatchRecord.SeedInfo seed(JsonObject o) {
        Map<UUID, String> nonces = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("clientNonces").entrySet()) {
            nonces.put(UUID.fromString(e.getKey()), e.getValue().getAsString());
        }
        JsonArray a = o.getAsJsonArray("seed");
        int[] seed = new int[a.size()];
        for (int i = 0; i < seed.length; i++) seed[i] = a.get(i).getAsInt();
        return new MatchRecord.SeedInfo(o.get("serverCommitment").getAsString(), o.get("serverNonce").getAsString(), nonces, seed);
    }

    private static JsonArray strings(List<String> list) {
        JsonArray a = new JsonArray();
        list.forEach(a::add);
        return a;
    }

    private static List<String> strings(JsonArray a) {
        List<String> list = new ArrayList<>();
        for (JsonElement e : a) list.add(e.getAsString());
        return list;
    }
}

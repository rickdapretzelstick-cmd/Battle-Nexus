package com.battlenexus.core.json;

import com.battlenexus.core.model.BattleProfile;
import com.battlenexus.core.model.Origin;
import com.battlenexus.core.model.PokemonSnapshot;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.model.StatSpread;
import com.battlenexus.core.provenance.AcquisitionMethod;
import com.battlenexus.core.provenance.OriginAttestation;
import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.provenance.ProvenanceEntry;
import com.battlenexus.core.provenance.Verdict;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Explicit JSON mapping for Battle Nexus records. Written by hand (no reflection) so the
 * stored format is stable and versioned, and decoding re-runs every constructor check:
 * a stored snapshot whose payload hash no longer matches fails to load.
 */
public final class NexusJson {
    public static final int FORMAT_VERSION = 1;

    private NexusJson() {}

    // ---- Registration ----

    public static JsonObject registration(Registration r) {
        JsonObject o = new JsonObject();
        o.addProperty("formatVersion", FORMAT_VERSION);
        o.add("snapshot", snapshot(r.snapshot()));
        o.add("verdict", verdict(r.verdict()));
        o.add("legalityProblems", strings(r.legalityProblems()));
        o.addProperty("registeredAt", r.registeredAt().toEpochMilli());
        if (!r.originAttestations().isEmpty()) {
            JsonArray atts = new JsonArray();
            for (OriginAttestation a : r.originAttestations()) {
                JsonObject j = new JsonObject();
                j.addProperty("entryHash", a.entryHash());
                j.addProperty("keyId", a.keyId());
                j.addProperty("signature", a.signature());
                atts.add(j);
            }
            o.add("originAttestations", atts);
        }
        return o;
    }

    public static List<OriginAttestation> attestations(JsonArray arr) {
        List<OriginAttestation> out = new ArrayList<>();
        if (arr == null) return out;
        for (JsonElement e : arr) {
            JsonObject j = e.getAsJsonObject();
            out.add(new OriginAttestation(j.get("entryHash").getAsString(), j.get("keyId").getAsString(), j.get("signature").getAsString()));
        }
        return out;
    }

    public static Registration registration(JsonObject o) {
        int version = o.get("formatVersion").getAsInt();
        if (version != FORMAT_VERSION) {
            throw new IllegalArgumentException("unsupported registration format " + version);
        }
        return new Registration(
                snapshot(o.getAsJsonObject("snapshot")),
                verdict(o.getAsJsonObject("verdict")),
                strings(o.getAsJsonArray("legalityProblems")),
                Instant.ofEpochMilli(o.get("registeredAt").getAsLong()),
                attestations(o.getAsJsonArray("originAttestations")));
    }

    // ---- Snapshot ----

    public static JsonObject snapshot(PokemonSnapshot s) {
        JsonObject o = new JsonObject();
        o.addProperty("pokemonUuid", s.pokemonUuid().toString());
        o.addProperty("ownerUuid", s.ownerUuid().toString());
        JsonObject origin = new JsonObject();
        origin.addProperty("type", s.origin().type().name());
        origin.addProperty("originId", s.origin().originId());
        origin.addProperty("displayName", s.origin().displayName());
        o.add("origin", origin);
        o.addProperty("cobblemonVersion", s.cobblemonVersion());
        o.addProperty("payloadFormat", s.payloadFormat());
        o.addProperty("payload", Base64.getEncoder().encodeToString(s.payload()));
        o.addProperty("payloadSha256", s.payloadSha256());
        o.add("profile", profile(s.profile()));
        o.add("provenance", chain(s.provenance()));
        o.addProperty("exportedAt", s.exportedAt().toEpochMilli());
        return o;
    }

    public static PokemonSnapshot snapshot(JsonObject o) {
        JsonObject origin = o.getAsJsonObject("origin");
        return new PokemonSnapshot(
                UUID.fromString(o.get("pokemonUuid").getAsString()),
                UUID.fromString(o.get("ownerUuid").getAsString()),
                new Origin(Origin.Type.valueOf(origin.get("type").getAsString()),
                        origin.get("originId").getAsString(), origin.get("displayName").getAsString()),
                o.get("cobblemonVersion").getAsString(),
                o.get("payloadFormat").getAsString(),
                Base64.getDecoder().decode(o.get("payload").getAsString()),
                profile(o.getAsJsonObject("profile")),
                chain(o.getAsJsonArray("provenance")),
                Instant.ofEpochMilli(o.get("exportedAt").getAsLong()),
                o.get("payloadSha256").getAsString());
    }

    // ---- Profile ----

    public static JsonObject profile(BattleProfile p) {
        JsonObject o = new JsonObject();
        o.addProperty("species", p.species());
        o.addProperty("form", p.form());
        o.addProperty("level", p.level());
        o.addProperty("nature", p.nature());
        o.addProperty("ability", p.ability());
        o.add("ivs", spread(p.ivs()));
        o.add("evs", spread(p.evs()));
        o.add("moves", strings(p.moves()));
        if (p.heldItem() != null) o.addProperty("heldItem", p.heldItem());
        o.add("aspects", strings(new ArrayList<>(p.aspects())));
        o.addProperty("shiny", p.shiny());
        return o;
    }

    public static BattleProfile profile(JsonObject o) {
        JsonElement held = o.get("heldItem");
        return new BattleProfile(
                o.get("species").getAsString(),
                o.get("form").getAsString(),
                o.get("level").getAsInt(),
                o.get("nature").getAsString(),
                o.get("ability").getAsString(),
                spread(o.getAsJsonArray("ivs")),
                spread(o.getAsJsonArray("evs")),
                strings(o.getAsJsonArray("moves")),
                held == null || held.isJsonNull() ? null : held.getAsString(),
                new HashSet<>(strings(o.getAsJsonArray("aspects"))),
                o.get("shiny").getAsBoolean());
    }

    private static JsonArray spread(StatSpread s) {
        JsonArray a = new JsonArray();
        a.add(s.hp()); a.add(s.attack()); a.add(s.defence());
        a.add(s.specialAttack()); a.add(s.specialDefence()); a.add(s.speed());
        return a;
    }

    private static StatSpread spread(JsonArray a) {
        if (a.size() != 6) throw new IllegalArgumentException("stat spread needs 6 values");
        return new StatSpread(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt(),
                a.get(3).getAsInt(), a.get(4).getAsInt(), a.get(5).getAsInt());
    }

    // ---- Provenance ----

    public static JsonArray chain(ProvenanceChain chain) {
        JsonArray a = new JsonArray();
        for (ProvenanceEntry e : chain.entries()) a.add(entry(e));
        return a;
    }

    public static ProvenanceChain chain(JsonArray a) {
        List<ProvenanceEntry> entries = new ArrayList<>();
        for (JsonElement el : a) entries.add(entry(el.getAsJsonObject()));
        return new ProvenanceChain(entries);
    }

    public static JsonObject entry(ProvenanceEntry e) {
        JsonObject o = new JsonObject();
        o.addProperty("type", e.type().name());
        if (e.method() != null) o.addProperty("method", e.method().name());
        o.addProperty("pokemonUuid", e.pokemonUuid().toString());
        o.addProperty("ownerUuid", e.ownerUuid().toString());
        o.addProperty("originId", e.originId());
        o.addProperty("timestamp", e.timestampMillis());
        o.addProperty("species", e.species());
        o.addProperty("level", e.level());
        o.addProperty("detail", e.detail());
        o.addProperty("prevHash", e.prevHash());
        o.addProperty("hash", e.hash());
        return o;
    }

    public static ProvenanceEntry entry(JsonObject o) {
        JsonElement method = o.get("method");
        return new ProvenanceEntry(
                ProvenanceEntry.Type.valueOf(o.get("type").getAsString()),
                method == null || method.isJsonNull() ? null : AcquisitionMethod.valueOf(method.getAsString()),
                UUID.fromString(o.get("pokemonUuid").getAsString()),
                UUID.fromString(o.get("ownerUuid").getAsString()),
                o.get("originId").getAsString(),
                o.get("timestamp").getAsLong(),
                o.get("species").getAsString(),
                o.get("level").getAsInt(),
                o.get("detail").getAsString(),
                o.get("prevHash").getAsString(),
                o.get("hash").getAsString());
    }

    // ---- Verdict ----

    public static JsonObject verdict(Verdict v) {
        JsonObject o = new JsonObject();
        o.addProperty("status", v.status().name());
        if (v.method() != null) o.addProperty("method", v.method().name());
        o.add("reasons", strings(v.reasons()));
        return o;
    }

    public static Verdict verdict(JsonObject o) {
        JsonElement method = o.get("method");
        return new Verdict(Verdict.Status.valueOf(o.get("status").getAsString()),
                method == null || method.isJsonNull() ? null : AcquisitionMethod.valueOf(method.getAsString()),
                strings(o.getAsJsonArray("reasons")));
    }

    // ---- helpers ----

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

    @SuppressWarnings("unused")
    private static Set<String> stringSet(JsonArray a) {
        return new HashSet<>(strings(a));
    }
}

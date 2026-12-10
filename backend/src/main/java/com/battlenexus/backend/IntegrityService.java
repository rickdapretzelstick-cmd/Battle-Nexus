package com.battlenexus.backend;

import com.battlenexus.core.crypto.Ed25519;
import com.battlenexus.core.json.MatchJson;
import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.provenance.OriginAttestation;
import com.battlenexus.core.provenance.ProvenanceEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Phase 5: what the backend can vouch for, and the public Integration API other servers and websites use.
 *
 * <ul>
 *   <li><b>Anchoring</b>: the first time a Pokémon's history reaches the backend it is recorded. Later
 *       uploads must extend that history, so a duplicated Pokémon, a rewritten history, or an old snapshot
 *       of a Pokémon that has since been traded away is refused.</li>
 *   <li><b>ORIGIN servers</b>: dedicated servers whose signing keys an admin trusts. Their signatures on a
 *       provenance entry ("caught on my server") are checked here.</li>
 *   <li><b>Signed export</b>: a registration plus the backend's signature, checkable by anyone with the
 *       public key from {@code /v1/keys}.</li>
 * </ul>
 */
public final class IntegrityService {
    private final BackendService core;

    public IntegrityService(BackendService core) {
        this.core = core;
        core.registrationHooks(this::checkAndAnchor, this::originVerified);
    }

    private BackendStore store() { return core.store(); }

    // ------------------------------------------------------------------ anchoring

    /** Refuses a registration whose history contradicts what was anchored; anchors it otherwise. Call under the core lock. */
    void checkAndAnchor(Registration r) {
        List<String> hashes = r.snapshot().provenance().entries().stream().map(ProvenanceEntry::hash).toList();
        if (hashes.isEmpty()) return; // nothing to anchor: such Pokémon are UNKNOWN and never ranked
        String key = "anchors/" + r.snapshot().pokemonUuid();
        JsonObject anchor = store().doc(key);
        Instant now = core.clockNow();
        if (anchor != null) {
            List<String> anchored = new ArrayList<>();
            anchor.getAsJsonArray("hashes").forEach(e -> anchored.add(e.getAsString()));
            boolean extendsAnchor = hashes.size() >= anchored.size() && hashes.subList(0, anchored.size()).equals(anchored);
            if (!extendsAnchor) {
                boolean stale = anchored.size() > hashes.size() && anchored.subList(0, hashes.size()).equals(hashes);
                throw ApiException.conflict(stale
                        ? "this Pokémon has newer history on record (it was traded or changed since this snapshot); register it again from the game it is in now"
                        : "this Pokémon's history differs from the history first recorded on " + anchor.get("first").getAsString()
                          + "; a duplicated or edited Pokémon cannot be registered");
            }
            if (hashes.size() == anchored.size()) return;
        } else {
            anchor = new JsonObject();
            anchor.addProperty("first", now.toString());
        }
        JsonArray arr = new JsonArray();
        hashes.forEach(arr::add);
        anchor.add("hashes", arr);
        anchor.addProperty("owner", r.snapshot().ownerUuid().toString());
        anchor.addProperty("updated", now.toString());
        store().putDoc(key, anchor);
    }

    String anchoredAt(UUID pokemon) {
        JsonObject a = store().doc("anchors/" + pokemon);
        return a == null ? null : a.get("first").getAsString();
    }

    // ------------------------------------------------------------------ ORIGIN servers

    /** Names of trusted ORIGIN servers that vouch for an entry of this registration's history. */
    List<String> originVerified(Registration r) {
        List<String> names = new ArrayList<>();
        for (OriginAttestation a : r.originAttestations()) {
            JsonObject origin = store().doc("origins/" + a.keyId());
            if (origin == null || !origin.has("publicKey")) continue; // unknown or revoked
            String pub = origin.get("publicKey").getAsString();
            for (ProvenanceEntry e : r.snapshot().provenance().entries()) {
                if (a.verifies(e, pub)) {
                    String n = origin.get("name").getAsString();
                    if (!names.contains(n)) names.add(n);
                }
            }
        }
        return names;
    }

    synchronized JsonObject trustOrigin(String name, String publicKey) {
        if (!looksLikeKey(publicKey)) throw ApiException.badRequest("not an Ed25519 public key");
        String id = Ed25519.keyId(publicKey);
        JsonObject o = new JsonObject();
        o.addProperty("keyId", id);
        o.addProperty("name", name);
        o.addProperty("publicKey", publicKey.trim());
        o.addProperty("trustedAt", core.clockNow().toString());
        store().putDoc("origins/" + id, o);
        return o;
    }

    synchronized JsonObject untrustOrigin(String keyId) {
        JsonObject o = store().doc("origins/" + keyId);
        if (o == null) throw ApiException.notFound("no trusted origin " + keyId);
        o.addProperty("revokedAt", core.clockNow().toString());
        store().putDoc("revoked-origins/" + keyId, o);
        store().putDoc("origins/" + keyId, revokedMarker());
        return o;
    }

    private static JsonObject revokedMarker() {
        // Kept as a document with no key, so lookups treat it as untrusted.
        return new JsonObject();
    }

    private static boolean looksLikeKey(String b64) {
        try {
            java.security.KeyFactory.getInstance("Ed25519").generatePublic(
                    new java.security.spec.X509EncodedKeySpec(java.util.Base64.getDecoder().decode(b64.trim())));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public JsonObject origins() {
        JsonArray arr = new JsonArray();
        for (String k : store().docKeys("origins/")) {
            JsonObject o = store().doc(k);
            if (o.has("publicKey")) arr.add(o);
        }
        JsonObject out = new JsonObject();
        out.add("origins", arr);
        return out;
    }

    // ------------------------------------------------------------------ signed export

    static String exportText(Registration r, String anchoredAt, List<String> origins) {
        return String.join("\n", "battle-nexus-registration-v1", r.snapshot().snapshotHash(), r.snapshot().pokemonUuid().toString(),
                r.snapshot().ownerUuid().toString(), r.verdict().status().name(), String.valueOf(anchoredAt), String.join(",", origins));
    }

    /** One of the caller's registrations with the backend's signature. */
    public JsonObject export(BackendService.Caller c, String key) {
        synchronized (core) {
            String json = store().registrations(c.uuid()).get(key);
            if (json == null) throw ApiException.notFound("no registration " + key);
            Registration r = NexusJson.registration(JsonParser.parseString(json).getAsJsonObject());
            String anchoredAt = anchoredAt(r.snapshot().pokemonUuid());
            List<String> origins = originVerified(r);
            JsonObject o = new JsonObject();
            o.add("registration", NexusJson.registration(r));
            o.addProperty("anchoredAt", anchoredAt);
            JsonArray oa = new JsonArray();
            origins.forEach(oa::add);
            o.add("originVerified", oa);
            o.addProperty("signature", core.signer().sign(exportText(r, anchoredAt, origins)));
            o.addProperty("publicKey", core.signer().publicKeyBase64());
            return o;
        }
    }

    /** Integration API: checks an export made by this backend (signature, payload hash, and that it is still current). */
    public JsonObject verifyExport(JsonObject export) {
        JsonObject out = new JsonObject();
        List<String> problems = new ArrayList<>();
        Registration r = null;
        try {
            r = NexusJson.registration(export.getAsJsonObject("registration"));
        } catch (RuntimeException e) {
            problems.add("registration does not parse or its payload was edited: " + e.getMessage());
        }
        if (r != null) {
            String anchoredAt = export.has("anchoredAt") && !export.get("anchoredAt").isJsonNull() ? export.get("anchoredAt").getAsString() : null;
            List<String> origins = new ArrayList<>();
            if (export.has("originVerified")) export.getAsJsonArray("originVerified").forEach(e -> origins.add(e.getAsString()));
            String sig = export.has("signature") ? export.get("signature").getAsString() : "";
            if (!ReceiptSigner.verify(core.signer().publicKeyBase64(), exportText(r, anchoredAt, origins), sig)) {
                problems.add("signature is not from this backend, or the export was changed");
            }
            synchronized (core) {
                JsonObject anchor = store().doc("anchors/" + r.snapshot().pokemonUuid());
                if (anchor != null && anchor.getAsJsonArray("hashes").size() > r.snapshot().provenance().entries().size()) {
                    out.addProperty("superseded", true); // the Pokémon has moved on since (traded, evolved…)
                }
            }
            out.addProperty("species", r.snapshot().profile().species());
            out.addProperty("owner", r.snapshot().ownerUuid().toString());
            out.addProperty("verdict", r.verdict().status().name());
        }
        out.addProperty("valid", problems.isEmpty());
        JsonArray p = new JsonArray();
        problems.forEach(p::add);
        out.add("problems", p);
        return out;
    }

    // ------------------------------------------------------------------ public read API

    public JsonObject publicPlayer(String name) {
        synchronized (core) {
            UUID u = store().findByName(name).orElseThrow(() -> ApiException.notFound("no such player"));
            JsonObject o = new JsonObject();
            o.addProperty("uuid", u.toString());
            o.addProperty("name", store().name(u));
            JsonObject ratings = new JsonObject();
            store().ratingsOf(u).forEach((f, r) -> {
                BackendStore.StoredRating e = core.effective(r);
                JsonObject j = new JsonObject();
                j.addProperty("rating", Math.round(e.rating().rating() * 10) / 10.0);
                j.addProperty("deviation", Math.round(e.rating().deviation() * 10) / 10.0);
                j.addProperty("games", e.games());
                ratings.add(f, j);
            });
            o.add("ratings", ratings);
            return o;
        }
    }

    /** A confirmed match: what both players' games agreed on, plus the signed receipt. */
    public JsonObject publicMatch(String matchId) {
        synchronized (core) {
            BackendStore.MatchEntry e = store().match(matchId);
            if (e == null || !e.status().equals("CONFIRMED")) throw ApiException.notFound("no confirmed match " + matchId);
            JsonObject o = new JsonObject();
            o.addProperty("matchId", matchId);
            o.addProperty("status", e.status());
            o.addProperty("receipt", e.receipt());
            String first = store().docKeys("records/" + matchId + "/").stream().findFirst().orElse(null);
            if (first != null) {
                JsonObject rec = store().doc(first);
                JsonObject summary = new JsonObject();
                summary.add("rules", rec.get("rules"));
                summary.add("winner", rec.get("winner"));
                summary.add("endReason", rec.get("endReason"));
                summary.add("turns", rec.get("turns"));
                JsonArray players = new JsonArray();
                for (JsonElement p : rec.getAsJsonArray("participants")) {
                    JsonObject pj = new JsonObject();
                    pj.add("uuid", p.getAsJsonObject().get("uuid"));
                    pj.add("name", p.getAsJsonObject().get("name"));
                    pj.add("team", p.getAsJsonObject().get("teamSpecies"));
                    players.add(pj);
                }
                summary.add("participants", players);
                o.add("summary", summary);
                o.addProperty("receiptText", BackendService.receiptText(MatchJson.record(rec)));
            }
            return o;
        }
    }
}

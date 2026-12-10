package com.battlenexus.backend;

import com.battlenexus.core.json.MatchJson;
import com.battlenexus.core.match.MatchRecord;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Admin actions, behind a token given at startup ({@code --admin-token} or {@code NEXUS_ADMIN_TOKEN}).
 * Without a token every admin call is refused: there is no default.
 */
public final class AdminService {
    private final BackendService core;
    private final IntegrityService integrity;
    private final CompetitionService competition;
    private final String token;

    public AdminService(BackendService core, IntegrityService integrity, CompetitionService competition, String token) {
        this.core = core;
        this.integrity = integrity;
        this.competition = competition;
        this.token = token == null || token.isBlank() ? null : token;
    }

    public void check(String presented) {
        if (token == null) throw ApiException.forbidden("admin API is disabled (start the backend with --admin-token)");
        if (presented == null || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), presented.getBytes(StandardCharsets.UTF_8))) {
            throw ApiException.forbidden("bad admin token");
        }
    }

    /** Disputed matches, with what each side's game reported. */
    public JsonObject disputes() {
        synchronized (core) {
            JsonArray arr = new JsonArray();
            for (BackendStore.MatchEntry e : core.store().matchesWithStatus("DISPUTED")) {
                JsonObject o = new JsonObject();
                o.addProperty("matchId", e.matchId());
                o.addProperty("reason", e.reason());
                JsonObject reports = new JsonObject();
                for (String key : core.store().docKeys("records/" + e.matchId() + "/")) {
                    reports.add(key.substring(key.lastIndexOf('/') + 1), core.store().doc(key));
                }
                o.add("reports", reports);
                arr.add(o);
            }
            JsonObject out = new JsonObject();
            out.add("disputes", arr);
            return out;
        }
    }

    /** {matchId, decision: "confirm"|"void", acceptReportOf: uuid (for confirm), note} */
    public JsonObject resolve(JsonObject body) {
        String matchId = body.get("matchId").getAsString();
        String decision = body.get("decision").getAsString();
        String note = "resolved by admin" + (body.has("note") ? ": " + body.get("note").getAsString() : "");
        MatchRecord accepted = null;
        if (decision.equals("confirm")) {
            if (!body.has("acceptReportOf")) throw ApiException.badRequest("confirm needs acceptReportOf (whose report is correct)");
            JsonObject rec = core.store().doc("records/" + matchId + "/" + body.get("acceptReportOf").getAsString());
            if (rec == null) throw ApiException.notFound("that player did not report this match");
            accepted = MatchJson.record(rec);
        } else if (!decision.equals("void")) {
            throw ApiException.badRequest("decision must be confirm or void");
        }
        return core.resolveMatch(matchId, accepted, note);
    }

    public JsonObject rollSeason(JsonObject body) { return competition.rollSeason(body); }

    public JsonObject trustOrigin(JsonObject body) {
        return integrity.trustOrigin(body.get("name").getAsString(), body.get("publicKey").getAsString());
    }

    public JsonObject untrustOrigin(JsonObject body) {
        return integrity.untrustOrigin(body.get("keyId").getAsString());
    }
}

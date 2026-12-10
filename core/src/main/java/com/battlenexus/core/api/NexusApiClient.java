package com.battlenexus.core.api;

import com.battlenexus.core.json.MatchJson;
import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.core.model.Registration;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

/**
 * Blocking client for the Nexus Backend API ({@link NexusApi}). Call it off the game thread.
 * Logging in needs one step only the game can do (Mojang's joinServer), so it is passed in.
 */
public final class NexusApiClient {
    /** Tells Mojang "this player is joining server {@code serverId}", proving the account without sharing its token. */
    @FunctionalInterface
    public interface JoinServer {
        void join(String serverId) throws Exception;
    }

    /** The backend answered with an error, or could not be reached (status 0). */
    public static final class ApiError extends IOException {
        public final int status;

        public ApiError(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private final String base;
    private final HttpClient http;
    private volatile String token;
    private volatile UUID uuid;
    private volatile String name;

    public NexusApiClient(String baseUrl) {
        this.base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    public boolean loggedIn() { return token != null; }
    public UUID uuid() { return uuid; }
    public String name() { return name; }
    public String baseUrl() { return base; }

    public JsonObject login(String playerName, JoinServer joinServer) throws IOException {
        JsonObject req = new JsonObject();
        req.addProperty("name", playerName);
        String serverId = send("POST", "/v1/auth/challenge", req, false).get("serverId").getAsString();
        try {
            joinServer.join(serverId);
        } catch (Exception e) {
            throw new ApiError(0, "Mojang session check failed: " + e.getMessage());
        }
        req.addProperty("serverId", serverId);
        JsonObject out = send("POST", "/v1/auth/verify", req, false);
        token = out.get("token").getAsString();
        uuid = UUID.fromString(out.get("uuid").getAsString());
        name = out.get("name").getAsString();
        return out;
    }

    public void logout() { token = null; }

    public JsonObject me() throws IOException { return send("GET", "/v1/me", null, true); }

    public JsonObject presence(String world) throws IOException {
        return send("POST", "/v1/presence", obj("world", world), true);
    }

    public JsonObject registrations() throws IOException { return send("GET", "/v1/registrations", null, true); }

    public JsonObject putRegistration(Registration r) throws IOException {
        return send("PUT", "/v1/registrations", NexusJson.registration(r), true);
    }

    public JsonObject removeRegistration(String key) throws IOException {
        return send("DELETE", "/v1/registrations?key=" + enc(key), null, true);
    }

    public JsonObject registrationsOf(UUID player) throws IOException {
        return send("GET", "/v1/registrations/of?uuid=" + player, null, true);
    }

    public JsonObject friends() throws IOException { return send("GET", "/v1/friends", null, true); }
    public JsonObject friendRequest(String playerName) throws IOException { return send("POST", "/v1/friends/request", obj("name", playerName), true); }
    public JsonObject friendAccept(UUID player) throws IOException { return send("POST", "/v1/friends/accept", obj("uuid", player.toString()), true); }
    public JsonObject friendRemove(UUID player) throws IOException { return send("POST", "/v1/friends/remove", obj("uuid", player.toString()), true); }

    public JsonObject challenge(UUID to, MatchRules rules) throws IOException {
        JsonObject o = obj("to", to.toString());
        o.add("rules", MatchJson.rules(rules));
        return send("POST", "/v1/challenges", o, true);
    }

    public JsonObject challenges() throws IOException { return send("GET", "/v1/challenges", null, true); }

    public JsonObject answerChallenge(String id, boolean accept) throws IOException {
        JsonObject o = obj("id", id);
        o.addProperty("accept", accept);
        return send("POST", "/v1/challenges/answer", o, true);
    }

    public JsonObject cancelChallenge(String id) throws IOException { return send("POST", "/v1/challenges/cancel", obj("id", id), true); }
    /** The host world timed out {@code player} for not picking a team. */
    public JsonObject reportNoPick(String id, java.util.UUID player) throws IOException {
        return send("POST", "/v1/challenges/cancel", obj("id", id, "reason", "nopick:" + player), true);
    }
    public JsonObject signal(String id, String payload) throws IOException { return send("POST", "/v1/signal", obj("id", id, "payload", payload), true); }
    public JsonObject signals(String id, int after) throws IOException { return send("GET", "/v1/signal?id=" + enc(id) + "&after=" + after, null, true); }

    public JsonObject queueJoin(String format) throws IOException { return send("POST", "/v1/queue/join", obj("format", format), true); }
    /** {@code canHost}: the player is in a world of their own and can open it for the match. */
    public JsonObject queueJoin(String format, boolean canHost) throws IOException {
        JsonObject body = obj("format", format);
        body.addProperty("canHost", canHost);
        return send("POST", "/v1/queue/join", body, true);
    }
    public JsonObject queueLeave() throws IOException { return send("POST", "/v1/queue/leave", new JsonObject(), true); }
    public JsonObject queueStatus() throws IOException { return send("GET", "/v1/queue", null, true); }

    public JsonObject report(MatchRecord record) throws IOException {
        JsonObject o = new JsonObject();
        o.add("record", MatchJson.record(record));
        return send("POST", "/v1/matches/report", o, true);
    }

    public JsonObject leaderboard(String format, int top) throws IOException {
        return send("GET", "/v1/ratings?format=" + enc(format) + "&top=" + top, null, false);
    }

    public JsonObject keys() throws IOException { return send("GET", "/v1/keys", null, false); }

    /** Host only: a relay token for an accepted match ({@code token}, {@code port}); the relay runs on the backend's host. */
    public JsonObject relayOpen(String challengeId) throws IOException { return send("POST", "/v1/relay/open", obj("id", challengeId), true); }

    /** The host name of the backend, which is also where its relay listens. */
    public String relayHost() { return URI.create(base).getHost(); }

    public JsonObject tournaments() throws IOException { return send("GET", "/v1/tournaments", null, false); }
    public JsonObject tournament(String id) throws IOException { return send("GET", "/v1/tournaments?id=" + enc(id), null, false); }

    public JsonObject tournamentCreate(String name, String format, int maxPlayers) throws IOException {
        JsonObject o = obj("name", name, "format", format);
        o.addProperty("maxPlayers", maxPlayers);
        return send("POST", "/v1/tournaments", o, true);
    }

    public JsonObject tournamentJoin(String id) throws IOException { return send("POST", "/v1/tournaments/join", obj("id", id), true); }
    public JsonObject tournamentLeave(String id) throws IOException { return send("POST", "/v1/tournaments/leave", obj("id", id), true); }
    public JsonObject tournamentStart(String id) throws IOException { return send("POST", "/v1/tournaments/start", obj("id", id), true); }

    public JsonObject seasons() throws IOException { return send("GET", "/v1/seasons", null, false); }
    public JsonObject season(int n) throws IOException { return send("GET", "/v1/seasons?n=" + n, null, false); }

    private JsonObject send(String method, String path, JsonObject body, boolean auth) throws IOException {
        if (auth && token == null) throw new ApiError(401, "not logged in to the Nexus backend");
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        if (auth) b.header("Authorization", "Bearer " + token);
        HttpResponse<String> r;
        try {
            r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiError(0, "interrupted");
        } catch (IOException e) {
            throw new ApiError(0, "backend unreachable at " + base + ": " + e.getMessage());
        }
        JsonObject out;
        try {
            out = JsonParser.parseString(r.body()).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new ApiError(r.statusCode(), "backend sent a non-JSON reply (HTTP " + r.statusCode() + ")");
        }
        if (r.statusCode() == 401 && auth) token = null; // session expired: log in again
        if (r.statusCode() / 100 != 2) {
            throw new ApiError(r.statusCode(), out.has("error") ? out.get("error").getAsString() : "HTTP " + r.statusCode());
        }
        return out;
    }

    private static JsonObject obj(String... kv) {
        JsonObject o = new JsonObject();
        for (int i = 0; i < kv.length; i += 2) o.addProperty(kv[i], kv[i + 1]);
        return o;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}

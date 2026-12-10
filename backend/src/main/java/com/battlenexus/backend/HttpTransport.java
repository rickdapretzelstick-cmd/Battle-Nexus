package com.battlenexus.backend;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

/** Serves {@link BackendService} over HTTP with the JDK's built-in server. */
public final class HttpTransport {
    private static final int MAX_BODY = 256 * 1024;

    private final Backend backend;
    private final BackendService service;
    private HttpServer server;

    /** Core API only, with the admin API disabled. */
    public HttpTransport(BackendService service) {
        this(new Backend(service, null));
    }

    public HttpTransport(Backend backend) {
        this.backend = backend;
        this.service = backend.core;
    }

    public void start(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress(port), 0);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.createContext("/v1/", this::handle);
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public void stop() {
        if (server != null) server.stop(0);
    }

    private void handle(HttpExchange ex) throws IOException {
        int status = 200;
        JsonObject out;
        try {
            out = route(ex);
        } catch (ApiException e) {
            status = e.status();
            out = error(e.getMessage());
        } catch (RuntimeException e) {
            status = 500;
            out = error("internal error");
            System.err.println("[backend] " + ex.getRequestMethod() + " " + ex.getRequestURI() + " failed: " + e);
        }
        byte[] bytes = out.toString().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private JsonObject route(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        Map<String, String> q = query(ex.getRequestURI().getRawQuery());
        JsonObject body = method.equals("GET") || method.equals("DELETE") ? new JsonObject() : body(ex);

        // Public endpoints.
        switch (method + " " + path) {
            case "POST /v1/auth/challenge": return service.authChallenge(body);
            case "POST /v1/auth/verify": return service.authVerify(body);
            case "GET /v1/keys": return service.keys();
            case "GET /v1/ratings": return service.leaderboard(required(q, "format"), Integer.parseInt(q.getOrDefault("top", "50")));
            // Integration API: public, read-only, for other servers and websites.
            case "GET /v1/public/player": return backend.integrity.publicPlayer(required(q, "name"));
            case "GET /v1/public/match": return backend.integrity.publicMatch(required(q, "id"));
            case "POST /v1/public/verify-registration": return backend.integrity.verifyExport(body);
            case "GET /v1/origins": return backend.integrity.origins();
            case "GET /v1/tournaments": return q.containsKey("id") ? backend.competition.get(q.get("id")) : backend.competition.list();
            case "GET /v1/seasons": return q.containsKey("n") ? backend.competition.season(Integer.parseInt(q.get("n"))) : backend.competition.seasons();
            default: break;
        }

        if (path.startsWith("/v1/admin/")) {
            backend.admin.check(ex.getRequestHeaders().getFirst("X-Admin-Token"));
            return switch (method + " " + path) {
                case "GET /v1/admin/disputes" -> backend.admin.disputes();
                case "POST /v1/admin/resolve" -> backend.admin.resolve(body);
                case "POST /v1/admin/season/roll" -> backend.admin.rollSeason(body);
                case "POST /v1/admin/origins/trust" -> backend.admin.trustOrigin(body);
                case "POST /v1/admin/origins/revoke" -> backend.admin.untrustOrigin(body);
                default -> throw ApiException.notFound("no such endpoint: " + method + " " + path);
            };
        }

        String auth = ex.getRequestHeaders().getFirst("Authorization");
        BackendService.Caller c = service.authenticate(auth != null && auth.startsWith("Bearer ") ? auth.substring(7) : null);
        return switch (method + " " + path) {
            case "GET /v1/me" -> service.me(c);
            case "POST /v1/presence" -> service.presence(c, body);
            case "GET /v1/registrations" -> service.registrations(c);
            case "PUT /v1/registrations" -> service.putRegistration(c, body);
            case "DELETE /v1/registrations" -> service.removeRegistration(c, required(q, "key"));
            case "GET /v1/registrations/of" -> service.registrationsOf(c, parseUuid(required(q, "uuid")));
            case "GET /v1/friends" -> service.friends(c);
            case "POST /v1/friends/request" -> service.friendRequest(c, body);
            case "POST /v1/friends/accept" -> service.friendAccept(c, body);
            case "POST /v1/friends/remove" -> service.friendRemove(c, body);
            case "POST /v1/challenges" -> service.challenge(c, body);
            case "GET /v1/challenges" -> service.challenges(c);
            case "POST /v1/challenges/answer" -> service.answerChallenge(c, body);
            case "POST /v1/challenges/cancel" -> service.cancelChallenge(c, body);
            case "POST /v1/signal" -> service.signal(c, body);
            case "GET /v1/signal" -> service.signals(c, required(q, "id"), Integer.parseInt(q.getOrDefault("after", "0")));
            case "POST /v1/relay/open" -> service.relayOpen(c, body);
            case "POST /v1/queue/join" -> service.queueJoin(c, body);
            case "POST /v1/queue/leave" -> service.queueLeave(c);
            case "GET /v1/queue" -> service.queueStatus(c);
            case "POST /v1/matches/report" -> service.reportMatch(c, body);
            case "GET /v1/matches/mine" -> service.myMatches(c);
            case "GET /v1/registrations/export" -> backend.integrity.export(c, required(q, "key"));
            case "POST /v1/tournaments" -> backend.competition.create(c, body);
            case "POST /v1/tournaments/join" -> backend.competition.join(c, body);
            case "POST /v1/tournaments/leave" -> backend.competition.leave(c, body);
            case "POST /v1/tournaments/start" -> backend.competition.start(c, body);
            default -> throw ApiException.notFound("no such endpoint: " + method + " " + path);
        };
    }

    private static JsonObject body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] data = in.readNBytes(MAX_BODY + 1);
            if (data.length > MAX_BODY) throw ApiException.badRequest("body too large");
            if (data.length == 0) return new JsonObject();
            try {
                return JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (RuntimeException e) {
                throw ApiException.badRequest("body is not a JSON object");
            }
        }
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null) return m;
        for (String kv : raw.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0) m.put(URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8), URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
        }
        return m;
    }

    private static String required(Map<String, String> q, String key) {
        String v = q.get(key);
        if (v == null || v.isBlank()) throw ApiException.badRequest("missing query parameter " + key);
        return v;
    }

    private static UUID parseUuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("bad uuid");
        }
    }

    private static JsonObject error(String message) {
        JsonObject o = new JsonObject();
        o.addProperty("error", message);
        return o;
    }
}

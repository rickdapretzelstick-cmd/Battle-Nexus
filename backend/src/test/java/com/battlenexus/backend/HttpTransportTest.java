package com.battlenexus.backend;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;

import static org.junit.jupiter.api.Assertions.*;

/** The real HTTP server on a random local port, called with a real HTTP client. */
class HttpTransportTest {
    HttpTransport http;
    HttpClient client = HttpClient.newHttpClient();
    String base;

    @BeforeEach
    void start() throws Exception {
        BackendService service = new BackendService(new BackendStore(null), new BackendServiceTest.TestVerifier(),
                ReceiptSigner.ephemeral(), Clock.systemUTC());
        http = new HttpTransport(service);
        http.start(0);
        base = "http://127.0.0.1:" + http.port();
    }

    @AfterEach
    void stop() {
        http.stop();
    }

    HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) b.header("Authorization", "Bearer " + token);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    JsonObject json(HttpResponse<String> r) {
        return JsonParser.parseString(r.body()).getAsJsonObject();
    }

    String login(String name) throws Exception {
        String serverId = json(call("POST", "/v1/auth/challenge", null, "{}")).get("serverId").getAsString();
        HttpResponse<String> r = call("POST", "/v1/auth/verify", null, "{\"name\":\"" + name + "\",\"serverId\":\"" + serverId + "\"}");
        assertEquals(200, r.statusCode(), r.body());
        return json(r).get("token").getAsString();
    }

    @Test
    void endToEndOverHttp() throws Exception {
        assertEquals(401, call("GET", "/v1/me", null, null).statusCode());
        String ash = login("Ash");
        String misty = login("Misty");
        assertEquals("Ash", json(call("GET", "/v1/me", ash, null)).get("name").getAsString());

        assertEquals(200, call("POST", "/v1/friends/request", ash, "{\"name\":\"Misty\"}").statusCode());
        String ashUuid = json(call("GET", "/v1/me", ash, null)).get("uuid").getAsString();
        assertEquals(200, call("POST", "/v1/friends/accept", misty, "{\"uuid\":\"" + ashUuid + "\"}").statusCode());
        assertEquals(1, json(call("GET", "/v1/friends", misty, null)).getAsJsonArray("friends").size());

        HttpResponse<String> bad = call("POST", "/v1/friends/request", ash, "not json");
        assertEquals(400, bad.statusCode());
        assertTrue(json(bad).has("error"));
        assertEquals(404, call("GET", "/v1/nope", ash, null).statusCode());
        assertEquals(200, call("GET", "/v1/ratings?format=singles-50", null, null).statusCode());
        assertEquals("Ed25519", json(call("GET", "/v1/keys", null, null)).get("algorithm").getAsString());
    }
}

package com.battlenexus.backend;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Proves who a player is. The real one asks Mojang's session server: the player's game has just
 * called {@code joinServer} with a random serverId we issued, which only the owner of that Minecraft
 * account can do. This is the same handshake online-mode Minecraft servers use.
 */
public interface IdentityVerifier {
    record Identity(UUID uuid, String name) {}

    Optional<Identity> hasJoined(String name, String serverId);

    /** Production: Mojang's session server. */
    final class Mojang implements IdentityVerifier {
        private static final String URL = "https://sessionserver.mojang.com/session/minecraft/hasJoined";
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

        @Override
        public Optional<Identity> hasJoined(String name, String serverId) {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(URL + "?username=" + URLEncoder.encode(name, StandardCharsets.UTF_8)
                        + "&serverId=" + URLEncoder.encode(serverId, StandardCharsets.UTF_8))).timeout(Duration.ofSeconds(5)).GET().build();
                HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() != 200 || res.body().isBlank()) return Optional.empty();
                JsonObject o = JsonParser.parseString(res.body()).getAsJsonObject();
                String id = o.get("id").getAsString();
                UUID uuid = UUID.fromString(id.replaceFirst("(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})", "$1-$2-$3-$4-$5"));
                return Optional.of(new Identity(uuid, o.get("name").getAsString()));
            } catch (Exception e) {
                return Optional.empty();
            }
        }
    }

    /**
     * 🧪 DEVELOPMENT ONLY (--dev-offline). Trusts the name and derives the offline-mode UUID, exactly
     * like an offline-mode Minecraft server. Anyone can claim any name. Never run a public backend this way.
     */
    final class OfflineDev implements IdentityVerifier {
        @Override
        public Optional<Identity> hasJoined(String name, String serverId) {
            UUID uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
            return Optional.of(new Identity(uuid, name));
        }
    }
}

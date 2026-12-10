package com.battlenexus.core.identity;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Decides whether Mojang signed a player certificate. In the game this is Minecraft's own validator
 * (it already holds Mojang's keys); elsewhere (the leaderboard crawler) it is {@link #ofKeys} with keys
 * from {@link #fetchMojangKeys()}.
 */
@FunctionalInterface
public interface MojangTrust {
    boolean vouches(byte[] payload, byte[] signature);

    /** Mojang's published key list (the same endpoint Minecraft reads at startup). */
    String PUBLIC_KEYS_URL = "https://api.minecraftservices.com/publickeys";

    /** Trusts a signature made by any of these RSA keys, with SHA1withRSA as Mojang signs certificates. */
    static MojangTrust ofKeys(List<PublicKey> keys) {
        List<PublicKey> copy = List.copyOf(keys);
        return (payload, signature) -> {
            for (PublicKey k : copy) {
                try {
                    Signature s = Signature.getInstance("SHA1withRSA");
                    s.initVerify(k);
                    s.update(payload);
                    if (s.verify(signature)) return true;
                } catch (GeneralSecurityException | RuntimeException ignored) {
                    // try the next key
                }
            }
            return false;
        };
    }

    /** Reads {@code playerCertificateKeys} from the publickeys JSON. */
    static List<PublicKey> parseMojangKeys(String json) throws GeneralSecurityException {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        List<PublicKey> keys = new ArrayList<>();
        KeyFactory rsa = KeyFactory.getInstance("RSA");
        for (JsonElement e : o.getAsJsonArray("playerCertificateKeys")) {
            byte[] der = Base64.getDecoder().decode(e.getAsJsonObject().get("publicKey").getAsString());
            keys.add(rsa.generatePublic(new X509EncodedKeySpec(der)));
        }
        return keys;
    }

    static List<PublicKey> fetchMojangKeys() throws Exception {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(PUBLIC_KEYS_URL)).timeout(Duration.ofSeconds(15)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new IllegalStateException("Mojang key list: HTTP " + r.statusCode());
        return parseMojangKeys(r.body());
    }
}

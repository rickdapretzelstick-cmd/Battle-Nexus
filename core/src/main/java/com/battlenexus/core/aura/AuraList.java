package com.battlenexus.core.aura;

import com.battlenexus.core.crypto.Ed25519;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.security.PrivateKey;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Who has which aura, signed by the creator's private key. Every game checks the signature against
 * {@link #CREATOR_KEY}, so a list changed by anyone else is ignored: only the holder of that key decides.
 * Players are matched by Minecraft name (case ignored); names in online battles are Mojang-proven.
 */
public final class AuraList {
    /** The creator's public key (Ed25519, X.509, base64). Its private half stays on the creator's computer. */
    public static final String CREATOR_KEY = "MCowBQYDK2VwAyEAmuh742IEfqP8cjDcQ0n6q6QBpyKus3XE/ggSsVwRNJo=";

    private final long version;
    private final Map<String, Aura> byName; // lower-case name -> aura
    private final Map<String, String> display; // lower-case name -> name as written

    private AuraList(long version, Map<String, Aura> byName, Map<String, String> display) {
        this.version = version;
        this.byName = Collections.unmodifiableMap(byName);
        this.display = Collections.unmodifiableMap(display);
    }

    public static AuraList empty() { return new AuraList(0, new TreeMap<>(), new TreeMap<>()); }

    public long version() { return version; }
    public Map<String, Aura> entries() { return byName; }
    public String displayName(String key) { return display.getOrDefault(key, key); }

    /** The aura for this Minecraft name, or null. */
    public Aura of(String name) {
        return name == null ? null : byName.get(name.toLowerCase(Locale.ROOT));
    }

    public AuraList with(String name, Aura aura) {
        Map<String, Aura> m = new TreeMap<>(byName);
        Map<String, String> d = new TreeMap<>(display);
        String k = name.toLowerCase(Locale.ROOT);
        if (aura == null) { m.remove(k); d.remove(k); } else { m.put(k, aura); d.put(k, name); }
        return new AuraList(version + 1, m, d);
    }

    /** Exactly what is signed: changing any name, aura or the version breaks the signature. */
    public String canonical() {
        StringBuilder b = new StringBuilder("battle-nexus-auras/1\n").append(version).append('\n');
        for (var e : byName.entrySet()) b.append(e.getValue().id).append(':').append(e.getKey()).append('\n');
        return b.toString();
    }

    public String toSignedJson(PrivateKey key, String publicB64) {
        JsonObject o = new JsonObject();
        o.addProperty("version", version);
        JsonArray arr = new JsonArray();
        for (var e : byName.entrySet()) {
            JsonObject x = new JsonObject();
            x.addProperty("name", displayName(e.getKey()));
            x.addProperty("aura", e.getValue().id);
            arr.add(x);
        }
        o.add("auras", arr);
        o.addProperty("key", Ed25519.keyId(publicB64));
        o.addProperty("signature", Ed25519.sign(key, canonical()));
        return new com.google.gson.GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(o) + "\n";
    }

    /** Parses without checking the signature (the creator's tool, editing its own file). */
    public static AuraList parseUnchecked(String json) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        Map<String, Aura> m = new TreeMap<>();
        Map<String, String> d = new TreeMap<>();
        for (var el : o.getAsJsonArray("auras")) {
            JsonObject x = el.getAsJsonObject();
            Aura a = Aura.byId(x.get("aura").getAsString());
            String name = x.get("name").getAsString().trim();
            if (a == null || !name.matches("[A-Za-z0-9_]{1,16}")) throw new IllegalArgumentException("bad aura entry " + x);
            m.put(name.toLowerCase(Locale.ROOT), a);
            d.put(name.toLowerCase(Locale.ROOT), name);
        }
        return new AuraList(o.get("version").getAsLong(), m, d);
    }

    /** Parses and checks the creator's signature; throws if it isn't theirs. */
    public static AuraList parseVerified(String json, String publicB64) {
        AuraList l = parseUnchecked(json);
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        if (!o.has("signature") || !Ed25519.verify(publicB64, l.canonical(), o.get("signature").getAsString())) {
            throw new IllegalArgumentException("the aura list is not signed by the creator");
        }
        return l;
    }
}

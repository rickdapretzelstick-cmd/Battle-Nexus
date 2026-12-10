package com.battlenexus.core.receipt;

import com.battlenexus.core.identity.MojangTrust;
import com.battlenexus.core.identity.PlayerCertificate;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

/**
 * The result of one online match, signed by both players with their Mojang account keys. It verifies on
 * its own, offline, years later: anyone with Mojang's public keys can confirm that both accounts agreed
 * on this result. Forging one needs both accounts' keys; a loser can't deny it, and a match where the
 * games disagreed never gets one.
 *
 * @param winnerSide 0 for no winner, else 1 or 2
 * @param endedAt    epoch milliseconds, proposed by side 1 and checked by side 2
 * @param sig1       side 1's SHA256withRSA signature over {@link #signedText()} (null until signed)
 * @param sig2       side 2's signature (null until signed)
 */
public record MatchReceipt(String matchId, String format, Side p1, Side p2, int winnerSide, int turns,
                           String finalState, long endedAt, byte[] sig1, byte[] sig2) {

    /**
     * @param installKey the player's install key (Base64 Ed25519), which their published record is stored
     *                   under, so anyone holding a receipt can find both players' records
     */
    public record Side(UUID uuid, String name, PlayerCertificate cert, String installKey) {}

    /** What both players sign. Names are left out (they can change); accounts and keys are in. */
    public String signedText() {
        return "battle-nexus/v1/receipt\n"
                + "match=" + matchId + "\n"
                + "format=" + format + "\n"
                + "p1=" + p1.uuid() + " " + certId(p1.cert()) + " " + p1.installKey() + "\n"
                + "p2=" + p2.uuid() + " " + certId(p2.cert()) + " " + p2.installKey() + "\n"
                + "winner=" + winnerSide + "\n"
                + "turns=" + turns + "\n"
                + "state=" + finalState + "\n"
                + "ended=" + endedAt + "\n";
    }

    private static String certId(PlayerCertificate c) {
        return com.battlenexus.core.util.Hashing.sha256Hex(Base64.getEncoder().encodeToString(c.publicKey()) + "/" + c.expiresAt());
    }

    /** Stable id: the same for everyone who holds this receipt. */
    public String id() {
        return com.battlenexus.core.util.Hashing.sha256Hex(signedText()).substring(0, 40);
    }

    public MatchReceipt withSig1(byte[] s) {
        return new MatchReceipt(matchId, format, p1, p2, winnerSide, turns, finalState, endedAt, s, sig2);
    }

    public MatchReceipt withSig2(byte[] s) {
        return new MatchReceipt(matchId, format, p1, p2, winnerSide, turns, finalState, endedAt, sig1, s);
    }

    public UUID winner() {
        return winnerSide == 1 ? p1.uuid() : winnerSide == 2 ? p2.uuid() : null;
    }

    /** Why this receipt doesn't count, or null if it does. */
    public String problem(MojangTrust trust) {
        if (p1.uuid().equals(p2.uuid())) return "a player can't play themselves";
        if (winnerSide < 0 || winnerSide > 2) return "bad winner";
        if (turns < 0) return "bad turn count";
        if (sig1 == null || sig2 == null) return "not signed by both players";
        String c1 = p1.cert().problem(p1.uuid(), endedAt, trust);
        if (c1 != null) return "player 1: " + c1;
        String c2 = p2.cert().problem(p2.uuid(), endedAt, trust);
        if (c2 != null) return "player 2: " + c2;
        byte[] text = signedText().getBytes(StandardCharsets.UTF_8);
        if (!p1.cert().verifies(text, sig1)) return "player 1's signature is wrong";
        if (!p2.cert().verifies(text, sig2)) return "player 2's signature is wrong";
        return null;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("v", 1);
        o.addProperty("match", matchId);
        o.addProperty("format", format);
        o.add("p1", side(p1));
        o.add("p2", side(p2));
        o.addProperty("winner", winnerSide);
        o.addProperty("turns", turns);
        o.addProperty("state", finalState);
        o.addProperty("ended", endedAt);
        if (sig1 != null) o.addProperty("sig1", Base64.getEncoder().encodeToString(sig1));
        if (sig2 != null) o.addProperty("sig2", Base64.getEncoder().encodeToString(sig2));
        return o;
    }

    private static JsonObject side(Side s) {
        JsonObject o = new JsonObject();
        o.addProperty("uuid", s.uuid().toString());
        o.addProperty("name", s.name());
        o.add("cert", s.cert().toJson());
        o.addProperty("install", s.installKey());
        return o;
    }

    private static Side side(JsonObject o) {
        return new Side(UUID.fromString(o.get("uuid").getAsString()), o.get("name").getAsString(),
                PlayerCertificate.fromJson(o.getAsJsonObject("cert")), o.get("install").getAsString());
    }

    public static MatchReceipt fromJson(JsonObject o) {
        return new MatchReceipt(o.get("match").getAsString(), o.get("format").getAsString(),
                side(o.getAsJsonObject("p1")), side(o.getAsJsonObject("p2")),
                o.get("winner").getAsInt(), o.get("turns").getAsInt(), o.get("state").getAsString(), o.get("ended").getAsLong(),
                o.has("sig1") ? Base64.getDecoder().decode(o.get("sig1").getAsString()) : null,
                o.has("sig2") ? Base64.getDecoder().decode(o.get("sig2").getAsString()) : null);
    }
}

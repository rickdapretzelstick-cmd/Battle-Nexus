package com.battlenexus.core.identity;

import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Proves to the other player which Minecraft account is on this end of the encrypted channel, and checks
 * their proof. Transport-free: messages in and out are JSON, like {@code LockstepPeer}.
 *
 * <p>Each side sends one {@code bind} message: its account, its Mojang certificate, and a signature with
 * the certificate's key over the channel's session transcript. The other side accepts it only if Mojang
 * signed the certificate for that account, it hasn't expired, and the signature covers <em>this</em>
 * session. Someone in the middle has different session keys on each side, so the transcripts differ and
 * the signatures fail; replaying an old bind fails for the same reason.
 */
public final class AccountBinding {

    public interface Listener {
        void onBound(PeerIdentity peer);

        void onFailed(String reason, boolean byPeer);
    }

    public record PeerIdentity(UUID uuid, String name, PlayerCertificate certificate) {}

    private final LocalIdentity me;
    private final UUID expectedPeer;
    private final String transcript;
    private final MojangTrust trust;
    private final Consumer<String> send;
    private final Listener listener;
    private final LongSupplier clock;
    private boolean started, checked, failed;
    private PeerIdentity peer;

    /**
     * @param expectedPeer the account matchmaking says we are playing, or null to accept any valid account
     * @param transcript   the channel's {@code PeerConnection#sessionTranscript()}
     * @param clock        epoch milliseconds
     */
    public AccountBinding(LocalIdentity me, UUID expectedPeer, String transcript, MojangTrust trust,
                          Consumer<String> send, Listener listener, LongSupplier clock) {
        this.me = me;
        this.expectedPeer = expectedPeer;
        this.transcript = transcript;
        this.trust = trust;
        this.send = send;
        this.listener = listener;
        this.clock = clock;
    }

    static byte[] signedText(String transcript, UUID who) {
        return ("battle-nexus/v1/bind\n" + transcript + "\n" + who).getBytes(StandardCharsets.UTF_8);
    }

    public static boolean handles(String type) {
        return type != null && type.startsWith("bind");
    }

    public synchronized PeerIdentity peer() { return peer; }

    public synchronized void start() {
        if (started) return;
        started = true;
        JsonObject o = new JsonObject();
        o.addProperty("t", "bind");
        o.addProperty("uuid", me.uuid().toString());
        o.addProperty("name", me.name());
        o.add("cert", me.certificate().toJson());
        o.addProperty("sig", Base64.getEncoder().encodeToString(me.sign(signedText(transcript, me.uuid()))));
        send.accept(o.toString());
    }

    public synchronized void receive(JsonObject msg) {
        if (failed) return;
        String t = msg.has("t") ? msg.get("t").getAsString() : "";
        if (t.equals("bind-fail")) {
            // Also after we accepted them: they may still refuse us.
            failed = true;
            listener.onFailed(msg.has("reason") ? msg.get("reason").getAsString() : "refused", true);
            return;
        }
        if (!t.equals("bind") || checked) return;
        String problem;
        PeerIdentity who = null;
        try {
            UUID uuid = UUID.fromString(msg.get("uuid").getAsString());
            String name = msg.get("name").getAsString();
            PlayerCertificate cert = PlayerCertificate.fromJson(msg.getAsJsonObject("cert"));
            byte[] sig = Base64.getDecoder().decode(msg.get("sig").getAsString());
            problem = cert.problem(uuid, clock.getAsLong(), trust);
            if (problem == null && uuid.equals(me.uuid())) problem = "that is our own account";
            if (problem == null && expectedPeer != null && !expectedPeer.equals(uuid)) problem = "this is not the player we were matched with";
            if (problem == null && !cert.verifies(signedText(transcript, uuid), sig)) {
                problem = "their account signature doesn't cover this connection (someone may be in the middle)";
            }
            if (problem == null && (name.isEmpty() || name.length() > 16)) problem = "bad player name";
            who = new PeerIdentity(uuid, name, cert);
        } catch (RuntimeException e) {
            problem = "unreadable account proof";
        }
        checked = true;
        if (problem != null) {
            failed = true;
            JsonObject f = new JsonObject();
            f.addProperty("t", "bind-fail");
            f.addProperty("reason", problem);
            send.accept(f.toString());
            listener.onFailed(problem, false);
            return;
        }
        peer = who;
        listener.onBound(who);
    }
}

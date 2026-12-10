package com.battlenexus.core.receipt;

import com.battlenexus.core.identity.AccountBinding.PeerIdentity;
import com.battlenexus.core.identity.LocalIdentity;
import com.battlenexus.core.identity.MojangTrust;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Gets both players' signatures on one {@link MatchReceipt} once their games agree on the result.
 * Transport-free, JSON messages.
 *
 * <p>Side 1 proposes the receipt (with its clock's end time) and signs. Side 2 checks every field against
 * its own game (accounts and certificates from the account binding, winner, turns, final state, a sane end
 * time), then countersigns. Neither side signs anything its own game didn't see.
 */
public final class ReceiptExchange {

    public interface Listener {
        void onReceipt(MatchReceipt receipt);

        void onReceiptFailed(String reason);
    }

    static final long MAX_CLOCK_SKEW_MS = 10 * 60_000L;

    private final LocalIdentity me;
    private final String myInstallKey;
    private final boolean amSide1;
    private final PeerIdentity peer;
    private final String matchId, format;
    private final MojangTrust trust;
    private final Consumer<String> send;
    private final Listener listener;
    private final LongSupplier clock;

    private boolean agreed, done, signing;
    private int winnerSide, turns;
    private String finalState;
    private String peerInstallKey;
    private MatchReceipt proposal;   // side 2: what side 1 sent; side 1: what we sent

    public ReceiptExchange(LocalIdentity me, String myInstallKey, boolean amSide1, PeerIdentity peer, String matchId, String format,
                           MojangTrust trust, Consumer<String> send, Listener listener, LongSupplier clock) {
        this.me = me;
        this.myInstallKey = myInstallKey;
        this.amSide1 = amSide1;
        this.peer = peer;
        this.matchId = matchId;
        this.format = format;
        this.trust = trust;
        this.send = send;
        this.listener = listener;
        this.clock = clock;
    }

    public static boolean handles(String type) {
        return type != null && type.startsWith("receipt");
    }

    /** Our game and the other game reported the same result. */
    public synchronized void resultAgreed(int winnerSide, int turns, String finalState) {
        if (agreed || done) return;
        agreed = true;
        this.winnerSide = winnerSide;
        this.turns = turns;
        this.finalState = finalState;
        if (amSide1) {
            // Side 2's install key arrives with its "receipt-hello"; we announce ours the same way.
            hello();
            proposeIfReady();
        } else {
            hello();
            if (proposal != null) countersign();
        }
    }

    private void hello() {
        JsonObject o = new JsonObject();
        o.addProperty("t", "receipt-hello");
        o.addProperty("install", myInstallKey);
        send.accept(o.toString());
    }

    private void proposeIfReady() {
        if (!amSide1 || !agreed || peerInstallKey == null || proposal != null || signing || done) return;
        signing = true;
        MatchReceipt.Side mine = new MatchReceipt.Side(me.uuid(), me.name(), me.certificate(), myInstallKey);
        MatchReceipt.Side theirs = new MatchReceipt.Side(peer.uuid(), peer.name(), peer.certificate(), peerInstallKey);
        MatchReceipt r = new MatchReceipt(matchId, format, mine, theirs, winnerSide, turns, finalState, clock.getAsLong(), null, null);
        // On a server the key is on the player's computer: the signature may arrive later.
        me.signAsync(r.signedText().getBytes(StandardCharsets.UTF_8)).whenComplete((sig, error) -> proposalSigned(r, sig, error));
    }

    private synchronized void proposalSigned(MatchReceipt r, byte[] sig, Throwable error) {
        if (done) return;
        if (error != null || sig == null) {
            fail("we could not sign the result: " + (error == null ? "no signature" : rootMessage(error)), true);
            return;
        }
        proposal = r.withSig1(sig);
        JsonObject o = new JsonObject();
        o.addProperty("t", "receipt-propose");
        o.add("receipt", proposal.toJson());
        send.accept(o.toString());
    }

    private static String rootMessage(Throwable t) {
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    public synchronized void receive(JsonObject msg) {
        if (done) return;
        String t = msg.has("t") ? msg.get("t").getAsString() : "";
        try {
            switch (t) {
                case "receipt-hello" -> {
                    peerInstallKey = msg.get("install").getAsString();
                    proposeIfReady();
                }
                case "receipt-propose" -> {
                    if (amSide1) return;
                    proposal = MatchReceipt.fromJson(msg.getAsJsonObject("receipt"));
                    if (agreed) countersign();
                }
                case "receipt-sign" -> {
                    if (!amSide1 || proposal == null) return;
                    MatchReceipt full = proposal.withSig2(Base64.getDecoder().decode(msg.get("sig").getAsString()));
                    finish(full);
                }
                case "receipt-refuse" -> fail("the other player refused to sign: " + msg.get("reason").getAsString(), false);
                default -> { }
            }
        } catch (RuntimeException e) {
            fail("unreadable receipt message", true);
        }
    }

    private void countersign() {
        if (signing) return;
        MatchReceipt r = proposal;
        String why = null;
        if (!r.matchId().equals(matchId) || !r.format().equals(format)) why = "it is for another match";
        else if (!r.p1().uuid().equals(peer.uuid()) || !r.p1().cert().equals(peer.certificate())) why = "player 1 is not the account we played";
        else if (!r.p2().uuid().equals(me.uuid()) || !r.p2().cert().equals(me.certificate()) || !r.p2().installKey().equals(myInstallKey)) {
            why = "player 2 is not us";
        } else if (r.winnerSide() != winnerSide || r.turns() != turns || !r.finalState().equals(finalState)) why = "it doesn't match our game";
        else if (Math.abs(r.endedAt() - clock.getAsLong()) > MAX_CLOCK_SKEW_MS) why = "its end time is off by more than 10 minutes";
        else if (r.sig1() == null || !peer.certificate().verifies(r.signedText().getBytes(StandardCharsets.UTF_8), r.sig1())) why = "their signature is wrong";
        if (why != null) {
            fail("their receipt was refused: " + why, true);
            return;
        }
        signing = true;
        me.signAsync(r.signedText().getBytes(StandardCharsets.UTF_8)).whenComplete((sig2, error) -> countersigned(r, sig2, error));
    }

    private synchronized void countersigned(MatchReceipt r, byte[] sig2, Throwable error) {
        if (done) return;
        if (error != null || sig2 == null) {
            fail("we could not sign the result: " + (error == null ? "no signature" : rootMessage(error)), true);
            return;
        }
        JsonObject o = new JsonObject();
        o.addProperty("t", "receipt-sign");
        o.addProperty("sig", Base64.getEncoder().encodeToString(sig2));
        send.accept(o.toString());
        finish(r.withSig2(sig2));
    }

    private void finish(MatchReceipt r) {
        String problem = r.problem(trust);
        if (problem != null) {
            fail("the finished receipt doesn't verify: " + problem, amSide1);
            return;
        }
        done = true;
        listener.onReceipt(r);
    }

    private void fail(String reason, boolean tellPeer) {
        if (done) return;
        done = true;
        if (tellPeer) {
            JsonObject o = new JsonObject();
            o.addProperty("t", "receipt-refuse");
            o.addProperty("reason", reason);
            send.accept(o.toString());
        }
        listener.onReceiptFailed(reason);
    }

}

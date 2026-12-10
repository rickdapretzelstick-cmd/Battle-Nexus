package com.battlenexus.core.receipt;

import com.battlenexus.core.crypto.Ed25519;
import com.battlenexus.core.identity.AccountBinding.PeerIdentity;
import com.battlenexus.core.identity.LocalIdentity;
import com.battlenexus.core.identity.MojangTrust;
import com.battlenexus.core.identity.TestMojang;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class ReceiptTest {

    static final TestMojang MOJANG = new TestMojang();
    static final MojangTrust TRUST = MOJANG.trust();
    static final LocalIdentity ALICE = MOJANG.player("Alice"), BOB = MOJANG.player("Bob"), CAROL = MOJANG.player("Carol");
    static final String ALICE_INSTALL = Ed25519.encodePublic(Ed25519.generate().getPublic());
    static final String BOB_INSTALL = Ed25519.encodePublic(Ed25519.generate().getPublic());

    static PeerIdentity asPeer(LocalIdentity p) { return new PeerIdentity(p.uuid(), p.name(), p.certificate()); }

    static final class Ear implements ReceiptExchange.Listener {
        MatchReceipt receipt;
        String failed;
        @Override public void onReceipt(MatchReceipt r) { receipt = r; }
        @Override public void onReceiptFailed(String reason) { failed = reason; }
    }

    /** Side 1 = Alice, side 2 = Bob, each told what its own game saw. */
    static Ear[] exchange(int aWinner, int bWinner, LongSupplier aClock, LongSupplier bClock, UnaryOperator<String> tamperAtoB) {
        List<String> aOut = new ArrayList<>(), bOut = new ArrayList<>();
        Ear ea = new Ear(), eb = new Ear();
        String match = UUID.randomUUID().toString();
        ReceiptExchange a = new ReceiptExchange(ALICE, ALICE_INSTALL, true, asPeer(BOB), match, "SINGLES/LEVEL_50", TRUST, aOut::add, ea, aClock);
        ReceiptExchange b = new ReceiptExchange(BOB, BOB_INSTALL, false, asPeer(ALICE), match, "SINGLES/LEVEL_50", TRUST, bOut::add, eb, bClock);
        b.resultAgreed(bWinner, 12, "state-abc");
        a.resultAgreed(aWinner, 12, "state-abc");
        for (int i = 0; i < 6; i++) {
            List<String> toB = new ArrayList<>(aOut), toA = new ArrayList<>(bOut);
            aOut.clear();
            bOut.clear();
            for (String m : toB) b.receive(JsonParser.parseString(tamperAtoB.apply(m)).getAsJsonObject());
            for (String m : toA) a.receive(JsonParser.parseString(m).getAsJsonObject());
        }
        return new Ear[] {ea, eb};
    }

    @Test
    void bothPlayersEndUpWithTheSameSignedReceipt() {
        Ear[] e = exchange(1, 1, System::currentTimeMillis, System::currentTimeMillis, UnaryOperator.identity());
        assertNull(e[0].failed);
        assertNull(e[1].failed);
        MatchReceipt ra = e[0].receipt, rb = e[1].receipt;
        assertNotNull(ra);
        assertEquals(ra.toJson(), rb.toJson());
        assertNull(ra.problem(TRUST));
        assertEquals(ALICE.uuid(), ra.winner());
        assertEquals(BOB_INSTALL, ra.p2().installKey());
        // survives being stored and read back
        MatchReceipt back = MatchReceipt.fromJson(JsonParser.parseString(ra.toJson().toString()).getAsJsonObject());
        assertNull(back.problem(TRUST));
        assertEquals(ra.id(), back.id());
    }

    @Test
    void theLoserWontSignAWinTheyDidntSee() {
        // Alice's proposal claims she won; Bob's game says Bob won.
        Ear[] e = exchange(1, 2, System::currentTimeMillis, System::currentTimeMillis, UnaryOperator.identity());
        assertNull(e[0].receipt);
        assertNull(e[1].receipt);
        assertTrue(e[1].failed.contains("doesn't match our game"), e[1].failed);
        assertTrue(e[0].failed.contains("refused to sign"), e[0].failed);
    }

    @Test
    void aBackdatedReceiptIsRefused() {
        long now = System.currentTimeMillis();
        Ear[] e = exchange(1, 1, () -> now - 3600_000L, () -> now, UnaryOperator.identity());
        assertTrue(e[1].failed.contains("end time"), e[1].failed);
    }

    @Test
    void aProposalChangedOnTheWayIsRefused() {
        Ear[] e = exchange(1, 1, System::currentTimeMillis, System::currentTimeMillis, m -> {
            JsonObject o = JsonParser.parseString(m).getAsJsonObject();
            if (o.get("t").getAsString().equals("receipt-propose")) o.getAsJsonObject("receipt").addProperty("turns", 99);
            return o.toString();
        });
        assertNull(e[1].receipt);
        assertNotNull(e[1].failed);
    }

    @Test
    void editingASignedReceiptBreaksIt() {
        MatchReceipt r = exchange(2, 2, System::currentTimeMillis, System::currentTimeMillis, UnaryOperator.identity())[0].receipt;
        JsonObject o = r.toJson();
        o.addProperty("winner", 1);
        assertEquals("player 1's signature is wrong", MatchReceipt.fromJson(o).problem(TRUST));
        assertEquals("player 1: Mojang did not sign this certificate", r.problem(new TestMojang().trust()));
    }

    // ---- rating replay ----

    static MatchReceipt signed(LocalIdentity p1, LocalIdentity p2, int winner, long ended) {
        String i1 = Ed25519.encodePublic(Ed25519.generate().getPublic()), i2 = Ed25519.encodePublic(Ed25519.generate().getPublic());
        MatchReceipt r = new MatchReceipt(UUID.randomUUID().toString(), "SINGLES/LEVEL_50",
                new MatchReceipt.Side(p1.uuid(), p1.name(), p1.certificate(), i1),
                new MatchReceipt.Side(p2.uuid(), p2.name(), p2.certificate(), i2), winner, 10, "s", ended, null, null);
        byte[] text = r.signedText().getBytes(StandardCharsets.UTF_8);
        return r.withSig1(p1.sign(text)).withSig2(p2.sign(text));
    }

    @Test
    void everyoneComputesTheSameRatingsInAnyOrder() {
        long t = System.currentTimeMillis() - 3600_000L;
        List<MatchReceipt> rs = new ArrayList<>(List.of(
                signed(ALICE, BOB, 1, t), signed(BOB, CAROL, 1, t + 1000), signed(CAROL, ALICE, 0, t + 2000),
                signed(ALICE, CAROL, 1, t + 3000), signed(BOB, ALICE, 2, t + 4000)));
        RatingReplay.Result first = RatingReplay.replay(rs, "SINGLES/LEVEL_50", TRUST);
        Collections.reverse(rs);
        rs.add(rs.get(0)); // a duplicate copy from another source
        RatingReplay.Result second = RatingReplay.replay(rs, "SINGLES/LEVEL_50", TRUST);
        assertEquals(5, first.counted());
        assertEquals(first.standings(), second.standings());
        RatingReplay.Standing alice = first.of(ALICE.uuid());
        assertEquals(4, alice.games());
        assertEquals(3, alice.wins());
        assertEquals(0, alice.losses());
        assertTrue(alice.rating().rating() > first.of(CAROL.uuid()).rating().rating());
    }

    @Test
    void forgedAndOtherFormatReceiptsDontCount() {
        long t = System.currentTimeMillis() - 1000;
        LocalIdentity fakeBob = new TestMojang().player(BOB.uuid(), "Bob", t + 3600_000L);
        MatchReceipt forged = signed(fakeBob, ALICE, 1, t); // Bob "beats" Alice with a self-made certificate
        MatchReceipt real = signed(ALICE, BOB, 1, t + 10);
        RatingReplay.Result r = RatingReplay.replay(List.of(forged, real), "SINGLES/LEVEL_50", TRUST);
        assertEquals(1, r.counted());
        assertEquals(1, r.rejected().size());
        assertEquals(0, r.of(BOB.uuid()).wins());
        assertEquals(0, RatingReplay.replay(List.of(real), "DOUBLES/LEVEL_50", TRUST).counted());
    }
}

package com.battlenexus.core.identity;

import com.battlenexus.core.receipt.MatchReceipt;
import com.battlenexus.core.receipt.ReceiptExchange;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A player on a server: the account key stays on their computer, so every signature arrives later
 * (or not at all, if they disconnect). The account proof and the result must still come out right.
 */
class RemoteSigningTest {

    static final TestMojang MOJANG = new TestMojang();

    /** Signs with the real key only when released, like a server waiting for the player's game. */
    static final class Held implements LocalIdentity.Signer {
        final LocalIdentity real;
        final List<Runnable> pending = new ArrayList<>();
        final List<String> asked = new ArrayList<>();

        Held(LocalIdentity real) { this.real = real; }

        @Override
        public CompletableFuture<byte[]> sign(byte[] data) {
            asked.add(new String(data, StandardCharsets.UTF_8));
            CompletableFuture<byte[]> f = new CompletableFuture<>();
            pending.add(() -> f.complete(real.sign(data)));
            return f;
        }

        void release() {
            List<Runnable> p = new ArrayList<>(pending);
            pending.clear();
            p.forEach(Runnable::run);
        }

        LocalIdentity identity() { return new LocalIdentity(real.uuid(), real.name(), real.certificate(), this); }
    }

    static void deliver(List<String> out, java.util.function.Consumer<com.google.gson.JsonObject> to) {
        List<String> copy = new ArrayList<>(out);
        out.clear();
        for (String m : copy) to.accept(JsonParser.parseString(m).getAsJsonObject());
    }

    @Test
    void theAccountProofWaitsForTheSignatureAndNothingOvertakesIt() {
        LocalIdentity alice = MOJANG.player("Alice"), bob = MOJANG.player("Bob");
        Held held = new Held(alice);
        AccountBindingTest.Ear ea = new AccountBindingTest.Ear(), eb = new AccountBindingTest.Ear();
        List<String> aOut = new ArrayList<>(), bOut = new ArrayList<>();
        AccountBinding a = new AccountBinding(held.identity(), bob.uuid(), "t", MOJANG.trust(), aOut::add, ea, System::currentTimeMillis);
        AccountBinding b = new AccountBinding(bob, alice.uuid(), "t", MOJANG.trust(), bOut::add, eb, System::currentTimeMillis);
        a.start();
        b.start();
        assertTrue(aOut.isEmpty(), "nothing is sent before the player's game signs");
        deliver(bOut, a::receive);
        assertNull(ea.bound, "Bob checks out, but Alice's side must not start the battle before her proof is out");
        assertNull(ea.failed);

        held.release();
        assertEquals(bob.uuid(), ea.bound.uuid());
        assertEquals(1, aOut.size());
        deliver(aOut, b::receive);
        assertEquals(alice.uuid(), eb.bound.uuid());
        assertTrue(held.asked.get(0).startsWith("battle-nexus/v1/bind\n"));
        assertTrue(LocalIdentity.signable(held.asked.get(0).getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void aPlayerWhoNeverSignsEndsTheBindingOnBothSides() {
        LocalIdentity alice = MOJANG.player("Alice"), bob = MOJANG.player("Bob");
        LocalIdentity gone = new LocalIdentity(alice.uuid(), alice.name(), alice.certificate(),
                data -> CompletableFuture.failedFuture(new IllegalStateException("the player left")));
        AccountBindingTest.Ear ea = new AccountBindingTest.Ear(), eb = new AccountBindingTest.Ear();
        List<String> aOut = new ArrayList<>(), bOut = new ArrayList<>();
        AccountBinding a = new AccountBinding(gone, null, "t", MOJANG.trust(), aOut::add, ea, System::currentTimeMillis);
        AccountBinding b = new AccountBinding(bob, null, "t", MOJANG.trust(), bOut::add, eb, System::currentTimeMillis);
        a.start();
        b.start();
        deliver(aOut, b::receive);
        deliver(bOut, a::receive);
        assertNull(ea.bound);
        assertTrue(ea.failed.contains("the player left"), ea.failed);
        assertNull(eb.bound);
        assertTrue(eb.byPeer, "the other player is told");
    }

    static final class Book implements ReceiptExchange.Listener {
        MatchReceipt receipt;
        String failed;
        @Override public void onReceipt(MatchReceipt r) { receipt = r; }
        @Override public void onReceiptFailed(String reason) { failed = reason; }
    }

    @Test
    void bothSidesSignTheResultLaterAndItStillVerifies() {
        LocalIdentity alice = MOJANG.player("Alice"), bob = MOJANG.player("Bob");
        Held ha = new Held(alice), hb = new Held(bob);
        var pa = new AccountBinding.PeerIdentity(alice.uuid(), alice.name(), alice.certificate());
        var pb = new AccountBinding.PeerIdentity(bob.uuid(), bob.name(), bob.certificate());
        Book ba = new Book(), bb = new Book();
        List<String> aOut = new ArrayList<>(), bOut = new ArrayList<>();
        ReceiptExchange a = new ReceiptExchange(ha.identity(), "installA", true, pb, "m1", "SINGLES/LEVEL_50", MOJANG.trust(),
                aOut::add, ba, System::currentTimeMillis);
        ReceiptExchange b = new ReceiptExchange(hb.identity(), "installB", false, pa, "m1", "SINGLES/LEVEL_50", MOJANG.trust(),
                bOut::add, bb, System::currentTimeMillis);
        a.resultAgreed(1, 7, "state");
        b.resultAgreed(1, 7, "state");
        for (int i = 0; i < 6; i++) {
            ha.release();
            hb.release();
            deliver(aOut, b::receive);
            deliver(bOut, a::receive);
        }
        assertNull(ba.failed);
        assertNull(bb.failed);
        assertNotNull(ba.receipt);
        assertNotNull(bb.receipt);
        assertNull(ba.receipt.problem(MOJANG.trust()));
        assertEquals(ba.receipt.id(), bb.receipt.id());
        assertTrue(ha.asked.get(0).startsWith("battle-nexus/v1/receipt\n"));
    }

    @Test
    void onlyBattleNexusTextCanBeSigned() {
        assertTrue(LocalIdentity.signable("battle-nexus/v1/bind\nx\ny".getBytes(StandardCharsets.UTF_8)));
        assertTrue(LocalIdentity.signable("battle-nexus/v1/receipt\nmatch=1".getBytes(StandardCharsets.UTF_8)));
        assertFalse(LocalIdentity.signable("hello chat".getBytes(StandardCharsets.UTF_8)));
        assertFalse(LocalIdentity.signable("battle-nexus/v1/bindX".getBytes(StandardCharsets.UTF_8)));
        assertFalse(LocalIdentity.signable(new byte[0]));
    }
}

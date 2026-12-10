package com.battlenexus.core.identity;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AccountBindingTest {

    static final TestMojang MOJANG = new TestMojang();

    static final class Ear implements AccountBinding.Listener {
        AccountBinding.PeerIdentity bound;
        String failed;
        boolean byPeer;
        @Override public void onBound(AccountBinding.PeerIdentity peer) { bound = peer; }
        @Override public void onFailed(String reason, boolean byPeer) { failed = reason; this.byPeer = byPeer; }
    }

    /** Two ends whose outgoing messages are collected, then delivered to the other end. */
    static final class Pair {
        final List<String> aOut = new ArrayList<>(), bOut = new ArrayList<>();
        final Ear ea = new Ear(), eb = new Ear();
        final AccountBinding a, b;

        Pair(LocalIdentity ia, LocalIdentity ib, String transcriptA, String transcriptB, UUID aExpects, UUID bExpects, MojangTrust trust) {
            a = new AccountBinding(ia, aExpects, transcriptA, trust, aOut::add, ea, System::currentTimeMillis);
            b = new AccountBinding(ib, bExpects, transcriptB, trust, bOut::add, eb, System::currentTimeMillis);
        }

        void run() {
            a.start();
            b.start();
            for (int i = 0; i < 4; i++) {
                List<String> toB = new ArrayList<>(aOut), toA = new ArrayList<>(bOut);
                aOut.clear();
                bOut.clear();
                for (String m : toB) b.receive(JsonParser.parseString(m).getAsJsonObject());
                for (String m : toA) a.receive(JsonParser.parseString(m).getAsJsonObject());
            }
        }
    }

    @Test
    void twoRealAccountsBindToTheSameChannel() {
        LocalIdentity alice = MOJANG.player("Alice"), bob = MOJANG.player("Bob");
        Pair p = new Pair(alice, bob, "transcript-1", "transcript-1", bob.uuid(), alice.uuid(), MOJANG.trust());
        p.run();
        assertNull(p.ea.failed);
        assertNull(p.eb.failed);
        assertEquals(bob.uuid(), p.ea.bound.uuid());
        assertEquals("Bob", p.ea.bound.name());
        assertEquals(bob.certificate(), p.ea.bound.certificate());
        assertEquals(alice.uuid(), p.eb.bound.uuid());
    }

    @Test
    void someoneInTheMiddleIsCaught() {
        // A man in the middle has its own session keys with each player, so each side signs a different transcript.
        LocalIdentity alice = MOJANG.player("Alice"), bob = MOJANG.player("Bob");
        Pair p = new Pair(alice, bob, "alice-to-mitm", "mitm-to-bob", null, null, MOJANG.trust());
        p.run();
        assertNull(p.ea.bound);
        assertNull(p.eb.bound);
        assertTrue(p.ea.failed.contains("someone may be in the middle"), p.ea.failed);
    }

    @Test
    void aCertificateNotSignedByMojangIsRefused() {
        TestMojang fake = new TestMojang(); // someone issuing their own "certificates"
        LocalIdentity alice = MOJANG.player("Alice"), forger = fake.player("Notch");
        Pair p = new Pair(alice, forger, "t", "t", null, null, MOJANG.trust());
        p.run();
        assertEquals("Mojang did not sign this certificate", p.ea.failed);
        assertTrue(p.eb.byPeer, "the forger is told why");
    }

    @Test
    void anExpiredCertificateIsRefused() {
        LocalIdentity alice = MOJANG.player("Alice");
        LocalIdentity old = MOJANG.player(UUID.randomUUID(), "Old", System.currentTimeMillis() - 1000);
        Pair p = new Pair(alice, old, "t", "t", null, null, MOJANG.trust());
        p.run();
        assertEquals("the certificate had expired", p.ea.failed);
    }

    @Test
    void someoneElsesCertificateDoesNotWork() {
        // Mallory has a valid certificate of their own but claims to be Bob.
        LocalIdentity alice = MOJANG.player("Alice"), bob = MOJANG.player("Bob"), mallory = MOJANG.player("Mallory");
        LocalIdentity claimsBob = new LocalIdentity(mallory.uuid(), "Bob", mallory.certificate(), mallory.privateKey());
        Pair p = new Pair(alice, claimsBob, "t", "t", bob.uuid(), null, MOJANG.trust());
        p.run();
        assertEquals("this is not the player we were matched with", p.ea.failed);
        // And Bob's certificate without Bob's private key can't sign.
        LocalIdentity stolenCert = new LocalIdentity(bob.uuid(), "Bob", bob.certificate(), mallory.privateKey());
        Pair q = new Pair(alice, stolenCert, "t", "t", bob.uuid(), null, MOJANG.trust());
        q.run();
        assertTrue(q.ea.failed.contains("doesn't cover this connection"), q.ea.failed);
    }

    @Test
    void garbageIsRefusedNotCrashedOn() {
        LocalIdentity alice = MOJANG.player("Alice");
        Ear ear = new Ear();
        List<String> out = new ArrayList<>();
        AccountBinding a = new AccountBinding(alice, null, "t", MOJANG.trust(), out::add, ear, System::currentTimeMillis);
        JsonObject junk = new JsonObject();
        junk.addProperty("t", "bind");
        junk.addProperty("uuid", "not-a-uuid");
        a.receive(junk);
        assertEquals("unreadable account proof", ear.failed);
    }

    @Test
    void certificateJsonRoundTrips() {
        PlayerCertificate c = MOJANG.player("Alice").certificate();
        assertEquals(c, PlayerCertificate.fromJson(JsonParser.parseString(c.toJson().toString()).getAsJsonObject()));
    }

    /** Mojang's real key list parses into RSA keys (needs internet; run with -PrealDht=true). */
    @Test
    @EnabledIfSystemProperty(named = "nexus.realDht", matches = "true")
    void mojangsRealKeyListParses() throws Exception {
        var keys = MojangTrust.fetchMojangKeys();
        System.out.println("Mojang playerCertificateKeys: " + keys.size());
        assertFalse(keys.isEmpty());
        assertEquals("RSA", keys.get(0).getAlgorithm());
    }
}

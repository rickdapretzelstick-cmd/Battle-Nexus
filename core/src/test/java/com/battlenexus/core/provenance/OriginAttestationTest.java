package com.battlenexus.core.provenance;

import com.battlenexus.core.crypto.Ed25519;
import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.json.NexusJsonTest;
import com.battlenexus.core.model.Registration;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class OriginAttestationTest {
    static final UUID MON = UUID.randomUUID(), OWNER = UUID.randomUUID();

    @Test
    void signsAndVerifiesOneEntry() {
        KeyPair server = Ed25519.generate();
        String pub = Ed25519.encodePublic(server.getPublic());
        ProvenanceChain chain = ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.CAPTURE, MON, OWNER,
                "server:abc", 10, "cobblemon:gible", 5, "ball=poke_ball");
        ProvenanceEntry e = chain.entries().get(0);
        OriginAttestation a = OriginAttestation.sign(e, pub, server.getPrivate());
        assertTrue(a.verifies(e, pub));

        // Another key, another entry, or an edited entry all fail.
        assertFalse(a.verifies(e, Ed25519.encodePublic(Ed25519.generate().getPublic())));
        ProvenanceEntry other = chain.append(ProvenanceEntry.Type.EVOLVE, null, MON, OWNER, "server:abc", 20, "cobblemon:gabite", 24, "").entries().get(1);
        assertFalse(a.verifies(other, pub));
        ProvenanceEntry edited = new ProvenanceEntry(e.type(), e.method(), e.pokemonUuid(), UUID.randomUUID(), e.originId(),
                e.timestampMillis(), e.species(), e.level(), e.detail(), e.prevHash(), e.hash());
        assertFalse(a.verifies(edited, pub));
    }

    @Test
    void attestationsSurviveJson() {
        Registration base = NexusJsonTest.sample();
        KeyPair server = Ed25519.generate();
        String pub = Ed25519.encodePublic(server.getPublic());
        OriginAttestation a = OriginAttestation.sign(base.snapshot().provenance().entries().get(0), pub, server.getPrivate());
        Registration r = new Registration(base.snapshot(), base.verdict(), base.legalityProblems(), base.registeredAt(), List.of(a));
        Registration back = NexusJson.registration(NexusJson.registration(r));
        assertEquals(List.of(a), back.originAttestations());
        assertTrue(NexusJson.registration(NexusJson.registration(base)).originAttestations().isEmpty());
    }
}

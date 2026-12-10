package com.battlenexus.core.provenance;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.battlenexus.core.provenance.ProvenanceEntry.Type.*;
import static org.junit.jupiter.api.Assertions.*;

class VerdictEngineTest {
    private static final UUID MON = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final String WORLD = "sp:alice-world";

    private static ProvenanceChain caught(UUID owner) {
        return ProvenanceChain.empty().append(ACQUIRE, AcquisitionMethod.CAPTURE, MON, owner, WORLD, 1000,
                "cobblemon:gible", 12, "ball=cobblemon:ultra_ball");
    }

    @Test
    void caughtPokemonIsLegitimate() {
        Verdict v = VerdictEngine.evaluate(caught(ALICE), MON, ALICE);
        assertEquals(Verdict.Status.LEGITIMATE, v.status());
        assertEquals(AcquisitionMethod.CAPTURE, v.method());
        assertTrue(v.allowedInRanked(false));
    }

    @Test
    void evolutionKeepsLegitimacy() {
        ProvenanceChain c = caught(ALICE)
                .append(EVOLVE, null, MON, ALICE, WORLD, 2000, "cobblemon:gabite", 24, "")
                .append(EVOLVE, null, MON, ALICE, WORLD, 3000, "cobblemon:garchomp", 48, "");
        assertEquals(Verdict.Status.LEGITIMATE, VerdictEngine.evaluate(c, MON, ALICE).status());
    }

    @Test
    void hatchedAndMaxedIsStillLegitimate() {
        // Stats are not part of provenance at all: a bred 6IV Pokémon is as legitimate as a wild one.
        ProvenanceChain c = ProvenanceChain.empty().append(ACQUIRE, AcquisitionMethod.HATCH, MON, ALICE, WORLD,
                1000, "cobblemon:gible", 1, "via=cobblemon");
        assertEquals(Verdict.Status.LEGITIMATE, VerdictEngine.evaluate(c, MON, ALICE).status());
    }

    @Test
    void tradeTransfersOwnership() {
        ProvenanceChain c = caught(ALICE).append(TRADE, null, MON, BOB, WORLD, 2000, "cobblemon:gible", 12, "from=alice");
        assertEquals(Verdict.Status.LEGITIMATE, VerdictEngine.evaluate(c, MON, BOB).status());
        assertEquals(Verdict.Status.TAMPERED, VerdictEngine.evaluate(c, MON, ALICE).status(),
                "the previous owner may not register a traded-away Pokémon");
    }

    @Test
    void commandCreatedIsAdminCreated() {
        ProvenanceChain c = ProvenanceChain.empty().append(ACQUIRE, AcquisitionMethod.ADMIN_CREATED, MON, ALICE,
                WORLD, 1000, "cobblemon:mewtwo", 70, "/pokegive");
        Verdict v = VerdictEngine.evaluate(c, MON, ALICE);
        assertEquals(Verdict.Status.ADMIN_CREATED, v.status());
        assertFalse(v.allowedInRanked(true));
        assertFalse(v.allowedInCasual());
        assertTrue(v.allowedInPrivate());
    }

    @Test
    void taintAfterCaptureMakesItAdminCreated() {
        ProvenanceChain c = caught(ALICE).append(TAINT, null, MON, ALICE, WORLD, 2000, "cobblemon:gible", 12, "/pokeedit");
        assertEquals(Verdict.Status.ADMIN_CREATED, VerdictEngine.evaluate(c, MON, ALICE).status());
    }

    @Test
    void emptyChainIsUnknown() {
        Verdict v = VerdictEngine.evaluate(ProvenanceChain.empty(), MON, ALICE);
        assertEquals(Verdict.Status.UNKNOWN, v.status());
        assertFalse(v.allowedInRanked(true));
        assertTrue(v.allowedInCasual());
    }

    @Test
    void legacyDependsOnFormatPolicy() {
        ProvenanceChain c = ProvenanceChain.empty().append(ACQUIRE, AcquisitionMethod.LEGACY, MON, ALICE, WORLD,
                1000, "cobblemon:gible", 30, "ot-match");
        Verdict v = VerdictEngine.evaluate(c, MON, ALICE);
        assertEquals(Verdict.Status.LEGACY, v.status());
        assertTrue(v.allowedInRanked(true));
        assertFalse(v.allowedInRanked(false));
    }

    @Test
    void editingAnEntryIsDetected() {
        ProvenanceChain c = caught(ALICE);
        ProvenanceEntry e = c.entries().get(0);
        // Swap CAPTURE for STARTER but keep the old hash.
        ProvenanceEntry forged = new ProvenanceEntry(e.type(), AcquisitionMethod.STARTER, e.pokemonUuid(),
                e.ownerUuid(), e.originId(), e.timestampMillis(), e.species(), e.level(), e.detail(), e.prevHash(), e.hash());
        Verdict v = VerdictEngine.evaluate(new ProvenanceChain(List.of(forged)), MON, ALICE);
        assertEquals(Verdict.Status.TAMPERED, v.status());
    }

    @Test
    void removingATaintEntryIsDetected() {
        ProvenanceChain c = caught(ALICE)
                .append(TAINT, null, MON, ALICE, WORLD, 2000, "cobblemon:gible", 12, "/pokeedit")
                .append(EVOLVE, null, MON, ALICE, WORLD, 3000, "cobblemon:gabite", 24, "");
        List<ProvenanceEntry> withoutTaint = new ArrayList<>(c.entries());
        withoutTaint.remove(1);
        assertEquals(Verdict.Status.TAMPERED,
                VerdictEngine.evaluate(new ProvenanceChain(withoutTaint), MON, ALICE).status());
    }

    @Test
    void chainForAnotherPokemonIsRejected() {
        UUID other = UUID.randomUUID();
        assertEquals(Verdict.Status.TAMPERED, VerdictEngine.evaluate(caught(ALICE), other, ALICE).status());
    }

    @Test
    void timestampsMustNotGoBackwards() {
        ProvenanceChain c = caught(ALICE).append(EVOLVE, null, MON, ALICE, WORLD, 500, "cobblemon:gabite", 24, "");
        assertEquals(Verdict.Status.TAMPERED, VerdictEngine.evaluate(c, MON, ALICE).status());
    }

    @Test
    void secondAcquisitionIsRejected() {
        ProvenanceChain c = caught(ALICE).append(ACQUIRE, AcquisitionMethod.CAPTURE, MON, ALICE, WORLD, 2000,
                "cobblemon:gible", 12, "");
        assertEquals(Verdict.Status.TAMPERED, VerdictEngine.evaluate(c, MON, ALICE).status());
    }

    @Test
    void entryRequiresMethodOnlyForAcquire() {
        assertThrows(IllegalArgumentException.class, () -> ProvenanceEntry.create(ACQUIRE, null, MON, ALICE, WORLD,
                0, "cobblemon:gible", 1, "", ProvenanceEntry.GENESIS));
        assertThrows(IllegalArgumentException.class, () -> ProvenanceEntry.create(EVOLVE, AcquisitionMethod.CAPTURE,
                MON, ALICE, WORLD, 0, "cobblemon:gible", 1, "", ProvenanceEntry.GENESIS));
    }
}

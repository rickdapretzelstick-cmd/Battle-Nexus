package com.battlenexus.core.model;

import com.battlenexus.core.provenance.AcquisitionMethod;
import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.provenance.ProvenanceEntry;
import com.battlenexus.core.util.Hashing;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PokemonSnapshotTest {
    private static final UUID MON = UUID.randomUUID();
    private static final UUID OWNER = UUID.randomUUID();
    private static final Origin ORIGIN = new Origin(Origin.Type.SINGLEPLAYER, "sp:test", "Test World");

    private static BattleProfile profile(int level) {
        return new BattleProfile("cobblemon:gible", "normal", level, "cobblemon:jolly", "cobblemon:roughskin",
                StatSpread.uniform(31), StatSpread.uniform(0), List.of("cobblemon:tackle"), null,
                Set.of("shiny"), true);
    }

    private static ProvenanceChain chain() {
        return ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.CAPTURE, MON, OWNER,
                "sp:test", 1, "cobblemon:gible", 5, "");
    }

    @Test
    void payloadHashIsComputedAndChecked() {
        byte[] payload = {1, 2, 3};
        PokemonSnapshot s = PokemonSnapshot.create(MON, OWNER, ORIGIN, "1.8.4", payload, profile(5), chain(), Instant.EPOCH);
        assertEquals(Hashing.sha256Hex(payload), s.payloadSha256());
        assertThrows(IllegalArgumentException.class, () -> new PokemonSnapshot(MON, OWNER, ORIGIN, "1.8.4",
                PokemonSnapshot.FORMAT_COBBLEMON_NBT_V1, new byte[]{9}, profile(5), chain(), Instant.EPOCH, s.payloadSha256()));
    }

    @Test
    void payloadIsDefensivelyCopied() {
        byte[] payload = {1, 2, 3};
        PokemonSnapshot s = PokemonSnapshot.create(MON, OWNER, ORIGIN, "1.8.4", payload, profile(5), chain(), Instant.EPOCH);
        payload[0] = 99;
        s.payload()[1] = 99;
        assertArrayEquals(new byte[]{1, 2, 3}, s.payload());
    }

    @Test
    void snapshotHashChangesWhenAnythingChanges() {
        byte[] payload = {1, 2, 3};
        PokemonSnapshot a = PokemonSnapshot.create(MON, OWNER, ORIGIN, "1.8.4", payload, profile(5), chain(), Instant.EPOCH);
        PokemonSnapshot same = PokemonSnapshot.create(MON, OWNER, ORIGIN, "1.8.4", payload, profile(5), chain(), Instant.EPOCH);
        PokemonSnapshot otherProfile = PokemonSnapshot.create(MON, OWNER, ORIGIN, "1.8.4", payload, profile(6), chain(), Instant.EPOCH);
        PokemonSnapshot otherPayload = PokemonSnapshot.create(MON, OWNER, ORIGIN, "1.8.4", new byte[]{4}, profile(5), chain(), Instant.EPOCH);
        assertEquals(a.snapshotHash(), same.snapshotHash());
        assertNotEquals(a.snapshotHash(), otherProfile.snapshotHash());
        assertNotEquals(a.snapshotHash(), otherPayload.snapshotHash());
    }

    @Test
    void canonicalProfileIgnoresAspectOrder() {
        BattleProfile x = new BattleProfile("s", "f", 1, "n", "a", StatSpread.uniform(0), StatSpread.uniform(0),
                List.of("m"), null, Set.of("b", "a", "c"), false);
        BattleProfile y = new BattleProfile("s", "f", 1, "n", "a", StatSpread.uniform(0), StatSpread.uniform(0),
                List.of("m"), null, Set.of("c", "a", "b"), false);
        assertEquals(x.canonical(), y.canonical());
    }
}

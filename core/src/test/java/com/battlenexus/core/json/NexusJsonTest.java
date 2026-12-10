package com.battlenexus.core.json;

import com.battlenexus.core.model.BattleProfile;
import com.battlenexus.core.model.Origin;
import com.battlenexus.core.model.PokemonSnapshot;
import com.battlenexus.core.model.Registration;
import com.battlenexus.core.model.StatSpread;
import com.battlenexus.core.provenance.AcquisitionMethod;
import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.provenance.ProvenanceEntry;
import com.battlenexus.core.provenance.Verdict;
import com.battlenexus.core.provenance.VerdictEngine;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

public class NexusJsonTest {
    private static final UUID MON = UUID.randomUUID();
    private static final UUID OWNER = UUID.randomUUID();

    public static Registration sample() {
        return sample("cobblemon:life_orb");
    }

    private static Registration sample(String heldItem) {
        ProvenanceChain chain = ProvenanceChain.empty()
                .append(ProvenanceEntry.Type.ACQUIRE, AcquisitionMethod.CAPTURE, MON, OWNER, "sp:x", 10,
                        "cobblemon:gible", 5, "ball=cobblemon:poke_ball")
                .append(ProvenanceEntry.Type.EVOLVE, null, MON, OWNER, "sp:x", 20, "cobblemon:gabite", 24, "");
        BattleProfile profile = new BattleProfile("cobblemon:gabite", "Normal", 24, "cobblemon:jolly", "roughskin",
                StatSpread.uniform(31), new StatSpread(0, 252, 0, 0, 4, 252), List.of("dragonclaw", "dig"),
                heldItem, Set.of("male"), false);
        PokemonSnapshot s = PokemonSnapshot.create(MON, OWNER, new Origin(Origin.Type.SINGLEPLAYER, "sp:x", "My World"),
                "1.8.4", new byte[]{10, 20, 30}, profile, chain, Instant.ofEpochMilli(1234));
        return new Registration(s, VerdictEngine.evaluate(chain, MON, OWNER), List.of(), Instant.ofEpochMilli(5678));
    }

    @Test
    void registrationRoundTripsExactly() {
        Registration original = sample("cobblemon:life_orb");
        String text = NexusJson.registration(original).toString();
        Registration back = NexusJson.registration(JsonParser.parseString(text).getAsJsonObject());

        assertEquals(original.snapshot().snapshotHash(), back.snapshot().snapshotHash());
        assertArrayEquals(original.snapshot().payload(), back.snapshot().payload());
        assertEquals(original.snapshot().profile(), back.snapshot().profile());
        assertEquals(original.snapshot().provenance(), back.snapshot().provenance());
        assertEquals(original.verdict(), back.verdict());
        assertEquals(original.registeredAt(), back.registeredAt());
        assertEquals(Verdict.Status.LEGITIMATE, back.verdict().status());
    }

    @Test
    void nullHeldItemRoundTrips() {
        Registration back = NexusJson.registration(NexusJson.registration(sample(null)));
        assertNull(back.snapshot().profile().heldItem());
    }

    @Test
    void tamperedPayloadFailsToLoad() {
        JsonObject o = NexusJson.registration(sample(null));
        o.getAsJsonObject("snapshot").addProperty("payload", "AAAA");
        assertThrows(IllegalArgumentException.class, () -> NexusJson.registration(o));
    }

    @Test
    void tamperedProvenanceIsDetectedAfterLoading() {
        JsonObject o = NexusJson.registration(sample(null));
        o.getAsJsonObject("snapshot").getAsJsonArray("provenance").get(0).getAsJsonObject()
                .addProperty("method", "STARTER");
        Registration back = NexusJson.registration(o);
        assertEquals(Verdict.Status.TAMPERED,
                VerdictEngine.evaluate(back.snapshot().provenance(), MON, OWNER).status());
    }

    @Test
    void unknownFormatVersionIsRejected() {
        JsonObject o = NexusJson.registration(sample(null));
        o.addProperty("formatVersion", 99);
        assertThrows(IllegalArgumentException.class, () -> NexusJson.registration(o));
    }
}

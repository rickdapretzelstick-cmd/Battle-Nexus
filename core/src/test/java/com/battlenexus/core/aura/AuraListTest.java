package com.battlenexus.core.aura;

import com.battlenexus.core.crypto.Ed25519;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;

import static org.junit.jupiter.api.Assertions.*;

class AuraListTest {
    @Test
    void onlyTheCreatorsSignatureCounts() {
        KeyPair creator = Ed25519.generate(), someoneElse = Ed25519.generate();
        String pub = Ed25519.encodePublic(creator.getPublic());
        AuraList l = AuraList.empty().with("Creator_1", Aura.CREATOR).with("tester", Aura.ALPHA_TESTER).with("Fan", Aura.SUPPORTER).with("Mason", Aura.BUILDER);
        String json = l.toSignedJson(creator.getPrivate(), pub);

        AuraList back = AuraList.parseVerified(json, pub);
        assertEquals(Aura.CREATOR, back.of("creator_1"), "names match whatever their case");
        assertEquals(Aura.BUILDER, back.of("MASON"));
        assertNull(back.of("nobody"));
        assertEquals(4, back.version());

        // Anyone else's key: refused.
        String forged = l.with("cheater", Aura.CREATOR).toSignedJson(someoneElse.getPrivate(), Ed25519.encodePublic(someoneElse.getPublic()));
        assertThrows(IllegalArgumentException.class, () -> AuraList.parseVerified(forged, pub));
        // The creator's file with a name edited in by hand: refused.
        String edited = json.replace("\"Fan\"", "\"Cheater\"");
        assertNotEquals(json, edited);
        assertThrows(IllegalArgumentException.class, () -> AuraList.parseVerified(edited, pub));
        // Taking an aura away bumps the version, so games take the newer list.
        AuraList less = back.with("Fan", null);
        assertNull(less.of("fan"));
        assertTrue(less.version() > back.version());
    }
}

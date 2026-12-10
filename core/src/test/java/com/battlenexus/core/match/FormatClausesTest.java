package com.battlenexus.core.match;

import com.battlenexus.core.model.BattleProfile;
import com.battlenexus.core.model.StatSpread;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FormatClausesTest {
    static BattleProfile mon(String species, String item) {
        return new BattleProfile(species, "Normal", 50, "cobblemon:jolly", "a", StatSpread.uniform(31), StatSpread.uniform(0),
                List.of("tackle"), item, Set.of(), false);
    }

    @Test
    void distinctTeamPasses() {
        assertTrue(FormatClauses.teamProblems(List.of(mon("cobblemon:garchomp", "cobblemon:leftovers"),
                mon("cobblemon:rotom", "cobblemon:choice_scarf"), mon("cobblemon:eevee", null), mon("cobblemon:pikachu", null))).isEmpty());
    }

    @Test
    void speciesClause() {
        List<String> p = FormatClauses.teamProblems(List.of(mon("cobblemon:garchomp", null), mon("cobblemon:garchomp", null)));
        assertEquals(List.of("Species Clause: more than one garchomp"), p);
    }

    @Test
    void itemClauseIgnoresEmptyHands() {
        List<String> p = FormatClauses.teamProblems(List.of(mon("cobblemon:a", "cobblemon:leftovers"), mon("cobblemon:b", "cobblemon:leftovers"),
                mon("cobblemon:c", "")));
        assertEquals(List.of("Item Clause: more than one Pokémon holds leftovers"), p);
    }

    @Test
    void sleepClauseOnlyWhenRanked() {
        assertTrue(FormatClauses.showdownRules(Set.of("Obtainable"), true).containsAll(Set.of("Obtainable", "Sleep Clause Mod")));
        assertEquals(Set.of("Obtainable"), FormatClauses.showdownRules(Set.of("Obtainable"), false));
    }
}

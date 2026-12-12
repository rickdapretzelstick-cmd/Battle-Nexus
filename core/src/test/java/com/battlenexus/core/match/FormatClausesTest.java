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

    static BattleProfile set(String species, String item, String ability, String... moves) {
        return new BattleProfile(species, "Normal", 50, "cobblemon:jolly", ability, StatSpread.uniform(31), StatSpread.uniform(0),
                List.of(moves), item, Set.of(), false);
    }

    @Test
    void rankedRulesCatchEveryClause() {
        java.util.function.Function<String, Set<String>> labels = s -> switch (s) {
            case "cobblemon:mewtwo" -> Set.of("legendary", "restricted");
            case "cobblemon:mew" -> Set.of("mythical");
            case "cobblemon:articuno" -> Set.of("legendary");
            default -> Set.of();
        };
        List<String> p = FormatClauses.rankedProblems(List.of(
                set("cobblemon:mewtwo", null, "pressure", "psychic"),
                set("cobblemon:mew", null, "synchronize", "psychic"),
                set("cobblemon:articuno", "cobblemon:bright_powder", "pressure", "sheer_cold", "double_team"),
                set("cobblemon:bidoof", null, "moody", "tackle")), false, labels);
        assertEquals(List.of("mewtwo is a restricted legendary: not allowed on the ladder", "mew is a Mythical Pokémon: not allowed on the ladder",
                "Evasion Items Clause: articuno holds bright_powder", "OHKO Clause: articuno knows sheer_cold",
                "Evasion Moves Clause: articuno knows double_team", "Moody Clause: bidoof has Moody"), p);
    }

    @Test
    void itemClauseIsForDoublesOnly() {
        List<BattleProfile> t = List.of(set("cobblemon:a", "cobblemon:leftovers", "x", "tackle"), set("cobblemon:b", "cobblemon:leftovers", "x", "tackle"));
        assertTrue(FormatClauses.rankedProblems(t, false, s -> Set.of()).isEmpty());
        assertEquals(List.of("Item Clause: more than one Pokémon holds leftovers"), FormatClauses.rankedProblems(t, true, s -> Set.of()));
    }
}

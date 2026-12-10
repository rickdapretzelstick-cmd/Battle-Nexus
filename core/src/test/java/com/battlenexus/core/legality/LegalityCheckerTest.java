package com.battlenexus.core.legality;

import com.battlenexus.core.model.BattleProfile;
import com.battlenexus.core.model.StatSpread;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LegalityCheckerTest {

    /** Small fake of Cobblemon's species data. */
    private static final SpeciesData DATA = new SpeciesData() {
        private final Map<String, FormData> forms = Map.of(
                "cobblemon:garchomp/normal", new FormData(
                        Set.of("cobblemon:earthquake", "cobblemon:dragonclaw", "cobblemon:swordsdance",
                                "cobblemon:stoneedge", "cobblemon:outrage"),
                        Set.of("cobblemon:sandveil", "cobblemon:roughskin")));

        @Override
        public Optional<FormData> form(String species, String form) {
            return Optional.ofNullable(forms.get(species + "/" + form));
        }

        @Override
        public boolean itemExists(String itemId) {
            return Set.of("cobblemon:choice_scarf", "cobblemon:life_orb").contains(itemId);
        }
    };

    private final LegalityChecker checker = new LegalityChecker(DATA);

    private static BattleProfile garchomp(StatSpread ivs, StatSpread evs, List<String> moves, String ability, String item, int level) {
        return new BattleProfile("cobblemon:garchomp", "normal", level, "cobblemon:jolly", ability,
                ivs, evs, moves, item, Set.of(), false);
    }

    private static BattleProfile maxedGarchomp() {
        return garchomp(StatSpread.uniform(31), new StatSpread(4, 252, 0, 0, 0, 252),
                List.of("cobblemon:earthquake", "cobblemon:dragonclaw", "cobblemon:swordsdance", "cobblemon:stoneedge"),
                "cobblemon:roughskin", "cobblemon:choice_scarf", 100);
    }

    @Test
    void perfectCompetitiveSpreadIsLegal() {
        assertEquals(List.of(), checker.check(maxedGarchomp()));
    }

    @Test
    void ivAbove31IsRejected() {
        BattleProfile p = garchomp(new StatSpread(32, 31, 31, 31, 31, 31), StatSpread.uniform(0),
                List.of("cobblemon:earthquake"), "cobblemon:roughskin", null, 50);
        assertTrue(checker.check(p).stream().anyMatch(s -> s.startsWith("IV HP")));
    }

    @Test
    void evTotalAbove510IsRejected() {
        BattleProfile p = garchomp(StatSpread.uniform(31), new StatSpread(252, 252, 252, 0, 0, 0),
                List.of("cobblemon:earthquake"), "cobblemon:roughskin", null, 50);
        assertTrue(checker.check(p).stream().anyMatch(s -> s.contains("EV total 756")));
    }

    @Test
    void evAbove252IsRejected() {
        BattleProfile p = garchomp(StatSpread.uniform(31), new StatSpread(0, 255, 0, 0, 0, 0),
                List.of("cobblemon:earthquake"), "cobblemon:roughskin", null, 50);
        assertTrue(checker.check(p).stream().anyMatch(s -> s.startsWith("EV ATTACK")));
    }

    @Test
    void unlearnableMoveIsRejected() {
        BattleProfile p = garchomp(StatSpread.uniform(31), StatSpread.uniform(0),
                List.of("cobblemon:earthquake", "cobblemon:spore"), "cobblemon:roughskin", null, 50);
        assertEquals(List.of("cobblemon:garchomp cannot learn cobblemon:spore"), checker.check(p));
    }

    @Test
    void wrongAbilityIsRejected() {
        BattleProfile p = garchomp(StatSpread.uniform(31), StatSpread.uniform(0),
                List.of("cobblemon:earthquake"), "cobblemon:levitate", null, 50);
        assertEquals(List.of("cobblemon:garchomp cannot have ability cobblemon:levitate"), checker.check(p));
    }

    @Test
    void tooManyAndDuplicateMovesAreRejected() {
        BattleProfile p = garchomp(StatSpread.uniform(31), StatSpread.uniform(0),
                List.of("cobblemon:earthquake", "cobblemon:earthquake", "cobblemon:dragonclaw",
                        "cobblemon:swordsdance", "cobblemon:outrage"),
                "cobblemon:roughskin", null, 50);
        List<String> problems = checker.check(p);
        assertTrue(problems.contains("5 moves (max 4)"));
        assertTrue(problems.contains("duplicate moves"));
    }

    @Test
    void unknownSpeciesItemAndLevelAreRejected() {
        BattleProfile p = new BattleProfile("cobblemon:fakemon", "normal", 101, "cobblemon:jolly", "x",
                StatSpread.uniform(31), StatSpread.uniform(0), List.of("cobblemon:tackle"), "cobblemon:hacked_orb",
                Set.of(), false);
        List<String> problems = checker.check(p);
        assertTrue(problems.contains("level 101 is outside 1-100"));
        assertTrue(problems.contains("unknown species/form cobblemon:fakemon/normal"));
        assertTrue(problems.contains("unknown held item cobblemon:hacked_orb"));
    }
}

package com.battlenexus.core.match;

import com.battlenexus.core.model.BattleProfile;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Competitive clauses used by ranked formats. Team clauses are checked when the team is locked in;
 * in-battle clauses are Pokémon Showdown rules, passed through Cobblemon's {@code BattleFormat.ruleSet}
 * (Cobblemon sends it to Showdown as the format's {@code ruleset}).
 *
 * <ul>
 *   <li><b>Species Clause</b>: no two Pokémon of the same species.</li>
 *   <li><b>Item Clause</b>: no two Pokémon holding the same item.</li>
 *   <li><b>Sleep Clause Mod</b> (Showdown): a player cannot put a second opposing Pokémon to sleep.</li>
 * </ul>
 * Private and casual matches use none of these: friends can agree on anything.
 */
public final class FormatClauses {
    private FormatClauses() {}

    public static final String SLEEP_CLAUSE_MOD = "Sleep Clause Mod";
    public static final List<String> TEAM_CLAUSES = List.of("Species Clause", "Item Clause");

    /** Problems with this team under the ranked team clauses (empty when fine). */
    public static List<String> teamProblems(List<BattleProfile> team) {
        List<String> problems = new ArrayList<>();
        Set<String> species = new HashSet<>();
        Set<String> items = new HashSet<>();
        for (BattleProfile p : team) {
            if (!species.add(p.species())) problems.add("Species Clause: more than one " + shortName(p.species()));
            if (p.heldItem() != null && !p.heldItem().isBlank() && !items.add(p.heldItem())) {
                problems.add("Item Clause: more than one Pokémon holds " + shortName(p.heldItem()));
            }
        }
        return problems.stream().distinct().toList();
    }

    /** Showdown rules for a match: the base format's rules, plus the in-battle clauses when ranked. */
    public static Set<String> showdownRules(Set<String> base, boolean ranked) {
        Set<String> out = new LinkedHashSet<>(base);
        if (ranked) out.add(SLEEP_CLAUSE_MOD);
        return out;
    }

    private static String shortName(String id) {
        int i = id.indexOf(':');
        return i >= 0 ? id.substring(i + 1) : id;
    }
}

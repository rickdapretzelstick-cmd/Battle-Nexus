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

    // ---- the competitive standard for online battles (Smogon "Standard" + VGC-style bans) ----

    /** In-battle Showdown rules every online battle plays under (both games use the same list). */
    public static final List<String> ONLINE_BATTLE_RULES = List.of(SLEEP_CLAUSE_MOD, "Endless Battle Clause");
    static final Set<String> OHKO_MOVES = Set.of("fissure", "guillotine", "horndrill", "sheercold");
    static final Set<String> EVASION_MOVES = Set.of("doubleteam", "minimize");
    static final Set<String> EVASION_ITEMS = Set.of("brightpowder", "laxincense");
    static final Set<String> BANNED_ABILITIES = Set.of("moody");
    static final Set<String> BANNED_LABELS = Set.of("mythical", "restricted");

    /** Lower case letters and digits only, namespace dropped: "cobblemon:Bright_Powder" → "brightpowder". */
    public static String id(String s) {
        if (s == null) return "";
        int i = s.indexOf(':');
        return (i >= 0 ? s.substring(i + 1) : s).toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    /**
     * Problems with a team under the ranked online rules (empty when fine): Species Clause, Item Clause
     * (doubles, as in VGC), OHKO Clause, Evasion Moves and Items Clauses, Moody Clause, and no Mythical
     * or restricted legendary Pokémon. {@code labels} gives a species' Cobblemon labels.
     */
    public static List<String> rankedProblems(List<BattleProfile> team, boolean doubles, java.util.function.Function<String, Set<String>> labels) {
        List<String> problems = new ArrayList<>();
        Set<String> species = new HashSet<>();
        Set<String> items = new HashSet<>();
        for (BattleProfile p : team) {
            String name = shortName(p.species());
            if (!species.add(p.species())) problems.add("Species Clause: more than one " + name);
            String item = id(p.heldItem());
            if (doubles && !item.isEmpty() && !items.add(item)) problems.add("Item Clause: more than one Pokémon holds " + shortName(p.heldItem()));
            if (EVASION_ITEMS.contains(item)) problems.add("Evasion Items Clause: " + name + " holds " + shortName(p.heldItem()));
            if (BANNED_ABILITIES.contains(id(p.ability()))) problems.add("Moody Clause: " + name + " has Moody");
            for (String m : p.moves()) {
                String mid = id(m);
                if (OHKO_MOVES.contains(mid)) problems.add("OHKO Clause: " + name + " knows " + shortName(m));
                if (EVASION_MOVES.contains(mid)) problems.add("Evasion Moves Clause: " + name + " knows " + shortName(m));
            }
            Set<String> l = labels == null ? Set.of() : labels.apply(p.species());
            if (l != null) for (String b : BANNED_LABELS) if (l.contains(b)) {
                problems.add(name + " is " + (b.equals("mythical") ? "a Mythical Pokémon" : "a restricted legendary") + ": not allowed on the ladder");
                break;
            }
        }
        return problems.stream().distinct().toList();
    }

    private static String shortName(String id) {
        int i = id.indexOf(':');
        return i >= 0 ? id.substring(i + 1) : id;
    }
}

package com.battlenexus.core.legality;

import com.battlenexus.core.model.BattleProfile;
import com.battlenexus.core.model.Stat;
import com.battlenexus.core.model.StatSpread;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

/**
 * Layer 1 of the provenance firewall: rejects data an unmodded game cannot produce.
 * Maxed stats are legal on purpose (31 IVs and 252 EVs are allowed); only impossible
 * values are rejected.
 */
public final class LegalityChecker {
    public static final int MAX_IV = 31;
    public static final int MAX_EV_PER_STAT = 252;
    public static final int MAX_EV_TOTAL = 510;
    public static final int MAX_LEVEL = 100;
    public static final int MAX_MOVES = 4;

    private final SpeciesData data;

    public LegalityChecker(SpeciesData data) {
        this.data = data;
    }

    public List<String> check(BattleProfile p) {
        List<String> problems = new ArrayList<>();

        if (p.level() < 1 || p.level() > MAX_LEVEL) {
            problems.add("level " + p.level() + " is outside 1-" + MAX_LEVEL);
        }
        checkRange(problems, "IV", p.ivs(), MAX_IV);
        checkRange(problems, "EV", p.evs(), MAX_EV_PER_STAT);
        if (p.evs().total() > MAX_EV_TOTAL) {
            problems.add("EV total " + p.evs().total() + " exceeds " + MAX_EV_TOTAL);
        }

        if (p.moves().isEmpty()) {
            problems.add("no moves");
        }
        if (p.moves().size() > MAX_MOVES) {
            problems.add(p.moves().size() + " moves (max " + MAX_MOVES + ")");
        }
        if (new HashSet<>(p.moves()).size() != p.moves().size()) {
            problems.add("duplicate moves");
        }

        Optional<SpeciesData.FormData> form = data.form(p.species(), p.form());
        if (form.isEmpty()) {
            problems.add("unknown species/form " + p.species() + "/" + p.form());
        } else {
            for (String move : p.moves()) {
                if (!form.get().learnableMoves().contains(move)) {
                    problems.add(p.species() + " cannot learn " + move);
                }
            }
            if (!form.get().abilities().contains(p.ability())) {
                problems.add(p.species() + " cannot have ability " + p.ability());
            }
        }

        if (p.heldItem() != null && !data.itemExists(p.heldItem())) {
            problems.add("unknown held item " + p.heldItem());
        }
        return problems;
    }

    private static void checkRange(List<String> problems, String label, StatSpread spread, int max) {
        for (Stat s : Stat.values()) {
            int v = spread.get(s);
            if (v < 0 || v > max) {
                problems.add(label + " " + s + " = " + v + " is outside 0-" + max);
            }
        }
    }
}

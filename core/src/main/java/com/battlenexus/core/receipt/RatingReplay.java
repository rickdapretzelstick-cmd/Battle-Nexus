package com.battlenexus.core.receipt;

import com.battlenexus.core.identity.MojangTrust;
import com.battlenexus.core.rating.Glicko2;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Ratings computed from receipts alone. Anyone (a player's game, an opponent, the leaderboard crawler)
 * holding the same receipts gets exactly the same numbers: receipts that don't verify are dropped, each
 * match counts once, and matches are replayed in a fixed order (end time, then receipt id), each as its
 * own Glicko-2 rating period.
 */
public final class RatingReplay {
    private RatingReplay() {}

    public record Standing(UUID uuid, String name, Glicko2.Rating rating, int games, int wins, int losses) {}

    public record Result(Map<UUID, Standing> standings, int counted, List<String> rejected) {
        public Standing of(UUID uuid) {
            return standings.getOrDefault(uuid, new Standing(uuid, "?", Glicko2.Rating.initial(), 0, 0, 0));
        }
    }

    public static Result replay(Collection<MatchReceipt> receipts, String format, MojangTrust trust) {
        List<String> rejected = new ArrayList<>();
        Map<String, MatchReceipt> byMatch = new HashMap<>();
        Set<String> seen = new HashSet<>();
        for (MatchReceipt r : receipts) {
            if (!r.format().equals(format) || !seen.add(r.id())) continue;
            String problem = r.problem(trust);
            if (problem != null) {
                rejected.add(r.id() + ": " + problem);
                continue;
            }
            // One receipt per match. Two different valid receipts for one match id would need both players'
            // keys; keep the one with the smaller id so everyone keeps the same one.
            byMatch.merge(r.matchId(), r, (a, b) -> a.id().compareTo(b.id()) <= 0 ? a : b);
        }
        List<MatchReceipt> ordered = new ArrayList<>(byMatch.values());
        ordered.sort(Comparator.comparingLong(MatchReceipt::endedAt).thenComparing(MatchReceipt::id));

        Glicko2 glicko = new Glicko2();
        Map<UUID, Standing> table = new LinkedHashMap<>();
        for (MatchReceipt r : ordered) {
            Standing a = table.getOrDefault(r.p1().uuid(), new Standing(r.p1().uuid(), r.p1().name(), Glicko2.Rating.initial(), 0, 0, 0));
            Standing b = table.getOrDefault(r.p2().uuid(), new Standing(r.p2().uuid(), r.p2().name(), Glicko2.Rating.initial(), 0, 0, 0));
            double scoreA = r.winnerSide() == 1 ? 1.0 : r.winnerSide() == 2 ? 0.0 : 0.5;
            Glicko2.Rating na = glicko.update(a.rating(), List.of(new Glicko2.Result(b.rating(), scoreA)));
            Glicko2.Rating nb = glicko.update(b.rating(), List.of(new Glicko2.Result(a.rating(), 1.0 - scoreA)));
            table.put(a.uuid(), new Standing(a.uuid(), r.p1().name(), na, a.games() + 1,
                    a.wins() + (r.winnerSide() == 1 ? 1 : 0), a.losses() + (r.winnerSide() == 2 ? 1 : 0)));
            table.put(b.uuid(), new Standing(b.uuid(), r.p2().name(), nb, b.games() + 1,
                    b.wins() + (r.winnerSide() == 2 ? 1 : 0), b.losses() + (r.winnerSide() == 1 ? 1 : 0)));
        }
        return new Result(Map.copyOf(table), ordered.size(), List.copyOf(rejected));
    }
}

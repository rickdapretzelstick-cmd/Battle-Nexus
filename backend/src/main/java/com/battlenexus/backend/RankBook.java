package com.battlenexus.backend;

import com.battlenexus.core.rating.Glicko2;
import com.battlenexus.core.rating.RankTiers;
import com.battlenexus.core.rating.RankTiers.Rung;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.UUID;

/**
 * Each player's rank per format, kept in the store as {@code ranks/<uuid>}:
 * the rung they hold (ranks move only after games, with a demotion buffer), career rated games
 * (placement counts across seasons), this season's best rung, and badges from ended seasons.
 *
 * Not thread-safe: always called inside {@link BackendService}'s lock.
 */
final class RankBook {
    private final BackendStore store;

    RankBook(BackendStore store) {
        this.store = store;
    }

    private JsonObject doc(UUID u) {
        JsonObject d = store.doc("ranks/" + u);
        if (d == null) {
            d = new JsonObject();
            d.add("formats", new JsonObject());
            d.add("badges", new JsonArray());
        }
        return d;
    }

    /** The stored state for one format, or a fresh one worked out from the rating (players from before ranks existed). */
    private JsonObject state(JsonObject doc, UUID u, String format) {
        JsonObject formats = doc.getAsJsonObject("formats");
        if (formats.has(format)) return formats.getAsJsonObject(format);
        JsonObject s = new JsonObject();
        BackendStore.StoredRating r = store.rating(u, format).orElse(null);
        int games = r == null ? 0 : r.games();
        Rung rung = r == null ? RankTiers.UNRANKED : RankTiers.afterGame(RankTiers.UNRANKED, RankTiers.conservative(r.rating()), games);
        s.addProperty("games", games);
        s.addProperty("rung", rung.index());
        s.addProperty("best", rung.index());
        return s;
    }

    Rung rung(UUID u, String format) {
        return RankTiers.byIndex(state(doc(u), u, format).get("rung").getAsInt());
    }

    int games(UUID u, String format) {
        return state(doc(u), u, format).get("games").getAsInt();
    }

    /**
     * After a rated game (or a no-show counted as a loss): one more game, and the rung follows the new
     * rating. Call it before the new rating is stored.
     */
    void afterGame(UUID u, String format, Glicko2.Rating after) {
        JsonObject d = doc(u);
        JsonObject s = state(d, u, format);
        int games = s.get("games").getAsInt() + 1;
        Rung next = RankTiers.afterGame(RankTiers.byIndex(s.get("rung").getAsInt()), RankTiers.conservative(after), games);
        s.addProperty("games", games);
        s.addProperty("rung", next.index());
        s.addProperty("best", Math.max(s.get("best").getAsInt(), next.index()));
        d.getAsJsonObject("formats").add(format, s);
        store.putDoc("ranks/" + u, d);
    }

    /**
     * A season ended. Everyone who played the format gets a badge with their best rung; the top
     * placed players get a Nether Star. Then each rung is set from the softly reset rating (no
     * buffer, so most players drop about a tier) and the season best starts again.
     *
     * @param ranked the format's players, best first, with their conservative rating before the reset
     * @param reset their ratings after the reset, in the same order
     */
    void seasonEnded(int season, String format, List<UUID> ranked, List<Glicko2.Rating> reset) {
        int place = 0;
        for (int i = 0; i < ranked.size(); i++) {
            UUID u = ranked.get(i);
            JsonObject d = doc(u);
            JsonObject s = state(d, u, format);
            int games = s.get("games").getAsInt();
            Rung best = RankTiers.byIndex(s.get("best").getAsInt());
            boolean placed = games >= RankTiers.PLACEMENT_GAMES;
            if (placed) place++;
            if (best.tier() != RankTiers.Tier.UNRANKED) {
                JsonObject badge = new JsonObject();
                badge.addProperty("season", season);
                badge.addProperty("format", format);
                badge.addProperty("best", best.label());
                badge.addProperty("icon", best.tier().icon);
                boolean star = placed && place <= RankTiers.NETHER_STAR_PLACES;
                badge.addProperty("netherStar", star);
                if (star) badge.addProperty("place", place);
                d.getAsJsonArray("badges").add(badge);
            }
            Rung after = placed ? RankTiers.rungFor(RankTiers.conservative(reset.get(i))) : RankTiers.UNRANKED;
            s.addProperty("rung", after.index());
            s.addProperty("best", after.index());
            d.getAsJsonObject("formats").add(format, s);
            store.putDoc("ranks/" + u, d);
        }
    }

    /** What clients draw: tier, division, label, icon, the rating shown for Netherite, and placement progress. */
    JsonObject json(UUID u, String format, Glicko2.Rating current) {
        JsonObject s = state(doc(u), u, format);
        Rung r = RankTiers.byIndex(s.get("rung").getAsInt());
        int games = s.get("games").getAsInt();
        JsonObject j = new JsonObject();
        j.addProperty("tier", r.tier().name());
        j.addProperty("division", r.division());
        String label = r.label();
        long points = Math.round(RankTiers.conservative(current));
        if (r.tier() == RankTiers.Tier.NETHERITE) label = label + " " + points;
        j.addProperty("label", label);
        j.addProperty("icon", r.tier().icon);
        j.addProperty("points", points);
        j.addProperty("games", games);
        if (r.tier() == RankTiers.Tier.UNRANKED) j.addProperty("placementLeft", Math.max(0, RankTiers.PLACEMENT_GAMES - games));
        j.addProperty("netherStars", (int) badges(u).asList().stream()
                .filter(b -> b.getAsJsonObject().get("netherStar").getAsBoolean()).count());
        return j;
    }

    JsonArray badges(UUID u) {
        return doc(u).getAsJsonArray("badges");
    }
}

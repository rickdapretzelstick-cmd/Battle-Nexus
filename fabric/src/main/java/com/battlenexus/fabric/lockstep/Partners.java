package com.battlenexus.fabric.lockstep;

import com.battlenexus.core.model.Registration;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.registration.TeamBook;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.UUID;

/**
 * Partner looks for the VS intro: species, form and aspects as a small JSON object
 * ({"species":"cobblemon:pikachu","aspects":["shiny"]}), "" for none. Cosmetic only.
 */
public final class Partners {
    private Partners() {}

    /** The player's partner (chosen in the Team tab, else the battle team's first Pokémon), or "". */
    public static String of(UUID player) {
        try {
            String key = TeamBook.get(player).partnerOrDefault();
            if (key.isEmpty()) return "";
            for (Registration r : NexusServices.registration().registrations(player)) {
                if (!r.key().equals(key)) continue;
                var prof = r.snapshot().profile();
                JsonObject o = new JsonObject();
                o.addProperty("species", prof.species());
                JsonArray a = new JsonArray();
                prof.aspects().forEach(a::add);
                if (prof.shiny() && !prof.aspects().contains("shiny")) a.add("shiny");
                o.add("aspects", a);
                return o.toString();
            }
        } catch (RuntimeException ignored) {
        }
        return "";
    }

    public static String of(Pokemon p) {
        if (p == null) return "";
        JsonObject o = new JsonObject();
        o.addProperty("species", p.getSpecies().getResourceIdentifier().toString());
        JsonArray a = new JsonArray();
        p.getAspects().forEach(a::add);
        o.add("aspects", a);
        return o.toString();
    }

    /** A partner from someone else's game: only the two known fields, length-capped. */
    public static String clean(String json) {
        if (json == null || json.isEmpty() || json.length() > 1024) return "";
        try {
            JsonObject in = JsonParser.parseString(json).getAsJsonObject();
            String species = in.get("species").getAsString();
            if (!species.matches("[a-z0-9_.-]+:[a-z0-9_/.-]+")) return "";
            JsonObject o = new JsonObject();
            o.addProperty("species", species);
            JsonArray a = new JsonArray();
            if (in.has("aspects")) for (var e : in.getAsJsonArray("aspects")) {
                String s = e.getAsString();
                if (a.size() < 16 && s.matches("[a-z0-9_=.-]{1,40}")) a.add(s);
            }
            o.add("aspects", a);
            return o.toString();
        } catch (RuntimeException e) {
            return "";
        }
    }
}

package com.battlenexus.fabric.lockstep;

import com.cobblemon.mod.common.api.battles.model.actor.BattleActor;
import com.cobblemon.mod.common.battles.DefaultActionResponse;
import com.cobblemon.mod.common.battles.ForcePassActionResponse;
import com.cobblemon.mod.common.battles.ForfeitActionResponse;
import com.cobblemon.mod.common.battles.MoveActionResponse;
import com.cobblemon.mod.common.battles.PassActionResponse;
import com.cobblemon.mod.common.battles.ShowdownActionResponse;
import com.cobblemon.mod.common.battles.SwitchActionResponse;
import com.cobblemon.mod.common.battles.pokemon.BattlePokemon;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A player's answer to one Showdown request (one response per active Pokémon) as lockstep JSON, and back.
 *
 * Both games build the battle with the same sides, so targets ("p2a") mean the same thing in both.
 * Pokémon are named by their slot in the team, never by UUID: the phase 0 test showed the two games
 * may give the same Pokémon different identities.
 */
public final class ChoiceCodec {
    private ChoiceCodec() {}

    public static String encode(List<? extends ShowdownActionResponse> responses, BattleActor owner) {
        JsonArray arr = new JsonArray();
        for (ShowdownActionResponse r : responses) {
            JsonObject o = new JsonObject();
            if (r instanceof MoveActionResponse m) {
                o.addProperty("a", "move");
                o.addProperty("move", m.getMoveName());
                if (m.getTargetPnx() != null) o.addProperty("target", m.getTargetPnx());
                if (m.getGimmickID() != null) o.addProperty("gimmick", m.getGimmickID());
            } else if (r instanceof SwitchActionResponse s) {
                o.addProperty("a", "switch");
                o.addProperty("slot", slotOf(owner, s.getNewPokemonId()));
            } else if (r instanceof ForfeitActionResponse) {
                o.addProperty("a", "forfeit");
            } else if (r instanceof ForcePassActionResponse) {
                o.addProperty("a", "forcepass");
            } else if (r instanceof PassActionResponse) {
                o.addProperty("a", "pass");
            } else if (r instanceof DefaultActionResponse) {
                o.addProperty("a", "default");
            } else {
                throw new IllegalArgumentException("this action can't be used in an online battle: " + r.getClass().getSimpleName());
            }
            arr.add(o);
        }
        return arr.toString();
    }

    public static List<ShowdownActionResponse> decode(String json, BattleActor target) {
        List<ShowdownActionResponse> out = new ArrayList<>();
        for (JsonElement e : JsonParser.parseString(json).getAsJsonArray()) {
            JsonObject o = e.getAsJsonObject();
            String a = o.get("a").getAsString();
            out.add(switch (a) {
                case "move" -> new MoveActionResponse(o.get("move").getAsString(),
                        o.has("target") ? o.get("target").getAsString() : null,
                        o.has("gimmick") ? o.get("gimmick").getAsString() : null);
                case "switch" -> new SwitchActionResponse(uuidAt(target, o.get("slot").getAsInt()));
                case "forfeit" -> new ForfeitActionResponse();
                case "forcepass" -> new ForcePassActionResponse();
                case "pass" -> PassActionResponse.INSTANCE;
                case "default" -> new DefaultActionResponse();
                default -> throw new IllegalArgumentException("unknown action '" + a + "'");
            });
        }
        return out;
    }

    private static int slotOf(BattleActor owner, UUID pokemon) {
        List<BattlePokemon> list = owner.getPokemonList();
        for (int i = 0; i < list.size(); i++) if (list.get(i).getUuid().equals(pokemon)) return i;
        throw new IllegalArgumentException("switch to a Pokémon that is not in the team: " + pokemon);
    }

    private static UUID uuidAt(BattleActor target, int slot) {
        List<BattlePokemon> list = target.getPokemonList();
        if (slot < 0 || slot >= list.size()) throw new IllegalArgumentException("switch to team slot " + slot + " of " + list.size());
        return list.get(slot).getUuid();
    }
}

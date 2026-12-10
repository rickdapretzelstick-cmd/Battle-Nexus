package com.battlenexus.fabric.lockstep;

import com.cobblemon.mod.common.api.battles.model.PokemonBattle;
import com.cobblemon.mod.common.api.battles.model.ai.BattleAI;
import com.cobblemon.mod.common.battles.ActiveBattlePokemon;
import com.cobblemon.mod.common.battles.BattleSide;
import com.cobblemon.mod.common.battles.ShowdownActionResponse;
import com.cobblemon.mod.common.battles.ShowdownMoveset;
import com.cobblemon.mod.common.battles.pokemon.BattlePokemon;
import com.cobblemon.mod.common.entity.npc.NPCBattleActor;
import com.cobblemon.mod.common.entity.npc.NPCEntity;

import java.util.List;
import java.util.function.Consumer;

/**
 * The opponent in a lockstep battle (docs/LOCKSTEP_PLAN.md): a trainer NPC in the local arena whose
 * choices come from the other player's game instead of an AI.
 *
 * It must not answer the moment Showdown asks, as Cobblemon's AI actors do. An instant answer from
 * side 1 makes Cobblemon dispatch before side 2's request has arrived and clear that request, so a
 * player on side 2 is never asked and the battle hangs on turn 1 (found by the phase 0 GameTest).
 * Like a player, it waits: Cobblemon dispatches once both sides have answered.
 *
 * When a choice is needed, {@code onRequest} is called; the caller answers later with
 * {@link #setActionResponses(List)}.
 */
public class RemoteBattleActor extends NPCBattleActor {
    private volatile Consumer<RemoteBattleActor> onRequest = a -> { };

    public RemoteBattleActor(NPCEntity npc, List<BattlePokemon> team) {
        super(npc, team, 0, NEVER);
    }

    /** Called (on the server thread) each time Showdown asks this side to choose. */
    public void onRequest(Consumer<RemoteBattleActor> listener) {
        this.onRequest = listener == null ? a -> { } : listener;
    }

    @Override
    public void onChoiceRequested() {
        onRequest.accept(this);
    }

    /** The AI slot NPCBattleActor requires. Never consulted: choices arrive from the network. */
    private static final BattleAI NEVER = new BattleAI() {
        @Override
        public ShowdownActionResponse choose(ActiveBattlePokemon active, PokemonBattle battle, BattleSide side, ShowdownMoveset moveset, boolean forceSwitch) {
            throw new IllegalStateException("a remote lockstep actor was asked to choose by itself");
        }
    };
}

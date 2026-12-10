package com.battlenexus.fabric.mixin;

import com.battlenexus.fabric.lockstep.LockstepService;
import com.cobblemon.mod.common.api.battles.model.actor.BattleActor;
import com.cobblemon.mod.common.battles.ShowdownActionResponse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Sees a player's choice the moment Cobblemon gets it, before Cobblemon may send it to Showdown and
 * clear it. Only lockstep battles act on it; every other battle passes through untouched.
 */
@Mixin(value = BattleActor.class, remap = false)
public abstract class BattleActorMixin {

    @Inject(method = "setActionResponses", at = @At("HEAD"))
    private void battleNexus$lockstepChoice(List<? extends ShowdownActionResponse> responses, CallbackInfo ci) {
        LockstepService.onActionResponses((BattleActor) (Object) this, responses);
    }
}

package com.battlenexus.fabric.mixin;

import com.battlenexus.fabric.match.ShowdownBridge;
import com.cobblemon.mod.common.api.battles.model.PokemonBattle;
import com.cobblemon.mod.common.battles.runner.graal.GraalShowdownService;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Seed injection and replay capture for Nexus matches (see {@link ShowdownBridge}). Battles that are
 * not Nexus matches pass through untouched.
 */
@Mixin(value = GraalShowdownService.class, remap = false)
public abstract class GraalShowdownServiceMixin {

    @Inject(method = "startBattle", at = @At("HEAD"))
    private void battleNexus$seed(PokemonBattle battle, String[] messages, CallbackInfo ci) {
        ShowdownBridge.onStartBattle(battle, messages);
    }

    @Inject(method = "endBattle", at = @At("HEAD"))
    private void battleNexus$capture(PokemonBattle battle, CallbackInfo ci) {
        ShowdownBridge.onEndBattle(this, battle);
    }
}

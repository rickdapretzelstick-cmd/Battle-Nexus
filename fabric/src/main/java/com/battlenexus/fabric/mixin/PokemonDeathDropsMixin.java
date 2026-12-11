package com.battlenexus.fabric.mixin;

import com.battlenexus.fabric.arena.ArenaManager;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.entity.pokemon.PokemonServerDelegate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Cobblemon's own death drops (species loot and held item), which by default fall after the faint animation,
 * outside the vanilla death-loot method: none in the arena, where every Nexus battle runs.
 */
@Mixin(value = PokemonServerDelegate.class, remap = false)
public abstract class PokemonDeathDropsMixin {
    @Inject(method = "doDeathDrops", at = @At("HEAD"), cancellable = true)
    private void battleNexus$noLootInTheArena(CallbackInfo ci) {
        PokemonEntity e = ((PokemonServerDelegate) (Object) this).getEntity();
        if (e != null && e.level().dimension().equals(ArenaManager.ARENA)) ci.cancel();
    }
}
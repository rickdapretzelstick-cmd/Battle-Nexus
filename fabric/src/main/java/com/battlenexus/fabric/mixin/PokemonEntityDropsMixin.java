package com.battlenexus.fabric.mixin;

import com.battlenexus.fabric.arena.ArenaManager;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * No loot from Nexus battles. The battle copies of both teams belong to nobody, so Cobblemon treats a
 * fainted one as wild: it dropped the species' loot, its held item and experience orbs. Every battle
 * (ranked, practice, online) runs in the arena dimension, so nothing that dies there drops anything.
 */
@Mixin(PokemonEntity.class)
public abstract class PokemonEntityDropsMixin {
    @Inject(method = "dropAllDeathLoot", at = @At("HEAD"), cancellable = true)
    private void battleNexus$noLootInTheArena(ServerLevel level, DamageSource source, CallbackInfo ci) {
        if (level.dimension().equals(ArenaManager.ARENA)) ci.cancel();
    }
}
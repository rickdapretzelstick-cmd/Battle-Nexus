package com.battlenexus.fabric.mixin;

import com.battlenexus.fabric.arena.FaceForward;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Arena stand-ins (online opponent, practice trainer) can't be hurt by anything, creative players and
 * /kill-style damage included, and can't be pushed.
 */
@Mixin(LivingEntity.class)
public abstract class LivingEntityStandInMixin {
    @Inject(method = "hurt", at = @At("HEAD"), cancellable = true)
    private void battleNexus$standInsTakeNoDamage(DamageSource source, float amount, CallbackInfoReturnable<Boolean> cir) {
        if (FaceForward.isHeld(this)) cir.setReturnValue(false);
    }

    @Inject(method = "isPushable", at = @At("HEAD"), cancellable = true)
    private void battleNexus$standInsCantBePushed(CallbackInfoReturnable<Boolean> cir) {
        if (FaceForward.isHeld(this)) cir.setReturnValue(false);
    }
}
package com.battlenexus.fabric.mixin.client;

import com.battlenexus.fabric.client.cine.BattleCamera;
import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The director camera takes the view during Nexus battles (and draws the player's own model). */
@Mixin(Camera.class)
public abstract class CameraMixin {
    @Shadow private boolean detached;

    @Shadow protected abstract void setPosition(double x, double y, double z);

    @Shadow protected abstract void setRotation(float yRot, float xRot);

    @Inject(method = "setup", at = @At("TAIL"))
    private void battleNexus$direct(BlockGetter level, Entity entity, boolean detachedIn, boolean mirror, float partialTick, CallbackInfo ci) {
        // The stadium show directs first (and blends itself into the battle camera); then the battle camera.
        double[] f = com.battlenexus.fabric.client.stadium.StadiumClient.frame(partialTick);
        if (f == null && !com.battlenexus.fabric.client.stadium.StadiumClient.directing()) f = BattleCamera.frame();
        if (f == null) return;
        setRotation((float) f[3], (float) f[4]);
        setPosition(f[0], f[1], f[2]);
        detached = true;
    }
}

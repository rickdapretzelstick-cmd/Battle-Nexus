package com.battlenexus.fabric.mixin.client;

import com.battlenexus.fabric.client.cine.BattleCamera;
import com.battlenexus.fabric.client.stadium.StadiumClient;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * No view bobbing and no hurt tilt on a directed camera: the game applies both to whatever the camera is,
 * so the player's own steps shook the stadium show's and battle camera's shots.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererBobMixin {
    @Inject(method = "bobView", at = @At("HEAD"), cancellable = true)
    private void battleNexus$noBob(PoseStack poseStack, float partialTick, CallbackInfo ci) {
        if (StadiumClient.directing() || BattleCamera.active()) ci.cancel();
    }

    @Inject(method = "bobHurt", at = @At("HEAD"), cancellable = true)
    private void battleNexus$noHurtTilt(PoseStack poseStack, float partialTick, CallbackInfo ci) {
        if (StadiumClient.directing() || BattleCamera.active()) ci.cancel();
    }
}

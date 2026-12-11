package com.battlenexus.fabric.mixin.client;

import com.battlenexus.fabric.client.cine.BattleCamera;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** No first-person hand floating in front of the director camera's shots. */
@Mixin(GameRenderer.class)
public abstract class GameRendererHandMixin {
    @Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true)
    private void battleNexus$noHand(Camera camera, float partialTick, Matrix4f projection, CallbackInfo ci) {
        if (BattleCamera.active() || com.battlenexus.fabric.client.stadium.StadiumClient.directing()) ci.cancel();
    }
}

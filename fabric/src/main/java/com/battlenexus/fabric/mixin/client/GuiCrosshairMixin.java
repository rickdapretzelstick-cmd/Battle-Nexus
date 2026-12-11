package com.battlenexus.fabric.mixin.client;

import com.battlenexus.fabric.client.cine.BattleCamera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** No crosshair over the director camera's shots. */
@Mixin(Gui.class)
public abstract class GuiCrosshairMixin {
    @Inject(method = "renderCrosshair", at = @At("HEAD"), cancellable = true)
    private void battleNexus$noCrosshair(GuiGraphics g, DeltaTracker delta, CallbackInfo ci) {
        if (BattleCamera.active() || com.battlenexus.fabric.client.stadium.StadiumClient.directing()) ci.cancel();
    }
}

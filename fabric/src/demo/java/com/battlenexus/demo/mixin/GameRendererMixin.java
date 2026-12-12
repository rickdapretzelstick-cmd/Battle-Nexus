package com.battlenexus.demo.mixin;

import com.battlenexus.demo.DemoRecorder;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** After the world, HUD and any screen are drawn into the main target: the frame as the player sees it. */
@Mixin(GameRenderer.class)
public class GameRendererMixin {
    @Inject(method = "render", at = @At("TAIL"))
    private void battleNexusDemo$frame(DeltaTracker delta, boolean renderLevel, CallbackInfo ci) {
        DemoRecorder.onFrame();
    }
}

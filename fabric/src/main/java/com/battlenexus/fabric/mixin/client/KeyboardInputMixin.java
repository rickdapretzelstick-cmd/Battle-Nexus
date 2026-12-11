package com.battlenexus.fabric.mixin.client;

import com.battlenexus.fabric.client.stadium.StadiumClient;
import net.minecraft.client.player.Input;
import net.minecraft.client.player.KeyboardInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * During the stadium show the player's movement input is scripted: still while the stadium goes up, then
 * a real walk out of their own tunnel onto their battle spot. Read after the keys, so no binding is touched.
 */
@Mixin(KeyboardInput.class)
public abstract class KeyboardInputMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void battleNexus$walkOut(boolean slow, float slowFactor, CallbackInfo ci) {
        StadiumClient.steer((Input) (Object) this);
    }
}

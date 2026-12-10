package com.battlenexus.fabric.mixin.client;

import com.battlenexus.fabric.client.OnlineClient;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A world opened to the Nexus relay is not on the LAN: say so in the window title. */
@Mixin(Minecraft.class)
public abstract class MinecraftTitleMixin {
    @Inject(method = "createTitle", at = @At("RETURN"), cancellable = true)
    private void battleNexus$title(CallbackInfoReturnable<String> cir) {
        if (OnlineClient.hostingOnline()) {
            String t = cir.getReturnValue();
            int dash = t.indexOf(" - ");
            cir.setReturnValue((dash >= 0 ? t.substring(0, dash) : t) + " - Battle Nexus (hosting online)");
        }
    }
}

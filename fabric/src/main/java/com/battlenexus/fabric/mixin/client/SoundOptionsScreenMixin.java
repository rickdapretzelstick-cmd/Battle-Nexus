package com.battlenexus.fabric.mixin.client;

import com.battlenexus.fabric.client.cine.CineSettings;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.options.SoundOptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Arrays;

/** A "Battle Music" slider in Music & Sounds, next to the game's own: battle music has its own volume, apart from Music. */
@Mixin(SoundOptionsScreen.class)
public abstract class SoundOptionsScreenMixin {
    @Inject(method = "getAllSoundOptionsExceptMaster", at = @At("RETURN"), cancellable = true)
    private void battleNexus$battleMusicSlider(CallbackInfoReturnable<OptionInstance<?>[]> cir) {
        OptionInstance<Double> slider = new OptionInstance<>("options.battle_nexus.battle_music", OptionInstance.noTooltip(),
                (caption, v) -> v <= 0 ? Options.genericValueLabel(caption, Component.translatable("options.off"))
                        : Component.translatable("options.percent_value", caption, (int) Math.round(v * 100)),
                OptionInstance.UnitDouble.INSTANCE, CineSettings.get().battleMusicVolume, v -> {
                    CineSettings.get().battleMusicVolume = v;
                    CineSettings.save();
                });
        OptionInstance<?>[] in = cir.getReturnValue();
        OptionInstance<?>[] out = Arrays.copyOf(in, in.length + 1);
        out[in.length] = slider;
        cir.setReturnValue(out);
    }
}

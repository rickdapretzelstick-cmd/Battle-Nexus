package com.battlenexus.fabric.mixin;

import com.mojang.serialization.Lifecycle;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.List;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Minecraft calls every non-vanilla dimension "experimental", which shows the "Worlds using Experimental
 * Settings are not supported" screen on every world load. The Battle Nexus arena is a plain void dimension
 * owned by this mod, so it is reported as stable. Other mods' dimensions are left exactly as they were.
 */
@Mixin(WorldDimensions.class)
public abstract class WorldDimensionsMixin {
    @Inject(method = "checkStability", at = @At("HEAD"), cancellable = true)
    private static void battleNexus$arenaIsStable(ResourceKey<LevelStem> key, LevelStem stem, CallbackInfoReturnable<Lifecycle> cir) {
        if (isOurs(key)) cir.setReturnValue(Lifecycle.stable());
    }

    /** {@code bake} also calls a world experimental when it has more dimensions than vanilla; the arena is not counted. */
    @Redirect(method = "bake", at = @At(value = "INVOKE", target = "Ljava/util/List;size()I"))
    private int battleNexus$countWithoutArena(List<?> entries) {
        int n = 0;
        for (Object e : entries) {
            if (!(e instanceof WorldDimensionsEntryAccessor a) || !isOurs(a.battleNexus$key())) n++;
        }
        return n;
    }

    private static boolean isOurs(ResourceKey<LevelStem> key) {
        return "battle_nexus".equals(key.location().getNamespace());
    }
}

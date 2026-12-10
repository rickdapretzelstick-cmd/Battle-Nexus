package com.battlenexus.fabric.mixin;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.dimension.LevelStem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Reads the key of the local {@code Entry} record inside {@code WorldDimensions.bake}. */
@Mixin(targets = "net.minecraft.world.level.levelgen.WorldDimensions$1Entry")
public interface WorldDimensionsEntryAccessor {
    @Accessor("key")
    ResourceKey<LevelStem> battleNexus$key();
}

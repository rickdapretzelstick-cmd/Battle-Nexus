package com.battlenexus.fabric.gametest.mixin;

import net.minecraft.core.Registry;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.WorldLoader;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * TEST HARNESS ONLY. Vanilla's GameTest server bakes its world with an empty dimension registry, so
 * datapack dimensions (like battle_nexus:arena) never load there, unlike in real singleplayer and
 * dedicated servers, which bake with the datapack's dimensions. This makes the test server do the same.
 */
@Mixin(GameTestServer.class)
public abstract class GameTestServerMixin {
    @Redirect(method = "method_40377", remap = false, at = @At(value = "INVOKE", remap = false,
            target = "Lnet/minecraft/world/level/levelgen/WorldDimensions;bake(Lnet/minecraft/core/Registry;)Lnet/minecraft/world/level/levelgen/WorldDimensions$Complete;"))
    private static WorldDimensions.Complete battleNexusTest$bakeWithDatapackDimensions(
            WorldDimensions dimensions, Registry<LevelStem> empty, LevelSettings settings, WorldLoader.DataLoadContext context) {
        return dimensions.bake(context.datapackDimensions().registryOrThrow(net.minecraft.core.registries.Registries.LEVEL_STEM));
    }
}

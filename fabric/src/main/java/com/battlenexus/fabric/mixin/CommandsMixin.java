package com.battlenexus.fabric.mixin;

import com.battlenexus.fabric.provenance.CommandTracker;
import com.mojang.brigadier.ParseResults;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Marks the span of every player/console/command-block command for {@link CommandTracker}. */
@Mixin(Commands.class)
public abstract class CommandsMixin {

    @Inject(method = "performCommand", at = @At("HEAD"))
    private void battleNexus$enter(ParseResults<CommandSourceStack> parse, String command, CallbackInfo ci) {
        CommandTracker.enter(command);
    }

    @Inject(method = "performCommand", at = @At("RETURN"))
    private void battleNexus$exit(ParseResults<CommandSourceStack> parse, String command, CallbackInfo ci) {
        CommandTracker.exit();
    }
}

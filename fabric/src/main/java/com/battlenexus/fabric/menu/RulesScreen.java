package com.battlenexus.fabric.menu;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;

/** Explains the eligibility rules that are actually enforced today. Format rules arrive in Phase 4. */
public final class RulesScreen extends MenuScreen {

    public RulesScreen(ServerPlayer player) {
        super(player);
    }

    @Override
    public Component title() {
        return Component.literal("Battle Rules");
    }

    @Override
    public int rows() {
        return 3;
    }

    @Override
    protected void build() {
        set(10, icon(new ItemStack(Items.LIME_DYE), Component.literal("Legitimately obtained").withStyle(ChatFormatting.GREEN),
                List.of(line("Caught, hatched, starter, revived fossil,", ChatFormatting.GRAY),
                        line("or traded from one of those.", ChatFormatting.GRAY),
                        line("Eligible for every format, including ranked.", ChatFormatting.WHITE))));
        set(11, icon(new ItemStack(Items.YELLOW_DYE), Component.literal("Legacy").withStyle(ChatFormatting.YELLOW),
                List.of(line("Owned before Battle Nexus was installed,", ChatFormatting.GRAY),
                        line("with matching original-trainer data.", ChatFormatting.GRAY),
                        line("Ranked: decided per format.", ChatFormatting.WHITE))));
        set(12, icon(new ItemStack(Items.ORANGE_DYE), Component.literal("Unknown origin").withStyle(ChatFormatting.GOLD),
                List.of(line("No recognised way it was obtained.", ChatFormatting.GRAY),
                        line("Casual and private battles only.", ChatFormatting.WHITE))));
        set(13, icon(new ItemStack(Items.RED_DYE), Component.literal("Command-created").withStyle(ChatFormatting.RED),
                List.of(line("Given or spawned by a command.", ChatFormatting.GRAY),
                        line("Private matches only.", ChatFormatting.WHITE))));
        set(15, icon(new ItemStack(Items.NETHER_STAR), Component.literal("Stats are never held against you").withStyle(ChatFormatting.AQUA),
                List.of(line("Perfect IVs, max EVs and bred Pokémon are fine.", ChatFormatting.GRAY),
                        line("Only impossible data is rejected", ChatFormatting.GRAY),
                        line("(e.g. IV 32, 600 EVs, unlearnable moves).", ChatFormatting.GRAY))));
        set(16, icon(new ItemStack(Items.SHIELD), Component.literal("Your Pokémon stay home").withStyle(ChatFormatting.AQUA),
                List.of(line("Registering stores a copy.", ChatFormatting.GRAY),
                        line("Battles use the copy and never change", ChatFormatting.GRAY),
                        line("the original Pokémon.", ChatFormatting.GRAY))));
        set(22, icon(new ItemStack(Items.MAP), Component.literal("Format rules").withStyle(ChatFormatting.GRAY),
                List.of(line("Level caps, bans, team size, Mega rules:", ChatFormatting.DARK_GRAY),
                        line("not available yet (planned for Phase 4).", ChatFormatting.RED))));
        set(18, icon(new ItemStack(Items.ARROW), Component.literal("Back"), List.of()),
                (type, button) -> new MainMenuScreen(player).open());
    }
}

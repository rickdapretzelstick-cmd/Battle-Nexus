package com.battlenexus.fabric.menu;

import com.battlenexus.fabric.NexusServices;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;

/** The Registrar's front desk: the eight entries from the design. */
public final class MainMenuScreen extends MenuScreen {

    public MainMenuScreen(ServerPlayer player) {
        super(player);
    }

    @Override
    public Component title() {
        return Component.literal("Battle Nexus Registrar");
    }

    @Override
    public int rows() {
        return 3;
    }

    @Override
    protected void build() {
        viaCommand(10, Items.NETHERITE_SWORD, "Competitive Matchmaking", "Ranked Singles & Doubles with Glicko-2 ratings.",
                "/nexusonline queue <format>");
        viaCommand(11, Items.IRON_SWORD, "Casual Battles", "Unranked battles with minimal restrictions.",
                "/nexusonline challenge <player> <format>");
        set(12, icon(new ItemStack(Items.BELL), Component.literal("Challenge a Player").withStyle(ChatFormatting.AQUA),
                List.of(line("Battle someone who is in this world.", ChatFormatting.GRAY),
                        line("Friends elsewhere: press N (Battle Nexus screen).", ChatFormatting.DARK_GRAY),
                        line("Click to open", ChatFormatting.YELLOW))),
                (type, button) -> new ChallengeScreen(player).open());
        viaCommand(13, Items.WRITABLE_BOOK, "Friend List", "Add, accept and manage friends.", "/nexusonline friends");
        set(14, icon(new ItemStack(Items.CLOCK), Component.literal("Battle History").withStyle(ChatFormatting.AQUA),
                List.of(line("Your recent Nexus battles and results.", ChatFormatting.GRAY),
                        line("Click to open", ChatFormatting.YELLOW))),
                (type, button) -> new HistoryScreen(player).open());
        viaCommand(15, Items.GOLDEN_HELMET, "Competitive Rankings", "Leaderboards for every ranked format.", "/nexusonline ladder");

        int count = NexusServices.registration().registrations(player.getUUID()).size();
        set(16, icon(new ItemStack(Items.ENDER_CHEST), Component.literal("Registered Pokémon").withStyle(ChatFormatting.AQUA),
                List.of(line("Pokémon you have registered for Nexus battles.", ChatFormatting.GRAY),
                        line(count + " registered", ChatFormatting.WHITE),
                        line("Click to open", ChatFormatting.YELLOW))),
                (type, button) -> new RosterScreen(player).open());

        viaCommand(21, Items.GOLDEN_SWORD, "Tournaments", "Single-elimination brackets, seeded by rating.", "/nexusonline tournament");
        viaCommand(23, Items.NETHER_STAR, "Seasons", "Final standings of past ranked seasons.", "/nexusonline season");
        set(22, icon(new ItemStack(Items.BOOK), Component.literal("Battle Rules").withStyle(ChatFormatting.AQUA),
                List.of(line("Which Pokémon may enter which battles.", ChatFormatting.GRAY),
                        line("Click to open", ChatFormatting.YELLOW))),
                (type, button) -> new RulesScreen(player).open());
    }

    /**
     * Online features live on the client (it talks to the backend with its own Mojang-verified login),
     * so this server-side menu cannot run them itself: it points to the client command honestly.
     */
    private void viaCommand(int slot, Item item, String name, String description, String command) {
        set(slot, icon(new ItemStack(item), Component.literal(name).withStyle(ChatFormatting.AQUA),
                List.of(line(description, ChatFormatting.GRAY),
                        line("Online: needs the Nexus backend", ChatFormatting.DARK_GRAY),
                        line("Use " + command, ChatFormatting.YELLOW))),
                (type, button) -> {
                    player.closeContainer();
                    message(Component.literal("[Battle Nexus] " + name + ": type " + command
                            + " (log in first with /nexusonline login).").withStyle(ChatFormatting.AQUA));
                });
    }
}

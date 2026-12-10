package com.battlenexus.fabric.menu;

import com.battlenexus.core.model.Registration;
import com.battlenexus.fabric.NexusServices;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;

/** The player's registered Pokémon. Shift-click removes a registration (the Pokémon itself is untouched). */
public final class RosterScreen extends MenuScreen {

    public RosterScreen(ServerPlayer player) {
        super(player);
    }

    @Override
    public Component title() {
        return Component.literal("Registered Pokémon");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    protected void build() {
        List<Registration> regs = NexusServices.registration().registrations(player.getUUID());
        for (int i = 0; i < Math.min(regs.size(), 45); i++) {
            Registration r = regs.get(i);
            List<Component> lore = new ArrayList<>(Labels.registrationLines(r));
            lore.add(Component.empty());
            lore.add(line("Shift-click to unregister", ChatFormatting.DARK_RED));
            String name = Labels.speciesName(r.snapshot().profile().species());
            set(i, icon(Labels.pokemonIcon(r.snapshot().profile()), Component.literal(name).withStyle(ChatFormatting.WHITE), lore),
                    (type, button) -> {
                        if (type != ClickType.QUICK_MOVE) return;
                        if (NexusServices.registration().unregister(player.getUUID(), r.key())) {
                            message(Component.literal("[Battle Nexus] Unregistered " + name
                                    + ". The Pokémon itself was not changed.").withStyle(ChatFormatting.YELLOW));
                        }
                    });
        }

        set(45, icon(new ItemStack(Items.ARROW), Component.literal("Back"), List.of()),
                (type, button) -> new MainMenuScreen(player).open());
        set(49, icon(new ItemStack(Items.EMERALD), Component.literal("Register from party").withStyle(ChatFormatting.GREEN),
                        List.of(line("Pick Pokémon from your current party.", ChatFormatting.GRAY),
                                line("A copy is registered; your Pokémon stays here.", ChatFormatting.GRAY))),
                (type, button) -> new PartyScreen(player).open());
        set(53, icon(new ItemStack(Items.COMPASS), Component.literal("Storage").withStyle(ChatFormatting.GRAY),
                List.of(line(regs.size() + " / " + NexusServices.backend().maxRegistrations() + " registered", ChatFormatting.WHITE),
                        line(NexusServices.backend().describe(), ChatFormatting.DARK_GRAY))));
    }
}

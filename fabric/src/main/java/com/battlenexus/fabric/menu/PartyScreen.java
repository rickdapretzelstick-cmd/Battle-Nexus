package com.battlenexus.fabric.menu;

import com.battlenexus.core.model.Registration;
import com.battlenexus.core.provenance.Verdict;
import com.battlenexus.core.provenance.VerdictEngine;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.cobblemon.ProfileExtractor;
import com.battlenexus.fabric.provenance.ProvenanceStore;
import com.battlenexus.fabric.registration.RegistrationService;
import com.cobblemon.mod.common.item.PokemonItem;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Shows the current party; clicking a Pokémon registers (or re-registers) a snapshot of it. */
public final class PartyScreen extends MenuScreen {

    public PartyScreen(ServerPlayer player) {
        super(player);
    }

    @Override
    public Component title() {
        return Component.literal("Register from party");
    }

    @Override
    public int rows() {
        return 2;
    }

    @Override
    protected void build() {
        Set<java.util.UUID> registered = NexusServices.registration().registrations(player.getUUID()).stream()
                .map(r -> r.snapshot().pokemonUuid()).collect(Collectors.toSet());

        var party = PlayerExtensionsKt.party(player);
        for (int slot = 0; slot < 6; slot++) {
            Pokemon p = party.get(slot);
            if (p == null) continue;
            Verdict preview = VerdictEngine.evaluate(ProvenanceStore.read(p), p.getUuid(), player.getUUID());
            boolean already = registered.contains(p.getUuid());

            List<Component> lore = new ArrayList<>(Labels.profileLines(ProfileExtractor.extract(p)));
            lore.add(Component.empty());
            lore.add(Labels.verdict(preview));
            lore.add(already ? line("Already registered — click to update the snapshot", ChatFormatting.AQUA)
                    : line("Click to register", ChatFormatting.YELLOW));

            set(slot + 1, icon(PokemonItem.from(p), Component.literal(p.getSpecies().getName()).withStyle(ChatFormatting.WHITE), lore),
                    (type, button) -> register(p));
        }
        set(9, icon(new ItemStack(Items.ARROW), Component.literal("Back"), List.of()),
                (type, button) -> new RosterScreen(player).open());
    }

    private void register(Pokemon p) {
        RegistrationService.Result result = NexusServices.registration().register(player.server, player.getUUID(), p);
        switch (result) {
            case RegistrationService.Accepted ok -> {
                Registration r = ok.registration();
                message(Component.literal("[Battle Nexus] " + (ok.replacedExisting() ? "Updated " : "Registered ")
                        + p.getSpecies().getName() + ". ").withStyle(ChatFormatting.GREEN).append(Labels.verdict(r.verdict())));
            }
            case RegistrationService.Rejected no -> {
                message(Component.literal("[Battle Nexus] Not registered: " + no.reason()).withStyle(ChatFormatting.RED));
                no.details().stream().limit(6).forEach(d -> message(Component.literal("  • " + d).withStyle(ChatFormatting.GRAY)));
            }
        }
    }
}

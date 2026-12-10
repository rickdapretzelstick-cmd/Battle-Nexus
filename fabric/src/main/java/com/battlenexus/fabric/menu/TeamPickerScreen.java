package com.battlenexus.fabric.menu;

import com.battlenexus.core.model.Registration;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.match.MatchService;
import com.battlenexus.fabric.registration.TeamVerifier;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;

/** Pick up to six registered Pokémon in battle order (the first one leads), then Ready. */
public final class TeamPickerScreen extends MenuScreen {
    private final MatchService.Match match;
    private final List<String> picked = new ArrayList<>(); // registration keys, in order

    public TeamPickerScreen(ServerPlayer player, MatchService.Match match) {
        super(player);
        this.match = match;
    }

    @Override
    public Component title() {
        return Component.literal("Pick your team · " + match.rules.displayName());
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
            int order = picked.indexOf(r.key());
            TeamVerifier.Checked c = NexusServices.teamVerifier().check(r, player.getUUID(), match.strictness, player.server.registryAccess());
            List<Component> lore = new ArrayList<>(Labels.registrationLines(r));
            lore.add(Component.empty());
            if (!c.ok()) {
                lore.add(line("Cannot be used in this match:", ChatFormatting.RED));
                c.problems().stream().limit(4).forEach(p -> lore.add(line(" • " + p, ChatFormatting.RED)));
            } else if (order >= 0) {
                lore.add(line("#" + (order + 1) + (order == 0 ? " (lead)" : "") + " — click to remove", ChatFormatting.AQUA));
            } else {
                lore.add(line("Click to add to your team", ChatFormatting.YELLOW));
            }
            ItemStack icon = Labels.pokemonIcon(r.snapshot().profile());
            if (order >= 0) icon.setCount(order + 1);
            String name = (order >= 0 ? "#" + (order + 1) + " " : "") + Labels.speciesName(r.snapshot().profile().species());
            set(i, icon(icon, Component.literal(name).withStyle(order >= 0 ? ChatFormatting.AQUA : ChatFormatting.WHITE), lore),
                    (type, button) -> {
                        if (!c.ok()) return;
                        if (picked.remove(r.key())) return;
                        if (picked.size() >= match.rules.gameType().maxTeam) {
                            message(Component.literal("[Battle Nexus] A team has at most " + match.rules.gameType().maxTeam + " Pokémon.").withStyle(ChatFormatting.RED));
                            return;
                        }
                        picked.add(r.key());
                    });
        }

        set(45, icon(new ItemStack(Items.BARRIER), Component.literal("Leave match").withStyle(ChatFormatting.RED),
                List.of(line("Calls the match off for both players.", ChatFormatting.GRAY))),
                (type, button) -> {
                    player.closeContainer();
                    if (MatchService.get(match.id) != null) {
                        MatchService.cancel(player.server, match, player.getGameProfile().getName() + " left the team selection.");
                    }
                });
        set(49, icon(new ItemStack(Items.PAPER), Component.literal(picked.size() + " picked").withStyle(ChatFormatting.WHITE),
                List.of(line(match.rules.displayName(), ChatFormatting.GRAY),
                        line("Opponent: " + match.name(1 - match.sideOf(player.getUUID())), ChatFormatting.GRAY),
                        line("Battles use copies: your Pokémon are not changed.", ChatFormatting.DARK_GRAY))));
        boolean sizeOk = match.rules.teamSizeProblem(picked.size()) == null;
        set(53, icon(new ItemStack(sizeOk ? Items.LIME_DYE : Items.GRAY_DYE),
                Component.literal("Ready").withStyle(sizeOk ? ChatFormatting.GREEN : ChatFormatting.DARK_GRAY),
                List.of(line(sizeOk ? "Lock in this team" : match.rules.teamSizeProblem(picked.size()), ChatFormatting.GRAY))),
                (type, button) -> ready(regs));
    }

    private void ready(List<Registration> regs) {
        List<Registration> team = new ArrayList<>();
        for (String key : picked) regs.stream().filter(r -> r.key().equals(key)).findFirst().ifPresent(team::add);
        List<String> problems = MatchService.setTeam(player.server, match, player.getUUID(), team);
        if (!problems.isEmpty()) {
            message(Component.literal("[Battle Nexus] Team not accepted:").withStyle(ChatFormatting.RED));
            problems.stream().limit(6).forEach(p -> message(Component.literal("  • " + p).withStyle(ChatFormatting.GRAY)));
            return;
        }
        player.closeContainer();
        if (match.state() == MatchService.State.PICKING) {
            message(Component.literal("[Battle Nexus] Team locked in. Waiting for your opponent…").withStyle(ChatFormatting.GREEN));
        }
    }
}

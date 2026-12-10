package com.battlenexus.fabric.menu;

import com.battlenexus.core.match.MatchRules;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.match.ChallengeService;
import com.battlenexus.fabric.match.MatchService;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.core.component.DataComponents;

import java.util.List;
import java.util.UUID;

/** Challenge someone on this world: pick a player, then the rules. */
public final class ChallengeScreen extends MenuScreen {
    private UUID target;
    private MatchRules.GameType gameType = MatchRules.DEFAULT.gameType();
    private MatchRules.LevelRule levelRule = MatchRules.DEFAULT.levelRule();

    public ChallengeScreen(ServerPlayer player) {
        super(player);
    }

    @Override
    public Component title() {
        return Component.literal(target == null ? "Challenge a player" : "Challenge · rules");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    protected void build() {
        if (target == null) buildPlayers();
        else buildRules();
    }

    private void buildPlayers() {
        List<ServerPlayer> others = player.server.getPlayerList().getPlayers().stream()
                .filter(p -> !p.getUUID().equals(player.getUUID())).toList();
        if (others.isEmpty()) {
            set(22, icon(new ItemStack(Items.GRAY_DYE), Component.literal("Nobody else is here").withStyle(ChatFormatting.GRAY),
                    List.of(line("Open your world to LAN, or join a server,", ChatFormatting.DARK_GRAY),
                            line("so someone can join and battle you.", ChatFormatting.DARK_GRAY),
                            line("Battles across worlds come in Phase 3.", ChatFormatting.DARK_GRAY))));
        }
        for (int i = 0; i < Math.min(others.size(), 45); i++) {
            ServerPlayer o = others.get(i);
            boolean synced = NexusServices.roster().isSynced(o.getUUID());
            String busy = MatchService.busyReason(o);
            ItemStack head = new ItemStack(Items.PLAYER_HEAD);
            head.set(DataComponents.PROFILE, new ResolvableProfile(o.getGameProfile()));
            List<Component> lore = busy != null ? List.of(line(busy, ChatFormatting.RED))
                    : !synced ? List.of(line("Does not have Battle Nexus installed", ChatFormatting.RED))
                    : List.of(line(NexusServices.registration().registrations(o.getUUID()).size() + " registered Pokémon", ChatFormatting.GRAY),
                    line("Click to choose rules", ChatFormatting.YELLOW));
            set(i, icon(head, Component.literal(o.getGameProfile().getName()).withStyle(ChatFormatting.WHITE), lore),
                    (type, button) -> {
                        if (busy == null && synced) target = o.getUUID();
                    });
        }
        set(45, icon(new ItemStack(Items.ARROW), Component.literal("Back"), List.of()),
                (type, button) -> new MainMenuScreen(player).open());
    }

    private void buildRules() {
        ServerPlayer o = player.server.getPlayerList().getPlayer(target);
        if (o == null) {
            target = null;
            buildPlayers();
            return;
        }
        int slot = 10;
        for (MatchRules.GameType g : MatchRules.GameType.values()) {
            boolean sel = g == gameType;
            set(slot++, icon(new ItemStack(sel ? Items.LIME_STAINED_GLASS_PANE : Items.WHITE_STAINED_GLASS_PANE),
                    Component.literal(g.displayName).withStyle(sel ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                    List.of(line(g.minTeam + "–" + g.maxTeam + " Pokémon", ChatFormatting.GRAY))),
                    (type, button) -> gameType = g);
        }
        slot = 19;
        for (MatchRules.LevelRule l : MatchRules.LevelRule.values()) {
            boolean sel = l == levelRule;
            set(slot++, icon(new ItemStack(sel ? Items.LIME_STAINED_GLASS_PANE : Items.WHITE_STAINED_GLASS_PANE),
                    Component.literal(l.displayName).withStyle(sel ? ChatFormatting.GREEN : ChatFormatting.WHITE),
                    List.of(line(l.adjustLevel == 0 ? "Pokémon battle at their own level" : "Every Pokémon battles at level " + l.adjustLevel,
                            ChatFormatting.GRAY))),
                    (type, button) -> levelRule = l);
        }
        MatchRules rules = new MatchRules(gameType, levelRule);
        set(45, icon(new ItemStack(Items.ARROW), Component.literal("Back"), List.of()), (type, button) -> target = null);
        set(53, icon(new ItemStack(Items.BELL), Component.literal("Challenge " + o.getGameProfile().getName()).withStyle(ChatFormatting.GOLD),
                List.of(line(rules.displayName(), ChatFormatting.GRAY))),
                (type, button) -> {
                    String problem = ChallengeService.challenge(player, o, rules);
                    player.closeContainer();
                    if (problem != null) message(Component.literal("[Battle Nexus] " + problem).withStyle(ChatFormatting.RED));
                });
    }
}

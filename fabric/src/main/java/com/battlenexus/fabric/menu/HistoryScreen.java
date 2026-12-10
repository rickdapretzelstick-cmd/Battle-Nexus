package com.battlenexus.fabric.menu;

import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.history.HistoryAccess;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The player's recent Nexus battles, newest first. */
public final class HistoryScreen extends MenuScreen {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    public HistoryScreen(ServerPlayer player) {
        super(player);
    }

    @Override
    public Component title() {
        return Component.literal("Battle History");
    }

    @Override
    public int rows() {
        return 6;
    }

    @Override
    protected void build() {
        UUID me = player.getUUID();
        List<MatchRecord> records = HistoryAccess.history(player);
        if (!HistoryAccess.isFull(player)) {
            set(49, icon(new ItemStack(Items.WRITABLE_BOOK), Component.literal("Only battles on this world, this session").withStyle(ChatFormatting.GOLD),
                    List.of(line("Your full history is kept by your own game.", ChatFormatting.GRAY),
                            line("Type /nexuslog to see all of it.", ChatFormatting.YELLOW))));
        }
        if (records.isEmpty()) {
            set(22, icon(new ItemStack(Items.CLOCK), Component.literal("No battles yet").withStyle(ChatFormatting.GRAY),
                    List.of(line("Challenge someone from the main menu.", ChatFormatting.DARK_GRAY))));
        } else {
            for (int i = 0; i < Math.min(records.size(), 45); i++) {
                MatchRecord r = records.get(i);
                String outcome = r.outcomeFor(me);
                String opp = r.opponentOf(me).map(MatchRecord.Participant::name).orElse("?");
                ChatFormatting color = switch (outcome) { case "WIN" -> ChatFormatting.GREEN; case "LOSS" -> ChatFormatting.RED; default -> ChatFormatting.YELLOW; };
                ItemStack icon = new ItemStack(switch (outcome) { case "WIN" -> Items.LIME_DYE; case "LOSS" -> Items.RED_DYE; default -> Items.YELLOW_DYE; });
                List<Component> lore = new ArrayList<>();
                lore.add(line(r.rules().displayName() + " · " + r.endReason().name().toLowerCase() + " · " + r.turns() + " turns", ChatFormatting.GRAY));
                lore.add(line("You: " + String.join(", ", r.participant(me).map(MatchRecord.Participant::teamSpecies).orElse(List.of())), ChatFormatting.GRAY));
                lore.add(line("Them: " + String.join(", ", r.opponentOf(me).map(MatchRecord.Participant::teamSpecies).orElse(List.of())), ChatFormatting.GRAY));
                lore.add(line(DATE.format(r.endedAt()), ChatFormatting.DARK_GRAY));
                lore.add(replayLine(r.replay()));
                set(i, icon(icon, Component.literal(outcome + " vs " + opp).withStyle(color), lore));
            }
        }
        set(45, icon(new ItemStack(Items.ARROW), Component.literal("Back"), List.of()),
                (type, button) -> new MainMenuScreen(player).open());
        set(53, icon(new ItemStack(Items.COMPASS), Component.literal("Where this is stored").withStyle(ChatFormatting.GRAY),
                List.of(line("Battle history is kept on this computer", ChatFormatting.DARK_GRAY))));
    }

    static Component replayLine(MatchRecord.Replay replay) {
        return switch (replay.status()) {
            case VERIFIED -> line("✔ Replay verified", ChatFormatting.GREEN);
            case MISMATCH -> line("✖ Replay mismatch: " + replay.detail(), ChatFormatting.RED);
            case UNAVAILABLE -> line("? Replay not checked: " + replay.detail(), ChatFormatting.GOLD);
        };
    }
}

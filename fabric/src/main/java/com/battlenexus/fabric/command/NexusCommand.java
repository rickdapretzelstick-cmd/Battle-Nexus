package com.battlenexus.fabric.command;

import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.provenance.ProvenanceEntry;
import com.battlenexus.core.provenance.Verdict;
import com.battlenexus.core.provenance.VerdictEngine;
import com.battlenexus.fabric.menu.Labels;
import com.battlenexus.fabric.menu.MainMenuScreen;
import com.battlenexus.fabric.provenance.ProvenanceStore;
import com.battlenexus.fabric.registrar.RegistrarNpc;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.fabric.match.ChallengeService;
import com.battlenexus.fabric.menu.HistoryScreen;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * /nexus menu                 open the Registrar menu without an NPC
 * /nexus challenge <player> [singles|doubles] [50|100|asis]
 * /nexus accept|decline <id>  answer a challenge (the chat buttons run these)
 * /nexus practice <trainer|"random:ACE"> [singles|doubles] [50|100|asis]   battle a premade AI team
 * /nexus practice leave        stop a practice battle
 * /nexus history              your recent Nexus battles
 * /nexus provenance <slot>    show the provenance chain and verdict of a party Pokémon
 * /nexus registrar spawn      (op) place a Registrar NPC where you stand
 */
public final class NexusCommand {
    private NexusCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("nexus")
                .then(Commands.literal("menu").executes(ctx -> {
                    // A player who closed the team picker gets it back instead of the main screen.
                    com.battlenexus.fabric.menu.NexusUi.openMain(ctx.getSource().getPlayerOrException());
                    return 1;
                }))
                .then(Commands.literal("challenge")
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(ctx -> challenge(ctx, null, null))
                                .then(Commands.argument("type", StringArgumentType.word())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(new String[]{"singles", "doubles"}, b))
                                        .executes(ctx -> challenge(ctx, StringArgumentType.getString(ctx, "type"), null))
                                        .then(Commands.argument("level", StringArgumentType.word())
                                                .suggests((c, b) -> SharedSuggestionProvider.suggest(new String[]{"50", "100", "asis"}, b))
                                                .executes(ctx -> challenge(ctx, StringArgumentType.getString(ctx, "type"),
                                                        StringArgumentType.getString(ctx, "level")))))))
                .then(Commands.literal("practice")
                        .then(Commands.literal("leave").executes(ctx -> com.battlenexus.fabric.practice.PracticeService.leave(
                                ctx.getSource().getServer(), ctx.getSource().getPlayerOrException().getUUID()) ? 1 : 0))
                        .then(Commands.argument("trainer", StringArgumentType.string())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(practiceIds(), b))
                                .executes(ctx -> practice(ctx, null, null))
                                .then(Commands.argument("type", StringArgumentType.word())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(new String[]{"singles", "doubles"}, b))
                                        .executes(ctx -> practice(ctx, StringArgumentType.getString(ctx, "type"), null))
                                        .then(Commands.argument("level", StringArgumentType.word())
                                                .suggests((c, b) -> SharedSuggestionProvider.suggest(new String[]{"50", "100", "asis"}, b))
                                                .executes(ctx -> practice(ctx, StringArgumentType.getString(ctx, "type"),
                                                        StringArgumentType.getString(ctx, "level")))))))
                .then(Commands.literal("accept")
                        .then(Commands.argument("id", StringArgumentType.word()).executes(ctx -> report(ctx.getSource(),
                                ChallengeService.accept(ctx.getSource().getServer(), ctx.getSource().getPlayerOrException(),
                                        StringArgumentType.getString(ctx, "id"))))))
                .then(Commands.literal("decline")
                        .then(Commands.argument("id", StringArgumentType.word()).executes(ctx -> report(ctx.getSource(),
                                ChallengeService.decline(ctx.getSource().getServer(), ctx.getSource().getPlayerOrException(),
                                        StringArgumentType.getString(ctx, "id"))))))
                .then(Commands.literal("history").executes(ctx -> {
                    new HistoryScreen(ctx.getSource().getPlayerOrException()).open();
                    return 1;
                }))
                .then(Commands.literal("provenance")
                        .then(Commands.argument("slot", IntegerArgumentType.integer(1, 6)).executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            int slot = IntegerArgumentType.getInteger(ctx, "slot");
                            Pokemon p = PlayerExtensionsKt.party(player).get(slot - 1);
                            if (p == null) {
                                ctx.getSource().sendFailure(Component.literal("No Pokémon in party slot " + slot));
                                return 0;
                            }
                            showProvenance(ctx.getSource(), player, p);
                            return 1;
                        })))
                .then(Commands.literal("registrar").requires(src -> src.hasPermission(2))
                        .then(Commands.literal("spawn").executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            boolean ok = RegistrarNpc.spawn(player.serverLevel(), player.position(), player.getYRot() + 180f);
                            if (!ok) {
                                ctx.getSource().sendFailure(Component.literal(
                                        "Could not spawn the Registrar: NPC class " + RegistrarNpc.NPC_CLASS + " is not loaded."));
                                return 0;
                            }
                            ctx.getSource().sendSuccess(() -> Component.literal("Battle Nexus Registrar placed."), true);
                            return 1;
                        })))
                .then(Commands.literal("spectate").then(Commands.argument("player", net.minecraft.commands.arguments.EntityArgument.player()).executes(ctx -> {
                    ServerPlayer viewer = ctx.getSource().getPlayerOrException();
                    ServerPlayer target = net.minecraft.commands.arguments.EntityArgument.getPlayer(ctx, "player");
                    String problem = com.battlenexus.fabric.match.SpectateService.spectate(viewer, target);
                    if (problem != null) {
                        ctx.getSource().sendFailure(Component.literal(problem));
                        return 0;
                    }
                    ctx.getSource().sendSuccess(() -> Component.literal("Watching " + target.getGameProfile().getName() + "'s battle."), false);
                    return 1;
                })))
                .then(Commands.literal("origin").requires(src -> src.hasPermission(3)).executes(ctx -> {
                    var signer = com.battlenexus.fabric.provenance.OriginSigner.active();
                    if (signer == null) {
                        ctx.getSource().sendSuccess(() -> Component.literal("ORIGIN mode is off. Set \"originMode\": true in "
                                + "config/battle_nexus.json on a dedicated server and restart.").withStyle(ChatFormatting.GRAY), false);
                        return 0;
                    }
                    String key = signer.publicKey();
                    ctx.getSource().sendSuccess(() -> Component.literal("ORIGIN mode on · key id " + signer.keyId() + " · ")
                            .append(Component.literal("[copy public key]").withStyle(s -> s.withColor(ChatFormatting.AQUA).withUnderlined(true)
                                    .withClickEvent(new net.minecraft.network.chat.ClickEvent(net.minecraft.network.chat.ClickEvent.Action.COPY_TO_CLIPBOARD, key)))), false);
                    ctx.getSource().sendSuccess(() -> Component.literal("Give the public key to your Nexus backend admin "
                            + "(POST /v1/admin/origins/trust). Until then the signatures vouch for nothing.").withStyle(ChatFormatting.GRAY), false);
                    return 1;
                })));
    }

    private static int challenge(CommandContext<CommandSourceStack> ctx, String type, String level) throws CommandSyntaxException {
        ServerPlayer from = ctx.getSource().getPlayerOrException();
        ServerPlayer to = EntityArgument.getPlayer(ctx, "player");
        MatchRules rules;
        try {
            rules = new MatchRules(type == null ? MatchRules.DEFAULT.gameType() : MatchRules.parseGameType(type),
                    level == null ? MatchRules.DEFAULT.levelRule() : MatchRules.parseLevelRule(level));
        } catch (IllegalArgumentException e) {
            ctx.getSource().sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
        return report(ctx.getSource(), ChallengeService.challenge(from, to, rules));
    }

    /** Trainer ids plus "random:DIFFICULTY" for each difficulty, quoted for the string argument. */
    private static java.util.List<String> practiceIds() {
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (var d : com.battlenexus.fabric.practice.PracticeTeams.Difficulty.values()) ids.add("\"random:" + d.name() + "\"");
        for (var t : com.battlenexus.fabric.practice.PracticeTeams.TRAINERS) ids.add(t.id());
        return ids;
    }

    private static int practice(CommandContext<CommandSourceStack> ctx, String type, String level) throws CommandSyntaxException {
        ServerPlayer p = ctx.getSource().getPlayerOrException();
        try {
            MatchRules.GameType gt = type == null ? MatchRules.GameType.SINGLES : MatchRules.parseGameType(type);
            MatchRules.LevelRule lr = level == null ? MatchRules.LevelRule.LEVEL_50 : MatchRules.parseLevelRule(level);
            return report(ctx.getSource(), com.battlenexus.fabric.practice.PracticeService.start(p,
                    StringArgumentType.getString(ctx, "trainer"), gt, lr));
        } catch (IllegalArgumentException e) {
            ctx.getSource().sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
    }

    /** Null problem = success. */
    private static int report(CommandSourceStack src, String problem) {
        if (problem == null) return 1;
        src.sendFailure(Component.literal(problem));
        return 0;
    }

    private static void showProvenance(CommandSourceStack src, ServerPlayer player, Pokemon p) {
        ProvenanceChain chain = ProvenanceStore.read(p);
        Verdict v = VerdictEngine.evaluate(chain, p.getUuid(), player.getUUID());
        src.sendSystemMessage(Component.literal(p.getSpecies().getName() + " — ").withStyle(ChatFormatting.WHITE)
                .append(Labels.verdict(v)));
        if (chain.isEmpty()) {
            src.sendSystemMessage(Component.literal("  (no provenance recorded)").withStyle(ChatFormatting.GRAY));
        }
        for (ProvenanceEntry e : chain.entries()) {
            String what = e.type() == ProvenanceEntry.Type.ACQUIRE ? "ACQUIRE " + e.method() : e.type().name();
            src.sendSystemMessage(Component.literal("  " + what + " · " + Labels.speciesName(e.species()) + " Lv." + e.level()
                    + (e.detail().isEmpty() ? "" : " · " + e.detail())).withStyle(ChatFormatting.GRAY));
        }
        v.reasons().forEach(r -> src.sendSystemMessage(Component.literal("  reason: " + r).withStyle(ChatFormatting.DARK_GRAY)));
    }
}

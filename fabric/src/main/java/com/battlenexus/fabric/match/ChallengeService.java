package com.battlenexus.fabric.match;

import com.battlenexus.core.match.MatchRules;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.menu.TeamPickerScreen;
import com.battlenexus.fabric.registration.TeamVerifier;
import com.battlenexus.fabric.util.ServerScheduler;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Challenges between two players on the same world (LAN or server). Cross-world challenges are Phase 3. */
public final class ChallengeService {
    public static final int EXPIRY_TICKS = 20 * 60;

    public record Challenge(String id, UUID from, String fromName, UUID to, String toName, MatchRules rules, long expiresAt) {}

    private static final Map<String, Challenge> CHALLENGES = new ConcurrentHashMap<>();

    private ChallengeService() {}

    public static Challenge pendingFor(UUID target) {
        return CHALLENGES.values().stream().filter(c -> c.to().equals(target)).findFirst().orElse(null);
    }

    /** Sends a challenge. Returns a problem message, or null when sent. */
    public static String challenge(ServerPlayer from, ServerPlayer to, MatchRules rules) {
        if (from.getUUID().equals(to.getUUID())) return "You cannot challenge yourself.";
        String busy = MatchService.busyReason(from);
        if (busy == null) busy = MatchService.busyReason(to);
        if (busy != null) return busy + ".";
        if (!NexusServices.roster().isSynced(to.getUUID())) {
            return to.getGameProfile().getName() + " does not have Battle Nexus installed (or their roster has not arrived yet).";
        }
        CHALLENGES.values().removeIf(c -> c.from().equals(from.getUUID()));
        String id = UUID.randomUUID().toString().substring(0, 8);
        Challenge c = new Challenge(id, from.getUUID(), from.getGameProfile().getName(), to.getUUID(), to.getGameProfile().getName(),
                rules, ServerScheduler.now() + EXPIRY_TICKS);
        CHALLENGES.put(id, c);
        ServerScheduler.later(EXPIRY_TICKS, server -> {
            if (CHALLENGES.remove(id) != null) {
                tell(server, c.from(), Component.literal("[Battle Nexus] Your challenge to " + c.toName() + " expired.").withStyle(ChatFormatting.GRAY));
                tell(server, c.to(), Component.literal("[Battle Nexus] The challenge from " + c.fromName() + " expired.").withStyle(ChatFormatting.GRAY));
            }
        });

        MutableComponent msg = Component.literal("[Battle Nexus] " + c.fromName() + " challenges you: " + rules.displayName() + ". ")
                .withStyle(ChatFormatting.GOLD);
        msg.append(button("[Accept]", ChatFormatting.GREEN, "/nexus accept " + id, "Pick your team and battle"));
        msg.append(Component.literal(" "));
        msg.append(button("[Decline]", ChatFormatting.RED, "/nexus decline " + id, "Say no"));
        to.sendSystemMessage(msg);
        from.sendSystemMessage(Component.literal("[Battle Nexus] Challenge sent to " + c.toName() + " (" + rules.displayName()
                + "). It expires in 60 seconds.").withStyle(ChatFormatting.GRAY));
        return null;
    }

    public static String accept(MinecraftServer server, ServerPlayer player, String id) {
        Challenge c = CHALLENGES.get(id);
        if (c == null || !c.to().equals(player.getUUID())) return "There is no such challenge for you (it may have expired).";
        ServerPlayer from = server.getPlayerList().getPlayer(c.from());
        CHALLENGES.remove(id);
        if (from == null) return c.fromName() + " is no longer online.";
        MatchService.Match m;
        try {
            m = MatchService.create(from, player, c.rules(), TeamVerifier.Strictness.PRIVATE);
        } catch (RuntimeException e) {
            return e.getMessage();
        }
        Component go = Component.literal("[Battle Nexus] Challenge accepted! Choose your team.").withStyle(ChatFormatting.GREEN);
        from.sendSystemMessage(go);
        player.sendSystemMessage(go);
        com.battlenexus.fabric.menu.NexusUi.openTeamPicker(from, m);
        com.battlenexus.fabric.menu.NexusUi.openTeamPicker(player, m);
        return null;
    }

    public static String decline(MinecraftServer server, ServerPlayer player, String id) {
        Challenge c = CHALLENGES.get(id);
        if (c == null || !c.to().equals(player.getUUID())) return "There is no such challenge for you.";
        CHALLENGES.remove(id);
        tell(server, c.from(), Component.literal("[Battle Nexus] " + c.toName() + " declined your challenge.").withStyle(ChatFormatting.GRAY));
        player.sendSystemMessage(Component.literal("[Battle Nexus] Declined.").withStyle(ChatFormatting.GRAY));
        return null;
    }

    public static void forget(UUID player) {
        CHALLENGES.values().removeIf(c -> c.from().equals(player) || c.to().equals(player));
    }

    public static void clear() {
        CHALLENGES.clear();
    }

    private static Component button(String label, ChatFormatting color, String command, String hover) {
        return Component.literal(label).withStyle(s -> s.withColor(color).withBold(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    private static void tell(MinecraftServer server, UUID id, Component text) {
        ServerPlayer p = server.getPlayerList().getPlayer(id);
        if (p != null) p.sendSystemMessage(text);
    }
}

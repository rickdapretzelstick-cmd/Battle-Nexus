package com.battlenexus.fabric.match;

import com.battlenexus.core.api.NexusApi;
import com.battlenexus.core.match.MatchRules;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.menu.NexusUi;
import com.battlenexus.fabric.registration.TeamVerifier;
import com.battlenexus.fabric.util.ServerScheduler;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Starts a match the Nexus backend arranged (a friend invite or a ranked queue pairing) once both
 * players are in the same world. Each player's client asks for it by itself as soon as both are there;
 * the match starts only when both asked for the same match id, naming each other, with the same format.
 * A request waits (up to {@link #AGREE_WINDOW_TICKS}) for the other player to arrive and their roster to sync.
 */
public final class OnlineMatchService {
    public static final int AGREE_WINDOW_TICKS = 20 * 300;

    record Request(UUID matchId, UUID from, UUID opponent, String format, boolean ranked, long expiresAt) {}

    /** (matchId, requesting player) → request. */
    private static final Map<String, Request> PENDING = new ConcurrentHashMap<>();

    private OnlineMatchService() {}

    private static String key(UUID matchId, UUID from) {
        return matchId + "/" + from;
    }

    /** Returns a problem message, or null if the request was accepted (match started or waiting for the other player). */
    public static String request(MinecraftServer server, ServerPlayer from, UUID matchId, UUID opponent, String format, boolean ranked) {
        try {
            NexusApi.parseFormatKey(format);
        } catch (RuntimeException e) {
            return "Unknown format " + format + ".";
        }
        if (from.getUUID().equals(opponent)) return "You cannot battle yourself.";
        MatchService.Match existing = MatchService.get(matchId);
        if (existing != null) {
            // Closing the team picker must not strand a player: asking again reopens it.
            if (existing.state == MatchService.State.PICKING && MatchService.matchOf(from.getUUID()) == existing) {
                NexusUi.openTeamPicker(from, existing);
                return null;
            }
            return "That match has already started.";
        }
        Request theirs = PENDING.get(key(matchId, opponent));
        if (theirs != null && (!theirs.opponent().equals(from.getUUID()) || !theirs.format().equals(format) || theirs.ranked() != ranked)) {
            return "The two players' match details do not agree.";
        }
        PENDING.put(key(matchId, from.getUUID()),
                new Request(matchId, from.getUUID(), opponent, format, ranked, ServerScheduler.now() + AGREE_WINDOW_TICKS));
        String problem = tryStart(server, matchId, from.getUUID(), opponent);
        if (problem != null) {
            PENDING.remove(key(matchId, from.getUUID()));
            return problem;
        }
        return null;
    }

    /** Called every second: starts any match whose two players are now both here and synced. */
    public static void tick(MinecraftServer server) {
        if (PENDING.isEmpty() || server.getTickCount() % 20 != 0) return;
        long now = ServerScheduler.now();
        PENDING.values().removeIf(r -> r.expiresAt() < now);
        for (Request r : List.copyOf(PENDING.values())) {
            if (!PENDING.containsKey(key(r.matchId(), r.from()))) continue;
            String problem = tryStart(server, r.matchId(), r.from(), r.opponent());
            if (problem != null) {
                PENDING.remove(key(r.matchId(), r.from()));
                PENDING.remove(key(r.matchId(), r.opponent()));
                ServerPlayer p = server.getPlayerList().getPlayer(r.from());
                if (p != null) p.sendSystemMessage(Component.literal("[Battle Nexus] " + problem).withStyle(ChatFormatting.RED));
            }
        }
    }

    /** Null when the match started or is still waiting; otherwise why it cannot start. */
    private static String tryStart(MinecraftServer server, UUID matchId, UUID a, UUID b) {
        Request ra = PENDING.get(key(matchId, a));
        Request rb = PENDING.get(key(matchId, b));
        if (ra == null || rb == null) return null; // waiting for the other client to ask
        ServerPlayer pa = server.getPlayerList().getPlayer(a);
        ServerPlayer pb = server.getPlayerList().getPlayer(b);
        if (pa == null || pb == null) return null;
        if (!NexusServices.roster().isSynced(a) || !NexusServices.roster().isSynced(b)) return null;
        PENDING.remove(key(matchId, a));
        PENDING.remove(key(matchId, b));
        MatchRules rules = NexusApi.parseFormatKey(ra.format());
        MatchService.Match m;
        try {
            // Ranked uses the strictest check; friendly online matches accept anything a casual match does.
            // Side 0 (p1) is whoever hosts this world, so the host stands on the red side.
            ServerPlayer first = server.isSingleplayerOwner(pb.getGameProfile()) ? pb : pa;
            ServerPlayer second = first == pa ? pb : pa;
            m = MatchService.create(matchId, first, second, rules, ra.ranked() ? TeamVerifier.Strictness.RANKED : TeamVerifier.Strictness.CASUAL);
        } catch (RuntimeException e) {
            return e.getMessage();
        }
        Component go = Component.literal("[Battle Nexus] " + (ra.ranked() ? "Ranked" : "Online") + " match " + rules.displayName()
                + ": choose your team.").withStyle(ChatFormatting.GREEN);
        pa.sendSystemMessage(go);
        pb.sendSystemMessage(go);
        NexusUi.openTeamPicker(pa, m);
        NexusUi.openTeamPicker(pb, m);
        return null;
    }

    public static void forget(UUID player) {
        PENDING.values().removeIf(r -> r.from().equals(player));
    }

    public static void clear() {
        PENDING.clear();
    }
}

package com.battlenexus.fabric.net;

import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.arena.ArenaManager;
import com.battlenexus.fabric.arena.ReturnPoints;
import com.battlenexus.fabric.history.HistoryAccess;
import com.battlenexus.fabric.match.ChallengeService;
import com.battlenexus.fabric.match.MatchService;
import com.battlenexus.fabric.match.OnlineMatchService;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;

/** Server side of the Battle Nexus packets, plus the join/leave/stop handling that keeps the arena safe. */
public final class ServerNetworking {
    private ServerNetworking() {}

    public static void init() {
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.RosterEntry.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> NexusServices.roster().acceptEntry(ctx.player(), payload.json())));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.RosterDone.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> NexusServices.roster().syncDone(ctx.player(), payload.count())));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.MatchNonce.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> MatchService.onNonce(ctx.server(), ctx.player(), payload.matchId(), payload.nonce())));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.ClientHello.TYPE, (payload, ctx) ->
                com.battlenexus.fabric.compat.Integrations.report(ctx.player().getUUID(),
                        java.util.Arrays.stream(payload.mods().split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList()));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.TeamPreviewPick.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> com.battlenexus.fabric.lockstep.LockstepService.previewPick(ctx.player(), payload.order())));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.StartOnlineMatch.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> {
                    String problem = OnlineMatchService.request(ctx.server(), ctx.player(), payload.matchId(), payload.opponent(),
                            payload.format(), payload.ranked());
                    if (problem != null) {
                        ctx.player().sendSystemMessage(Component.literal("[Battle Nexus] " + problem).withStyle(ChatFormatting.RED));
                    }
                }));

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            NexusServices.roster().attach(server);
            com.battlenexus.fabric.provenance.OriginSigner.start(server);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(MatchService::shutdown);
        ServerLifecycleEvents.SERVER_STOPPING.register(com.battlenexus.fabric.practice.PracticeService::shutdown);
        com.battlenexus.fabric.practice.PracticeService.init();
        com.battlenexus.fabric.arena.StadiumShow.init();
        ServerLifecycleEvents.SERVER_STOPPING.register(com.battlenexus.fabric.lockstep.LockstepService::shutdown);
        ServerLifecycleEvents.SERVER_STOPPING.register(com.battlenexus.fabric.p2p.P2PSessions::shutdown);
        ServerTickEvents.END_SERVER_TICK.register(com.battlenexus.fabric.p2p.P2PSessions::tick);
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> server.execute(() ->
                com.battlenexus.fabric.p2p.P2PSessions.leave(handler.getPlayer().getUUID())));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.P2PHello.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> com.battlenexus.fabric.p2p.P2PSessions.hello(ctx.server(), ctx.player(), payload.json())));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.P2PAction.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> com.battlenexus.fabric.p2p.P2PSessions.action(ctx.server(), ctx.player(), payload.json())));
        ServerPlayNetworking.registerGlobalReceiver(NexusPayloads.P2PSignature.TYPE, (payload, ctx) ->
                ctx.server().execute(() -> com.battlenexus.fabric.p2p.P2PSessions.signature(ctx.player(), payload.requestId(), payload.signature(), payload.error())));
        com.battlenexus.fabric.lockstep.LockstepService.init();
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            NexusServices.roster().detach();
            com.battlenexus.fabric.provenance.OriginSigner.stop();
            ChallengeService.clear();
            OnlineMatchService.clear();
            com.battlenexus.fabric.compat.Integrations.clear();
            HistoryAccess.clearSession();
        });
        ServerTickEvents.END_SERVER_TICK.register(MatchService::tick);
        ServerTickEvents.END_SERVER_TICK.register(OnlineMatchService::tick);
        com.battlenexus.fabric.menu.NexusUi.init();

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer p = handler.getPlayer();
            // Anyone left in the arena by a crash or disconnect goes home.
            if (MatchService.matchOf(p.getUUID()) == null
                    && (ReturnPoints.get(server).has(p.getUUID()) || ArenaManager.isInArena(p))) {
                if (!ReturnPoints.get(server).returnPlayer(p)) {
                    var spawn = server.overworld().getSharedSpawnPos();
                    p.teleportTo(server.overworld(), spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5, p.getYRot(), p.getXRot());
                }
            }
            NexusServices.roster().requestSync(p);
            com.battlenexus.fabric.arena.Visitors.onJoin(p);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerPlayer p = handler.getPlayer();
            MatchService.onDisconnect(server, p);
            com.battlenexus.fabric.practice.PracticeService.onDisconnect(server, p);
            com.battlenexus.fabric.lockstep.LockstepService.onDisconnect(p);
            ChallengeService.forget(p.getUUID());
            OnlineMatchService.forget(p.getUUID());
            com.battlenexus.fabric.compat.Integrations.forget(p.getUUID());
            NexusServices.roster().forget(p.getUUID());
            com.battlenexus.fabric.arena.Visitors.onLeave(p);
        });
    }
}

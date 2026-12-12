package com.battlenexus.fabric.client;

import com.battlenexus.core.json.MatchJson;
import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.match.MatchRecord;
import com.battlenexus.core.match.SeedProtocol;
import com.battlenexus.core.model.Registration;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.NexusServices;
import com.battlenexus.fabric.net.NexusPayloads;
import com.google.gson.JsonParser;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The player's own side of host mode: this computer keeps the player's registrations and history.
 * When the player joins someone else's world, that host asks for the roster here, and sends back
 * new registrations and match results to keep.
 */
public final class BattleNexusClient implements ClientModInitializer {
    /** matchId → [commitment seen before our nonce was sent, our nonce] */
    private static final Map<UUID, String[]> SEED_TICKETS = new ConcurrentHashMap<>();

    @Override
    public void onInitializeClient() {
        Auras.init();
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.RequestRoster.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> sendRoster(payload.player())));

        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.StoreRegistration.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> store(payload.json())));

        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.RemoveRegistration.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> {
                    if (payload.owner().equals(me())) NexusServices.localBackend().removeRegistration(payload.owner(), payload.key());
                }));

        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.MatchCommit.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> {
                    // Our nonce is only created after the host has committed, so the host cannot pick its
                    // part of the seed knowing ours.
                    String nonce = SeedProtocol.newNonce();
                    SEED_TICKETS.put(payload.matchId(), new String[]{payload.commitment(), nonce});
                    ClientPlayNetworking.send(new NexusPayloads.MatchNonce(payload.matchId(), nonce));
                }));

        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.MatchResult.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> receiveResult(payload.json())));

        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.OpenNexusUi.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> {
                    if (!TeamPickScreen.reopen()) ctx.client().setScreen(new NexusScreen(payload.tab()));
                }));
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.OpenTeamPicker.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> TeamPickScreen.open(payload.json())));
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.TeamResult.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> TeamPickScreen.onResult(payload.matchId(), payload.problems())));
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.CloseTeamPicker.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> {
                    TeamPickScreen.onClose(payload.matchId());
                    if (payload.cancelled()) {
                        if (!payload.noPick().isEmpty()) OnlineClient.reportNoPick(payload.matchId(), payload.noPick());
                        OnlineClient.afterMatch(payload.matchId());
                    }
                }));
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.PracticeStatus.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> NexusScreen.setPracticing(payload.trainer())));
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.Notice.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> {
                    NexusScreen.showNotice(payload.text(), payload.error());
                    if (ctx.client().player != null && !(ctx.client().screen instanceof NexusScreen)) {
                        ctx.client().player.displayClientMessage(Component.literal("[Battle Nexus] " + payload.text())
                                .withStyle(payload.error() ? ChatFormatting.RED : ChatFormatting.GREEN), false);
                    }
                }));

        // A new key of our own (N by default, changeable in Controls); no vanilla binding is touched.
        net.minecraft.client.KeyMapping openKey = net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper.registerKeyBinding(
                new net.minecraft.client.KeyMapping("key.battle_nexus.open", com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM,
                        org.lwjgl.glfw.GLFW.GLFW_KEY_N, "key.categories.battle_nexus"));
        // Battle camera on/off mid-battle: unbound by default (bind it in Controls if wanted).
        net.minecraft.client.KeyMapping cameraKey = net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper.registerKeyBinding(
                new net.minecraft.client.KeyMapping("key.battle_nexus.battle_camera", com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM,
                        com.mojang.blaze3d.platform.InputConstants.UNKNOWN.getValue(), "key.categories.battle_nexus"));
        // Skip the stadium show: unbound by default too (or type /nexusskip).
        net.minecraft.client.KeyMapping skipKey = net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper.registerKeyBinding(
                new net.minecraft.client.KeyMapping("key.battle_nexus.skip_intro", com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM,
                        com.mojang.blaze3d.platform.InputConstants.UNKNOWN.getValue(), "key.categories.battle_nexus"));
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (openKey.consumeClick()) {
                if (mc.player != null && mc.screen == null && !TeamPreviewScreen.reopen() && !TeamPickScreen.reopen()) mc.setScreen(new NexusScreen(0));
            }
            while (cameraKey.consumeClick()) com.battlenexus.fabric.client.cine.BattleCamera.toggle();
            while (skipKey.consumeClick()) com.battlenexus.fabric.client.stadium.StadiumClient.skip();
            com.battlenexus.fabric.client.stadium.StadiumHud.setSkipKey(skipKey.isUnbound() ? "" : skipKey.getTranslatedKeyMessage().getString());
            com.battlenexus.fabric.client.cine.BattleScene.tick();
            com.battlenexus.fabric.client.stadium.StadiumClient.tick();
            com.battlenexus.fabric.client.music.BattleMusic.tick();
        });
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT.register((h, mc) -> {
            TeamPickScreen.forget();
            com.battlenexus.fabric.client.music.BattleMusic.reset();
            NexusScreen.setPracticing("");
            P2PClient.reset();
            com.battlenexus.fabric.client.stadium.StadiumClient.reset();
            com.battlenexus.fabric.client.stadium.JumboScreens.reset();
        });
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.P2PState.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> P2PClient.onState(payload.json())));
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.P2PSignRequest.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> P2PClient.onSignRequest(payload.requestId(), payload.data())));
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.StadiumStart.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> com.battlenexus.fabric.client.stadium.StadiumClient.start(payload.json())));
        net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents.LAST.register(com.battlenexus.fabric.client.stadium.JumboScreens::capture);
        net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents.AFTER_ENTITIES.register(com.battlenexus.fabric.client.stadium.JumboScreens::draw);
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.TeamPreview.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> TeamPreviewScreen.handle(payload.json())));
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.BattleIntro.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> com.battlenexus.fabric.client.cine.VsIntro.start(payload.json())));
        // The VS intro plays over the HUD, and over any screen (Cobblemon's battle screen opens right away).
        net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback.EVENT.register((g, delta) -> {
            if (net.minecraft.client.Minecraft.getInstance().screen == null) {
                com.battlenexus.fabric.client.stadium.StadiumHud.render(g, delta.getGameTimeDeltaPartialTick(true));
                com.battlenexus.fabric.client.cine.VsIntro.render(g, delta.getGameTimeDeltaPartialTick(true));
            }
        });
        net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.AFTER_INIT.register((mc, screen, w, h) ->
                net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.afterRender(screen).register((sc, g, mx, my, delta) ->
                        com.battlenexus.fabric.client.cine.VsIntro.render(g, delta)));
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.TeamState.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> NexusScreen.setTeams(payload.json())));
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.PcPage.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> NexusScreen.setPcPage(payload.json())));
        ClientPlayNetworking.registerGlobalReceiver(NexusPayloads.P2PReceipt.TYPE, (payload, ctx) ->
                ctx.client().execute(() -> P2PClient.onReceipt(payload.json())));

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(ClientCommandManager.literal("nexuslog").executes(ctx -> {
                showLog();
                return 1;
            }));
            OnlineClient.registerCommands(dispatcher);
            dispatcher.register(ClientCommandManager.literal("nexusskip").executes(ctx -> {
                com.battlenexus.fabric.client.stadium.StadiumClient.skip();
                return 1;
            }));
        });
        OnlineClient.init();
        // Tell the host which optional battle mods we have (Mega Showdown), so it can allow or refuse their items.
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            if (ClientPlayNetworking.canSend(NexusPayloads.ClientHello.TYPE)) {
                ClientPlayNetworking.send(new NexusPayloads.ClientHello(String.join(",", com.battlenexus.fabric.compat.Integrations.localMods())));
            }
            // Which stadium show this player wants before their battles (config/battle_nexus_client.json).
            if (ClientPlayNetworking.canSend(NexusPayloads.StadiumPrefs.TYPE)) {
                ClientPlayNetworking.send(new NexusPayloads.StadiumPrefs(com.battlenexus.fabric.client.cine.CineSettings.get().stadiumIntro));
            }
            client.execute(P2PClient::joined);
        });
    }

    private static UUID me() {
        var p = Minecraft.getInstance().player;
        return p == null ? null : p.getUUID();
    }

    private static void sendRoster(UUID player) {
        if (!player.equals(me())) return; // only ever hand out our own roster
        List<Registration> regs = NexusServices.localBackend().registrations(player);
        int sent = 0;
        for (Registration r : regs) {
            String json = NexusJson.registration(r).toString();
            if (json.getBytes(StandardCharsets.UTF_8).length > NexusPayloads.MAX_C2S_JSON) {
                BattleNexusMod.LOG.warn("[Battle Nexus] registration {} is too large to send ({} bytes); skipped", r.key(), json.length());
                continue;
            }
            ClientPlayNetworking.send(new NexusPayloads.RosterEntry(json));
            sent++;
        }
        ClientPlayNetworking.send(new NexusPayloads.RosterDone(sent));
    }

    private static void store(String json) {
        try {
            Registration r = NexusJson.registration(JsonParser.parseString(json).getAsJsonObject());
            if (!r.snapshot().ownerUuid().equals(me())) return;
            NexusServices.localBackend().putRegistration(r.snapshot().ownerUuid(), r);
            OnlineClient.onRegistrationStored(r);
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] host sent a registration that could not be stored: {}", e.toString());
        }
    }

    private static void receiveResult(String json) {
        UUID me = me();
        MatchRecord r;
        try {
            r = MatchJson.record(JsonParser.parseString(json).getAsJsonObject());
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] unreadable match result: {}", e.toString());
            return;
        }
        if (me == null || r.participant(me).isEmpty()) return;

        String[] ticket = SEED_TICKETS.remove(r.matchId());
        List<String> seedProblems;
        if (ticket == null) {
            seedProblems = List.of("this game did not take part in the seed exchange");
        } else {
            seedProblems = SeedProtocol.verify(r.matchId(), ticket[0], r.seed().serverNonce(), r.seed().clientNonces(),
                    me, ticket[1], r.seed().seed());
        }
        boolean added = NexusServices.history().add(me, r);
        OnlineClient.afterMatch(r.matchId());
        var mc = Minecraft.getInstance();
        if (mc.player == null) return;
        if (seedProblems.isEmpty()) {
            mc.player.displayClientMessage(Component.literal("[Battle Nexus] Seed checked: the host could not choose it.")
                    .withStyle(ChatFormatting.DARK_GREEN), false);
            // Only a result whose seed we could check is reported to the backend from our side.
            OnlineClient.onMatchFinished(r);
        } else {
            mc.player.displayClientMessage(Component.literal("[Battle Nexus] Seed check FAILED: " + String.join("; ", seedProblems))
                    .withStyle(ChatFormatting.RED), false);
        }
        if (added) {
            mc.player.displayClientMessage(Component.literal("[Battle Nexus] Saved to your battle history (/nexuslog).")
                    .withStyle(ChatFormatting.GRAY), false);
        }
    }

    private static void showLog() {
        var mc = Minecraft.getInstance();
        UUID me = me();
        if (mc.player == null || me == null) return;
        List<MatchRecord> records = NexusServices.history().history(me);
        if (records.isEmpty()) {
            mc.player.displayClientMessage(Component.literal("[Battle Nexus] No battles in your history yet.").withStyle(ChatFormatting.GRAY), false);
            return;
        }
        mc.player.displayClientMessage(Component.literal("[Battle Nexus] Your last " + Math.min(10, records.size()) + " battles:")
                .withStyle(ChatFormatting.AQUA), false);
        for (MatchRecord r : records.subList(0, Math.min(10, records.size()))) {
            String outcome = r.outcomeFor(me);
            String opp = r.opponentOf(me).map(MatchRecord.Participant::name).orElse("?");
            ChatFormatting color = "WIN".equals(outcome) ? ChatFormatting.GREEN : "LOSS".equals(outcome) ? ChatFormatting.RED : ChatFormatting.YELLOW;
            mc.player.displayClientMessage(Component.literal(" " + outcome + " vs " + opp + " · " + r.rules().displayName()
                    + " · " + r.turns() + " turns · replay " + r.replay().status()).withStyle(color), false);
        }
    }
}

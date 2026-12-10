package com.battlenexus.fabric.arena;

import com.battlenexus.fabric.match.MatchService;
import com.cobblemon.mod.common.Cobblemon;
import com.cobblemon.mod.common.api.Priority;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.api.events.pokemon.PokemonSentEvent;
import com.cobblemon.mod.common.api.events.starter.StarterChosenEvent;
import com.cobblemon.mod.common.api.storage.player.GeneralPlayerData;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Players who came into someone else's world only to battle them. A Battle Nexus host's world is
 * reachable only through the relay, so on a player-hosted world every connection from this computer
 * other than the owner's is such a visitor.
 *
 * A visitor never touches the host's world: they wait in the arena lobby, cannot break, place, use or
 * attack anything, cannot pick a starter or send out Pokémon there, and cannot register Pokémon there.
 * Their battle team comes from the registrations on their own computer.
 */
public final class Visitors {
    private Visitors() {}

    /** Visitor → their Cobblemon "starter locked" flag before we locked it, restored when they leave. */
    private static final Map<UUID, Boolean> STARTER_LOCK = new ConcurrentHashMap<>();

    /** GameTests only: players treated as visitors on the (never published) test server. */
    public static final java.util.Set<UUID> TEST_VISITORS = ConcurrentHashMap.newKeySet();

    public static boolean isVisitor(ServerPlayer p) {
        if (!TEST_VISITORS.isEmpty() && TEST_VISITORS.contains(p.getUUID())) return true;
        MinecraftServer server = p.server;
        if (server == null || server.isDedicatedServer() || !server.isPublished()) return false;
        if (server.isSingleplayerOwner(p.getGameProfile())) return false;
        if (p.connection == null) return false;
        SocketAddress a = p.connection.getRemoteAddress();
        // The relay hands connections to the world on this computer; a vanilla "Open to LAN" friend on
        // another computer arrives from their own address and is left alone.
        return !(a instanceof InetSocketAddress ia) || ia.getAddress() == null || ia.getAddress().isLoopbackAddress();
    }

    private static boolean isVisitor(Player p) {
        return p instanceof ServerPlayer sp && isVisitor(sp);
    }

    public static void init() {
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, be) -> !isVisitor(player));
        AttackBlockCallback.EVENT.register((player, level, hand, pos, dir) -> isVisitor(player) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> isVisitor(player) ? InteractionResult.FAIL : InteractionResult.PASS);
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) -> isVisitor(player) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> isVisitor(player) ? InteractionResult.FAIL : InteractionResult.PASS);
        UseItemCallback.EVENT.register((player, level, hand) -> isVisitor(player)
                ? InteractionResultHolder.fail(player.getItemInHand(hand)) : InteractionResultHolder.pass(player.getItemInHand(hand)));

        Consumer<StarterChosenEvent> noStarter = e -> {
            if (isVisitor(e.getPlayer())) {
                e.cancel();
                e.getPlayer().sendSystemMessage(Component.literal("[Battle Nexus] You are visiting this world for a battle: choose your starter in your own world.")
                        .withStyle(ChatFormatting.RED));
            }
        };
        CobblemonEvents.STARTER_CHOSEN.subscribe(Priority.HIGHEST, noStarter);

        Consumer<PokemonSentEvent.Pre> noSendOut = e -> {
            ServerPlayer owner = e.getPokemon().getOwnerPlayer();
            if (owner != null && isVisitor(owner) && MatchService.matchOf(owner.getUUID()) == null) e.cancel();
        };
        CobblemonEvents.POKEMON_SENT_PRE.subscribe(Priority.HIGHEST, noSendOut);

        // Anyone who somehow ends up outside the arena (death, a stray teleport) goes back to the lobby.
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 20 != 0) return;
            // Only a world opened through the relay has visitors (Fabric's GameTests run on a dedicated server: TEST_VISITORS).
            if (TEST_VISITORS.isEmpty() && (server.isDedicatedServer() || !server.isPublished())) return;
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (isVisitor(p) && !ArenaManager.isInArena(p) && MatchService.matchOf(p.getUUID()) == null) {
                    ArenaManager.toLobby(p);
                }
            }
        });
    }

    /** Called when a player joins: visitors go straight to the lobby, with their starter locked. */
    public static void onJoin(ServerPlayer p) {
        if (!isVisitor(p)) return;
        ArenaManager.toLobby(p);
        try {
            GeneralPlayerData data = Cobblemon.INSTANCE.getPlayerDataManager().getGenericData(p);
            if (!data.getStarterSelected() && !data.getStarterLocked()) {
                STARTER_LOCK.put(p.getUUID(), false);
                data.setStarterLocked(true);
                data.setStarterPrompted(true);
                data.sendToPlayer(p);
            }
        } catch (RuntimeException ignored) {
            // The STARTER_CHOSEN guard above still refuses a starter.
        }
        p.sendSystemMessage(Component.literal("[Battle Nexus] Welcome! You are in the arena lobby as a visitor: this world cannot be changed by you, and the battle uses your own registered Pokémon.")
                .withStyle(ChatFormatting.AQUA));
    }

    public static void onLeave(ServerPlayer p) {
        Boolean was = STARTER_LOCK.remove(p.getUUID());
        if (was == null) return;
        try {
            Cobblemon.INSTANCE.getPlayerDataManager().getGenericData(p).setStarterLocked(was);
        } catch (RuntimeException ignored) { }
    }
}

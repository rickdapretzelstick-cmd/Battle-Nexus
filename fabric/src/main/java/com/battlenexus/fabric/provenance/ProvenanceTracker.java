package com.battlenexus.fabric.provenance;

import com.battlenexus.core.provenance.AcquisitionMethod;
import com.battlenexus.core.provenance.ProvenanceChain;
import com.battlenexus.core.provenance.ProvenanceEntry;
import com.battlenexus.fabric.BattleNexusMod;
import com.cobblemon.mod.common.api.Priority;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.api.events.pokemon.FossilRevivedEvent;
import com.cobblemon.mod.common.api.events.pokemon.HatchEggEvent;
import com.cobblemon.mod.common.api.events.pokemon.PokemonCapturedEvent;
import com.cobblemon.mod.common.api.events.pokemon.PokemonGainedEvent;
import com.cobblemon.mod.common.api.events.pokemon.TradeEvent;
import com.cobblemon.mod.common.api.events.pokemon.evolution.EvolutionCompleteEvent;
import com.cobblemon.mod.common.api.events.starter.StarterChosenEvent;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.pokemon.OriginalTrainerType;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.PlayerExtensionsKt;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Records how every Pokémon enters a player's possession (Layer 2 of the provenance firewall).
 *
 * Specific events (capture, starter, hatch, fossil) stamp immediately. The catch-all
 * {@code POKEMON_GAINED} is checked a couple of ticks later, so whichever order Cobblemon
 * fires events in, a specific stamp wins; a Pokémon still unstamped by then is ADMIN_CREATED
 * (it appeared while a command ran) or UNKNOWN.
 */
public final class ProvenanceTracker {
    private static final int DEFER_TICKS = 2;

    private record Deferred(long dueTick, Runnable action) {}

    private static final Deque<Deferred> DEFERRED = new ArrayDeque<>();
    private static MinecraftServer server;

    private ProvenanceTracker() {}

    public static void init() {
        ServerLifecycleEvents.SERVER_STARTED.register(s -> server = s);
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> { server = null; DEFERRED.clear(); });
        ServerTickEvents.END_SERVER_TICK.register(ProvenanceTracker::runDeferred);

        Consumer<PokemonCapturedEvent> onCapture = e -> {
            Pokemon p = e.getPokemon();
            String spawnedBy = ProvenanceStore.commandSpawnedBy(p);
            if (spawnedBy != null) {
                acquire(p, e.getPlayer().getUUID(), AcquisitionMethod.ADMIN_CREATED, "captured after " + spawnedBy);
            } else {
                acquire(p, e.getPlayer().getUUID(), AcquisitionMethod.CAPTURE, "ball=" + p.getCaughtBall().getName());
            }
        };
        CobblemonEvents.POKEMON_CAPTURED.subscribe(Priority.LOWEST, onCapture);

        Consumer<StarterChosenEvent> onStarter = e -> {
            if (!e.isCanceled()) acquire(e.getPokemon(), e.getPlayer().getUUID(), AcquisitionMethod.STARTER, "");
        };
        CobblemonEvents.STARTER_CHOSEN.subscribe(Priority.LOWEST, onStarter);

        Consumer<HatchEggEvent.Post> onHatch = e ->
                acquire(e.getPokemon(), e.getPlayer().getUUID(), AcquisitionMethod.HATCH, "via=cobblemon");
        CobblemonEvents.HATCH_EGG_POST.subscribe(Priority.LOWEST, onHatch);

        Consumer<FossilRevivedEvent> onFossil = e -> {
            if (e.getPlayer() != null) acquire(e.getPokemon(), e.getPlayer().getUUID(), AcquisitionMethod.FOSSIL, "");
        };
        CobblemonEvents.FOSSIL_REVIVED.subscribe(Priority.LOWEST, onFossil);

        Consumer<PokemonGainedEvent> onGained = e -> {
            Pokemon p = e.getPokemon();
            UUID player = e.getPlayerId();
            String command = CommandTracker.current();   // captured now, while the command is still running
            defer(() -> {
                if (p.isBattleClone() || ProvenanceStore.hasChain(p)) return;
                if (command != null) {
                    acquire(p, player, AcquisitionMethod.ADMIN_CREATED, command);
                } else {
                    acquire(p, player, AcquisitionMethod.UNKNOWN, "gained with no recognised source");
                }
            });
        };
        CobblemonEvents.POKEMON_GAINED.subscribe(Priority.LOWEST, onGained);

        Consumer<TradeEvent.Post> onTrade = e -> {
            Pokemon a = e.getTradeParticipant1Pokemon();
            Pokemon b = e.getTradeParticipant2Pokemon();
            defer(() -> { recordTrade(a); recordTrade(b); });
        };
        CobblemonEvents.TRADE_EVENT_POST.subscribe(Priority.LOWEST, onTrade);

        Consumer<EvolutionCompleteEvent> onEvolve = e -> {
            Pokemon p = e.getPokemon();
            ProvenanceChain chain = ProvenanceStore.read(p);
            if (chain.isEmpty() || p.isBattleClone()) return;
            UUID owner = currentOwner(chain);
            ProvenanceStore.write(p, chain.append(ProvenanceEntry.Type.EVOLVE, null, p.getUuid(), owner,
                    originId(), System.currentTimeMillis(), speciesId(p), p.getLevel(), ""));
        };
        CobblemonEvents.EVOLUTION_COMPLETE.subscribe(Priority.LOWEST, onEvolve);

        // Wild Pokémon entities created while a command runs (/pokespawn and similar) are flagged,
        // so catching one later counts as ADMIN_CREATED instead of a real capture.
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            String command = CommandTracker.current();
            if (command != null && entity instanceof PokemonEntity pe && pe.getPokemon().getOwnerUUID() == null) {
                ProvenanceStore.markCommandSpawned(pe.getPokemon(), command);
            }
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, s) -> legacySweep(handler.getPlayer()));
    }

    /** Stamps the first acquisition. Does nothing if the Pokémon already has a chain. */
    static void acquire(Pokemon p, UUID owner, AcquisitionMethod method, String detail) {
        if (p.isBattleClone() || ProvenanceStore.hasChain(p)) return;
        ProvenanceStore.write(p, ProvenanceChain.empty().append(ProvenanceEntry.Type.ACQUIRE, method, p.getUuid(),
                owner, originId(), System.currentTimeMillis(), speciesId(p), p.getLevel(), detail));
        BattleNexusMod.LOG.debug("[Battle Nexus] provenance {} {} for {}", method, speciesId(p), owner);
    }

    private static void recordTrade(Pokemon p) {
        ProvenanceChain chain = ProvenanceStore.read(p);
        UUID newOwner = p.getOwnerUUID();
        if (chain.isEmpty() || newOwner == null || newOwner.equals(currentOwner(chain))) return;
        ProvenanceStore.write(p, chain.append(ProvenanceEntry.Type.TRADE, null, p.getUuid(), newOwner, originId(),
                System.currentTimeMillis(), speciesId(p), p.getLevel(), "from=" + currentOwner(chain)));
    }

    /**
     * First time a player joins a world with Battle Nexus installed: their existing unstamped
     * Pokémon are stamped LEGACY if they carry matching original-trainer data, otherwise UNKNOWN.
     * After that, any unstamped Pokémon that appears is handled by the live hooks.
     */
    private static void legacySweep(ServerPlayer player) {
        WorldIdentity world = WorldIdentity.get(player.server);
        if (world.isLegacySwept(player.getUUID())) return;
        List<Pokemon> all = new ArrayList<>();
        PlayerExtensionsKt.party(player).forEach(all::add);
        PlayerExtensionsKt.pc(player).forEach(all::add);
        int legacy = 0, unknown = 0;
        for (Pokemon p : all) {
            if (ProvenanceStore.hasChain(p)) continue;
            boolean otMatches = p.getOriginalTrainerType() == OriginalTrainerType.PLAYER
                    && player.getUUID().toString().equals(p.getOriginalTrainer());
            if (otMatches) {
                acquire(p, player.getUUID(), AcquisitionMethod.LEGACY, "ot-match, pre-install");
                legacy++;
            } else {
                acquire(p, player.getUUID(), AcquisitionMethod.UNKNOWN, "pre-install, original trainer does not match");
                unknown++;
            }
        }
        world.markLegacySwept(player.getUUID());
        if (legacy + unknown > 0) {
            BattleNexusMod.LOG.info("[Battle Nexus] legacy sweep for {}: {} LEGACY, {} UNKNOWN",
                    player.getGameProfile().getName(), legacy, unknown);
        }
    }

    static UUID currentOwner(ProvenanceChain chain) {
        UUID owner = null;
        for (ProvenanceEntry e : chain.entries()) {
            if (e.type() == ProvenanceEntry.Type.ACQUIRE || e.type() == ProvenanceEntry.Type.TRADE) owner = e.ownerUuid();
        }
        return owner;
    }

    private static String speciesId(Pokemon p) {
        return p.getSpecies().getResourceIdentifier().toString();
    }

    private static String originId() {
        return server == null ? "unknown" : WorldIdentity.get(server).originId(server);
    }

    private static void defer(Runnable action) {
        if (server == null) return;
        DEFERRED.add(new Deferred(server.getTickCount() + DEFER_TICKS, action));
    }

    private static void runDeferred(MinecraftServer s) {
        while (!DEFERRED.isEmpty() && DEFERRED.peek().dueTick() <= s.getTickCount()) {
            try {
                DEFERRED.poll().action().run();
            } catch (RuntimeException e) {
                BattleNexusMod.LOG.error("[Battle Nexus] provenance task failed", e);
            }
        }
    }
}

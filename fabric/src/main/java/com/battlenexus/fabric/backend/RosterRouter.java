package com.battlenexus.fabric.backend;

import com.battlenexus.core.backend.NexusBackend;
import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.model.Registration;
import com.battlenexus.fabric.BattleNexusMod;
import com.battlenexus.fabric.net.NexusPayloads;
import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Where a player's roster lives, seen from whoever runs the world.
 *
 * In host mode registrations belong to the player and are stored on the player's own computer.
 * The singleplayer/LAN host's own roster is the local store in this JVM. Everyone else's roster is
 * held by their client: the server asks for it on join, keeps a copy while they are online, and
 * sends every change back to that client to store. Nothing a client sends is trusted: matches
 * re-check every snapshot with {@link com.battlenexus.fabric.registration.TeamVerifier}.
 */
public final class RosterRouter implements NexusBackend {
    private final NexusBackend local;
    private final Map<UUID, Map<String, Registration>> remote = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> syncState = new ConcurrentHashMap<>(); // pending entries; absent = not synced
    private volatile MinecraftServer server;

    public RosterRouter(NexusBackend local) {
        this.local = local;
    }

    public void attach(MinecraftServer server) {
        this.server = server;
    }

    public void detach() {
        this.server = null;
        remote.clear();
        syncState.clear();
    }

    public NexusBackend local() {
        return local;
    }

    /** True when this player's roster is the store on this computer (singleplayer, or the LAN host). */
    public boolean isLocal(UUID player) {
        MinecraftServer s = server;
        if (s == null) return true; // client-only or before a world is open
        GameProfile owner = s.getSingleplayerProfile();
        return owner != null && owner.getId().equals(player);
    }

    @Override
    public String describe() {
        return local.describe();
    }

    @Override
    public void putRegistration(UUID owner, Registration registration) {
        if (isLocal(owner)) {
            local.putRegistration(owner, registration);
            return;
        }
        ServerPlayer p = player(owner);
        if (p == null || !ServerPlayNetworking.canSend(p, NexusPayloads.StoreRegistration.TYPE)) {
            throw new IllegalStateException("your game does not have Battle Nexus installed, so there is nowhere to keep the registration");
        }
        Map<String, Registration> map = remote.computeIfAbsent(owner, o -> new LinkedHashMap<>());
        synchronized (map) {
            if (!map.containsKey(registration.key()) && map.size() >= maxRegistrations()) {
                throw new IllegalStateException("roster is full (" + maxRegistrations() + ")");
            }
            map.put(registration.key(), registration);
        }
        ServerPlayNetworking.send(p, new NexusPayloads.StoreRegistration(NexusJson.registration(registration).toString()));
    }

    @Override
    public List<Registration> registrations(UUID owner) {
        if (isLocal(owner)) return local.registrations(owner);
        Map<String, Registration> map = remote.get(owner);
        if (map == null) return List.of();
        synchronized (map) {
            return List.copyOf(map.values());
        }
    }

    @Override
    public boolean removeRegistration(UUID owner, String key) {
        if (isLocal(owner)) return local.removeRegistration(owner, key);
        Map<String, Registration> map = remote.get(owner);
        if (map == null) return false;
        boolean removed;
        synchronized (map) {
            removed = map.remove(key) != null;
        }
        ServerPlayer p = player(owner);
        if (removed && p != null && ServerPlayNetworking.canSend(p, NexusPayloads.RemoveRegistration.TYPE)) {
            ServerPlayNetworking.send(p, new NexusPayloads.RemoveRegistration(owner, key));
        }
        return removed;
    }

    @Override
    public int maxRegistrations() {
        return local.maxRegistrations();
    }

    // ---- sync from clients ----

    /** Asks a joining remote player's client for its roster. Returns false if the client lacks the mod. */
    public boolean requestSync(ServerPlayer p) {
        if (isLocal(p.getUUID())) return true;
        if (!ServerPlayNetworking.canSend(p, NexusPayloads.RequestRoster.TYPE)) return false;
        remote.put(p.getUUID(), new LinkedHashMap<>());
        syncState.put(p.getUUID(), -1);
        ServerPlayNetworking.send(p, new NexusPayloads.RequestRoster(p.getUUID()));
        return true;
    }

    /** One registration from the player's client. Bad or foreign entries are dropped, not repaired. */
    public void acceptEntry(ServerPlayer p, String json) {
        if (isLocal(p.getUUID())) return;
        Registration r;
        try {
            r = NexusJson.registration(com.google.gson.JsonParser.parseString(json).getAsJsonObject());
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] {} sent an unreadable registration: {}", p.getGameProfile().getName(), e.toString());
            return;
        }
        if (!r.snapshot().ownerUuid().equals(p.getUUID())) {
            BattleNexusMod.LOG.warn("[Battle Nexus] {} sent a registration owned by someone else; ignored", p.getGameProfile().getName());
            return;
        }
        Map<String, Registration> map = remote.computeIfAbsent(p.getUUID(), o -> new LinkedHashMap<>());
        synchronized (map) {
            if (map.size() < maxRegistrations() || map.containsKey(r.key())) map.put(r.key(), r);
        }
    }

    public void syncDone(ServerPlayer p, int count) {
        syncState.put(p.getUUID(), 0);
        int got = registrations(p.getUUID()).size();
        if (got != count) {
            BattleNexusMod.LOG.info("[Battle Nexus] {}: client listed {} registrations, {} accepted", p.getGameProfile().getName(), count, got);
        }
    }

    public boolean isSynced(UUID player) {
        return isLocal(player) || Integer.valueOf(0).equals(syncState.get(player));
    }

    public void forget(UUID player) {
        remote.remove(player);
        syncState.remove(player);
    }

    private ServerPlayer player(UUID id) {
        MinecraftServer s = server;
        return s == null ? null : s.getPlayerList().getPlayer(id);
    }

    /** Test hook: inject a remote roster as if the client had synced it. */
    public void injectRemote(UUID player, List<Registration> regs) {
        Map<String, Registration> map = new LinkedHashMap<>();
        for (Registration r : new ArrayList<>(regs)) map.put(r.key(), r);
        remote.put(player, map);
        syncState.put(player, 0);
    }
}

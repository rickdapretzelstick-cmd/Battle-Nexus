package com.battlenexus.fabric.registrar;

import com.battlenexus.fabric.menu.MainMenuScreen;
import com.cobblemon.mod.common.api.npc.NPCClass;
import com.cobblemon.mod.common.api.npc.NPCClasses;
import com.cobblemon.mod.common.entity.npc.NPCEntity;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The Battle Nexus Registrar: a Cobblemon NPC (so vanilla Cobblemon clients render it) whose
 * class is defined by this mod's datapack ({@code data/battle_nexus/npcs/registrar.json}).
 * Right-clicking it opens the server-side Registrar menu instead of Cobblemon's dialogue.
 */
public final class RegistrarNpc {
    public static final ResourceLocation NPC_CLASS = ResourceLocation.fromNamespaceAndPath("battle_nexus", "registrar");

    private RegistrarNpc() {}

    /** Player → server tick of the last menu open, so one right-click opens the menu once. */
    private static final Map<UUID, Integer> LAST_OPEN_TICK = new HashMap<>();

    public static void init() {
        UseEntityCallback.EVENT.register((player, level, hand, entity, hit) -> {
            if (!(entity instanceof NPCEntity npc) || !isRegistrar(npc)) return InteractionResult.PASS;
            if (hand != InteractionHand.MAIN_HAND) return InteractionResult.SUCCESS;
            if (level.isClientSide()) return InteractionResult.SUCCESS;
            // A right-click reaches the server as an "interact at" packet (hit != null). The plain
            // "interact" packet (hit == null) follows only if the client did not already consume the
            // click, so neither can be relied on alone: open on whichever arrives first, once per tick.
            if (player instanceof ServerPlayer sp) {
                int tick = sp.server.getTickCount();
                Integer last = LAST_OPEN_TICK.put(sp.getUUID(), tick);
                if (last == null || tick - last > 1) {
                    com.battlenexus.fabric.menu.NexusUi.openMain(sp);
                }
            }
            return InteractionResult.SUCCESS;
        });
    }

    public static boolean isRegistrar(NPCEntity npc) {
        NPCClass cls = npc.getNpc();
        return cls != null && NPC_CLASS.equals(cls.getId());
    }

    /** Spawns a Registrar facing the given direction. Returns false if the NPC class is not loaded. */
    public static boolean spawn(ServerLevel level, Vec3 pos, float yaw) {
        NPCClass cls = NPCClasses.getByIdentifier(NPC_CLASS);
        if (cls == null) return false;
        NPCEntity npc = new NPCEntity(level);
        npc.moveTo(pos.x, pos.y, pos.z, yaw, 0f);
        npc.setNpc(cls);
        npc.initialize(1);
        npc.setMovable(false);
        npc.setInvulnerable(true);
        npc.setLeashable(false);
        npc.setYHeadRot(yaw);
        return level.addFreshEntity(npc);
    }
}

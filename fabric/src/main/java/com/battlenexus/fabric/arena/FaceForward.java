package com.battlenexus.fabric.arena;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.world.entity.LivingEntity;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Keeps arena stand-ins (the online opponent, practice trainers) facing the other side. Setting only the
 * spawn yaw turned the head; the body kept its default, side-on, and the NPC''s own behaviour could turn it
 * again. Body, head and facing are set together and held every tick while the stand-in exists.
 */
public final class FaceForward {
    private FaceForward() {}

    private record Spot(net.minecraft.world.phys.Vec3 pos, float yaw) { }
    private static final Map<LivingEntity, Spot> HELD = new WeakHashMap<>();

    /** Stand-ins take no damage and can't be pushed (see LivingEntityStandInMixin). */
    public static synchronized boolean isHeld(Object e) {
        return e instanceof LivingEntity l && HELD.containsKey(l);
    }
    private static boolean registered;

    /** Faces {@code e} along {@code yaw} now and for as long as it lives. Server thread. */
    public static synchronized void hold(LivingEntity e, float yaw) {
        if (!registered) {
            registered = true;
            ServerTickEvents.END_SERVER_TICK.register(server -> tick());
        }
        e.setInvulnerable(true);
        HELD.put(e, new Spot(e.position(), yaw));
        face(e, yaw);
    }

    /** Lets go of {@code e} (it can be moved again; still invulnerable). */
    public static synchronized void release(LivingEntity e) {
        HELD.remove(e);
    }

    /** Faces {@code e} along {@code yaw} once (while something else moves it). */
    public static void faceOnce(LivingEntity e, float yaw) {
        face(e, yaw);
    }

    private static synchronized void tick() {
        HELD.entrySet().removeIf(en -> en.getKey().isRemoved());
        HELD.forEach((e, spot) -> {
            // Back on its spot, still, at full health, facing the other side.
            if (e.position().distanceToSqr(spot.pos()) > 1.0e-4) e.teleportTo(spot.pos().x, spot.pos().y, spot.pos().z);
            e.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            if (e.getHealth() < e.getMaxHealth()) e.setHealth(e.getMaxHealth());
            e.clearFire();
            face(e, spot.yaw());
        });
    }

    private static void face(LivingEntity e, float yaw) {
        e.setYRot(yaw);
        e.yRotO = yaw;
        e.setYBodyRot(yaw);
        e.yBodyRotO = yaw;
        e.setYHeadRot(yaw);
        e.yHeadRotO = yaw;
        e.setXRot(0f);
    }
}
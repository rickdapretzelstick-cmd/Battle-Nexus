package com.battlenexus.fabric.lockstep;

import com.battlenexus.fabric.net.NexusPayloads;
import com.google.gson.JsonObject;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/** Tells a player's game to play the VS intro for the battle that just started (docs/BATTLE_CINEMATICS.md). */
public final class Intro {
    private Intro() {}

    public static void send(ServerPlayer p, String myPartner, String theirName, String theirPartner, Entity standIn, String title) {
        if (p == null || !ServerPlayNetworking.canSend(p, NexusPayloads.BattleIntro.TYPE)) return;
        JsonObject me = new JsonObject();
        me.addProperty("name", p.getGameProfile().getName());
        me.addProperty("partner", myPartner == null ? "" : myPartner);
        JsonObject them = new JsonObject();
        them.addProperty("name", theirName);
        them.addProperty("partner", theirPartner == null ? "" : theirPartner);
        them.addProperty("entity", standIn == null ? -1 : standIn.getId());
        JsonObject o = new JsonObject();
        o.add("me", me);
        o.add("them", them);
        o.addProperty("title", title);
        ServerPlayNetworking.send(p, new NexusPayloads.BattleIntro(o.toString()));
    }
}

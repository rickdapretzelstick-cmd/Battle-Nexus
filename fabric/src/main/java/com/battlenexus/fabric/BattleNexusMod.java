package com.battlenexus.fabric;

import com.battlenexus.fabric.command.NexusCommand;
import com.battlenexus.fabric.net.NexusPayloads;
import com.battlenexus.fabric.net.ServerNetworking;
import com.battlenexus.fabric.util.ServerScheduler;
import com.battlenexus.fabric.provenance.ProvenanceTracker;
import com.battlenexus.fabric.registrar.RegistrarNpc;
import com.cobblemon.mod.common.Cobblemon;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Common entrypoint. Runs on the client, the integrated server and dedicated servers. */
public final class BattleNexusMod implements ModInitializer {
    public static final String MOD_ID = "battle_nexus";
    public static final Logger LOG = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        LOG.info("[Battle Nexus] initializing against Cobblemon {}", Cobblemon.VERSION);
        NexusServices.init();
        NexusPayloads.register();
        ServerScheduler.init();
        ServerNetworking.init();
        ProvenanceTracker.init();
        RegistrarNpc.init();
        com.battlenexus.fabric.arena.Visitors.init();
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                NexusCommand.register(dispatcher));
    }
}

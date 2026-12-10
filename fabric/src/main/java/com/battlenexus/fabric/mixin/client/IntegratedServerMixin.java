package com.battlenexus.fabric.mixin.client;

import com.battlenexus.fabric.client.OnlineHosting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.io.IOException;
import java.net.InetAddress;

@Mixin(IntegratedServer.class)
public abstract class IntegratedServerMixin implements OnlineHosting {
    @Shadow private int publishedPort;
    @Shadow @Final private Minecraft minecraft;

    @Override
    public int battleNexus$openOnline(int port) throws IOException {
        IntegratedServer self = (IntegratedServer) (Object) this;
        if (self.isPublished()) return self.getPort();
        minecraft.prepareForMultiplayer();
        minecraft.getProfileKeyPairManager().prepareKeyPair().thenAcceptAsync(kp -> kp.ifPresent(k -> {
            var conn = minecraft.getConnection();
            if (conn != null) conn.setKeyPair(k);
        }), minecraft);
        // Loopback only, and no LanServerPinger: nothing is reachable or announced on the local network.
        self.getConnection().startTcpServerListener(InetAddress.getLoopbackAddress(), port);
        publishedPort = port;
        // Visitors get no commands; the owner keeps whatever the world allows.
        self.getPlayerList().setAllowCommandsForAllPlayers(false);
        return port;
    }
}

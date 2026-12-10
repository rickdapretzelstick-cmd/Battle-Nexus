package com.battlenexus.fabric.p2p;

import com.battlenexus.core.identity.LocalIdentity;
import com.battlenexus.core.identity.PlayerCertificate;
import net.minecraft.client.Minecraft;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * The logged-in player's Mojang profile key (the one Minecraft signs chat with) as a {@link LocalIdentity}.
 * Kept apart so dedicated servers, which have no client classes, never load it. Empty when Mojang gave the
 * account no key (offline mode, or no Microsoft login): such accounts can't play rated online matches.
 */
final class ClientIdentity {
    private ClientIdentity() {}

    static CompletableFuture<Optional<LocalIdentity>> fetch() {
        Minecraft mc = Minecraft.getInstance();
        var user = mc.getUser();
        return mc.getProfileKeyPairManager().prepareKeyPair().thenApply(opt -> opt.map(kp -> {
            var data = kp.publicKey().data();
            PlayerCertificate cert = new PlayerCertificate(user.getProfileId(), data.expiresAt().toEpochMilli(),
                    data.key().getEncoded(), data.keySignature());
            return new LocalIdentity(user.getProfileId(), user.getName(), cert, kp.privateKey());
        }));
    }
}
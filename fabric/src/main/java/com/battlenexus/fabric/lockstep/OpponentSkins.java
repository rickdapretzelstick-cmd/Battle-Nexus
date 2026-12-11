package com.battlenexus.fabric.lockstep;

import com.battlenexus.fabric.BattleNexusMod;
import com.cobblemon.mod.common.entity.npc.NPCEntity;
import com.cobblemon.mod.common.entity.npc.NPCPlayerModelType;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.ProfileLookupCallback;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The online opponent stands in the arena wearing their own Minecraft skin, looked up by their (proven)
 * account name, on Cobblemon's player-shaped NPC model. Until the skin arrives, or when it can't be had
 * (offline, Mojang down), they keep the substitute model. Some accounts keep the substitute on purpose.
 */
public final class OpponentSkins {
    private OpponentSkins() {}

    /** Accounts that stay a substitute (lower case). */
    public static final Set<String> KEEP_SUBSTITUTE = Set.of("ultraknight360");

    private static final ResourceLocation PLAYER_MODEL = ResourceLocation.fromNamespaceAndPath("cobblemon", "standard");
    private record Skin(URI uri, NPCPlayerModelType model) {}
    private static final Map<String, Skin> CACHE = new ConcurrentHashMap<>();
    private static final ExecutorService LOOKUPS = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "battle-nexus-skins");
        t.setDaemon(true);
        return t;
    });

    /** Whether this account keeps the substitute model. */
    public static boolean keepsSubstitute(String name) {
        return name == null || KEEP_SUBSTITUTE.contains(name.toLowerCase(Locale.ROOT));
    }

    /** Puts {@code name}'s skin on {@code npc} once it has been fetched. Server thread. */
    public static void apply(MinecraftServer server, NPCEntity npc, String name) {
        if (keepsSubstitute(name) || name.isBlank()) return;
        String key = name.toLowerCase(Locale.ROOT);
        Skin cached = CACHE.get(key);
        if (cached != null) {
            wear(npc, cached);
            return;
        }
        LOOKUPS.execute(() -> {
            Skin skin = fetch(server, name);
            if (skin == null) return;
            CACHE.put(key, skin);
            server.execute(() -> {
                if (npc.isAlive()) wear(npc, skin);
            });
        });
    }

    private static void wear(NPCEntity npc, Skin skin) {
        npc.loadTexture(skin.uri(), skin.model());
        npc.setForcedResourceIdentifier(PLAYER_MODEL);
    }

    /** Mojang lookup: name, then profile, then skin texture. Null when any step fails. Off the server thread. */
    private static Skin fetch(MinecraftServer server, String name) {
        try {
            GameProfile[] found = new GameProfile[1];
            server.getProfileRepository().findProfilesByNames(new String[]{name}, new ProfileLookupCallback() {
                @Override public void onProfileLookupSucceeded(GameProfile profile) { found[0] = profile; }
                @Override public void onProfileLookupFailed(String profileName, Exception e) { }
            });
            if (found[0] == null) return null;
            var result = server.getSessionService().fetchProfile(found[0].getId(), true);
            if (result == null) return null;
            var skin = server.getSessionService().getTextures(result.profile()).skin();
            if (skin == null) return null;
            String model = skin.getMetadata("model");
            return new Skin(URI.create(skin.getUrl()), "slim".equalsIgnoreCase(model) ? NPCPlayerModelType.SLIM : NPCPlayerModelType.DEFAULT);
        } catch (RuntimeException e) {
            BattleNexusMod.LOG.info("[Battle Nexus] couldn't get {}'s skin: {}", name, e.toString());
            return null;
        }
    }
}
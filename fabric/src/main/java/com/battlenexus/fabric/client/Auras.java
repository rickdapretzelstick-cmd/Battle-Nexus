package com.battlenexus.fabric.client;

import com.battlenexus.core.aura.Aura;
import com.battlenexus.core.aura.AuraList;
import com.battlenexus.fabric.BattleNexusMod;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.joml.Vector3f;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Cosmetic auras. The list ships in the jar and is refreshed from the GitHub repository every half hour; a list
 * is used only if the creator's key signed it ({@link AuraList#CREATOR_KEY}), and only if it's newer than the one
 * in hand. Shown as particles around players (and opponents' stand-ins in the arena) and as a badge on the N screen.
 */
public final class Auras {
    private Auras() {}

    static final String URL = "https://raw.githubusercontent.com/rickdapretzelstick-cmd/Battle-Nexus/main/auras/auras.json";
    private static volatile AuraList list = AuraList.empty();
    private static long tick;

    public static Aura of(String name) { return list.of(name); }

    public static void init() {
        try (InputStream in = Auras.class.getResourceAsStream("/battle_nexus_auras.json")) {
            if (in != null) offer(new String(in.readAllBytes(), StandardCharsets.UTF_8), "built in");
        } catch (Exception e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] built-in aura list unreadable: {}", e.toString());
        }
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "battle-nexus-auras");
            t.setDaemon(true);
            return t;
        });
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        ex.scheduleWithFixedDelay(() -> {
            try {
                HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(URL)).timeout(Duration.ofSeconds(15)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 200) offer(r.body(), "GitHub");
            } catch (Exception e) {
                BattleNexusMod.LOG.debug("[Battle Nexus] aura list not refreshed: {}", e.toString());
            }
        }, 5, 30 * 60, TimeUnit.SECONDS);
        ClientTickEvents.END_CLIENT_TICK.register(Auras::tick);
    }

    /** Takes a list if the creator signed it and it's newer. */
    static boolean offer(String json, String from) {
        try {
            AuraList l = AuraList.parseVerified(json, AuraList.CREATOR_KEY);
            if (l.version() <= list.version()) return false;
            list = l;
            BattleNexusMod.LOG.info("[Battle Nexus] aura list version {} ({}), {} players", l.version(), from, l.entries().size());
            return true;
        } catch (Exception e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] aura list from {} ignored: {}", from, e.getMessage());
            return false;
        }
    }

    // ---- particles ----

    private static void tick(Minecraft mc) {
        if (mc.level == null || mc.isPaused() || list.entries().isEmpty()) return;
        tick++;
        var cam = mc.gameRenderer.getMainCamera().getPosition();
        for (Entity e : mc.level.entitiesForRendering()) {
            String name;
            if (e instanceof Player p) {
                if (p.isInvisible() || p.isSpectator()) continue;
                if (p == mc.player && mc.options.getCameraType() == CameraType.FIRST_PERSON) continue;
                name = p.getGameProfile().getName();
            } else if (e instanceof com.cobblemon.mod.common.entity.npc.NPCEntity && e.getCustomName() != null) {
                name = e.getCustomName().getString(); // an opponent's stand-in in the arena
            } else continue;
            Aura a = list.of(name);
            if (a == null || e.distanceToSqr(cam) > 48 * 48) continue;
            emit(mc, e, a);
        }
    }

    private static DustParticleOptions dust(int rgb, float size) {
        return new DustParticleOptions(new Vector3f(((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f), size);
    }

    private static void emit(Minecraft mc, Entity e, Aura a) {
        var lvl = mc.level;
        double x = e.getX(), y = e.getY(), z = e.getZ();
        double t = (tick + (e.getId() * 7L)) * 0.18;
        switch (a) {
            case CREATOR -> {
                // Two streams spiralling up in opposite directions, red and white: the Battle Nexus mark.
                double h = (tick % 40) / 40.0 * 2.0;
                lvl.addParticle(dust(a.primary, 0.9f), x + Math.cos(t) * 0.75, y + h, z + Math.sin(t) * 0.75, 0, 0, 0);
                lvl.addParticle(dust(a.secondary, 0.9f), x + Math.cos(-t + Math.PI) * 0.75, y + 2.0 - h, z + Math.sin(-t + Math.PI) * 0.75, 0, 0, 0);
            }
            case ALPHA_TESTER -> {
                // A ring at the feet, alternating violet and cyan.
                for (int i = 0; i < 2; i++) {
                    double ang = t * 1.4 + i * Math.PI;
                    lvl.addParticle(dust(i == 0 ? a.primary : a.secondary, 0.8f), x + Math.cos(ang) * 0.8, y + 0.1, z + Math.sin(ang) * 0.8, 0, 0.01, 0);
                }
            }
            case SUPPORTER -> {
                // Gold sparks drifting up around the body.
                if (tick % 2 == 0) {
                    double ang = Math.random() * Math.PI * 2, r = 0.45 + Math.random() * 0.35;
                    lvl.addParticle(dust(Math.random() < 0.7 ? a.primary : a.secondary, 0.7f), x + Math.cos(ang) * r, y + Math.random() * 1.8, z + Math.sin(ang) * r, 0, 0.03, 0);
                }
            }
            case BUILDER -> {
                // A square traced block by block around the feet, green, like a build outline.
                double s = 0.8, p = (t * 0.6) % 4.0;
                int side = (int) p;
                double f = p - side, px, pz;
                switch (side) {
                    case 0 -> { px = -s + 2 * s * f; pz = -s; }
                    case 1 -> { px = s; pz = -s + 2 * s * f; }
                    case 2 -> { px = s - 2 * s * f; pz = s; }
                    default -> { px = -s; pz = s - 2 * s * f; }
                }
                lvl.addParticle(dust(a.primary, 0.8f), x + px, y + 0.1, z + pz, 0, 0, 0);
                lvl.addParticle(dust(a.secondary, 0.8f), x - px, y + 0.1, z - pz, 0, 0, 0);
            }
        }
    }
}

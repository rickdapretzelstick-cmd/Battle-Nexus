package com.battlenexus.fabric.client.cine;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Client-side settings for the battle camera and the VS intro: config/battle_nexus_client.json. */
public final class CineSettings {
    public boolean battleCamera = true;
    public boolean vsIntro = true;
    /** Impact shake, 0 (off) to 2. */
    public float shake = 1f;
    /** The stadium show before a battle: FULL (construction, crowd, walk-out), ENTRANCE (crowd, walk-out) or OFF. */
    public String stadiumIntro = "FULL";
    /** Most villagers in the crowd (0 to 1500). */
    public int crowdSize = 350;
    /** The stadium's giant screens show the live camera. */
    public boolean jumboScreens = true;

    private static CineSettings current;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("battle_nexus_client.json");
    }

    public static synchronized CineSettings get() {
        if (current == null) {
            CineSettings s = null;
            try {
                if (Files.exists(file())) s = GSON.fromJson(Files.readString(file(), StandardCharsets.UTF_8), CineSettings.class);
            } catch (Exception ignored) {
            }
            current = s == null ? new CineSettings() : s;
            current.shake = Math.max(0f, Math.min(2f, current.shake));
            current.crowdSize = Math.max(0, Math.min(1500, current.crowdSize));
            if (current.stadiumIntro == null) current.stadiumIntro = "FULL";
            save();
        }
        return current;
    }

    public static synchronized void save() {
        try {
            Files.writeString(file(), GSON.toJson(current), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
    }
}

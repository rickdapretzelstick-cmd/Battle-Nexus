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
    /**
     * The stadium show before a battle: BUILD (a 10-second construction time-lapse, then the walk-out),
     * FULL (the extended version: the crew arrives, a longer build, the crowd filling in stages),
     * ENTRANCE (finished stadium, the walk-out) or OFF.
     */
    public String stadiumIntro = "BUILD";
    /** Most villagers in the crowd (0 to 1500). */
    public int crowdSize = 350;
    /** The stadium's giant screens show the live camera. */
    public boolean jumboScreens = true;
    /** Music during Nexus battles (the bundled theme, or a .nbs in config/battle_nexus/battle_music/). */
    public boolean battleMusic = true;
    /** Battle music volume (0-1), its own slider in Music & Sounds, apart from the Music slider. */
    public double battleMusicVolume = 0.4;
    /** Which version of these settings the file was written by (older files are brought up to date once). */
    public int version; // 0 in files from before it existed (Gson keeps the initial value when the key is missing)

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
            if (s == null) {
                s = new CineSettings();
                s.version = 2;
            }
            current = s;
            current.shake = Math.max(0f, Math.min(2f, current.shake));
            current.crowdSize = Math.max(0, Math.min(1500, current.crowdSize));
            if (current.stadiumIntro == null) current.stadiumIntro = "BUILD";
            // Before version 2 every file got "FULL" written as the default: move them to the new default once.
            if (current.version < 2) {
                if ("FULL".equalsIgnoreCase(current.stadiumIntro)) current.stadiumIntro = "BUILD";
                current.version = 2;
            }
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

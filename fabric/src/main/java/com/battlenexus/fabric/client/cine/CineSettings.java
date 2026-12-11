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

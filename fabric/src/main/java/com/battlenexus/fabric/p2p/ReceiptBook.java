package com.battlenexus.fabric.p2p;

import com.battlenexus.core.receipt.MatchReceipt;
import com.battlenexus.fabric.BattleNexusMod;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * This account's signed match results, kept on this computer ({@code config/battle_nexus/receipts_<uuid>.json}),
 * newest first. The game republishes the most recent ones to the DHT; the leaderboard archive keeps
 * them all.
 */
public final class ReceiptBook {
    private final Path file;
    private final List<MatchReceipt> receipts = new ArrayList<>();

    public ReceiptBook(Path file) {
        this.file = file;
        if (Files.exists(file)) {
            try {
                for (JsonElement e : JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonArray()) {
                    receipts.add(MatchReceipt.fromJson(e.getAsJsonObject()));
                }
            } catch (IOException | RuntimeException e) {
                BattleNexusMod.LOG.warn("[Battle Nexus] could not read {}: {}", file, e.toString());
            }
        }
    }

    public static ReceiptBook forAccount(Path configDir, UUID account) {
        return new ReceiptBook(configDir.resolve("battle_nexus").resolve("receipts_" + account + ".json"));
    }

    public synchronized void add(MatchReceipt r) {
        if (receipts.stream().anyMatch(x -> x.id().equals(r.id()))) return;
        receipts.add(0, r);
        JsonArray a = new JsonArray();
        receipts.forEach(x -> a.add(x.toJson()));
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, new GsonBuilder().setPrettyPrinting().create().toJson(a), StandardCharsets.UTF_8);
        } catch (IOException e) {
            BattleNexusMod.LOG.warn("[Battle Nexus] could not save {}: {}", file, e.toString());
        }
    }

    public synchronized List<MatchReceipt> all() {
        return List.copyOf(receipts);
    }

    public synchronized List<MatchReceipt> recent(int n) {
        return List.copyOf(receipts.subList(0, Math.min(n, receipts.size())));
    }
}

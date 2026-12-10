package com.battlenexus.fabric.client;

import com.battlenexus.core.json.NexusJson;
import com.battlenexus.core.model.Registration;
import com.battlenexus.fabric.client.ui.Ui;
import com.battlenexus.fabric.menu.Labels;
import com.battlenexus.fabric.net.NexusPayloads;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Choose up to six registered Pokémon in battle order (the first leads), then Ready. */
public final class TeamPickScreen extends Screen {
    private static final int BOX = 32;
    private static final int PITCH = 36;

    /** The picker the world asked us to show, until the match leaves team selection (reopened with N). */
    private static TeamPickScreen pending;

    private record Entry(String key, boolean ok, List<String> problems, Registration reg, ItemStack icon) {}

    private final UUID matchId;
    private final String rules;
    private final String opponent;
    private final boolean ranked;
    private final int minTeam, maxTeam;
    /** When team selection ends (wall clock), or 0 if the world did not say. */
    private final long deadline;
    private final List<Entry> entries = new ArrayList<>();
    private final List<String> picked = new ArrayList<>();
    private boolean locked;
    private List<String> problems = List.of();
    private int scroll;
    private int px, py, pw, ph, gridW;
    private Ui.FlatButton ready;

    private TeamPickScreen(JsonObject o) {
        super(Component.literal("Choose your team"));
        matchId = UUID.fromString(o.get("matchId").getAsString());
        rules = o.get("rules").getAsString();
        opponent = o.get("opponent").getAsString();
        ranked = o.get("ranked").getAsBoolean();
        minTeam = o.get("minTeam").getAsInt();
        maxTeam = o.get("maxTeam").getAsInt();
        deadline = o.has("secondsLeft") ? System.currentTimeMillis() + o.get("secondsLeft").getAsInt() * 1000L : 0;
        for (JsonElement e : o.getAsJsonArray("entries")) {
            JsonObject j = e.getAsJsonObject();
            List<String> pr = new ArrayList<>();
            j.getAsJsonArray("problems").forEach(p -> pr.add(p.getAsString()));
            Registration r = NexusJson.registration(j.getAsJsonObject("registration"));
            entries.add(new Entry(j.get("key").getAsString(), j.get("ok").getAsBoolean(), pr, r, Labels.pokemonIcon(r.snapshot().profile())));
        }
        entries.sort((a, b) -> Boolean.compare(b.ok(), a.ok()));
    }

    // ------------------------------------------------------------------ packets

    public static void open(String json) {
        TeamPickScreen s = new TeamPickScreen(JsonParser.parseString(json).getAsJsonObject());
        if (pending != null && pending.matchId.equals(s.matchId)) {
            s.picked.addAll(pending.picked.stream().filter(k -> s.entries.stream().anyMatch(e -> e.key().equals(k) && e.ok())).toList());
            s.locked = pending.locked;
        }
        pending = s;
        Minecraft.getInstance().setScreen(s);
    }

    public static void onResult(UUID matchId, String problemText) {
        TeamPickScreen s = pending;
        if (s == null || !s.matchId.equals(matchId)) return;
        if (problemText.isEmpty()) {
            s.locked = true;
            s.problems = List.of();
        } else {
            s.locked = false;
            s.problems = List.of(problemText.split("\n"));
        }
        if (Minecraft.getInstance().screen == s) s.rebuildWidgets();
    }

    public static void onClose(UUID matchId) {
        TeamPickScreen s = pending;
        if (s == null || !s.matchId.equals(matchId)) return;
        pending = null;
        if (Minecraft.getInstance().screen == s) Minecraft.getInstance().setScreen(null);
    }

    /** Reopens the picker the player closed, if the match is still in team selection. */
    public static boolean reopen() {
        if (pending == null) return false;
        Minecraft.getInstance().setScreen(pending);
        return true;
    }

    public static void forget() {
        pending = null;
    }

    // ------------------------------------------------------------------ screen

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        pw = Math.min(width - 16, 460);
        ph = Math.min(height - 16, 270);
        px = (width - pw) / 2;
        py = (height - ph) / 2;
        gridW = pw - 16 - 150;
        int rx = px + 8 + gridW + 8;
        boolean sizeOk = picked.size() >= minTeam && picked.size() <= maxTeam;
        ready = addRenderableWidget(new Ui.FlatButton(rx, py + ph - 48, 134, 18, locked ? "Locked in ✔" : "Ready", 0xFF2E9E57, this::sendReady)
                .enabled(sizeOk && !locked));
        addRenderableWidget(new Ui.FlatButton(rx, py + ph - 26, 134, 16, "Leave match", 0xFF8A3B3B, () -> {
            ClientPlayNetworking.send(new NexusPayloads.LeaveMatch(matchId));
        }));
    }

    private void sendReady() {
        if (locked) return;
        ClientPlayNetworking.send(new NexusPayloads.PickTeam(matchId, String.join(",", picked)));
        problems = List.of();
    }

    private int cols() {
        return Math.max(1, (gridW - 12) / PITCH);
    }

    private int visibleRows() {
        return Math.max(1, (ph - 40 - 30) / PITCH);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float pt) {
        super.renderBackground(g, mx, my, pt);
        Ui.panel(g, px, py, pw, ph);
        Ui.header(g, px, py, pw, 30);
        g.drawString(font, "CHOOSE YOUR TEAM", px + 10, py + 6, Ui.GOLD, true);
        g.drawString(font, rules + (ranked ? "  ·  RANKED" : "") + "  ·  vs " + opponent, px + 10, py + 18, Ui.TEXT, false);
        // Time left to pick, top right.
        if (deadline > 0 && !locked) {
            long left = Math.max(0, (deadline - System.currentTimeMillis() + 999) / 1000);
            String clock = left / 60 + ":" + String.format("%02d", left % 60);
            g.drawString(font, clock, px + pw - 10 - font.width(clock), py + 6, left <= 20 ? Ui.BAD : Ui.GOLD, false);
        }
        // Both ranks in this format (online matches): you vs them.
        JsonObject a = OnlineClient.active();
        if (a != null && OnlineClient.matchId(a).equals(matchId) && a.has("fromRank")) {
            JsonObject mine = a.getAsJsonObject(OnlineClient.opponentIsFrom(a) ? "toRank" : "fromRank");
            JsonObject theirs = a.getAsJsonObject(OnlineClient.opponentIsFrom(a) ? "fromRank" : "toRank");
            int x = px + pw - 10 - 10 - font.width(" vs ") - 10;
            Ui.rank(g, font, mine, x, py + 17, 0.625f, true);
            g.drawString(font, " vs ", x + 10, py + 18, Ui.MUTED, false);
            Ui.rank(g, font, theirs, x + 10 + font.width(" vs "), py + 17, 0.625f, true);
        }
        Ui.card(g, px + 8, py + 36, gridW, ph - 44);
        Ui.cardTitle(g, font, "Your registered Pokémon", px + 14, py + 41);
        int rx = px + 8 + gridW + 8;
        Ui.card(g, rx - 2, py + 36, 138, ph - 90);
        Ui.cardTitle(g, font, "Battle order", rx + 4, py + 41);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        List<Component> tooltip = null;
        int cols = cols(), rows = visibleRows();
        int maxScroll = Math.max(0, (entries.size() + cols - 1) / cols - rows);
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        if (entries.isEmpty()) {
            g.drawString(font, "You have no registered Pokémon.", px + 14, py + 60, Ui.MUTED, false);
            g.drawString(font, "Register them in your own world (Team tab).", px + 14, py + 72, Ui.MUTED, false);
        }
        for (int i = scroll * cols; i < Math.min(entries.size(), (scroll + rows) * cols); i++) {
            Entry e = entries.get(i);
            int x = px + 14 + (i % cols) * PITCH, y = py + 54 + (i / cols - scroll) * PITCH;
            int order = picked.indexOf(e.key());
            boolean hover = Ui.inside(mx, my, x, y, BOX, BOX);
            g.fill(x, y, x + BOX, y + BOX, order >= 0 ? Ui.ACCENT : hover && e.ok() && !locked ? 0xFF4A5A6A : 0xFF0E141B);
            g.fill(x + 1, y + 1, x + BOX - 1, y + BOX - 1, e.ok() ? 0xFF1E2833 : 0xFF2A1A1E);
            g.fill(x + 1, y + BOX - 3, x + BOX - 1, y + BOX - 1, NexusScreen.verdictColor(e.reg()));
            g.renderItem(e.icon(), x + 8, y + 7);
            if (!e.ok()) {
                g.fill(x + 1, y + 1, x + BOX - 1, y + BOX - 3, 0x90000000);
                g.drawCenteredString(font, "✖", x + BOX / 2, y + 11, Ui.BAD);
            }
            if (order >= 0) {
                g.fill(x + BOX - 11, y, x + BOX, y + 10, Ui.ACCENT);
                g.drawCenteredString(font, String.valueOf(order + 1), x + BOX - 5, y + 1, 0xFF0B1016);
            }
            if (hover) {
                List<Component> t = new ArrayList<>();
                t.add(Component.literal(Labels.speciesName(e.reg().snapshot().profile().species())).withStyle(ChatFormatting.WHITE));
                t.addAll(Labels.registrationLines(e.reg()));
                if (!e.ok()) {
                    t.add(Component.empty());
                    t.add(Component.literal("Cannot be used in this match:").withStyle(ChatFormatting.RED));
                    e.problems().forEach(p -> t.add(Component.literal(" • " + p).withStyle(ChatFormatting.RED)));
                } else if (!locked) {
                    t.add(Component.literal(order >= 0 ? "Click to remove" : "Click to add").withStyle(ChatFormatting.YELLOW));
                }
                tooltip = t;
            }
        }

        int rx = px + 8 + gridW + 8;
        int y = py + 54;
        for (int i = 0; i < picked.size(); i++) {
            String key = picked.get(i);
            Entry e = entries.stream().filter(en -> en.key().equals(key)).findFirst().orElse(null);
            if (e == null) continue;
            g.fill(rx + 2, y, rx + 132, y + 20, 0x40000000);
            g.renderItem(e.icon(), rx + 4, y + 2);
            String name = (i + 1) + ". " + Labels.speciesName(e.reg().snapshot().profile().species()) + (i == 0 ? " (lead)" : "");
            Ui.clipped(g, font, name, rx + 24, y + 3, 106, Ui.TEXT);
            g.drawString(font, "Lv. " + e.reg().snapshot().profile().level(), rx + 24, y + 12, Ui.MUTED, false);
            y += 22;
        }
        if (picked.isEmpty()) {
            g.drawString(font, "Click Pokémon to add", rx + 4, y + 2, Ui.MUTED, false);
            g.drawString(font, "them in order.", rx + 4, y + 12, Ui.MUTED, false);
        }

        int sy = py + ph - 66;
        if (locked) {
            g.drawString(font, "Waiting for " + opponent + "…", rx, sy, Ui.GOOD, false);
        } else if (!problems.isEmpty()) {
            Ui.clipped(g, font, problems.get(0), rx, sy, 134, Ui.BAD);
            if (problems.size() > 1) Ui.clipped(g, font, problems.get(1), rx, sy - 10, 134, Ui.BAD);
        } else {
            String size = picked.size() < minTeam ? "Pick at least " + minTeam : picked.size() + " / " + maxTeam + " picked";
            g.drawString(font, size, rx, sy, Ui.MUTED, false);
        }
        if (tooltip != null) g.renderComponentTooltip(font, tooltip, mx, my);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        if (locked) return false;
        int cols = cols(), rows = visibleRows();
        for (int i = scroll * cols; i < Math.min(entries.size(), (scroll + rows) * cols); i++) {
            int x = px + 14 + (i % cols) * PITCH, y = py + 54 + (i / cols - scroll) * PITCH;
            if (!Ui.inside(mx, my, x, y, BOX, BOX)) continue;
            Entry e = entries.get(i);
            if (!e.ok()) return true;
            if (!picked.remove(e.key()) && picked.size() < maxTeam) picked.add(e.key());
            problems = List.of();
            rebuildWidgets();
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        scroll = Math.max(0, scroll + (dy > 0 ? -1 : 1));
        return true;
    }
}

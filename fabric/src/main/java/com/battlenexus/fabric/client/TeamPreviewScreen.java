package com.battlenexus.fabric.client;

import com.battlenexus.fabric.client.ui.Skin;
import com.battlenexus.fabric.client.ui.Ui;
import com.battlenexus.fabric.menu.Labels;
import com.battlenexus.fabric.net.NexusPayloads;
import com.cobblemon.mod.common.item.PokemonItem;
import com.cobblemon.mod.common.pokemon.Species;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;

/**
 * Team preview before an online battle, as in competitive play: both teams on show (theirs as species, level,
 * gender and shininess only), and you pick your lead (singles) or the four you bring and their order (doubles,
 * the first two lead). Your pick is sent committed: the other player can't see it until both have picked.
 */
public final class TeamPreviewScreen extends Screen {
    private static final int D_W = 1280, D_H = 720;
    private static TeamPreviewScreen open;

    private final JsonObject data;
    private final List<Integer> picked = new ArrayList<>();
    private final long deadline;
    private final int pick;
    private final boolean singles;
    private boolean locked;
    private int px, py, pw, ph;

    private TeamPreviewScreen(JsonObject data) {
        super(Component.literal("Team preview"));
        this.data = data;
        this.pick = data.get("pick").getAsInt();
        this.singles = pick == data.getAsJsonArray("mine").size() && !data.get("format").getAsString().startsWith("Doubles");
        this.deadline = System.currentTimeMillis() + data.get("seconds").getAsInt() * 1000L;
    }

    /** From the server: "pick" opens the screen, "wait" shows the pick is locked, "close" closes it. */
    public static void handle(String json) {
        Minecraft mc = Minecraft.getInstance();
        JsonObject o;
        try {
            o = JsonParser.parseString(json).getAsJsonObject();
        } catch (RuntimeException e) {
            return;
        }
        switch (o.get("phase").getAsString()) {
            case "pick" -> {
                open = new TeamPreviewScreen(o);
                mc.setScreen(open);
            }
            case "wait" -> {
                if (open != null) open.locked = true;
            }
            case "close" -> {
                if (open != null && mc.screen == open) mc.setScreen(null);
                open = null;
            }
            default -> { }
        }
    }

    /** Reopens the preview if the player closed it while still picking (key N, or after Esc). */
    public static boolean reopen() {
        if (open == null) return false;
        Minecraft.getInstance().setScreen(open);
        return true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false; // the clock keeps running; picking is the way out
    }

    private int mx(int x) { return px + Math.round(x * pw / (float) D_W); }

    private int my(int y) { return py + Math.round(y * ph / (float) D_H); }

    private float sc(int size) { return Skin.crisp(Math.max(0.5f, size * ph / (float) D_H / 7f)); }

    private void text(GuiGraphics g, String s, int x, int y, int size, int color) {
        Skin.text(g, font, s, mx(x), my(y), color, sc(size), false);
    }

    private int dw(String s, int size) { return Math.round(font.width(s) * sc(size) * D_W / (float) pw); }

    private String fit(String s, int size, int maxW) {
        return Ui.clip(font, s, Math.max(4, (int) (maxW * pw / (float) D_W / sc(size))));
    }

    @Override
    protected void init() {
        pw = width - 8;
        ph = Math.round(pw * D_H / (float) D_W);
        if (ph > height - 8) {
            ph = height - 8;
            pw = Math.round(ph * D_W / (float) D_H);
        }
        px = (width - pw) / 2;
        py = (height - ph) / 2;
        boolean ready = picked.size() == (singles ? 1 : pick);
        String label = locked ? "Waiting for " + data.get("theirName").getAsString() + "…" : singles ? "Lock in lead" : "Lock in " + pick;
        var b = addRenderableWidget(new NexusScreen.Btn(mx(912), my(612), mx(1252) - mx(912), my(676) - my(612), label,
                NexusScreen.Kind.PRIMARY, sc(18), this::lockIn));
        b.sub = locked ? "Your pick is hidden until both are in" : singles ? "Click the Pokémon you send out first" : "Click four, in order: the first two lead";
        b.enabled(ready && !locked);
        if (!locked && !picked.isEmpty()) {
            addRenderableWidget(new NexusScreen.Btn(mx(780), my(624), mx(900) - mx(780), my(664) - my(624), "Clear",
                    NexusScreen.Kind.GHOST, sc(12), () -> {
                        picked.clear();
                        rebuildWidgets();
                    }));
        }
    }

    private void lockIn() {
        if (locked) return;
        List<Integer> order = new ArrayList<>(picked);
        if (singles) {
            for (int i = 0; i < data.getAsJsonArray("mine").size(); i++) if (!order.contains(i)) order.add(i);
        }
        if (order.size() != pick) return;
        StringBuilder sb = new StringBuilder();
        for (int i : order) sb.append(sb.length() > 0 ? "," : "").append(i);
        if (ClientPlayNetworking.canSend(NexusPayloads.TeamPreviewPick.TYPE)) ClientPlayNetworking.send(new NexusPayloads.TeamPreviewPick(sb.toString()));
        locked = true;
        rebuildWidgets();
    }

    @Override
    public void tick() {
        if (!locked && System.currentTimeMillis() > deadline + 2000) {
            locked = true; // the server picks the built order now
            rebuildWidgets();
        }
    }

    // ---- layout: your six cards on the left (2 x 3), their six on the right ----

    private int[] mineBox(int i) {
        int x0 = 28 + (i % 3) * 196, y0 = 132 + (i / 3) * 222;
        return new int[]{x0, y0, x0 + 184, y0 + 210};
    }

    private int[] theirBox(int i) {
        int x0 = 652 + (i % 3) * 204, y0 = 132 + (i / 3) * 222;
        return new int[]{x0, y0, x0 + 192, y0 + 210};
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float pt) {
        super.renderBackground(g, mouseX, mouseY, pt);
        g.fill(px, py, px + pw, py + ph, NexusScreen.BG);
        Skin.outline(g, px - 1, py - 1, pw + 2, ph + 2, NexusScreen.LINE);
        g.fill(px, my(64), px + pw, my(64) + 1, NexusScreen.LINE);
        text(g, "Team preview", 28, 25, 16, NexusScreen.TX);
        String vs = "vs " + data.get("theirName").getAsString() + "  ·  " + data.get("format").getAsString();
        text(g, vs, 28 + dw("Team preview", 16) + 24, 29, 11, NexusScreen.MU);
        long left = Math.max(0, (deadline - System.currentTimeMillis() + 999) / 1000);
        String clock = left / 60 + ":" + String.format("%02d", left % 60);
        text(g, clock, 1252 - dw(clock, 18), 22, 18, left <= 15 && !locked ? NexusScreen.RED : NexusScreen.TX);

        text(g, "YOUR TEAM", 28, 104, 10, NexusScreen.MU);
        text(g, "THEIR TEAM · items, moves and abilities hidden", 652, 104, 10, NexusScreen.MU);
        JsonArray mine = data.getAsJsonArray("mine"), theirs = data.getAsJsonArray("theirs");
        for (int i = 0; i < mine.size(); i++) {
            JsonObject m = mine.get(i).getAsJsonObject();
            int[] b = mineBox(i);
            int at = picked.indexOf(i);
            boolean hover = !locked && Ui.inside(mouseX, mouseY, mx(b[0]), my(b[1]), mx(b[2]) - mx(b[0]), my(b[3]) - my(b[1]));
            Skin.rounded(g, mx(b[0]), my(b[1]), mx(b[2]) - mx(b[0]), my(b[3]) - my(b[1]), hover ? 0xFF262B34 : NexusScreen.P1,
                    at >= 0 ? NexusScreen.RED : NexusScreen.LINE, null);
            if (at >= 0) Skin.outline(g, mx(b[0]) + 1, my(b[1]) + 1, mx(b[2]) - mx(b[0]) - 2, my(b[3]) - my(b[1]) - 2, NexusScreen.RED);
            if (at >= 0) {
                String tag = singles ? "LEAD" : (at < 2 ? "LEAD " : "BACK ") + (at + 1);
                int tw = dw(tag, 10) + 14;
                Skin.rounded(g, mx(b[2] - 10 - tw), my(b[1] + 10), mx(b[2] - 10) - mx(b[2] - 10 - tw), my(b[1] + 30) - my(b[1] + 10),
                        NexusScreen.RED, NexusScreen.RED, null);
                text(g, tag, b[2] - 3 - tw, b[1] + 16, 10, 0xFFFFFFFF);
            }
            icon(g, m, (b[0] + b[2]) / 2, b[1] + 58, 76);
            text(g, fit(m.get("name").getAsString(), 13, 160), b[0] + 12, b[1] + 104, 13, NexusScreen.TX);
            text(g, fit("Lv " + m.get("level").getAsInt() + gender(m) + (m.get("item").getAsString().isEmpty() ? "" : " · " + m.get("item").getAsString()), 9, 160),
                    b[0] + 12, b[1] + 124, 9, NexusScreen.MU);
            JsonArray mv = m.getAsJsonArray("moves");
            for (int k = 0; k < Math.min(4, mv.size()); k++) {
                text(g, fit(mv.get(k).getAsString(), 9, 160), b[0] + 12, b[1] + 142 + k * 15, 9, NexusScreen.TX);
            }
        }
        for (int i = 0; i < theirs.size(); i++) {
            JsonObject t = theirs.get(i).getAsJsonObject();
            int[] b = theirBox(i);
            Skin.rounded(g, mx(b[0]), my(b[1]), mx(b[2]) - mx(b[0]), my(b[3]) - my(b[1]), NexusScreen.P1, NexusScreen.LINE, null);
            icon(g, t, (b[0] + b[2]) / 2, b[1] + 78, 100);
            String name = Labels.speciesName(t.get("species").getAsString());
            text(g, fit(name, 13, 170), b[0] + 12, b[1] + 150, 13, NexusScreen.TX);
            text(g, "Lv " + t.get("level").getAsInt() + gender(t) + (t.get("shiny").getAsBoolean() ? " · shiny" : ""), b[0] + 12, b[1] + 172, 9, NexusScreen.MU);
        }
        String hint = locked ? "Locked in. The battle starts when both players have picked." : singles
                ? "Pick the Pokémon you send out first. The rest follow in your team's order."
                : "Doubles: bring four. Pick them in order: the first two lead, the other two wait in the back.";
        text(g, hint, 28, 624, 10, NexusScreen.MU);
        text(g, "Time up = your team goes in its built order.", 28, 644, 9, NexusScreen.MU);
    }

    private static String gender(JsonObject m) {
        return switch (m.get("gender").getAsString()) {
            case "MALE" -> " · ♂";
            case "FEMALE" -> " · ♀";
            default -> "";
        };
    }

    private void icon(GuiGraphics g, JsonObject m, int cxDesign, int cyDesign, int sizeDesign) {
        ItemStack stack;
        Species sp = Labels.species(m.get("species").getAsString());
        if (sp == null) {
            stack = new ItemStack(Items.PAPER);
        } else {
            List<String> aspects = new ArrayList<>();
            for (JsonElement e : m.getAsJsonArray("aspects")) aspects.add(e.getAsString());
            stack = PokemonItem.from(sp, aspects.toArray(String[]::new), 1);
        }
        int size = my(sizeDesign) - my(0);
        float s = size / 16f;
        g.pose().pushPose();
        g.pose().translate(mx(cxDesign) - size / 2f, my(cyDesign) - size / 2f, 0);
        g.pose().scale(s, s, 1f);
        g.renderItem(stack, 0, 0);
        g.pose().popPose();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (locked) return false;
        JsonArray mine = data.getAsJsonArray("mine");
        for (int i = 0; i < mine.size(); i++) {
            int[] b = mineBox(i);
            if (!Ui.inside(mouseX, mouseY, mx(b[0]), my(b[1]), mx(b[2]) - mx(b[0]), my(b[3]) - my(b[1]))) continue;
            Integer slot = i;
            if (picked.contains(slot)) {
                picked.remove(slot);
            } else if (singles) {
                picked.clear();
                picked.add(slot);
            } else if (picked.size() < pick) {
                picked.add(slot);
            }
            rebuildWidgets();
            return true;
        }
        return false;
    }
}

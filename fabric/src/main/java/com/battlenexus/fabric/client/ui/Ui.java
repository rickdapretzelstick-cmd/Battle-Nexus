package com.battlenexus.fabric.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;

/** The Battle Nexus look: dark glass panels, teal accents, gold titles. */
public final class Ui {
    private Ui() {}

    public static final int PANEL = 0xF0121820;
    public static final int PANEL_EDGE = 0xFF2C3B4A;
    public static final int HEADER_TOP = 0xFF1C4466;
    public static final int HEADER_BOTTOM = 0xFF13263A;
    public static final int CARD = 0xC01A232E;
    public static final int CARD_EDGE = 0xFF263241;
    public static final int ACCENT = 0xFF3CC8C8;
    public static final int GOLD = 0xFFFFD166;
    public static final int TEXT = 0xFFE8EEF4;
    public static final int MUTED = 0xFF8A9AAB;
    public static final int GOOD = 0xFF5BD47A;
    public static final int BAD = 0xFFFF6B6B;
    public static final int WARN = 0xFFFFB347;

    public static void panel(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, PANEL_EDGE);
        g.fill(x, y, x + w, y + h, PANEL);
    }

    public static void header(GuiGraphics g, int x, int y, int w, int h) {
        g.fillGradient(x, y, x + w, y + h, HEADER_TOP, HEADER_BOTTOM);
        g.fill(x, y + h - 1, x + w, y + h, ACCENT);
    }

    /** A card (drawn, see {@link Skin}). */
    public static void card(GuiGraphics g, int x, int y, int w, int h) {
        Skin.card(g, x, y, w, h);
    }

    // ---- textures cut from the UI mockup (tools/ui/slice_mockup.py) ----

    private static final java.util.Map<String, int[]> SIZES = loadSizes();

    private static java.util.Map<String, int[]> loadSizes() {
        java.util.Map<String, int[]> m = new java.util.HashMap<>();
        try (var in = Ui.class.getResourceAsStream("/assets/battle_nexus/textures/gui/nexus/sizes.json")) {
            if (in == null) return m;
            var o = com.google.gson.JsonParser.parseString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            for (var e : o.entrySet()) {
                var a = e.getValue().getAsJsonArray();
                m.put(e.getKey(), new int[]{a.get(0).getAsInt(), a.get(1).getAsInt()});
            }
        } catch (Exception ignored) {
        }
        return m;
    }

    public static net.minecraft.resources.ResourceLocation tex(String name) {
        return net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("battle_nexus", "textures/gui/nexus/" + name + ".png");
    }

    public static int[] size(String name) {
        return SIZES.getOrDefault(name, new int[]{16, 16});
    }

    private static void begin() {
        com.mojang.blaze3d.systems.RenderSystem.enableBlend();
        com.mojang.blaze3d.systems.RenderSystem.defaultBlendFunc();
    }

    private static void end() {
        com.mojang.blaze3d.systems.RenderSystem.disableBlend();
    }

    /** The named piece over the box, drawn by {@link Skin} (the mockup textures are gone). */
    public static void sprite(GuiGraphics g, String name, int x, int y, int w, int h) {
        sprite(g, name, x, y, w, h, 1f, 1f, 1f);
    }

    private static void textureSprite(GuiGraphics g, String name, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0) return;
        int[] s = size(name);
        begin();
        g.blit(tex(name), x, y, w, h, 0, 0, s[0], s[1], s[0], s[1]);
        end();
    }

    /** {@link #sprite}; a tint below 1 means dimmed (offline) or, for a waiting step, failed. */
    public static void sprite(GuiGraphics g, String name, int x, int y, int w, int h, float r, float gr, float b) {
        if (w <= 0 || h <= 0) return;
        boolean dim = r < 1f || gr < 1f || b < 1f;
        switch (name) {
            case "slot" -> Skin.slot(g, x, y, w, h, true, false, false);
            case "field" -> Skin.well(g, x, y, w, h);
            case "icon_check" -> Skin.check(g, x, y, Math.min(w, h));
            case "icon_online" -> Skin.onlineDot(g, x, y, Math.min(w, h), !dim);
            case "icon_cycle" -> Skin.cycle(g, x, y, Math.max(1, Math.min(w, h) / 7), 0xFFFFFFFF);
            case "dot_done" -> Skin.step(g, x + w / 2, y + h / 2, Math.min(w, h), "done");
            case "dot_active" -> Skin.step(g, x + w / 2, y + h / 2, Math.min(w, h), "now");
            case "dot_pending" -> Skin.step(g, x + w / 2, y + h / 2, Math.min(w, h), dim ? "failed" : "waiting");
            case "badge_flagged" -> Skin.chip(g, Minecraft.getInstance().font, x, y, w, h, 0xFFB34A2A, "Flagged");
            default -> {
                g.setColor(r, gr, b, 1f);
                textureSprite(g, name, x, y, w, h);
                g.setColor(1f, 1f, 1f, 1f);
            }
        }
    }

    /** Stretched sideways only between the end caps ({@code cap} texture pixels each), as buttons are. */
    public static void slice3(GuiGraphics g, String name, int x, int y, int w, int h, int cap) {
        if (w <= 0 || h <= 0) return;
        int[] s = size(name);
        int c = Math.min(w / 2, Math.max(1, Math.round(cap * h / (float) s[1])));
        var id = tex(name);
        begin();
        g.blit(id, x, y, c, h, 0, 0, cap, s[1], s[0], s[1]);
        g.blit(id, x + c, y, w - 2 * c, h, cap, 0, s[0] - 2 * cap, s[1], s[0], s[1]);
        g.blit(id, x + w - c, y, c, h, s[0] - cap, 0, cap, s[1], s[0], s[1]);
        end();
    }

    /** Corners kept, edges and middle stretched: {@code border} texture pixels drawn {@code b} GUI pixels wide. */
    public static void slice9(GuiGraphics g, String name, int x, int y, int w, int h, int border, int b) {
        if (w <= 0 || h <= 0) return;
        int[] s = size(name);
        var id = tex(name);
        int mw = s[0] - 2 * border, mh = s[1] - 2 * border;
        begin();
        g.blit(id, x, y, b, b, 0, 0, border, border, s[0], s[1]);
        g.blit(id, x + b, y, w - 2 * b, b, border, 0, mw, border, s[0], s[1]);
        g.blit(id, x + w - b, y, b, b, s[0] - border, 0, border, border, s[0], s[1]);
        g.blit(id, x, y + b, b, h - 2 * b, 0, border, border, mh, s[0], s[1]);
        g.blit(id, x + b, y + b, w - 2 * b, h - 2 * b, border, border, mw, mh, s[0], s[1]);
        g.blit(id, x + w - b, y + b, b, h - 2 * b, s[0] - border, border, border, mh, s[0], s[1]);
        g.blit(id, x, y + h - b, b, b, 0, s[1] - border, border, border, s[0], s[1]);
        g.blit(id, x + b, y + h - b, w - 2 * b, b, border, s[1] - border, mw, border, s[0], s[1]);
        g.blit(id, x + w - b, y + h - b, b, b, s[0] - border, s[1] - border, border, border, s[0], s[1]);
        end();
    }

    /** Text at a scale, rounded down so it stays pixel-exact (see {@link Skin#crisp}). */
    public static void text(GuiGraphics g, Font font, String s, int x, int y, int color, float scale, boolean shadow) {
        Skin.text(g, font, s, x, y, color, scale, shadow);
    }

    /** The button texture from the mockup closest to a colour (buttons keep their colour, get the mockup's look). */
    static String skinFor(int argb) {
        String[][] skins = {
                {"button_teal", "1F7A86"}, {"button_green", "3F9A45"}, {"button_red", "A9302F"}, {"button_purple", "6443A9"},
                {"pill_blue", "2B85B8"}, {"pill_orange", "D9772A"}, {"pill_magenta", "B3285A"}, {"pill_green", "3F9A45"}};
        int r = (argb >> 16) & 0xFF, gr = (argb >> 8) & 0xFF, b = argb & 0xFF;
        String best = null;
        int bestD = Integer.MAX_VALUE;
        for (String[] s : skins) {
            int c = Integer.parseInt(s[1], 16);
            int d = sq(((c >> 16) & 0xFF) - r) + sq(((c >> 8) & 0xFF) - gr) + sq((c & 0xFF) - b);
            if (d < bestD) {
                bestD = d;
                best = s[0];
            }
        }
        return bestD < 9000 ? best : null;
    }

    private static int sq(int v) { return v * v; }

    public static void cardTitle(GuiGraphics g, Font font, String title, int x, int y) {
        g.drawString(font, title.toUpperCase(), x, y, ACCENT, false);
    }

    private static final java.util.Map<String, net.minecraft.world.item.ItemStack> ITEM_ICONS = new java.util.HashMap<>();

    /** A vanilla item as an icon ("minecraft:diamond"). */
    public static net.minecraft.world.item.ItemStack item(String id) {
        return ITEM_ICONS.computeIfAbsent(id, k -> new net.minecraft.world.item.ItemStack(
                net.minecraft.core.registries.BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(k))));
    }

    /** Text colour for a rank tier (backend tier name). */
    public static int tierColor(String tier) {
        return switch (tier) {
            case "WOOD" -> 0xFFB08A55;
            case "STONE" -> 0xFF9AA0A6;
            case "COPPER" -> 0xFFE07B4F;
            case "IRON" -> 0xFFD8D8D8;
            case "GOLD" -> 0xFFF2C84B;
            case "EMERALD" -> 0xFF41D97A;
            case "DIAMOND" -> 0xFF5DE3E0;
            case "NETHERITE" -> 0xFF9C7FA8;
            default -> MUTED;
        };
    }

    /**
     * Draws a rank (backend rank JSON): its material icon at {@code scale} (1 = 16 px), then the label
     * unless {@code iconOnly}. Returns the width drawn.
     */
    public static int rank(GuiGraphics g, Font font, com.google.gson.JsonObject rank, int x, int y, float scale, boolean iconOnly) {
        if (rank == null) return 0;
        int size = Math.round(16 * scale);
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        g.pose().scale(scale, scale, 1f);
        g.renderItem(item(rank.get("icon").getAsString()), 0, 0);
        g.pose().popPose();
        if (iconOnly) return size;
        String label = rank.get("label").getAsString();
        if (rank.has("placementLeft")) label = label + " (" + rank.get("placementLeft").getAsInt() + " to place)";
        g.drawString(font, label, x + size + 3, y + (size - 8) / 2, tierColor(rank.get("tier").getAsString()), false);
        int w = size + 3 + font.width(label);
        int stars = rank.has("netherStars") ? rank.get("netherStars").getAsInt() : 0;
        if (stars > 0) {
            int sx = x + w + 4;
            g.pose().pushPose();
            g.pose().translate(sx, y, 0);
            g.pose().scale(scale, scale, 1f);
            g.renderItem(item(com.battlenexus.core.rating.RankTiers.NETHER_STAR_ICON), 0, 0);
            g.pose().popPose();
            w += 4 + size;
            if (stars > 1) {
                g.drawString(font, "×" + stars, x + w + 1, y + (size - 8) / 2, GOLD, false);
                w += 1 + font.width("×" + stars);
            }
        }
        return w;
    }

    /** Draws {@code text} cut to {@code maxWidth} with an ellipsis. */
    public static void clipped(GuiGraphics g, Font font, String text, int x, int y, int maxWidth, int color) {
        g.drawString(font, clip(font, text, maxWidth), x, y, color, false);
    }

    public static String clip(Font font, String text, int maxWidth) {
        if (font.width(text) <= maxWidth) return text;
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("…"))) + "…";
    }

    public static boolean inside(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && my >= y && mx < x + w && my < y + h;
    }

    /** A button drawn with a texture from the mockup (or the closest one to its colour). */
    public static class FlatButton extends AbstractButton {
        private final Runnable action;
        private int color;
        private boolean selected;
        private Integer idle;
        private String skin, skinOn, icon;
        private int cap = 12;
        private boolean bakedLabel;
        private float labelScale = 1f;
        private float tint = 1f;

        public FlatButton(int x, int y, int w, int h, String label, int color, Runnable action) {
            super(x, y, w, h, Component.literal(label));
            this.color = color;
            this.action = action;
        }

        public FlatButton selected(boolean s) {
            this.selected = s;
            return this;
        }

        /** Use this colour (not a darkened {@code color}) when not selected: for buttons drawn at full colour. */
        public FlatButton idle(int c) {
            this.idle = c;
            return this;
        }

        public FlatButton enabled(boolean e) {
            this.active = e;
            return this;
        }

        /** Draw this texture (end caps of {@code cap} texture pixels). */
        public FlatButton skin(String texture, int cap) {
            this.skin = texture;
            this.cap = cap;
            return this;
        }

        /** Textures with the label already in them (the tabs): off and on. */
        public FlatButton baked(String off, String on) {
            this.skin = off;
            this.skinOn = on;
            this.bakedLabel = true;
            this.cap = 14;
            return this;
        }

        public FlatButton labelScale(float s) {
            this.labelScale = s;
            return this;
        }

        /** A white icon from the mockup after the label (the cycle arrow). */
        public FlatButton icon(String texture) {
            this.icon = texture;
            return this;
        }

        /** Darker (a "stop" look on the same texture). */
        public FlatButton tint(float t) {
            this.tint = t;
            return this;
        }

        @Override
        public void onPress() {
            action.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX(), y = getY(), w = getWidth(), h = getHeight();
            Font f = Minecraft.getInstance().font;
            if (bakedLabel) { // a tab
                Skin.tab(g, f, x, y, w, h, getMessage().getString(), selected, active && isHoveredOrFocused(), labelScale);
                return;
            }
            String named = skin != null ? skin : skinFor(idle != null ? idle : color);
            if (named != null) {
                int c = Skin.colorOf(named);
                if (tint < 1f) c = Skin.shade(c, tint);
                Skin.button(g, f, x, y, w, h, c, getMessage().getString(), labelScale, active, active && isHoveredOrFocused(),
                        selected, icon == null ? null : "cycle");
                return;
            }
            String tex = null;
            if (tex != null) {
                float k = !active ? 0.45f : tint;
                g.setColor(k, k, k, 1f);
                slice3(g, tex, x, y, w, h, cap);
                g.setColor(1f, 1f, 1f, 1f);
                if (active && isHoveredOrFocused()) g.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0x22FFFFFF);
                if (selected && skinOn == null) {
                    g.fill(x, y, x + w, y + 1, 0xFFFFFFFF);
                    g.fill(x, y + h - 1, x + w, y + h, 0xFFFFFFFF);
                    g.fill(x, y, x + 1, y + h, 0xFFFFFFFF);
                    g.fill(x + w - 1, y, x + w, y + h, 0xFFFFFFFF);
                }
                if (bakedLabel) return;
                Font font = Minecraft.getInstance().font;
                String label = getMessage().getString();
                int iconW = icon == null ? 0 : Math.round(9 * labelScale);
                int gap = icon == null ? 0 : Math.round(4 * labelScale);
                label = Ui.clip(font, label, (int) ((w - 6 - iconW - gap) / labelScale));
                int tw = Math.round(font.width(label) * labelScale) + gap + iconW;
                int tx = x + (w - tw) / 2, ty = y + Math.round((h - 8 * labelScale) / 2f);
                int tc = active ? 0xFFFFFFFF : 0xFFB8BEC6;
                text(g, font, label, tx, ty, tc, labelScale, true);
                if (icon != null) sprite(g, icon, tx + tw - iconW, ty - Math.round(0.5f * labelScale), iconW, iconW);
                return;
            }
            int base = !active ? 0xFF2A323C : selected ? color : idle != null ? idle : darken(color, 0.55f);
            if (active && isHoveredOrFocused()) base = selected || idle != null ? brighten(base) : darken(color, 0.75f);
            g.fill(x, y, x + w, y + h, 0xFF0B1016);
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1, base);
            if (selected) g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, 0xFFFFFFFF);
            Font font = Minecraft.getInstance().font;
            int tc = active ? 0xFFFFFFFF : 0xFF6B7682;
            g.drawCenteredString(font, Ui.clip(font, getMessage().getString(), w - 4), x + w / 2, y + (h - 8) / 2, tc);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput out) {
            defaultButtonNarrationText(out);
        }
    }

    static int darken(int argb, float f) {
        int r = (int) (((argb >> 16) & 0xFF) * f), gr = (int) (((argb >> 8) & 0xFF) * f), b = (int) ((argb & 0xFF) * f);
        return 0xFF000000 | (r << 16) | (gr << 8) | b;
    }

    static int brighten(int argb) {
        int r = Math.min(255, ((argb >> 16) & 0xFF) + 30), gr = Math.min(255, ((argb >> 8) & 0xFF) + 30), b = Math.min(255, (argb & 0xFF) + 30);
        return 0xFF000000 | (r << 16) | (gr << 8) | b;
    }
}

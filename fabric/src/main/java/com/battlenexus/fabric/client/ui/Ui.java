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

    public static void card(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, CARD_EDGE);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, CARD);
    }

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

    /** A flat button in the Battle Nexus colours. */
    public static class FlatButton extends AbstractButton {
        private final Runnable action;
        private int color;
        private boolean selected;
        private Integer idle;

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

        @Override
        public void onPress() {
            action.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x = getX(), y = getY(), w = getWidth(), h = getHeight();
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

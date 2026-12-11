package com.battlenexus.fabric.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/**
 * The "Crisp Nexus" look (docs/ui/REDESIGN.md): everything drawn from rectangles on whole GUI pixels, so it is
 * sharp at every GUI scale, and text scaled only so a font pixel is a whole number of screen pixels.
 * tools/ui/preview_v3.py draws the same pieces offline.
 */
public final class Skin {
    private Skin() {}

    // ---- palette
    public static final int FRAME = 0xFF14181E, FRAME_EDGE = 0xFF07090C, FRAME_RIM = 0xFF2C3540, HEAD_TOP = 0xFF1C232D;
    public static final int CARD = 0xFF1B222B, CARD_EDGE = 0xFF0B0E12, CARD_RIM = 0xFF2A3440;
    public static final int WELL = 0xFF0F1318, WELL_DARK = 0xFF080A0D, WELL_LIGHT = 0xFF2A323C;
    public static final int TEXT = 0xFFEEF2F6, MUTED = 0xFF97A3B0, FAINT = 0xFF5E6873, RULE = 0xFF2A323C, ZEBRA = 0xFF1F2731;
    public static final int TEAL = 0xFF2BB3BF, TEAL_DARK = 0xFF17606A, GOLD = 0xFFF2C14E;
    public static final int GREEN = 0xFF3FA557, RED = 0xFFC2403D, PURPLE = 0xFF6C4CC2, BLUE = 0xFF2E86C1, ORANGE = 0xFFD9772A, MAGENTA = 0xFFB3285A;
    public static final int DISABLED = 0xFF262D36, DISABLED_TEXT = 0xFF5E6873, LINK = 0xFF5FB7F0;
    public static final int SILVER = 0xFFC9D1D9, BRONZE = 0xFFD08A4E;

    /** Button colour for a mockup texture name (the screen still names them that way). */
    public static int colorOf(String skin) {
        if (skin == null) return TEAL;
        if (skin.contains("green")) return GREEN;
        if (skin.contains("red")) return RED;
        if (skin.contains("purple")) return PURPLE;
        if (skin.contains("blue")) return BLUE;
        if (skin.contains("orange")) return ORANGE;
        if (skin.contains("magenta")) return MAGENTA;
        return TEAL;
    }

    // ---- text

    private static double guiScale() {
        return Minecraft.getInstance().getWindow().getGuiScale();
    }

    /** The largest scale not above {@code scale} where one font pixel is a whole number of screen pixels. */
    public static float crisp(float scale) {
        double gs = guiScale();
        return (float) (Math.max(1, Math.floor(scale * gs + 1e-3)) / gs);
    }

    /** {@link #crisp}, stepped down until {@code s} fits in {@code maxWidth} (never below one screen pixel per font pixel). */
    public static float fit(Font font, String s, float scale, int maxWidth) {
        double gs = guiScale();
        int k = (int) Math.max(1, Math.floor(scale * gs + 1e-3));
        while (k > 1 && font.width(s) * k / gs > maxWidth) k--;
        return (float) (k / gs);
    }

    public static void text(GuiGraphics g, Font font, String s, int x, int y, int color, float scale, boolean shadow) {
        float k = crisp(scale);
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        g.pose().scale(k, k, 1f);
        g.drawString(font, s, 0, 0, color, shadow);
        g.pose().popPose();
    }

    // ---- colour helpers

    public static int shade(int c, float f) {
        int r = Math.min(255, (int) (((c >> 16) & 255) * f)), gr = Math.min(255, (int) (((c >> 8) & 255) * f)), b = Math.min(255, (int) ((c & 255) * f));
        return 0xFF000000 | (r << 16) | (gr << 8) | b;
    }

    public static int lift(int c, int add) {
        int r = Math.min(255, ((c >> 16) & 255) + add), gr = Math.min(255, ((c >> 8) & 255) + add), b = Math.min(255, (c & 255) + add);
        return 0xFF000000 | (r << 16) | (gr << 8) | b;
    }

    // ---- boxes

    public static void outline(GuiGraphics g, int x, int y, int w, int h, int c) {
        g.fill(x, y, x + w, y + 1, c);
        g.fill(x, y + h - 1, x + w, y + h, c);
        g.fill(x, y, x + 1, y + h, c);
        g.fill(x + w - 1, y, x + w, y + h, c);
    }

    /** A box with a 1 px outline, corners cut by a pixel, and an optional light top rim. */
    public static void rounded(GuiGraphics g, int x, int y, int w, int h, int body, int edge, Integer rim) {
        if (w < 3 || h < 3) {
            g.fill(x, y, x + w, y + h, body);
            return;
        }
        g.fill(x + 1, y, x + w - 1, y + 1, edge);
        g.fill(x + 1, y + h - 1, x + w - 1, y + h, edge);
        g.fill(x, y + 1, x + 1, y + h - 1, edge);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, edge);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, body);
        if (rim != null) g.fill(x + 2, y + 1, x + w - 2, y + 2, rim);
    }

    public static void card(GuiGraphics g, int x, int y, int w, int h) {
        rounded(g, x, y, w, h, CARD, CARD_EDGE, CARD_RIM);
    }

    /** Sunken: slots, fields, the status strip. */
    public static void well(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, WELL);
        g.fill(x, y, x + w, y + 1, WELL_DARK);
        g.fill(x, y, x + 1, y + h, WELL_DARK);
        g.fill(x, y + h - 1, x + w, y + h, WELL_LIGHT);
        g.fill(x + w - 1, y, x + w, y + h, WELL_LIGHT);
    }

    // ---- pixel art

    private static void art(GuiGraphics g, String[] rows, int x, int y, int px, char key, int color) {
        for (int j = 0; j < rows.length; j++) {
            String r = rows[j];
            for (int i = 0; i < r.length(); i++) {
                if (r.charAt(i) == key) g.fill(x + i * px, y + j * px, x + (i + 1) * px, y + (j + 1) * px, color);
            }
        }
    }

    private static final String[] POKEBALL = {
            "..XXXX..",
            ".XRRRRX.",
            "XRRRRRWX",
            "XXXWWXXX",
            "XWXWWXWX",
            "XWWXXWWX",
            ".XWWWWX.",
            "..XXXX.."};
    private static final String[] BALL_OUTLINE = {
            "..XXXX..",
            ".X....X.",
            "X......X",
            "XXX..XXX",
            "X..XX..X",
            "X......X",
            ".X....X.",
            "..XXXX.."};
    private static final String[] DOT = {
            "..XXXX..",
            ".XXXXXX.",
            "XXXXXXXX",
            "XXXXXXXX",
            "XXXXXXXX",
            "XXXXXXXX",
            ".XXXXXX.",
            "..XXXX.."};
    private static final String[] RING = {
            "..XXXX..",
            ".XXXXXX.",
            "XXX..XXX",
            "XX....XX",
            "XX....XX",
            "XXX..XXX",
            ".XXXXXX.",
            "..XXXX.."};
    private static final String[] TICK = {
            "........",
            "........",
            "......W.",
            ".....W..",
            ".W..W...",
            "..WW....",
            "........",
            "........"};
    private static final String[] CROSS = {
            "........",
            "........",
            "..W..W..",
            "...WW...",
            "...WW...",
            "..W..W..",
            "........",
            "........"};
    private static final String[] CHECK_BADGE = {
            ".GGGGG.",
            "GGGGGWG",
            "GGGGWGG",
            "GWGWGGG",
            "GGWGGGG",
            ".GGGGG."};
    private static final String[] CYCLE = {
            "..XXX.X",
            ".X...XX",
            "X...XXX",
            "X......",
            "X.....X",
            ".X...X.",
            "..XXX.."};

    private static final String[] STAR = {
            "...X...",
            "...X...",
            "XXXXXXX",
            ".XXXXX.",
            "..XXX..",
            ".XX.XX.",
            "X.....X"};

    /** A gold star about {@code size} pixels wide (the partner mark), with a dark outline. */
    public static void star(GuiGraphics g, int x, int y, int size) {
        int px = Math.max(1, size / 7);
        art(g, STAR, x + 1, y + 1, px, 'X', 0xFF3A2A06);
        art(g, STAR, x, y, px, 'X', GOLD);
    }

    /** The Poké Ball, 8 px drawn {@code px} pixels per art pixel. */
    public static void pokeball(GuiGraphics g, int x, int y, int px) {
        art(g, POKEBALL, x, y, px, 'X', 0xFF101215);
        art(g, POKEBALL, x, y, px, 'R', 0xFFE0353A);
        art(g, POKEBALL, x, y, px, 'W', 0xFFF2F4F6);
    }

    /** A green check badge about {@code size} pixels wide. */
    public static void check(GuiGraphics g, int x, int y, int size) {
        int px = Math.max(1, size / 7);
        art(g, CHECK_BADGE, x, y, px, 'G', GREEN);
        art(g, CHECK_BADGE, x, y, px, 'W', 0xFFFFFFFF);
    }

    public static void onlineDot(GuiGraphics g, int x, int y, int size, boolean on) {
        art(g, DOT, x, y, Math.max(1, size / 8), 'X', on ? GREEN : 0xFF3A424C);
    }

    public static void cycle(GuiGraphics g, int x, int y, int px, int color) {
        art(g, CYCLE, x, y, px, 'X', color);
    }

    /** A step of the match tracker centred on (cx, cy): "done", "now", "failed" or anything else for waiting. */
    public static void step(GuiGraphics g, int cx, int cy, int size, String kind) {
        int px = Math.max(1, size / 8), x = cx - 4 * px, y = cy - 4 * px;
        switch (kind) {
            case "done" -> {
                art(g, DOT, x, y, px, 'X', GREEN);
                art(g, TICK, x, y, px, 'W', 0xFFFFFFFF);
            }
            case "now" -> art(g, RING, x, y, px, 'X', TEAL);
            case "failed" -> {
                art(g, DOT, x, y, px, 'X', RED);
                art(g, CROSS, x, y, px, 'W', 0xFFFFFFFF);
            }
            default -> art(g, RING, x, y, px, 'X', 0xFF4A535E);
        }
    }

    // ---- composite pieces

    /** The window: outline, header band with the title, a teal line under the tabs. */
    public static void frame(GuiGraphics g, Font font, int x, int y, int w, int h, int headerH, int tabsBottom) {
        rounded(g, x, y, w, h, FRAME, FRAME_EDGE, FRAME_RIM);
        g.fillGradient(x + 1, y + 2, x + w - 1, y + headerH, HEAD_TOP, FRAME);
        g.fill(x + 1, tabsBottom, x + w - 1, tabsBottom + 1, TEAL_DARK);
        float ts = fit(font, "Battle Nexus", headerH / 12f, w / 2);
        int ballPx = Math.max(1, Math.round(ts));
        int ballY = y + (headerH - 8 * ballPx) / 2;
        pokeball(g, x + 8, ballY, ballPx);
        int tx = x + 8 + 8 * ballPx + 6, ty = y + Math.round((headerH - 7 * ts) / 2f);
        text(g, font, "Battle ", tx, ty, TEXT, ts, true);
        text(g, font, "Nexus", tx + Math.round(font.width("Battle ") * ts), ty, GOLD, ts, true);
    }

    public static void close(GuiGraphics g, int x, int y, int w, int h, boolean hover) {
        int s = Math.min(w, h), bx = x + (w - s) / 2, by = y + (h - s) / 2;
        rounded(g, bx, by, s, s, hover ? 0xFF8E2E2C : 0xFF2A313B, FRAME_EDGE, hover ? 0xFFB04440 : 0xFF3A434E);
        int n = Math.max(3, s - 8), ox = bx + (s - n) / 2, oy = by + (s - n) / 2;
        for (int i = 0; i < n; i++) {
            g.fill(ox + i, oy + i, ox + i + 1, oy + i + 1, TEXT);
            g.fill(ox + n - 1 - i, oy + i, ox + n - i, oy + i + 1, TEXT);
        }
    }

    public static void tab(GuiGraphics g, Font font, int x, int y, int w, int h, String label, boolean on, boolean hover, float scale) {
        int color;
        if (on) {
            y -= 1;
            h += 1;
            rounded(g, x, y, w, h, TEAL, FRAME_EDGE, lift(TEAL, 40));
            g.fill(x + 1, y + h - 2, x + w - 1, y + h, GOLD);
            color = 0xFFFFFFFF;
        } else {
            int body = hover ? lift(TEAL_DARK, 18) : TEAL_DARK;
            rounded(g, x, y, w, h, body, FRAME_EDGE, lift(body, 22));
            g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, shade(body, 0.7f));
            color = hover ? 0xFFD7E3E8 : 0xFFA9C3C8;
        }
        float s = fit(font, label, scale, w - 6);
        int tw = Math.round(font.width(label) * s);
        text(g, font, label, x + (w - tw) / 2, y + Math.round((h - 7 * s) / 2f) - 1, color, s, true);
    }

    /**
     * A button: colour body on a darker lip, light top edge, outline. Hover brightens; disabled is flat slate
     * with faint text. {@code icon} "cycle" puts the cycle arrow after the label.
     */
    public static void button(GuiGraphics g, Font font, int x, int y, int w, int h, int color, String label, float scale,
                              boolean enabled, boolean hover, boolean selected, String icon) {
        int tc;
        int lip = 0;
        if (!enabled) {
            rounded(g, x, y, w, h, DISABLED, FRAME_EDGE, null);
            tc = DISABLED_TEXT;
        } else {
            int body = hover ? lift(color, 16) : color;
            lip = h >= 14 ? 2 : 1;
            rounded(g, x, y, w, h, shade(body, 0.62f), FRAME_EDGE, null);
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1 - lip, body);
            g.fill(x + 2, y + 1, x + w - 2, y + 2, lift(body, 34));
            tc = 0xFFFFFFFF;
        }
        if (selected) outline(g, x, y, w, h, GOLD);
        if (label == null || label.isEmpty()) return;
        boolean cyc = "cycle".equals(icon);
        float s = fit(font, label, scale, w - 6 - (cyc ? Math.round(10 * scale) : 0));
        int px = Math.max(1, Math.round(s));
        int iw = cyc ? 7 * px + 3 * px : 0;
        int tw = Math.round(font.width(label) * s) + iw;
        int tx = x + (w - tw) / 2, ty = y + Math.round((h - lip - 7 * s) / 2f);
        text(g, font, label, tx, ty, tc, s, enabled);
        if (cyc) cycle(g, tx + tw - 7 * px, ty + Math.round((7 * s - 7 * px) / 2f), px, tc);
    }

    /** A slot: sunken, a faint Poké Ball when empty, teal rim on hover, gold rim and corner ticks when selected. */
    public static void slot(GuiGraphics g, int x, int y, int w, int h, boolean empty, boolean hover, boolean selected) {
        well(g, x, y, w, h);
        if (empty) {
            int px = Math.max(1, Math.min(w, h) / 24);
            art(g, BALL_OUTLINE, x + (w - 8 * px) / 2, y + (h - 8 * px) / 2, px, 'X', 0xFF1E252E);
        }
        if (hover) outline(g, x, y, w, h, TEAL);
        if (selected) {
            outline(g, x, y, w, h, GOLD);
            int t = Math.max(3, Math.min(w, h) / 6);
            g.fill(x, y, x + t, y + 2, GOLD);
            g.fill(x, y, x + 2, y + t, GOLD);
            g.fill(x + w - t, y, x + w, y + 2, GOLD);
            g.fill(x + w - 2, y, x + w, y + t, GOLD);
            g.fill(x, y + h - 2, x + t, y + h, GOLD);
            g.fill(x, y + h - t, x + 2, y + h, GOLD);
            g.fill(x + w - t, y + h - 2, x + w, y + h, GOLD);
            g.fill(x + w - 2, y + h - t, x + w, y + h, GOLD);
        }
    }

    /** A small coloured label chip ("Flagged"). */
    public static void chip(GuiGraphics g, Font font, int x, int y, int w, int h, int color, String s) {
        rounded(g, x, y, w, h, color, FRAME_EDGE, null);
        float k = fit(font, s, Math.max(0.5f, (h - 3) / 8f), w - 3);
        text(g, font, s, x + (w - Math.round(font.width(s) * k)) / 2, y + Math.round((h - 7 * k) / 2f), 0xFFFFFFFF, k, false);
    }
}

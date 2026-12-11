package com.battlenexus.fabric.client.stadium;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/**
 * Over the stadium show: letterbox bars and a small note on how to skip. No captions: the time jumps
 * are plain cuts.
 */
public final class StadiumHud {
    private StadiumHud() {}

    private static String skipKey = "";

    static void begin() { }

    /** The name of the bound skip key, or empty when it isn't bound. */
    public static void setSkipKey(String name) {
        skipKey = name == null ? "" : name;
    }

    public static void render(GuiGraphics g, float partial) {
        if (!StadiumClient.directing()) return;
        Minecraft mc = Minecraft.getInstance();
        Font font = mc.font;
        int w = g.guiWidth(), h = g.guiHeight();
        boolean running = StadiumClient.running();

        // Letterbox (eases away during the hand-off to the battle camera).
        double bar = running ? 1 : 0;
        int bh = (int) Math.round(h * 0.085 * bar);
        if (bh > 0) {
            g.fill(0, 0, w, bh, 0xFF000000);
            g.fill(0, h - bh, w, h, 0xFF000000);
        }
        if (!running) return;

        // How to skip, small, top right.
        String hint = skipKey.isEmpty() ? "/nexusskip to skip" : "[" + skipKey + "] skip";
        g.drawString(font, Component.literal(hint), w - font.width(hint) - 8, Math.max(4, bh / 2 - 4), 0xB0FFFFFF, false);
    }
}

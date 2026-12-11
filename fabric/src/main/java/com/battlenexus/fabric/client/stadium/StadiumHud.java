package com.battlenexus.fabric.client.stadium;

import com.battlenexus.fabric.arena.StadiumTimeline;
import com.battlenexus.fabric.arena.StadiumTimeline.Mode;
import com.battlenexus.fabric.arena.StadiumTimeline.Segment;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/**
 * Over the stadium show: letterbox bars, a dip to black at each time jump, the time-jump card
 * (day and stage, with a dry line of commentary), and how to skip.
 */
public final class StadiumHud {
    private StadiumHud() {}

    private static String skipKey = "";

    static void begin() { }

    /** The name of the bound skip key, or empty when it isn't bound. */
    public static void setSkipKey(String name) {
        skipKey = name == null ? "" : name;
    }

    private static String[] card(Segment s, int side) {
        return switch (s) {
            case ARRIVAL -> new String[]{"DAY 1", "The crew has arrived. So have the blueprints. Reading them is a separate matter."};
            case FOUNDATION -> new String[]{"DAY 3 · FOUNDATION", "Step one: make the ground flat. Step two: make it grass."};
            case STRUCTURE -> new String[]{"DAY 9 · WALLS & PILLARS", "Morale is high. Supplies are mostly where they should be."};
            case SEATING -> new String[]{"DAY 16 · SEATING", "Thousands of seats. The first complaint about legroom is already in."};
            case ROOF -> new String[]{"DAY 24 · ROOF, LIGHTS & SCREENS", "Somebody finally found the light switch."};
            case FINALE -> new String[]{"DAY 30 · FINAL INSPECTION", "The foreman checks the blueprints one last time."};
            case CROWD_FEW -> new String[]{"GATES OPEN", "The early birds find their seats."};
            case CROWD_MORE -> new String[]{"20 MINUTES TO BATTLE", "Snacks acquired. Opinions formed."};
            case CROWD_PACKED -> new String[]{"SOLD OUT", "Every seat taken."};
            case ENTRANCE -> new String[]{side == 0 ? "RED CORNER" : "TEAL CORNER", "Now entering the stadium..."};
        };
    }

    public static void render(GuiGraphics g, float partial) {
        if (!StadiumClient.directing()) return;
        Minecraft mc = Minecraft.getInstance();
        Font font = mc.font;
        int w = g.guiWidth(), h = g.guiHeight();
        double t = StadiumClient.t();
        Mode mode = StadiumClient.mode();
        boolean running = StadiumClient.running();

        // Letterbox (eases away during the hand-off to the battle camera).
        double bar = running ? 1 : 0;
        int bh = (int) Math.round(h * 0.085 * bar);
        if (bh > 0) {
            g.fill(0, 0, w, bh, 0xFF000000);
            g.fill(0, h - bh, w, h, 0xFF000000);
        }
        if (!running) return;

        Segment seg = StadiumClient.walkT() >= 0 ? Segment.ENTRANCE : StadiumTimeline.at(mode, t);
        double segStart = StadiumClient.walkT() >= 0 ? t - StadiumClient.walkT() : StadiumTimeline.start(mode, seg);
        double u = t - segStart;

        // Dip to black across each montage time jump: out over the last 0.3 s, in over the first 0.35 s.
        double dip = 0;
        if (seg != Segment.ENTRANCE || StadiumClient.walkT() < 0) {
            Segment next = nextOf(mode, seg);
            if (next != null) {
                double toNext = StadiumTimeline.start(mode, next) - t;
                if (toNext < 0.3) dip = Math.max(dip, 1 - toNext / 0.3);
            }
        }
        if (u < 0.35) dip = Math.max(dip, 1 - u / 0.35);
        if (mode == Mode.ENTRANCE && t < 0.35) dip = Math.max(dip, 1 - t / 0.35);
        if (dip > 0) g.fill(0, 0, w, h, ((int) (Math.min(1, dip) * 255) << 24));

        // The card: in for 0.3 s, held, out by 2.6 s.
        double a = u < 0.3 ? u / 0.3 : u < 2.3 ? 1 : Math.max(0, 1 - (u - 2.3) / 0.3);
        if (a > 0.02) {
            String[] c = card(seg, StadiumClient.side());
            int alpha = (int) (a * 255);
            int x = Math.max(12, w / 14), y = h - bh - 46;
            int tw = Math.max(font.width(c[0]) * 2, font.width(c[1])) + 20;
            g.fill(x - 8, y - 6, x - 8 + tw, y + 34, (int) (a * 150) << 24);
            g.fill(x - 8, y - 6, x - 5, y + 34, (alpha << 24) | (StadiumClient.side() == 0 ? 0xE0384A : 0x2BC4B5));
            g.pose().pushPose();
            g.pose().translate(x, y, 0);
            g.pose().scale(2f, 2f, 1f);
            g.drawString(font, c[0], 0, 0, (alpha << 24) | 0xFFFFFF, true);
            g.pose().popPose();
            g.drawString(font, c[1], x, y + 22, (alpha << 24) | 0xD8D8D8, true);
        }

        // How to skip, small, top right.
        String hint = skipKey.isEmpty() ? "/nexusskip to skip" : "[" + skipKey + "] skip";
        g.drawString(font, Component.literal(hint), w - font.width(hint) - 8, Math.max(4, bh / 2 - 4), 0xB0FFFFFF, false);
    }

    private static Segment nextOf(Mode mode, Segment s) {
        for (int i = s.ordinal() + 1; i < Segment.values().length; i++) {
            Segment n = Segment.values()[i];
            if (StadiumTimeline.start(mode, n) >= 0) return n;
        }
        return null;
    }
}

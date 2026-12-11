package com.battlenexus.fabric.client.cine;

import com.battlenexus.fabric.client.ui.Skin;
import com.cobblemon.mod.common.api.pokemon.PokemonSpecies;
import com.cobblemon.mod.common.client.gui.PokemonGuiUtilsKt;
import com.cobblemon.mod.common.client.gui.ProfileTransformType;
import com.cobblemon.mod.common.client.render.models.blockbench.FloatingState;
import com.cobblemon.mod.common.pokemon.RenderablePokemon;
import com.cobblemon.mod.common.pokemon.Species;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.HashSet;
import java.util.Set;

/**
 * The VS intro (docs/BATTLE_CINEMATICS.md, part 2): the screen splits along a slash, you on the left and your
 * opponent on the right, each with their partner Pokémon towering behind them, and VS slammed into the slash.
 * About 3.5 s, drawn over everything (the battle screen included).
 */
public final class VsIntro {
    private VsIntro() {}

    static final double LENGTH = 3.5;

    private record Side(String name, RenderablePokemon partner, String partnerName, FloatingState state, int entityId) { }

    private static Side me, them;
    private static String title = "";
    private static long startNanos = -1;

    /** From the server's BattleIntro message. */
    public static void start(String json) {
        if (!CineSettings.get().vsIntro) return;
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            me = side(o.getAsJsonObject("me"), Minecraft.getInstance().player == null ? -1 : Minecraft.getInstance().player.getId());
            JsonObject t = o.getAsJsonObject("them");
            them = side(t, t.has("entity") ? t.get("entity").getAsInt() : -1);
            title = o.has("title") ? o.get("title").getAsString() : "";
            startNanos = System.nanoTime();
        } catch (RuntimeException e) {
            startNanos = -1;
        }
    }

    private static Side side(JsonObject o, int entity) {
        String name = o.has("name") ? o.get("name").getAsString() : "?";
        RenderablePokemon partner = null;
        String partnerName = "";
        try {
            String pj = o.has("partner") ? o.get("partner").getAsString() : "";
            if (!pj.isEmpty()) {
                JsonObject p = JsonParser.parseString(pj).getAsJsonObject();
                Species sp = PokemonSpecies.getByIdentifier(ResourceLocation.parse(p.get("species").getAsString()));
                if (sp != null) {
                    Set<String> aspects = new HashSet<>();
                    if (p.has("aspects")) for (var a : p.getAsJsonArray("aspects")) aspects.add(a.getAsString());
                    partner = new RenderablePokemon(sp, aspects, net.minecraft.world.item.ItemStack.EMPTY);
                    partnerName = sp.getTranslatedName().getString();
                }
            }
        } catch (RuntimeException ignored) {
        }
        return new Side(name, partner, partnerName, new FloatingState(), entity);
    }

    public static boolean playing() {
        return startNanos >= 0 && elapsed() < LENGTH;
    }

    private static double elapsed() {
        return (System.nanoTime() - startNanos) / 1e9;
    }

    // ---------------------------------------------------------------- drawing

    private static final int MY_TOP = 0xFF1F8C96, MY_BOTTOM = 0xFF0E3F47, MY_LIGHT = 0xFF8FE6EE;
    private static final int TH_TOP = 0xFFB8323A, TH_BOTTOM = 0xFF4A1218, TH_LIGHT = 0xFFFFA3A8;

    /** Draws the intro if it is playing. Call last, over the HUD or the current screen. */
    public static void render(GuiGraphics g, float partialTick) {
        if (!playing()) return;
        double t = elapsed();
        Minecraft mc = Minecraft.getInstance();
        int w = g.guiWidth(), h = g.guiHeight();
        Font font = mc.font;

        // Overall fade-out at the end; a short shake when VS lands.
        float alpha = (float) (t < 3.2 ? 1 : 1 - (t - 3.2) / 0.3);
        double shake = t > 0.65 && t < 0.95 ? (1 - (t - 0.65) / 0.3) * 3.0 : 0;
        float sx = (float) (Math.sin(t * 90) * shake), sy = (float) (Math.cos(t * 77) * shake);

        g.pose().pushPose();
        g.pose().translate(0, 0, 400);

        // Dim the world.
        g.fill(0, 0, w, h, argb(alpha * 0.65f, 0));

        double in = easeOutBack(clamp01((t - 0.05) / 0.45));
        double drift = t > 0.65 ? (t - 0.65) * 1.2 : 0;
        float leftOff = (float) (-w * (1 - in) - drift) + sx, rightOff = (float) (w * (1 - in) + drift) + sx;

        float xTop = w * 0.58f, xBot = w * 0.42f;
        // Halves.
        quad(g, leftOff + 0, sy, leftOff + xTop, sy, leftOff + xBot, h + sy, leftOff + 0, h + sy, MY_TOP, MY_TOP, MY_BOTTOM, MY_BOTTOM, alpha);
        quad(g, rightOff + xTop, sy, rightOff + w, sy, rightOff + w, h + sy, rightOff + xBot, h + sy, TH_TOP, TH_TOP, TH_BOTTOM, TH_BOTTOM, alpha);
        speedLines(g, t, w, h, xTop, xBot, leftOff, rightOff, sy, alpha);

        // Partners and trainers, each cut at the slash (scissor on its own side).
        double rise = easeOutCubic(clamp01((t - 0.15) / 0.45));
        int cutL = (int) (Math.min(xTop, xBot) + leftOff), cutR = (int) (Math.max(xTop, xBot) + rightOff);
        g.enableScissor(0, 0, Math.max(0, Math.min(w, cutL + 6)), h);
        drawSide(g, me, true, w * 0.24f + leftOff, h, rise, partialTick, alpha);
        g.disableScissor();
        g.enableScissor(Math.max(0, Math.min(w, cutR - 6)), 0, w, h);
        drawSide(g, them, false, w * 0.76f + rightOff, h, rise, partialTick, alpha);
        g.disableScissor();
        g.flush();
        // Everything from here sits in front of the 3D models.
        g.pose().pushPose();
        g.pose().translate(0, 0, 900);

        // Names under each trainer.
        if (t > 0.7) {
            float na = (float) clamp01((t - 0.7) / 0.3) * alpha;
            nameplate(g, font, me, w * 0.29f + leftOff, h * 0.86f + sy, MY_LIGHT, na);
            nameplate(g, font, them, w * 0.71f + rightOff, h * 0.86f + sy, TH_LIGHT, na);
        }

        // The slash ignites at 0.55 s.
        if (t > 0.5) slash(g, t, w, h, xTop, xBot, sx, sy, alpha);

        // VS slams in at 0.65 s.
        if (t > 0.65) vs(g, font, t, w, h, sx, sy, alpha);

        if (!title.isEmpty() && t > 0.8) {
            float ta = (float) clamp01((t - 0.8) / 0.3) * alpha;
            float k = Skin.crisp(1f);
            int tw = Math.round(font.width(title) * k);
            g.drawString(font, title, (w - tw) / 2, Math.round(h * 0.06f), argb(ta, 0xFFFFFF), true);
        }

        // Exit: the slash flares into a white wipe.
        if (t > 2.9) {
            double f = (t - 2.9) / 0.6;
            float wa = (float) (Math.sin(Math.PI * clamp01(f)) * 0.85);
            g.fill(0, 0, w, h, argb(wa, 0xFFFFFF));
        }
        // Opening flash.
        if (t < 0.12) g.fill(0, 0, w, h, argb((float) (1 - t / 0.12) * 0.9f, 0xFFFFFF));
        g.flush();
        g.pose().popPose();
        g.pose().popPose();
    }

    private static void drawSide(GuiGraphics g, Side s, boolean left, float cx, int h, double rise, float pt, float alpha) {
        if (s == null || alpha < 0.05f) return;
        int w = g.guiWidth();
        float out = left ? -1 : 1; // toward this side's screen edge
        // Side by side, never on top of each other: the trainer toward the slash, the partner beside them
        // toward the edge, standing on the same line, a little bigger and a step back.
        float trainerX = cx - out * w * 0.05f;
        float partnerX = cx + out * w * 0.12f;
        g.flush(); // the halves and lines are down before any model
        if (s.partner() != null) {
            float ph = h * 0.50f;
            float scale = (float) ((0.85 + 0.15 * rise) * ph / 33f);
            float py = h * 0.24f - (float) ((1 - rise) * h * 0.05);
            g.pose().pushPose();
            // Well in front of the coloured halves (a big model is deep: at +100 its back half sank behind them
            // and came out black), but behind the trainer.
            g.pose().translate(partnerX, py, 250);
            g.pose().scale(scale, scale, scale);
            Quaternionf rot = new Quaternionf().rotationXYZ((float) Math.toRadians(13), (float) Math.toRadians(left ? 325 : 35), 0);
            try {
                PokemonGuiUtilsKt.drawProfilePokemon(s.partner(), g.pose(), rot, com.cobblemon.mod.common.entity.PoseType.PROFILE, s.state(), pt, 20f,
                        ProfileTransformType.SUMMARY, false, 1f, 1f, 1f, 1f, 0f, 0f, 15728880);
            } catch (RuntimeException ignored) {
                // A model that can't draw in a GUI just doesn't appear.
            }
            g.pose().popPose();
        }
        // Trainer: the real model (me, or their stand-in wearing their skin), lower third, facing the middle.
        Entity e = Minecraft.getInstance().level == null ? null : Minecraft.getInstance().level.getEntity(s.entityId());
        if (e instanceof LivingEntity le) {
            float th = h * 0.42f;
            float scale = th / Math.max(0.5f, le.getBbHeight());
            float ty = h * 0.80f;
            trainer(g, le, trainerX, ty, scale, left ? 155f : 205f);
        }
    }

    /** An entity drawn like the inventory preview, turned to {@code bodyYaw} (180 = facing the viewer). */
    private static void trainer(GuiGraphics g, LivingEntity e, float x, float y, float scale, float bodyYaw) {
        float yBody = e.yBodyRot, yRot = e.getYRot(), xRot = e.getXRot(), yHeadO = e.yHeadRotO, yHead = e.yHeadRot;
        e.yBodyRot = bodyYaw;
        e.setYRot(bodyYaw);
        e.setXRot(0);
        e.yHeadRot = bodyYaw;
        e.yHeadRotO = bodyYaw;
        try {
            Quaternionf pose = new Quaternionf().rotateZ((float) Math.PI);
            Quaternionf cam = new Quaternionf().rotateX((float) Math.toRadians(-6));
            pose.mul(cam);
            g.pose().pushPose();
            g.pose().translate(0, 0, 450);
            InventoryScreen.renderEntityInInventory(g, x, y, scale, new Vector3f(0, 0, 0), pose, cam, e);
            g.pose().popPose();
        } catch (RuntimeException ignored) {
        } finally {
            e.yBodyRot = yBody;
            e.setYRot(yRot);
            e.setXRot(xRot);
            e.yHeadRotO = yHeadO;
            e.yHeadRot = yHead;
        }
    }

    private static void nameplate(GuiGraphics g, Font font, Side s, float cx, float y, int light, float a) {
        if (s == null || a < 0.05f) return;
        float k = Skin.crisp(2f);
        int nw = Math.round(font.width(s.name()) * k);
        Skin.text(g, font, s.name(), Math.round(cx - nw / 2f), Math.round(y), argb(a, 0xFFFFFF), k, true);
        if (!s.partnerName().isEmpty()) {
            String p = "& " + s.partnerName();
            int pw = font.width(p);
            g.drawString(font, p, Math.round(cx - pw / 2f), Math.round(y + 8 * k + 3), argb(a, light & 0xFFFFFF), true);
        }
    }

    /** A jagged white-gold bolt along the slash with a glow; re-jitters every 0.08 s so it crackles. */
    private static void slash(GuiGraphics g, double t, int w, int h, float xTop, float xBot, float sx, float sy, float alpha) {
        double ignite = clamp01((t - 0.5) / 0.15);
        double flare = t > 2.9 ? 1 + 4 * clamp01((t - 2.9) / 0.4) : 1;
        int segs = 12;
        long seed = (long) (t / 0.08);
        float[] xs = new float[segs + 1], ys = new float[segs + 1];
        for (int i = 0; i <= segs; i++) {
            float f = i / (float) segs;
            float jitter = (i == 0 || i == segs) ? 0 : (float) ((hash(seed * 31 + i) - 0.5) * w * 0.035);
            ys[i] = h * f * (float) ignite + sy;
            xs[i] = xTop + (xBot - xTop) * f + jitter + sx;
        }
        int segsLit = (int) Math.ceil(segs * ignite);
        for (int pass = 0; pass < 3; pass++) {
            float width = (float) ((pass == 0 ? 9 : pass == 1 ? 4.5 : 1.8) * flare);
            int color = pass == 0 ? 0xF2C14E : pass == 1 ? 0xFFE9A8 : 0xFFFFFF;
            float a = alpha * (pass == 0 ? 0.35f : pass == 1 ? 0.8f : 1f);
            for (int i = 0; i < segsLit; i++) thickLine(g, xs[i], ys[i], xs[i + 1], ys[i + 1], width, color, a);
        }
        // Sparks thrown off the bolt.
        for (int i = 0; i < 18; i++) {
            double life = (t * 1.7 + hash(i * 7L)) % 1.0;
            int seg = (int) (hash(i * 13L) * segsLit);
            if (seg >= segsLit) continue;
            float bx = xs[seg], by = ys[seg];
            float dir = hash(i * 17L) > 0.5 ? 1 : -1;
            float px = bx + dir * (float) (life * w * 0.08), py = by + (float) ((hash(i * 19L) - 0.5) * 30 + life * 18);
            float a = alpha * (float) (1 - life);
            g.fill(Math.round(px), Math.round(py), Math.round(px) + 2, Math.round(py) + 1, argb(a, 0xFFE9A8));
        }
    }

    private static void vs(GuiGraphics g, Font font, double t, int w, int h, float sx, float sy, float alpha) {
        double land = easeOutExpo(clamp01((t - 0.65) / 0.25));
        double breathe = t > 0.9 ? 1 + 0.03 * Math.sin((t - 0.9) * 5) : 1;
        float base = h * 0.24f / 7f;
        float s = (float) ((3 - 2 * land) * base * breathe);
        float a = alpha * (float) clamp01((t - 0.65) / 0.08);
        float cx = w * 0.5f + sx, cy = h * 0.5f + sy;

        // Radial burst when it lands.
        double since = t - 0.82;
        if (since > 0 && since < 0.45) {
            float ba = (float) (1 - since / 0.45) * alpha;
            for (int i = 0; i < 16; i++) {
                double ang = i * Math.PI * 2 / 16 + 0.2;
                float r0 = (float) (h * 0.18 + since * h * 0.5), r1 = r0 + h * 0.12f;
                thickLine(g, cx + (float) Math.cos(ang) * r0, cy + (float) Math.sin(ang) * r0,
                        cx + (float) Math.cos(ang) * r1, cy + (float) Math.sin(ang) * r1, 2.5f, 0xFFE9A8, ba);
            }
        }

        String text = "VS";
        g.pose().pushPose();
        g.pose().translate(cx, cy, 50);
        g.pose().mulPose(new Quaternionf().rotateZ((float) Math.toRadians(-8)));
        g.pose().scale(s, s, 1);
        float tw = font.width(text) - 1;
        float ox = -tw / 2f, oy = -3.5f;
        int outline = argb(a, 0x1A0F02);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                if (dx == 0 && dy == 0) continue;
                g.pose().pushPose();
                g.pose().translate(ox + dx * 0.7f, oy + dy * 0.7f, 0);
                g.drawString(font, text, 0, 0, outline, false);
                g.pose().popPose();
            }
        }
        g.pose().pushPose();
        g.pose().translate(ox, oy, 1);
        g.drawString(font, text, 0, 0, argb(a, 0xF2C14E), false);
        g.pose().popPose();
        // A light top band on the letters: a little shine.
        g.pose().pushPose();
        g.pose().translate(ox, oy, 2);
        g.enableScissor(0, 0, g.guiWidth(), Math.round(cy - s * 1.2f));
        g.drawString(font, text, 0, 0, argb(a, 0xFFF1C2), false);
        g.disableScissor();
        g.pose().popPose();
        g.pose().popPose();
    }

    private static void speedLines(GuiGraphics g, double t, int w, int h, float xTop, float xBot, float lo, float ro, float sy, float alpha) {
        for (int i = 0; i < 26; i++) {
            boolean left = i % 2 == 0;
            float y = (float) (hash(i * 3L + 1) * h) + sy;
            float slashX = xTop + (xBot - xTop) * (y / h);
            float len = (float) (w * (0.06 + 0.12 * hash(i * 5L)));
            double speed = 0.6 + hash(i * 11L);
            double phase = (t * speed + hash(i * 23L)) % 1.0;
            float a = alpha * 0.28f;
            if (left) {
                float x1 = slashX - (float) (phase * slashX * 1.3);
                float x0 = Math.max(0, x1 - len);
                x1 = Math.min(x1, slashX - 4);
                if (x1 > x0) g.fill(Math.round(x0 + lo), Math.round(y), Math.round(x1 + lo), Math.round(y) + 1, argb(a, MY_LIGHT & 0xFFFFFF));
            } else {
                float x0 = slashX + (float) (phase * (w - slashX) * 1.3);
                float x1 = Math.min(w, x0 + len);
                x0 = Math.max(x0, slashX + 4);
                if (x1 > x0) g.fill(Math.round(x0 + ro), Math.round(y), Math.round(x1 + ro), Math.round(y) + 1, argb(a, TH_LIGHT & 0xFFFFFF));
            }
        }
    }

    // ---------------------------------------------------------------- primitives

    private static void quad(GuiGraphics g, float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
                             int c0, int c1, int c2, int c3, float alpha) {
        g.flush(); // fills queued before this stay underneath
        Matrix4f m = g.pose().last().pose();
        RenderSystem.disableCull();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        BufferBuilder b = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        // Counter-clockwise on screen (top-left, bottom-left, bottom-right, top-right) so the quad isn't culled.
        b.addVertex(m, x0, y0, 0).setColor(argb(alpha, c0 & 0xFFFFFF));
        b.addVertex(m, x3, y3, 0).setColor(argb(alpha, c3 & 0xFFFFFF));
        b.addVertex(m, x2, y2, 0).setColor(argb(alpha, c2 & 0xFFFFFF));
        b.addVertex(m, x1, y1, 0).setColor(argb(alpha, c1 & 0xFFFFFF));
        BufferUploader.drawWithShader(b.buildOrThrow());
        RenderSystem.disableBlend();
        RenderSystem.enableCull();
    }

    private static void thickLine(GuiGraphics g, float x0, float y0, float x1, float y1, float width, int rgb, float alpha) {
        float dx = x1 - x0, dy = y1 - y0;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 0.001f || alpha <= 0.01f) return;
        float nx = -dy / len * width / 2, ny = dx / len * width / 2;
        quad(g, x0 + nx, y0 + ny, x1 + nx, y1 + ny, x1 - nx, y1 - ny, x0 - nx, y0 - ny, rgb, rgb, rgb, rgb, alpha);
    }

    private static int argb(float a, int rgb) {
        int ai = Math.max(0, Math.min(255, Math.round(a * 255)));
        return (ai << 24) | (rgb & 0xFFFFFF);
    }

    private static double hash(long n) {
        n = (n ^ 0x9E3779B97F4A7C15L) * 0xBF58476D1CE4E5B9L;
        n = (n ^ (n >>> 27)) * 0x94D049BB133111EBL;
        n ^= n >>> 31;
        return (n >>> 11) / (double) (1L << 53);
    }

    private static double clamp01(double v) {
        return Math.max(0, Math.min(1, v));
    }

    private static double easeOutBack(double x) {
        double c1 = 1.70158, c3 = c1 + 1;
        return 1 + c3 * Math.pow(x - 1, 3) + c1 * Math.pow(x - 1, 2);
    }

    private static double easeOutCubic(double x) {
        return 1 - Math.pow(1 - x, 3);
    }

    private static double easeOutExpo(double x) {
        return x >= 1 ? 1 : 1 - Math.pow(2, -10 * x);
    }
}

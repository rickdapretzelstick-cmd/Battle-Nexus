package com.battlenexus.fabric.client.stadium;

import com.battlenexus.fabric.arena.ArenaManager;
import com.battlenexus.fabric.arena.StadiumTemplate;
import com.battlenexus.fabric.client.cine.CineSettings;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * The stadium's two giant screens show, live, exactly what the player's camera shows: each frame the
 * finished world image (before the hand and the HUD) is copied, scaled down and cropped to the screens'
 * shape, into a texture, and the next frame draws that texture over the screens' black faces, glowing.
 * Whatever is directing the camera (the stadium show, the battle camera, or the player's own view) is
 * what the screens show, with one frame of delay; when a screen is in its own shot it shows itself, again
 * and again, like a real stadium feed. Drawn only when the screens' blocks are there (not mid-construction).
 */
public final class JumboScreens {
    private JumboScreens() {}

    private static final ResourceLocation TEX = ResourceLocation.fromNamespaceAndPath("battle_nexus", "dynamic/jumbo_feed");
    private static final int TEX_W = 544, TEX_H = 288;
    private static final double ASPECT = (double) (StadiumTemplate.SCREEN_X1 - StadiumTemplate.SCREEN_X0) / (StadiumTemplate.SCREEN_Y1 - StadiumTemplate.SCREEN_Y0);

    private static TextureTarget feed;
    private static boolean registered, fresh;

    /** The feed texture, as a texture the game's render types can use (its GL id is the copy target's colour texture). */
    private static final class FeedTexture extends AbstractTexture {
        @Override public int getId() { return feed == null ? 0 : feed.getColorTextureId(); }
        @Override public void load(ResourceManager manager) { }
        @Override public void releaseId() { }
        @Override public void close() { }
    }

    private static boolean enabled() {
        Minecraft mc = Minecraft.getInstance();
        return CineSettings.get().jumboScreens && mc.level != null && mc.player != null && mc.level.dimension().equals(ArenaManager.ARENA);
    }

    private static BlockPos centerNear(Vec3 p) {
        return new BlockPos((int) Math.round(p.x / ArenaManager.SPACING) * ArenaManager.SPACING, ArenaManager.FLOOR_Y, 0);
    }

    private static boolean built(BlockPos center, boolean north) {
        Minecraft mc = Minecraft.getInstance();
        BlockPos m = StadiumTemplate.world(center, StadiumTemplate.MARKER_X, StadiumTemplate.MARKER_Y, north ? StadiumTemplate.MARKER_Z : 111);
        return mc.level.getBlockState(m).is(Blocks.BLACK_CONCRETE);
    }

    /** WorldRenderEvents.LAST: copy this frame's picture into the feed. */
    public static void capture(WorldRenderContext ctx) {
        if (!enabled()) return;
        Minecraft mc = Minecraft.getInstance();
        BlockPos center = centerNear(mc.player.position());
        if (!built(center, true) && !built(center, false)) return;
        RenderTarget main = mc.getMainRenderTarget();
        if (feed == null) {
            feed = new TextureTarget(TEX_W, TEX_H, false, Minecraft.ON_OSX);
            feed.setFilterMode(9729); // GL_LINEAR
            main.bindWrite(true);
            if (!registered) {
                registered = true;
                mc.getTextureManager().register(TEX, new FeedTexture());
            }
        }
        // Crop the frame to the screens' shape (centred), then scale it into the feed.
        int sw = main.width, sh = main.height, x0 = 0, y0 = 0;
        if ((double) sw / sh > ASPECT) {
            int cw = (int) Math.round(sh * ASPECT);
            x0 = (sw - cw) / 2;
            sw = cw;
        } else {
            int ch = (int) Math.round(sw / ASPECT);
            y0 = (sh - ch) / 2;
            sh = ch;
        }
        GlStateManager._glBindFramebuffer(36008, main.frameBufferId); // GL_READ_FRAMEBUFFER
        GlStateManager._glBindFramebuffer(36009, feed.frameBufferId); // GL_DRAW_FRAMEBUFFER
        GlStateManager._glBlitFrameBuffer(x0, y0, x0 + sw, y0 + sh, 0, 0, TEX_W, TEX_H, 16384, 9729); // colour, linear
        main.bindWrite(true);
        fresh = true;
    }

    /** WorldRenderEvents.AFTER_ENTITIES: the feed on both screens. */
    public static void draw(WorldRenderContext ctx) {
        if (!fresh || feed == null || !enabled() || ctx.consumers() == null || ctx.matrixStack() == null) return;
        Minecraft mc = Minecraft.getInstance();
        BlockPos center = centerNear(mc.player.position());
        Vec3 cam = ctx.camera().getPosition();
        PoseStack ms = ctx.matrixStack();
        ms.pushPose();
        ms.translate(-cam.x, -cam.y, -cam.z);
        VertexConsumer vc = ctx.consumers().getBuffer(RenderType.eyes(TEX));
        double ox = center.getX() - StadiumTemplate.CX, oy = center.getY() - StadiumTemplate.CY, oz = center.getZ() - StadiumTemplate.CZ;
        double xa = ox + StadiumTemplate.SCREEN_X0, xb = ox + StadiumTemplate.SCREEN_X1;
        double ya = oy + StadiumTemplate.SCREEN_Y0, yb = oy + StadiumTemplate.SCREEN_Y1;
        // North screen faces south (+z): seen from the field, west (x small) is on the left.
        if (built(center, true)) quad(ms, vc, xa, xb, ya, yb, oz + StadiumTemplate.SCREEN_NORTH_Z + 0.02, false);
        // South screen faces north: seen from the field, east (x large) is on the left.
        if (built(center, false)) quad(ms, vc, xa, xb, ya, yb, oz + StadiumTemplate.SCREEN_SOUTH_Z - 0.02, true);
        ms.popPose();
    }

    private static void quad(PoseStack ms, VertexConsumer vc, double xa, double xb, double ya, double yb, double z, boolean mirrored) {
        PoseStack.Pose pose = ms.last();
        Matrix4f m = pose.pose();
        // The copy's rows run bottom-up: v = 1 is the top of the picture.
        float uL = mirrored ? 1 : 0, uR = mirrored ? 0 : 1;
        float nz = mirrored ? -1 : 1;
        // Both windings, so it shows whichever way culling sees it (only the face toward the viewer passes).
        v(vc, m, pose, xa, ya, z, uL, 0, nz);
        v(vc, m, pose, xb, ya, z, uR, 0, nz);
        v(vc, m, pose, xb, yb, z, uR, 1, nz);
        v(vc, m, pose, xa, yb, z, uL, 1, nz);

        v(vc, m, pose, xa, yb, z, uL, 1, nz);
        v(vc, m, pose, xb, yb, z, uR, 1, nz);
        v(vc, m, pose, xb, ya, z, uR, 0, nz);
        v(vc, m, pose, xa, ya, z, uL, 0, nz);
    }

    private static void v(VertexConsumer vc, Matrix4f m, PoseStack.Pose pose, double x, double y, double z, float u, float v, float nz) {
        vc.addVertex(m, (float) x, (float) y, (float) z).setColor(255, 255, 255, 255).setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(LightTexture.FULL_BRIGHT).setNormal(pose, 0, 0, nz);
    }

    /** Frees the GL copy target (on leaving a world). */
    public static void reset() {
        fresh = false;
        if (feed != null) {
            feed.destroyBuffers();
            feed = null;
        }
    }
}

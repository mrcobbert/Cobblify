package com.bedwarsqol.gui.render;

import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import org.lwjgl.opengl.GL11;

/**
 * Minimal immediate-mode draw kit for custom GUIs, built only on the LWJGL2-era stack that
 * Minecraft 1.8.9 ships ({@link GlStateManager} / {@link Tessellator} / {@link GL11}) plus
 * {@link FontRenderer} — no NanoVG (that needs LWJGL3, which 1.8.9 doesn't have). It mirrors the
 * immediate-mode pattern in {@code feature/NametagStats.drawLineAbove} and the scaled-text
 * pattern in {@code hud/BedwarsHudRenderer.drawScaledString}.
 *
 * <p>Colors are ARGB ints (e.g. {@code 0xFF4A90E2}). Every shape is wrapped in
 * {@link #beginShapes()}/{@link #endShapes()} so GL state is always restored — in particular
 * texturing is re-enabled and the color reset to white <b>before any text is drawn</b> (forgetting
 * this tints/garbles the font — the classic bug), blending is turned back off so nothing leaks
 * into the rest of the frame, and face culling is toggled off while drawing so triangle-fan
 * corners can't be culled by winding order.
 */
public final class GuiRender {

    private GuiRender() {
    }

    // ---- ARGB channel helpers (normalized 0..1) ----
    private static float a(int c) { return (c >>> 24 & 0xFF) / 255f; }
    private static float r(int c) { return (c >> 16 & 0xFF) / 255f; }
    private static float g(int c) { return (c >> 8 & 0xFF) / 255f; }
    private static float b(int c) { return (c & 0xFF) / 255f; }

    private static void beginShapes() {
        GlStateManager.enableBlend();
        GlStateManager.disableTexture2D();
        GlStateManager.disableCull();
        GlStateManager.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    }

    private static void endShapes() {
        GlStateManager.enableCull();
        GlStateManager.enableTexture2D();
        GlStateManager.disableBlend();
        GlStateManager.color(1f, 1f, 1f, 1f);
    }

    /** Filled rectangle (the workhorse). Color carries its own alpha in the high byte. */
    public static void rect(float x1, float y1, float x2, float y2, int color) {
        if (x1 > x2) { float t = x1; x1 = x2; x2 = t; }
        if (y1 > y2) { float t = y1; y1 = y2; y2 = t; }
        beginShapes();
        Tessellator tess = Tessellator.getInstance();
        WorldRenderer wr = tess.getWorldRenderer();
        float rr = r(color), gg = g(color), bb = b(color), aa = a(color);
        wr.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        wr.pos(x1, y2, 0).color(rr, gg, bb, aa).endVertex();
        wr.pos(x2, y2, 0).color(rr, gg, bb, aa).endVertex();
        wr.pos(x2, y1, 0).color(rr, gg, bb, aa).endVertex();
        wr.pos(x1, y1, 0).color(rr, gg, bb, aa).endVertex();
        tess.draw();
        endShapes();
    }

    /** A rectangle whose colour runs from {@code left} at {@code x1} to {@code right} at {@code x2} (ARGB). */
    public static void fadeAcross(float x1, float y1, float x2, float y2, int left, int right) {
        beginShapes();
        GlStateManager.disableAlpha(); // the test drops the faint end
        GlStateManager.shadeModel(GL11.GL_SMOOTH);
        Tessellator tess = Tessellator.getInstance();
        WorldRenderer wr = tess.getWorldRenderer();
        wr.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        wr.pos(x1, y2, 0).color(r(left), g(left), b(left), a(left)).endVertex();
        wr.pos(x2, y2, 0).color(r(right), g(right), b(right), a(right)).endVertex();
        wr.pos(x2, y1, 0).color(r(right), g(right), b(right), a(right)).endVertex();
        wr.pos(x1, y1, 0).color(r(left), g(left), b(left), a(left)).endVertex();
        tess.draw();
        GlStateManager.shadeModel(GL11.GL_FLAT);
        GlStateManager.enableAlpha();
        endShapes();
    }

    /** {@code n} filled rectangles in one draw: four corners each in {@code xy} (left, top, right, bottom). */
    public static void rects(float[] xy, int[] colors, int n) {
        if (n <= 0) return;
        beginShapes();
        Tessellator tess = Tessellator.getInstance();
        WorldRenderer wr = tess.getWorldRenderer();
        wr.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_COLOR);
        for (int i = 0; i < n; i++) {
            float x1 = xy[4 * i], y1 = xy[4 * i + 1], x2 = xy[4 * i + 2], y2 = xy[4 * i + 3];
            float rr = r(colors[i]), gg = g(colors[i]), bb = b(colors[i]), aa = a(colors[i]);
            wr.pos(x1, y2, 0).color(rr, gg, bb, aa).endVertex();
            wr.pos(x2, y2, 0).color(rr, gg, bb, aa).endVertex();
            wr.pos(x2, y1, 0).color(rr, gg, bb, aa).endVertex();
            wr.pos(x1, y1, 0).color(rr, gg, bb, aa).endVertex();
        }
        tess.draw();
        endShapes();
    }

    /** ARGB linear interpolation; {@code t} clamped to [0,1]. */
    public static int lerpColor(int c0, int c1, float t) {
        if (t < 0f) t = 0f; else if (t > 1f) t = 1f;
        int a0 = c0 >>> 24 & 0xFF, r0 = c0 >> 16 & 0xFF, g0 = c0 >> 8 & 0xFF, b0 = c0 & 0xFF;
        int a1 = c1 >>> 24 & 0xFF, r1 = c1 >> 16 & 0xFF, g1 = c1 >> 8 & 0xFF, b1 = c1 & 0xFF;
        int a = Math.round(a0 + (a1 - a0) * t), rr = Math.round(r0 + (r1 - r0) * t);
        int g = Math.round(g0 + (g1 - g0) * t), b = Math.round(b0 + (b1 - b0) * t);
        return (a << 24) | (rr << 16) | (g << 8) | b;
    }

    /** Rectangle outline drawn as four thin filled rects. */
    public static void border(float x1, float y1, float x2, float y2, int color, float t) {
        rect(x1, y1, x2, y1 + t, color);           // top
        rect(x1, y2 - t, x2, y2, color);           // bottom
        rect(x1, y1 + t, x1 + t, y2 - t, color);   // left
        rect(x2 - t, y1 + t, x2, y2 - t, color);   // right
    }

    /** Left-aligned Inter text (flat, no shadow — the clean GUI look). */
    public static void text(String s, float x, float y, float scale, int color) {
        BedwarsQolFont.draw(s, x, y, scale, color, false);
    }

    public static void text(String s, float x, float y, float scale, int color, BedwarsQolFont.Weight weight) {
        BedwarsQolFont.draw(s, x, y, scale, color, false, weight);
    }

    /** Inter text centered horizontally around {@code centerX}. */
    public static void textCentered(String s, float centerX, float y, float scale, int color) {
        textCentered(s, centerX, y, scale, color, BedwarsQolFont.Weight.REGULAR);
    }

    public static void textCentered(String s, float centerX, float y, float scale, int color, BedwarsQolFont.Weight weight) {
        float w = BedwarsQolFont.width(s, scale, weight);
        BedwarsQolFont.draw(s, centerX - w / 2f, y, scale, color, false, weight);
    }

    /** Width of an Inter string at the given scale. */
    public static float textWidth(String s, float scale) {
        return BedwarsQolFont.width(s, scale);
    }

    public static float textWidth(String s, float scale, BedwarsQolFont.Weight weight) {
        return BedwarsQolFont.width(s, scale, weight);
    }

    /** Point-in-rect test (inclusive). */
    public static boolean inside(int mx, int my, float x1, float y1, float x2, float y2) {
        return mx >= x1 && mx <= x2 && my >= y1 && my <= y2;
    }
}

package com.bedwarsqol.feature;

import com.bedwarsqol.gui.render.GuiRender;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.entity.RenderManager;
import org.lwjgl.opengl.GL11;

/**
 * Draws the {@link ComboPop} numbers in the world. Each stays where the hit was, flying a little off to its side, so a
 * combo leaves a trail of numbers behind the player it knocks away. It never follows anyone, so it shows nothing about
 * where a player is now. Costs nothing while no number is alive.
 */
final class ComboPops {

    private static final int MOST = 6;
    /** Blocks per font pixel of a first step's number up to {@link #NEAR} blocks away; farther ones keep that look. */
    private static final float SCALE = 0.05f;
    private static final float NEAR = 4f;
    /** The gap from the hit player's middle to the number's near edge, and how far it flies, in blocks. */
    private static final float CLEAR = 0.45f, SIDE_DRIFT = 0.45f, UP_DRIFT = 0.75f;
    private static final float TILT = 8f;
    private static final int OUTLINE = 0xFF101010, SOLID = 0xFF000000;

    private final ComboPop[] pops = new ComboPop[MOST];
    private final double[] at = new double[3 * MOST];
    private int next;

    private final float[] sparkXy = new float[4 * ComboPop.MAX_SPARKS];
    private final int[] sparkArgb = new int[ComboPop.MAX_SPARKS];

    void add(ComboPop pop, double x, double y, double z) {
        pops[next] = pop;
        at[3 * next] = x;
        at[3 * next + 1] = y;
        at[3 * next + 2] = z;
        next = (next + 1) % MOST;
    }

    void clear() {
        for (int i = 0; i < MOST; i++) pops[i] = null;
    }

    void draw(Minecraft mc) {
        long now = System.currentTimeMillis();
        boolean any = false;
        for (int i = 0; i < MOST; i++) {
            if (pops[i] == null) continue;
            if (pops[i].alive(now)) any = true;
            else pops[i] = null;
        }
        RenderManager rm = any ? mc.getRenderManager() : null;
        FontRenderer fr = rm == null ? null : mc.fontRendererObj;
        if (fr == null) return;

        boolean lighting = GL11.glIsEnabled(GL11.GL_LIGHTING);
        boolean depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        try {
            GlStateManager.disableLighting();
            GlStateManager.depthMask(false);
            GlStateManager.disableDepth();
            for (int i = 0; i < MOST; i++) { // the oldest first, so the newest number is on top
                int k = (next + i) % MOST;
                if (pops[k] != null) draw(rm, fr, pops[k], at[3 * k], at[3 * k + 1], at[3 * k + 2], now);
            }
        } finally {
            if (depthTest) GlStateManager.enableDepth();
            else GlStateManager.disableDepth();
            GlStateManager.depthMask(depthMask);
            if (cull) GlStateManager.enableCull();
            else GlStateManager.disableCull();
            if (blend) GlStateManager.enableBlend();
            else GlStateManager.disableBlend();
            if (lighting) GlStateManager.enableLighting();
            else GlStateManager.disableLighting();
            GlStateManager.color(1f, 1f, 1f, 1f);
        }
    }

    private void draw(RenderManager rm, FontRenderer fr, ComboPop pop, double wx, double wy, double wz, long now) {
        double x = wx - rm.viewerPosX, y = wy - rm.viewerPosY, z = wz - rm.viewerPosZ;
        float away = Math.max(1f, (float) Math.sqrt(x * x + y * y + z * z) / NEAR);
        float drift = pop.drift(now), scale = SCALE * away;
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translate((float) x, (float) y, (float) z);
            GL11.glNormal3f(0f, 1f, 0f);
            GlStateManager.rotate(-rm.playerViewY, 0f, 1f, 0f);
            GlStateManager.rotate(rm.playerViewX, 1f, 0f, 0f);
            GlStateManager.scale(-scale, -scale, scale); // from here x is right and y down, in font pixels
            String text = "§l" + pop.text();
            float half = fr.getStringWidth(text) / 2f;
            GlStateManager.translate(pop.side * ((CLEAR + SIDE_DRIFT * drift) / SCALE + half * pop.size()),
                    -UP_DRIFT * drift / SCALE, 0f);

            int sparks = pop.sparks(now, sparkXy, sparkArgb);
            GuiRender.rects(sparkXy, sparkArgb, sparks);

            float size = pop.scale(now);
            GlStateManager.rotate(pop.side * TILT, 0f, 0f, 1f);
            GlStateManager.scale(size, size, 1f);
            GlStateManager.enableBlend();
            GlStateManager.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            float left = -half, top = -fr.FONT_HEIGHT / 2f;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    if (dx != 0 || dy != 0) fr.drawString(text, left + dx, top + dy, OUTLINE, false);
                }
            }
            fr.drawString(text, left, top, SOLID | pop.rgb(now), false);
        } finally {
            GlStateManager.popMatrix();
        }
    }
}

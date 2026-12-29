package com.bedwarsqol.feature;

import com.bedwarsqol.gui.render.GuiRender;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.entity.RenderManager;
import org.lwjgl.opengl.GL11;

/**
 * Draws the {@link ComboPop} numbers in the world, flat to the camera and as large on screen at any distance. Each
 * starts beside the hit player and goes the way the hit threw them. It never follows anyone, so it shows nothing about
 * where a player is now. Costs nothing while no number is alive.
 */
final class ComboPops {

    /** The newest and the one it sent off; more only while hits come faster than they can. */
    private static final int MOST = 3;
    /** Of the distance to the camera: the height of one of its pixels, at full size. */
    private static final float SCALE = 0.014f;
    /** Per number: the hit player's feet, then the level direction of the hit. */
    private static final int STRIDE = 5;

    private final ComboPop[] pops = new ComboPop[MOST];
    private final double[] at = new double[STRIDE * MOST];
    private int next;

    private final float[] xy = new float[4 * ComboPop.MOST];
    private final int[] argb = new int[ComboPop.MOST];

    /** A step landed on a player standing at {@code x, y, z}, hit from {@code fromX, fromZ}. */
    void add(ComboPop pop, double x, double y, double z, double fromX, double fromZ) {
        for (ComboPop old : pops) if (old != null) old.replaced(pop.bornMs);
        double dx = x - fromX, dz = z - fromZ, length = Math.max(1e-3, Math.sqrt(dx * dx + dz * dz));
        int o = STRIDE * next;
        pops[next] = pop;
        at[o] = x;
        at[o + 1] = y;
        at[o + 2] = z;
        at[o + 3] = dx / length;
        at[o + 4] = dz / length;
        next = (next + 1) % MOST;
    }

    void clear() {
        for (int i = 0; i < MOST; i++) pops[i] = null;
    }

    void draw(Minecraft mc, float size) {
        long now = System.currentTimeMillis();
        boolean any = false;
        for (int i = 0; i < MOST; i++) {
            if (pops[i] == null) continue;
            if (pops[i].alive(now)) any = true;
            else pops[i] = null;
        }
        RenderManager rm = any ? mc.getRenderManager() : null;
        if (rm == null) return;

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
                if (pops[k] != null) draw(rm, k, now, size);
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

    private void draw(RenderManager rm, int k, long now, float size) {
        ComboPop pop = pops[k];
        float forward = pop.forward(now);
        double x = at[STRIDE * k] + at[STRIDE * k + 3] * forward - rm.viewerPosX;
        double y = at[STRIDE * k + 1] + ComboPop.HEIGHT + pop.up(now) - rm.viewerPosY;
        double z = at[STRIDE * k + 2] + at[STRIDE * k + 4] * forward - rm.viewerPosZ;
        float scale = SCALE * size * (float) Math.sqrt(x * x + y * y + z * z);
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translate((float) x, (float) y, (float) z);
            GL11.glNormal3f(0f, 1f, 0f);
            GlStateManager.rotate(-rm.playerViewY, 0f, 1f, 0f);
            GlStateManager.rotate(rm.playerViewX, 1f, 0f, 0f);
            GlStateManager.scale(-1f, -1f, 1f); // from here x is right and y down
            GlStateManager.translate(ComboPop.SIDE * (ComboPop.GAP + pop.halfWidth() * scale), 0f, 0f);
            GlStateManager.scale(scale, scale, 1f);
            GlStateManager.rotate(ComboPop.TILT, 0f, 0f, 1f);
            GuiRender.rects(xy, argb, pop.squares(now, xy, argb));
        } finally {
            GlStateManager.popMatrix();
        }
    }
}

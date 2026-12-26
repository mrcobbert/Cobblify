package com.bedwarsqol.rewind.watch;

import com.bedwarsqol.feature.MotionBlur;
import com.bedwarsqol.rewind.export.RewindExport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * What the window shows while the export range is trimmed. There going back rebuilds the world (the stills need every
 * tick on the way), so the viewer keeps the last picture up meanwhile ({@link PlaybackSession#rebuildInView}) and keeps
 * a small still every {@link StillIndex#EVERY} ticks of what a rebuild plays through; a handle dragged over those shows
 * them at once.
 *
 * <p>Copies come from the framebuffer the game draws into, after the world, the HUD and the recorded screen and before
 * the bar. Textures only, no framebuffer objects: a still is drawn small into a corner, copied from there, and drawn
 * over in the same frame. Freed when export mode or the session ends. Client thread.
 */
final class ScrubPictures implements PlaybackSession.Stills, PlaybackPart {

    static final ScrubPictures INSTANCE = new ScrubPictures();

    /** Stills kept; 960 x 540 at 16 bits each: 133 MB while export mode is open. */
    private static final int PLACES = 128;
    private static final int STILL_HEIGHT = 540;
    /** A rebuilt world's terrain is shown once its meshes are built, or after this long. */
    private static final long TERRAIN_CAP_MS = 1500;
    /** The same for a renderer that does not say when it is done. */
    private static final long TERRAIN_BLIND_MS = 400;
    /** A still waits this long for terrain that came into view since the last one, all stills of a rebuild together. */
    private static final long STILL_WAIT_MS = 60, STILLS_WAIT_MS = 1000;
    /** A seek forward stops for stills only this near its target: it is to keep up with the handle. */
    private static final long FORWARD_TICKS = 100;
    /** No screen drew these pictures for this long: no rebuild waits for a still. */
    private static final long SEEN_MS = 500;

    private final StillIndex index = new StillIndex(PLACES);
    private final int[] stills = new int[PLACES];
    private int last;
    private int work;
    private int width;
    private int height;
    private int stillWidth;
    private int stillHeight;
    private boolean on;
    private boolean failed;
    private boolean dragging;
    /** The tick asked for at the last frame. */
    private long nearTick;
    private long seenMs;
    private long view;
    /** Playback time {@link #last} shows, or -1. */
    private long lastUs = -1;
    /** The place of the still shown over the world, or -1. */
    private int shown = -1;
    private boolean held;
    private int rebuilds;
    private boolean blurWas;
    /** The world's meshes are up since the last rebuild. */
    private boolean terrain = true;
    private long terrainMs = -1;
    private long rebuildMs;
    private long stillAskedMs = -1;
    private long stillsWaitedMs;
    /** The last rebuild's numbers (the log's line, also read by cobdev). */
    private String report = "";
    private boolean reported = true;

    private ScrubPictures() {
    }

    // ------------------------------------------------------------------ export mode

    /** Export mode opened on a game that can be watched from {@code first} on. */
    void open(long first) {
        on = true;
        index.open(first);
        shown = -1;
    }

    /** Export mode closed; a rebuild still running keeps its picture until it lands. */
    void close() {
        on = false;
        if (!held) free();
    }

    StillIndex index() {
        return index;
    }

    /** What one step of a dragged handle covers, in ticks. */
    void step(long ticks) {
        index.step(ticks);
    }

    /** A handle is held: a seek forward takes stills too, as the handle may come back over it. */
    void dragging(boolean now) {
        dragging = now;
    }

    /** A still near enough to {@code tick} to show for it. */
    boolean near(long tick) {
        return on && index.nearest(tick) >= 0;
    }

    @Override
    public boolean wants(long ticksRun) {
        boolean back = RewindPlayback.holding();
        return on && !failed && (back || dragging && nearTick - ticksRun <= FORWARD_TICKS)
                && nowMs() - seenMs < SEEN_MS && index.wants(ticksRun, nearTick);
    }

    @Override
    public boolean shows(long tick) {
        return !failed && near(tick);
    }

    @Override
    public boolean covering() {
        return nowMs() - seenMs < SEEN_MS && !failed && (!terrain || rebuilds != RewindPlayback.session().rebuilds());
    }

    /** Motion Blur is held off for a rebuild until the next frame drawn after it (an export saves that setting). */
    boolean holds() {
        return held;
    }

    @Override
    public void exit() {
        on = false;
        hold(false);
        terrain = true;
        free();
    }

    // ------------------------------------------------------------------ each frame

    /**
     * Before a screen draws over the world: {@code under} (the recorded screen) where the world was drawn, then the
     * picture for {@code tick} when the world does not show it.
     */
    void draw(long tick, Runnable under) {
        PlaybackSession s = RewindPlayback.session();
        boolean drawn = s.playingWorld() && !s.skipWorldDraw();
        if (drawn && under != null) under.run();
        seenMs = nowMs();
        nearTick = tick;
        if (s.rebuilds() != rebuilds) { // also one that began and landed since the last frame
            rebuilds = s.rebuilds();
            terrain = false;
            terrainMs = -1;
            rebuildMs = seenMs;
            stillAskedMs = -1;
            stillsWaitedMs = 0;
            reported = false;
        }
        hold(s.holding());
        if (!on && !held && terrain) {
            if (last != 0) free();
            return;
        }
        if (failed) return;
        try {
            pictures(s, tick, drawn);
        } catch (Throwable t) {
            failed = true; // the world as it is drawn
            com.bedwarsqol.feature.DiagLog.log("rewind-watch: stills failed " + t.getClass().getSimpleName());
        }
    }

    private void pictures(PlaybackSession s, long tick, boolean drawn) {
        size();
        long v = view(s.view());
        if (v != view) {
            view = v;
            index.clear();
            shown = -1;
        }
        if (drawn && !terrain) terrain = terrainUp();
        long run = s.ticks().ticksRun();
        if (held || !terrain) {
            if (drawn && terrain && wants(run) && stillReady()) {
                copy(work);
                keep(work, index.put(run, tick));
            }
            cover(tick);
            return;
        }
        if (!reported) {
            reported = true;
            report = "ms=" + (nowMs() - rebuildMs) + " firstDrawnMs=" + (terrainMs - rebuildMs) + " stillsWaitedMs="
                    + stillsWaitedMs + " stills=" + index.size() + " tick=" + run;
            com.bedwarsqol.feature.DiagLog.log("rewind-watch: rebuilt in view " + report);
        }
        boolean still = on && index.wants(run, tick);
        if (drawn && (still || s.renderTimeUs() != lastUs)) {
            lastUs = s.renderTimeUs();
            copy(last);
            if (still) {
                keep(last, index.put(run, tick));
                quad(last, 0, 0, width, height);
            }
        }
        // the world as it is, unless it is not drawn, is about to go back, or runs forward to a moment that has a still
        if (drawn && tick == s.playheadTick() && (tick == run || tick > run && index.nearest(tick) < 0)) shown = -1;
        else cover(tick);
    }

    /** The still for {@code tick}; without one the picture shown last stays. */
    private void cover(long tick) {
        int place = index.nearest(tick);
        if (place >= 0) shown = place;
        quad(shown >= 0 ? stills[shown] : last, 0, 0, width, height);
    }

    /** A rebuild began or landed: Motion Blur would mix moments seconds apart. */
    private void hold(boolean now) {
        if (now == held) return;
        held = now;
        if (now) {
            blurWas = MotionBlur.suppressed();
            MotionBlur.suppress(true);
        } else {
            MotionBlur.suppress(blurWas);
        }
    }

    private boolean terrainUp() {
        long now = nowMs();
        if (terrainMs < 0) {
            terrainMs = now;
            return false;
        }
        Boolean ready = RewindExport.terrainReady();
        return ready == null ? now - terrainMs >= TERRAIN_BLIND_MS : ready || now - terrainMs >= TERRAIN_CAP_MS;
    }

    /** The terrain in this picture is complete, or it was waited for long enough. */
    private boolean stillReady() {
        long now = nowMs();
        if (stillAskedMs < 0) stillAskedMs = now;
        long waited = now - stillAskedMs;
        if (Boolean.FALSE.equals(RewindExport.terrainReady()) && waited < STILL_WAIT_MS
                && stillsWaitedMs + waited < STILLS_WAIT_MS) {
            return false;
        }
        stillsWaitedMs += waited;
        stillAskedMs = -1;
        return true;
    }

    /** What else than the time decides the picture: the camera chosen (not the recorded F5) and the window. */
    private static long view(ViewState v) {
        Minecraft mc = Minecraft.getMinecraft();
        FreeCameraMath.Camera c = CameraController.freePose();
        boolean free = v.freeCamera();
        return Arrays.hashCode(new double[]{v.view().ordinal(), v.riddenEntityId(), v.clean() ? 1 : 0,
                v.overridden() ? v.perspective() : -1, mc.gameSettings.guiScale,
                free ? c.x : 0, free ? c.y : 0, free ? c.z : 0, free ? c.yaw : 0, free ? c.pitch : 0});
    }

    // ------------------------------------------------------------------ textures

    private void size() {
        Minecraft mc = Minecraft.getMinecraft();
        if (last != 0 && width == mc.displayWidth && height == mc.displayHeight) return;
        free();
        width = mc.displayWidth;
        height = mc.displayHeight;
        stillHeight = Math.min(STILL_HEIGHT, height);
        stillWidth = Math.max(1, Math.round(width * (float) stillHeight / height));
        last = texture(GL11.GL_RGB8, width, height);
        work = texture(GL11.GL_RGB8, width, height);
        copy(last); // something of this window, should a rebuild come before the first picture
    }

    private static int texture(int format, int w, int h) {
        int t = GL11.glGenTextures();
        GlStateManager.bindTexture(t);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, 0x812F /* CLAMP_TO_EDGE */);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, 0x812F);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format, w, h, 0, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
        return t;
    }

    /** The window's picture into {@code texture} (as large as the window). */
    private void copy(int texture) {
        GlStateManager.bindTexture(texture);
        GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height);
    }

    /** {@code picture} small into still {@code place}, by way of the window's bottom left corner. */
    private void keep(int picture, int place) {
        quad(picture, 0, height - stillHeight, stillWidth, stillHeight);
        if (stills[place] == 0) stills[place] = texture(GL11.GL_RGB5, stillWidth, stillHeight);
        GlStateManager.bindTexture(stills[place]);
        GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, stillWidth, stillHeight);
    }

    /** {@code texture} opaque over a rectangle of the window, in window pixels from its top left. */
    private static void quad(int texture, int x, int y, int w, int h) {
        double s = new ScaledResolution(Minecraft.getMinecraft()).getScaleFactor();
        double x0 = x / s, y0 = y / s, x1 = (x + w) / s, y1 = (y + h) / s;
        GlStateManager.disableDepth();
        GlStateManager.disableLighting();
        GlStateManager.disableAlpha();
        GlStateManager.disableBlend();
        GlStateManager.enableTexture2D();
        GlStateManager.color(1f, 1f, 1f, 1f);
        GlStateManager.bindTexture(texture);
        Tessellator t = Tessellator.getInstance();
        WorldRenderer r = t.getWorldRenderer();
        r.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        r.pos(x0, y1, 0).tex(0, 0).endVertex();
        r.pos(x1, y1, 0).tex(1, 0).endVertex();
        r.pos(x1, y0, 0).tex(1, 1).endVertex();
        r.pos(x0, y0, 0).tex(0, 1).endVertex();
        t.draw();
        GlStateManager.enableAlpha();
        GlStateManager.enableDepth();
    }

    private void free() {
        index.clear();
        shown = -1;
        lastUs = -1;
        failed = false;
        for (int i = 0; i < stills.length; i++) {
            if (stills[i] != 0) GlStateManager.deleteTexture(stills[i]);
            stills[i] = 0;
        }
        if (last != 0) GlStateManager.deleteTexture(last);
        if (work != 0) GlStateManager.deleteTexture(work);
        last = work = 0;
    }

    private static long nowMs() {
        return System.nanoTime() / 1_000_000L;
    }
}

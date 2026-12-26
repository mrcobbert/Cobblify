package com.bedwarsqol.hud;

import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.gui.render.BedwarsQolFont;
import com.bedwarsqol.gui.render.GuiRender;
import com.bedwarsqol.gui.render.GuiTheme;
import com.bedwarsqol.spotify.SongState;
import com.bedwarsqol.spotify.Spotify;
import com.bedwarsqol.spotify.SpotifyCard;
import com.bedwarsqol.spotify.SpotifyCardPainter;
import com.bedwarsqol.spotify.SpotifyCover;
import com.ibm.icu.text.ArabicShaping;
import com.ibm.icu.text.ArabicShapingException;
import com.ibm.icu.text.Bidi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.nio.IntBuffer;
import java.util.Arrays;

/**
 * Draws the Spotify card in the game: {@link SpotifyCardPainter}'s pen on the HUD's own font and pixels. Everything
 * lands on whole device pixels, and all rectangles between two pictures or texts go out in one draw. Render thread.
 */
final class SpotifyHud implements SpotifyCardPainter.Pen {

    /** How far the example's bar is. */
    private static final float EXAMPLE_PROGRESS = 0.4f;

    private static final SpotifyHud PEN = new SpotifyHud();
    private static final SpotifyCardPainter.Look LOOK = new SpotifyCardPainter.Look();
    private static final CutText TITLE = new CutText();
    private static final CutText ARTIST = new CutText();

    // the one cover texture, at the size it is drawn at
    private static int texture = -1;
    private static int[] uploaded;
    private static int uploadedSize;

    private float x, y, e;
    private int factor;
    private int[] picture;
    private float[] corners = new float[4 * 64];
    private int[] colors = new int[64];
    private int rects;

    private SpotifyHud() {
    }

    static void draw(Minecraft mc, ClientSettings cfg, BedwarsHudRenderer.HudBox box, float e, SongState song,
                     boolean example) {
        long now = System.nanoTime();
        Spotify spotify = Spotify.get();
        SpotifyCardPainter.Look l = LOOK;
        l.song = song;
        l.open = !example && spotify.open(mc, song);
        l.hover = l.open ? spotify.pointer(mc) : null;
        l.quiet = !example && spotify.quiet(now);
        l.volume = example ? 0 : spotify.volume(now);
        l.progress = example ? EXAMPLE_PROGRESS : song.progress(now);
        l.background = HudModules.background(cfg, BedwarsHudRenderer.SPOTIFY_HUD);
        l.accent = 0xFF000000 | GuiTheme.color(cfg.guiAccent);
        l.title = TITLE.of(mc, cfg, SpotifyCard.title(song), SpotifyCard.TEXT_WIDTH);
        l.artist = ARTIST.of(mc, cfg, SpotifyCard.artist(song),
                SpotifyCardPainter.artistWidth(song.play == SongState.Play.PAUSED, l.quiet));

        SpotifyHud pen = PEN;
        pen.factor = new ScaledResolution(mc).getScaleFactor();
        pen.x = Math.round(box.x * pen.factor);
        pen.y = Math.round(box.y * pen.factor);
        pen.e = e * pen.factor;
        pen.picture = example || song.blocked() ? null : spotify.cover(now);
        l.cover = pen.picture != null;
        SpotifyCardPainter.draw(pen, l, HudBackground.FILL);
        pen.flush();
    }

    // ----- the pen: card pixels to GUI units on the device pixel grid -----

    private float gx(float cardX) {
        return Math.round(x + cardX * e) / (float) factor;
    }

    private float gy(float cardY) {
        return Math.round(y + cardY * e) / (float) factor;
    }

    @Override
    public void rect(float x1, float y1, float x2, float y2, int argb) {
        if (rects == colors.length) {
            corners = Arrays.copyOf(corners, corners.length * 2);
            colors = Arrays.copyOf(colors, colors.length * 2);
        }
        corners[4 * rects] = gx(x1);
        corners[4 * rects + 1] = gy(y1);
        corners[4 * rects + 2] = gx(x2);
        corners[4 * rects + 3] = gy(y2);
        colors[rects++] = argb;
    }

    private void flush() {
        GuiRender.rects(corners, colors, rects);
        rects = 0;
    }

    @Override
    public void text(String s, float tx, float ty, int argb) {
        flush();
        BedwarsQolFont.drawHud(s, gx(tx), gy(ty), e / factor, argb, true, BedwarsQolFont.Weight.BOLD);
    }

    @Override
    public void cover(float cx, float cy, float size) {
        flush();
        float x1 = gx(cx), y1 = gy(cy), x2 = gx(cx + size), y2 = gy(cy + size);
        GlStateManager.enableTexture2D();
        bind(picture, Math.round((x2 - x1) * factor));
        GlStateManager.color(1f, 1f, 1f, 1f);
        Tessellator tess = Tessellator.getInstance();
        WorldRenderer wr = tess.getWorldRenderer();
        wr.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        wr.pos(x1, y2, 0).tex(0, 1).endVertex();
        wr.pos(x2, y2, 0).tex(1, 1).endVertex();
        wr.pos(x2, y1, 0).tex(1, 0).endVertex();
        wr.pos(x1, y1, 0).tex(0, 0).endVertex();
        tess.draw();
    }

    /** Binds the cover, made anew only for another picture or another size: {@code size} device pixels a side. */
    private static void bind(int[] picture, int size) {
        if (texture < 0) texture = GL11.glGenTextures();
        GlStateManager.bindTexture(texture);
        if (picture == uploaded && size == uploadedSize) return;
        uploaded = picture;
        uploadedSize = size;
        int[] at = SpotifyCover.at(picture, Math.max(1, size));
        int side = (int) Math.round(Math.sqrt(at.length));
        IntBuffer buf = BufferUtils.createIntBuffer(at.length);
        buf.put(at).flip();
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, side, side, 0, GL12.GL_BGRA,
                GL12.GL_UNSIGNED_INT_8_8_8_8_REV, buf);
    }

    // ----- texts -----

    /** One line cut to its room, worked out again only when the text, the room or the font changes. */
    private static final class CutText {
        private String text;
        private String font;
        private int width;
        private boolean unicode, bidi;
        private String out = "";

        String of(Minecraft mc, ClientSettings cfg, String s, int room) {
            FontRenderer fr = mc.fontRendererObj;
            boolean u = fr != null && fr.getUnicodeFlag(), b = fr != null && fr.getBidiFlag();
            if (!s.equals(text) || room != width || !String.valueOf(cfg.guiFont).equals(font) || u != unicode || b != bidi) {
                text = s;
                width = room;
                font = String.valueOf(cfg.guiFont);
                unicode = u;
                bidi = b;
                // an Arabic or Hebrew game language orders every text itself
                out = b ? SpotifyCard.fit(s, room, SpotifyHud::width)
                        : ordered(SpotifyCard.fit(s, room, t -> width(ordered(t))));
            }
            return out;
        }
    }

    private static int width(String s) {
        return (int) Math.ceil(BedwarsQolFont.width(s, 1f, BedwarsQolFont.Weight.BOLD));
    }

    /** Arabic and Hebrew as they are read, as the game's font does it for a game in those languages. */
    static String ordered(String s) {
        if (!Bidi.requiresBidi(s.toCharArray(), 0, s.length())) return s;
        try {
            Bidi bidi = new Bidi(new ArabicShaping(ArabicShaping.LETTERS_SHAPE).shape(s), Bidi.LEVEL_DEFAULT_RTL);
            bidi.setReorderingMode(Bidi.REORDER_DEFAULT);
            return bidi.writeReordered(Bidi.DO_MIRRORING);
        } catch (ArabicShapingException e) {
            return s;
        }
    }
}

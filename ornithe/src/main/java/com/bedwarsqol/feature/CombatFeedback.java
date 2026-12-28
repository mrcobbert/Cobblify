package com.bedwarsqol.feature;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.gui.SettingsGui;
import com.bedwarsqol.gui.render.BedwarsQolFont;
import com.bedwarsqol.gui.render.GuiRender;
import com.bedwarsqol.gui.render.GuiTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.ISound;
import net.minecraft.client.audio.PositionedSound;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.Vec3;

/**
 * Feedback: a sound, a visual or both when a technique lands, in every game. For now one technique, the W tap
 * ({@link WTapDetector}); it plays with the red flash of the hit it belongs to. It only watches: attacks as they are
 * sent, the attacked player's hurt time, and the player's own forward key and sprint. The detector runs with the
 * module off too, so switching it on mid-fight works at once.
 *
 * <p>The sound has no position, so Rewind does not record it, and nothing here runs while a recording plays (the
 * events are muted).
 */
public final class CombatFeedback {

    private static final String W_TAP = "W Tap";
    /** Gap from the crosshair's middle pixel to the marker, and each diagonal's length, in GUI px. */
    private static final int MARKER_GAP = 4, MARKER_LENGTH = 3;
    private static final int MARKER_SHADOW = 0x90000000;
    private static final float TEXT_BELOW = 12f;
    /** The glow's strongest alpha, and its width as a part of the screen's. */
    private static final float GLOW_ALPHA = 0.5f, GLOW_WIDTH = 0.12f;

    private static final float[] MARKER_XY = new float[4 * 8 * MARKER_LENGTH];
    private static final int[] MARKER_COLORS = new int[8 * MARKER_LENGTH];

    /** Picking Combo in the settings again within this time shows the next step. */
    private static final long TRY_AGAIN_MS = 1500;
    private static final float TRY_DISTANCE = 3f;

    private static final ComboPops POPS = new ComboPops();
    private static int shown = FeedbackRules.VISUAL_OFF;
    private static long shownAt;
    private static int tried;
    private static long triedAt;

    private final WTapDetector wTap = new WTapDetector();

    public void onWorldLoad() {
        wTap.reset();
        POPS.clear();
    }

    public void onAttack(Entity target) {
        if (!(target instanceof EntityPlayer)) return;
        wTap.attack(target.getEntityId(), ((EntityPlayer) target).hurtTime);
    }

    public void onClientTick(Minecraft mc) {
        EntityPlayerSP player = mc == null ? null : mc.thePlayer;
        if (player == null || mc.theWorld == null) return;
        int id = wTap.waitingFor();
        Entity target = id < 0 ? null : mc.theWorld.getEntityByID(id);
        if (target instanceof EntityPlayer && wTap.hurtTime(((EntityPlayer) target).hurtTime)) {
            wTapLanded(BedwarsQol.config, target);
        }
        wTap.tick(mc.gameSettings.keyBindForward.isKeyDown(), player.isSprinting());
    }

    private void wTapLanded(ClientSettings c, Entity target) {
        if (c == null || !c.feedback || !c.fbWTap) return;
        if (c.fbWTapVisual == FeedbackRules.VISUAL_COMBO) {
            int combo = wTap.combo();
            play(c.fbWTapSound, FeedbackRules.comboPitch(c.fbWTapSound, combo));
            Entity from = Minecraft.getMinecraft().thePlayer;
            POPS.add(new ComboPop(combo, System.currentTimeMillis()), target.posX, target.posY, target.posZ, from.posX, from.posZ);
            return;
        }
        play(c.fbWTapSound, FeedbackRules.soundPitch(c.fbWTapSound));
        show(c.fbWTapVisual);
    }

    /** A sound choice was picked in the settings: plays it once. */
    public static void trySound(int sound) {
        play(sound, FeedbackRules.soundPitch(sound));
    }

    /** A visual choice was picked in the settings: shows it once. Combo counts up while it is picked again and again. */
    public static void tryVisual(int visual) {
        Minecraft mc = Minecraft.getMinecraft();
        ClientSettings c = BedwarsQol.config;
        if (visual != FeedbackRules.VISUAL_COMBO) {
            show(visual);
            return;
        }
        show(FeedbackRules.VISUAL_OFF);
        if (mc == null || mc.thePlayer == null || c == null) return;
        long now = System.currentTimeMillis();
        tried = now - triedAt <= TRY_AGAIN_MS ? tried + 1 : 1;
        triedAt = now;
        play(c.fbWTapSound, FeedbackRules.comboPitch(c.fbWTapSound, tried));
        // as if a player stood in front, in the middle of the view
        Vec3 look = mc.thePlayer.getLook(1f);
        double eyes = mc.thePlayer.posY + mc.thePlayer.getEyeHeight();
        POPS.add(new ComboPop(tried, now), mc.thePlayer.posX + look.xCoord * TRY_DISTANCE,
                eyes - ComboPop.HEIGHT + look.yCoord * TRY_DISTANCE, mc.thePlayer.posZ + look.zCoord * TRY_DISTANCE,
                mc.thePlayer.posX, mc.thePlayer.posZ);
    }

    private static void play(int sound, float pitch) {
        Minecraft mc = Minecraft.getMinecraft();
        String event = FeedbackRules.soundEvent(sound);
        if (mc == null || mc.getSoundHandler() == null || event == null) return;
        mc.getSoundHandler().playSound(new Cue(event, pitch));
    }

    private static void show(int visual) {
        shown = FeedbackRules.cleanVisual(visual);
        shownAt = System.currentTimeMillis();
    }

    /** End of the world pass: the combo numbers. */
    public void onRenderWorldLast() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.theWorld != null) POPS.draw(mc);
    }

    public void onRenderHud() {
        float strength = FeedbackRules.strength(shown, System.currentTimeMillis() - shownAt);
        if (strength <= 0f) return;
        Minecraft mc = Minecraft.getMinecraft();
        ClientSettings c = BedwarsQol.config;
        if (mc == null || c == null) return;
        // under the settings sheet too: picking a visual there shows it
        if (mc.currentScreen != null && !(mc.currentScreen instanceof SettingsGui)) return;
        ScaledResolution sr = new ScaledResolution(mc);
        int w = sr.getScaledWidth(), h = sr.getScaledHeight();
        int rgb = GuiTheme.color(c.guiAccent) & 0xFFFFFF;
        switch (shown) {
            case FeedbackRules.VISUAL_MARKER:
                marker(w / 2, h / 2, rgb, strength);
                break;
            case FeedbackRules.VISUAL_TEXT:
                int alpha = Math.round(255f * strength);
                if (alpha < 8) break; // the font draws an alpha near 0 as solid
                BedwarsQolFont.draw(W_TAP, w / 2f - BedwarsQolFont.width(W_TAP, 1f, BedwarsQolFont.Weight.MEDIUM) / 2f,
                        h / 2f + TEXT_BELOW, 1f, alpha << 24 | rgb, true, BedwarsQolFont.Weight.MEDIUM);
                break;
            case FeedbackRules.VISUAL_GLOW:
                int edge = Math.round(255f * GLOW_ALPHA * strength) << 24 | rgb;
                float reach = w * GLOW_WIDTH;
                GuiRender.fadeAcross(0f, 0f, reach, h, edge, rgb);
                GuiRender.fadeAcross(w - reach, 0f, w, h, rgb, edge);
                break;
            default:
                break;
        }
    }

    /**
     * Four diagonals of single GUI pixels around the crosshair's middle pixel ({@code x}, {@code y}), each pixel with
     * a dark one down and right of it so it reads on snow and sky. The dark ones come first, so none covers a light one.
     */
    private static void marker(int x, int y, int rgb, float strength) {
        int light = Math.round(255f * strength) << 24 | rgb;
        int dark = Math.round((MARKER_SHADOW >>> 24) * strength) << 24;
        int n = 0;
        for (int pass = 0; pass < 2; pass++) {
            int off = pass == 0 ? 1 : 0;
            for (int i = 0; i < MARKER_LENGTH; i++) {
                int d = MARKER_GAP + i;
                for (int corner = 0; corner < 4; corner++) {
                    float px = x + ((corner & 1) == 0 ? -d : d) + off, py = y + ((corner & 2) == 0 ? -d : d) + off;
                    MARKER_XY[4 * n] = px;
                    MARKER_XY[4 * n + 1] = py;
                    MARKER_XY[4 * n + 2] = px + 1f;
                    MARKER_XY[4 * n + 3] = py + 1f;
                    MARKER_COLORS[n++] = pass == 0 ? dark : light;
                }
            }
        }
        GuiRender.rects(MARKER_XY, MARKER_COLORS, n);
    }

    /** A sound at full volume with no place in the world, like a menu click. */
    private static final class Cue extends PositionedSound {
        Cue(String event, float pitch) {
            super(new ResourceLocation(event));
            this.volume = 1f;
            this.pitch = pitch;
            this.attenuationType = ISound.AttenuationType.NONE;
        }
    }
}

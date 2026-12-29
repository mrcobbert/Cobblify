package com.bedwarsqol.feature;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.ISound;
import net.minecraft.client.audio.PositionedSound;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.Vec3;

/**
 * Combo Counter and W Tap Sound, in every game: the combo's number beside the hit player ({@link ComboPop}), and a ding
 * when a W tap works.
 * Both come with the red flash of the hit they belong to. It only watches: attacks as they are sent, the hurt time of
 * the attacked player and of the own one, and the own forward key and sprint. The detector runs with both off
 * too, so switching it on mid-fight works at once.
 *
 * <p>The ding has no position, so Rewind does not record it, and nothing here runs while a recording plays (the
 * events are muted).
 */
public final class CombatFeedback {

    /** Above the hurt sound it plays together with (about 3 kHz, 40 ms). */
    private static final ResourceLocation DING = new ResourceLocation("random.successful_hit");
    private static final float DING_PITCH = 1.25f;
    private static final float TRY_DISTANCE = 3f;
    /** While the size is dragged, a new number this often: before the last one shrinks away. */
    private static final long TRY_AGAIN_MS = 700;

    private static final ComboPops POPS = new ComboPops();
    private static long triedAt;

    private final WTapDetector hits = new WTapDetector();
    /** The own player's hurt time a tick ago: it counts down, and jumps up when they are hurt. */
    private int ownHurtTime;

    public void onWorldLoad() {
        hits.reset();
        ownHurtTime = 0;
        POPS.clear();
    }

    public void onAttack(Entity target) {
        if (!(target instanceof EntityPlayer)) return;
        hits.attack(target.getEntityId(), ((EntityPlayer) target).hurtTime);
    }

    public void onClientTick(Minecraft mc) {
        EntityPlayerSP player = mc == null ? null : mc.thePlayer;
        if (player == null || mc.theWorld == null) return;
        if (player.hurtTime > ownHurtTime) hits.hurtSelf();
        ownHurtTime = player.hurtTime;
        int id = hits.waitingFor();
        Entity target = id < 0 ? null : mc.theWorld.getEntityByID(id);
        if (target instanceof EntityPlayer && hits.hurtTime(((EntityPlayer) target).hurtTime)) {
            landed(BedwarsQol.config, player, target);
        }
        hits.tick(mc.gameSettings.keyBindForward.isKeyDown(), player.isSprinting());
    }

    private void landed(ClientSettings c, Entity player, Entity target) {
        if (c == null) return;
        if (c.wTapSound && hits.wTap()) ding();
        if (c.comboCounter) {
            POPS.add(new ComboPop(hits.combo(), System.currentTimeMillis(), hits.wTap() && c.comboWTaps),
                    target.posX, target.posY, target.posZ, player.posX, player.posZ);
        }
    }

    public static void ding() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.getSoundHandler() != null) mc.getSoundHandler().playSound(new Ding());
    }

    /** The size is being dragged: a number to see it on. */
    public static void trySize() {
        long since = System.currentTimeMillis() - triedAt;
        if (since < 0 || since >= TRY_AGAIN_MS) tryCombo();
    }

    /** Shows a first step once, as the settings have it, as if a player stood in front in the middle of the view. */
    public static void tryCombo() {
        Minecraft mc = Minecraft.getMinecraft();
        ClientSettings c = BedwarsQol.config;
        if (mc == null || mc.thePlayer == null || c == null) return;
        Vec3 look = mc.thePlayer.getLook(1f);
        double eyes = mc.thePlayer.posY + mc.thePlayer.getEyeHeight();
        triedAt = System.currentTimeMillis();
        POPS.add(new ComboPop(1, triedAt, c.comboWTaps), mc.thePlayer.posX + look.xCoord * TRY_DISTANCE,
                eyes - ComboPop.HEIGHT + look.yCoord * TRY_DISTANCE, mc.thePlayer.posZ + look.zCoord * TRY_DISTANCE,
                mc.thePlayer.posX, mc.thePlayer.posZ);
    }

    /** End of the world pass: the combo numbers. */
    public void onRenderWorldLast() {
        Minecraft mc = Minecraft.getMinecraft();
        ClientSettings c = BedwarsQol.config;
        if (mc != null && mc.theWorld != null && c != null) POPS.draw(mc, c.comboSize / 100f);
    }

    /** At full volume with no place in the world, like a menu click. */
    private static final class Ding extends PositionedSound {
        Ding() {
            super(DING);
            this.volume = 1f;
            this.pitch = DING_PITCH;
            this.attenuationType = ISound.AttenuationType.NONE;
        }
    }
}

package com.bedwarsqol.feature;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.gui.render.BedwarsQolFont;
import com.bedwarsqol.ornithe.ChatReceivedEvent;
import com.bedwarsqol.stats.DevFakeHypixel;
import com.bedwarsqol.stats.HypixelContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.scoreboard.ScorePlayerTeam;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.util.EnumChatFormatting;
import org.lwjgl.opengl.GL11;

/**
 * Split, the Minecraft side: a thin adapter that feeds {@link SplitEngine} and draws what it says. After a teammate's
 * non-final death in a Hypixel Bed Wars game a red {@code SPLIT 5} ... {@code SPLIT 1} countdown shows, then a plain
 * {@code SPLIT} while the teammate is still respawning (the engine's window). Within
 * {@link SplitEngine#CROSSHAIR_RANGE} blocks of the home forge (or before a forge is locked) it is drawn above the
 * crosshair, whichever way the player faces; from there to {@link SplitEngine#WORLD_RANGE} blocks it is the label in
 * the world above the forge; farther out nothing. With the Teammate Returning row on, a yellow {@code CHECK} is drawn
 * above the forge when a teammate comes back to base toward it ({@link SplitInbound}), unless a window is open.
 *
 * <p>Every 4 ticks the scan passes the in-game signal and the pregame signal (the queue board,
 * {@link HypixelContext#isInBedwarsPregame}) to {@link SplitEngine#gate}, every scoreboard team member's board colour
 * (first colour code of the formatted name, the player flagged) to {@link SplitEngine#observe}, the nearest iron/gold
 * item to the forge learner while the player can learn, and, once the forge is locked, every teammate's distance to
 * it to {@link SplitInbound}. Chat passes death lines (non-final and final, with the victim's
 * board colour and the line's first colour code; final victims via {@link SessionChatLine#finalKillVictim}) and
 * {@code reconnected.} / {@code disconnected.} lines to the engine; a counted death also arms the teammate in
 * {@link SplitInbound}. All of this runs whether or not the module is on, so the state is right when it is switched
 * on mid-game; only drawing obeys the switch. The engine's decisions go to {@link DiagLog} with the player's own
 * names masked.
 *
 * <p>Observe-only: no chat event is cancelled or edited. Every entry point swallows its own errors.
 */
public final class SplitWatch {

    private static final int TICK_INTERVAL = 4;
    private static final double LABEL_HEIGHT = 1.25;
    private static final float SCALE = 0.016666668F * 1.6F * 2.0F;
    private static final int COLOUR = 0xFFFF5555;
    private static final int CHECK_COLOUR = 0xFFFFFF55;
    private static final float HUD_SCALE = 2.0f;
    /** Pixels above screen centre; TNT Fuse sits at 30, so the two stay apart. */
    private static final float HUD_CROSSHAIR_OFFSET = 48f;

    private static final SplitEngine ENGINE = new SplitEngine(new SplitEngine.Sink() {
        @Override
        public void event(SplitEngine.Event e) {
            DiagLog.log(masked(e));
        }
    });
    private static final SplitInbound INBOUND = new SplitInbound();

    private int ticks;

    public void onWorldLoad() {
        try {
            ENGINE.worldLoad();
        } catch (Throwable ignored) {
            // the next scan starts from whatever state is left
        }
        INBOUND.reset();
    }

    public void onChat(ChatReceivedEvent event) {
        if (event == null || event.message == null) return;
        if (event.type == 2) return; // action bar
        try {
            if (!HypixelContext.isOnHypixelFor(DevFakeHypixel.SPLIT)) return;
            String plain = EnumChatFormatting.getTextWithoutFormattingCodes(event.message.getUnformattedText());
            long now = System.currentTimeMillis();
            String victim = SessionChatLine.deathVictim(plain);
            if (victim != null) {
                if (ENGINE.onDeathLine(victim, SessionStatsWatch.isLocalName(victim), TeamColors.code(victim),
                        SplitRules.leadingColour(event.message.getFormattedText()), false, now)) {
                    INBOUND.arm(victim);
                }
                return;
            }
            String finalVictim = SessionChatLine.finalKillVictim(plain);
            if (finalVictim != null) {
                ENGINE.onDeathLine(finalVictim, SessionStatsWatch.isLocalName(finalVictim), TeamColors.code(finalVictim),
                        SplitRules.leadingColour(event.message.getFormattedText()), true, now);
                return;
            }
            GameChatLine line = GameChatLine.parse(plain);
            if (line == null) return;
            switch (line.kind) {
                case RECONNECT:
                    ENGINE.onReconnect(line.name, now);
                    break;
                case DISCONNECT:
                    ENGINE.onDisconnect(line.name, now);
                    break;
                default:
                    break;
            }
        } catch (Throwable ignored) {
            // never propagate into the chat pipeline
        }
    }

    public void onClientTick() {
        if (++ticks < TICK_INTERVAL) return;
        ticks = 0;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            EntityPlayerSP player = mc == null ? null : mc.thePlayer;
            boolean ready = mc != null && mc.theWorld != null && player != null;
            long now = System.currentTimeMillis();
            boolean active = ready && HypixelContext.isInActiveBedwarsGame();
            boolean pregame = ready && !active && HypixelContext.isInBedwarsPregame();
            if (ENGINE.gate(now, active, pregame)) INBOUND.reset();
            if (!ready || !ENGINE.inGame()) return;
            observeRoster(mc, now);
            if (!ENGINE.hasForge()) learnForge(mc, player);
            if (ENGINE.hasForge()) scanTeammates(mc, player, now);
        } catch (Throwable ignored) {
            // a failed scan only delays the next decision
        }
    }

    /** Every member of every scoreboard team, with their board colour, to the engine's colour latch. */
    private static void observeRoster(Minecraft mc, long now) {
        Scoreboard board = mc.theWorld.getScoreboard();
        if (board == null) return;
        for (ScorePlayerTeam team : board.getTeams()) {
            if (team == null) continue;
            for (String name : team.getMembershipCollection()) {
                if (name == null || name.isEmpty()) continue;
                // The same first-colour-code rule as TeamColors.code.
                char colour = SplitRules.leadingColour(ScorePlayerTeam.formatPlayerName(team, name));
                ENGINE.observe(name, colour, SessionStatsWatch.isLocalName(name), now);
            }
        }
    }

    /** The nearest iron/gold item to the forge learner, while the player can learn (alive, not flying). */
    private static void learnForge(Minecraft mc, EntityPlayerSP player) {
        boolean canLearn = !player.capabilities.allowFlying && !player.isInvisible();
        if (!canLearn) return;
        EntityItem nearest = null;
        double best = Double.MAX_VALUE;
        for (Object o : mc.theWorld.loadedEntityList) {
            if (!(o instanceof EntityItem)) continue;
            EntityItem item = (EntityItem) o;
            if (!isForgeResource(item.getEntityItem())) continue;
            double d = item.getDistanceSqToEntity(player);
            if (d < best) {
                best = d;
                nearest = item;
            }
        }
        if (nearest == null) return;
        ENGINE.offerResource(canLearn, player.posX, player.posY, player.posZ, nearest.posX, nearest.posY, nearest.posZ);
    }

    /**
     * Feeds every teammate's distance to the forge to {@link SplitInbound}, then closes the scan. Who counts as a
     * teammate is {@link SplitCheckTeam}: with the engine's latched own colour known, a live board colour equal to it
     * that the latch agrees on (so the player's own grey prefix while dead does not hide them); while the latch is
     * unknown, a live board colour equal to the player's live one, as CHECK did before the engine.
     */
    private static void scanTeammates(Minecraft mc, EntityPlayerSP player, long now) {
        char latched = ENGINE.ownColour();
        char live = SessionStatsWatch.ownTeamCode();
        if (SplitCheckTeam.ownColour(latched, live) == 0) return; // own team unknown: no scan marks anyone away
        for (EntityPlayer other : mc.theWorld.playerEntities) {
            if (other == null || other == player) continue;
            String name = other.getName();
            if (name == null) continue;
            char code = TeamColors.code(name);
            if (!SplitCheckTeam.scans(code, latched, live, latched != 0 && ENGINE.isTeammate(name))) continue;
            if (SessionStatsWatch.isLocalName(name)) continue;
            if (INBOUND.observe(name, distToForge(other), now)) DiagLog.log("split: inbound cue");
        }
        INBOUND.endScan(now);
    }

    /** 3-D distance from an entity to the locked forge. */
    private static double distToForge(Entity e) {
        double dx = e.posX - ENGINE.forgeX(), dy = e.posY - ENGINE.forgeY(), dz = e.posZ - ENGINE.forgeZ();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * Whether the Teammate Returning {@code CHECK} shows: the row is on, no SPLIT window is open (it wins), and
     * a teammate's cue is live while the player stands at the forge.
     */
    private static boolean inboundCue(ClientSettings cfg, EntityPlayerSP player, long now) {
        return cfg.splitInbound && !ENGINE.windowOpen(now) && ENGINE.hasForge() && INBOUND.cue(distToForge(player), now);
    }

    private static boolean isForgeResource(ItemStack stack) {
        if (stack == null) return false;
        Item item = stack.getItem();
        return item == Items.iron_ingot || item == Items.gold_ingot;
    }

    /**
     * An engine event as a log line, with the player's own account name masked as {@code <self>} and their nick as
     * {@code <nick>} ({@link SessionChatLine#maskSelf}). Only the event's name field carries a name.
     */
    private static String masked(SplitEngine.Event e) {
        String line = e.line();
        if (e.name == null || !SessionStatsWatch.isLocalName(e.name)) return line;
        Minecraft mc = Minecraft.getMinecraft();
        String self = mc == null || mc.thePlayer == null ? null : mc.thePlayer.getName();
        boolean account = self != null && e.name.equalsIgnoreCase(self);
        return SessionChatLine.maskSelf(line, account ? e.name : null, account ? null : e.name);
    }

    /** End of the world pass ({@code ModEvents.WORLD_LAST}): the SPLIT label 8-32 blocks out, or CHECK. */
    public void onRenderWorldLast(float partialTicks) {
        try {
            ClientSettings cfg = BedwarsQol.config;
            if (cfg == null || !cfg.splitEnabled) return;
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.theWorld == null || mc.thePlayer == null) return;
            long now = System.currentTimeMillis();
            if (!ENGINE.hasForge() || !HypixelContext.isInActiveBedwarsGame()) return;
            SplitEngine.Cue cue = ENGINE.cue(now, mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ);
            if (cue.where == SplitEngine.Where.WORLD) {
                draw(mc, "§l" + cue.text(), COLOUR);
            } else if (inboundCue(cfg, mc.thePlayer, now)) {
                draw(mc, "§lCHECK", CHECK_COLOUR);
            }
        } catch (Throwable ignored) {
            // a failed draw never breaks the frame
        }
    }

    /**
     * HUD text pass ({@code ModEvents.HUD_TEXT}): the SPLIT cue above the crosshair while the player is within
     * {@link SplitEngine#CROSSHAIR_RANGE} blocks of the forge (or no forge is locked), because at the forge they look
     * at the items or away, not at a label above them. Not while a screen is open.
     */
    public void onRenderHud() {
        try {
            ClientSettings cfg = BedwarsQol.config;
            if (cfg == null || !cfg.splitEnabled) return;
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.theWorld == null || mc.thePlayer == null || mc.currentScreen != null) return;
            if (!HypixelContext.isInActiveBedwarsGame()) return;
            long now = System.currentTimeMillis();
            SplitEngine.Cue cue = ENGINE.cue(now, mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ);
            if (cue.where != SplitEngine.Where.CROSSHAIR) return;
            String text = cue.text();
            ScaledResolution sr = new ScaledResolution(mc);
            float x = sr.getScaledWidth() / 2f - BedwarsQolFont.width(text, HUD_SCALE, BedwarsQolFont.Weight.MEDIUM) / 2f;
            float y = sr.getScaledHeight() / 2f - HUD_CROSSHAIR_OFFSET;
            BedwarsQolFont.draw(text, x, y, HUD_SCALE, COLOUR, true, BedwarsQolFont.Weight.MEDIUM);
        } catch (Throwable ignored) {
            // a failed draw never breaks the frame
        }
    }

    /**
     * A camera-facing label at the forge, like the nametag stats line but with no background, through walls, and
     * with the touched GL state put back as it was.
     */
    private static void draw(Minecraft mc, String text, int colour) {
        RenderManager rm = mc.getRenderManager();
        FontRenderer fr = rm == null ? null : rm.getFontRenderer();
        if (fr == null) return;
        double x = ENGINE.forgeX() - rm.viewerPosX;
        double y = ENGINE.forgeY() + LABEL_HEIGHT - rm.viewerPosY;
        double z = ENGINE.forgeZ() - rm.viewerPosZ;

        boolean lighting = GL11.glIsEnabled(GL11.GL_LIGHTING);
        boolean depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);

        GlStateManager.pushMatrix();
        try {
            GlStateManager.translate((float) x, (float) y, (float) z);
            GL11.glNormal3f(0f, 1f, 0f);
            GlStateManager.rotate(-rm.playerViewY, 0f, 1f, 0f);
            GlStateManager.rotate(rm.playerViewX, 1f, 0f, 0f);
            GlStateManager.scale(-SCALE, -SCALE, SCALE);
            GlStateManager.disableLighting();
            GlStateManager.depthMask(false);
            GlStateManager.disableDepth();
            GlStateManager.enableBlend();
            GlStateManager.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            fr.drawString(text, -fr.getStringWidth(text) / 2, 0, colour);
        } finally {
            if (depthTest) GlStateManager.enableDepth();
            else GlStateManager.disableDepth();
            GlStateManager.depthMask(depthMask);
            if (blend) GlStateManager.enableBlend();
            else GlStateManager.disableBlend();
            if (lighting) GlStateManager.enableLighting();
            else GlStateManager.disableLighting();
            GlStateManager.color(1f, 1f, 1f, 1f);
            GlStateManager.popMatrix();
        }
    }
}

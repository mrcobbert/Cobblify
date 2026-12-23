package com.bedwarsqol.spotify;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.gui.SettingsGui;
import com.bedwarsqol.hud.BedwarsHudRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.PositionedSoundRecord;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import java.io.File;
import java.util.Locale;

/**
 * The Spotify module in the game: runs the helper while the module is on, and holds what the card shows. It works on the
 * client tick, which stands still while a recording plays. Client thread. No text of a song leaves this class except
 * to be drawn: never into a log, a setting or a recording.
 */
public final class Spotify {

    private static final Spotify INSTANCE = new Spotify(System.getProperty("os.name", "").toLowerCase(Locale.ROOT),
            new File(new File(System.getProperty("user.home"), ".cobblify"), "media"));

    /** In Minecraft's Controls, unbound at first; one for each of {@link SpotifyCard#BUTTONS}. */
    public static final KeyBinding[] KEYS = {key("Spotify Previous Song"), key("Spotify Play/Pause"),
            key("Spotify Next Song"), key("Spotify Quiet")};
    /** A longer gap between two ticks means the game stood still for the module: a recording played. */
    private static final long STOOD_STILL = 1_000_000_000L;

    private final boolean mac;
    private final SpotifyHelperFiles files;
    /** The dev client's bridge puts its own here, to play a song without Spotify. */
    private SpotifyHelper helper;
    private final SpotifyAsk ask = new SpotifyAsk();
    private final SpotifyCovers covers = new SpotifyCovers(SpotifyCover::load);
    private final SpotifyControls controls = new SpotifyControls(command -> helper.send(command));
    private SongState song = SongState.NOTHING;
    private boolean begun;
    private boolean on;
    /** The helper was started since the module went on. */
    private boolean started;
    private long tickedAt;

    private static KeyBinding key(String name) {
        return new KeyBinding(name, Keyboard.KEY_NONE, "Cobblify");
    }

    Spotify(String os, File folder) {
        mac = os.startsWith("mac");
        boolean windows = os.startsWith("windows");
        files = new SpotifyHelperFiles(folder, windows, SpotifyHelperFiles.jar());
        helper = new SpotifyHelper(mac || windows ? files : () -> null, SpotifyHelper.inFolder(folder, windows));
    }

    public static Spotify get() {
        return INSTANCE;
    }

    public void onClientTick(Minecraft mc) {
        ClientSettings cfg = BedwarsQol.config;
        if (mc == null || cfg == null) return;
        long now = System.nanoTime();
        lifecycle(mc, cfg.spotifyEnabled, now);
        helper.tick(now);
        song = helper.song();
        covers.tick(song, helper.takeCover(), now);
        if (controls.held() && (!open(mc, song) || !Mouse.isButtonDown(0))) controls.release();
        keys(now);
        controls.tick(now);
        tickedAt = now;
    }

    /** Every press counts, but one made while the module was off or a recording played is forgotten. */
    private void keys(long now) {
        boolean heard = on && now - tickedAt < STOOD_STILL;
        for (int i = 0; i < KEYS.length; i++) {
            while (KEYS[i].isPressed()) {
                if (heard) controls.press(SpotifyCard.BUTTONS[i], song, now);
            }
        }
    }

    /**
     * A left click while the chat is open. The card takes it wherever it is hit, so nothing in the chat behind it is
     * clicked; a card without buttons takes none.
     */
    public boolean click(Minecraft mc, int guiX, int guiY) {
        if (!on || !open(mc, song)) return false;
        float[] at = BedwarsHudRenderer.spotifyPoint(mc, guiX + 0.5f, guiY + 0.5f);
        SpotifyCard.Part part = at == null ? null : SpotifyCard.at(at[0], at[1], song);
        if (part == null) return false;
        long now = System.nanoTime();
        if (part == SpotifyCard.Part.VOLUME) {
            controls.grab(SpotifyCard.volumeAt(at[0]), now);
        } else if (controls.press(part, song, now)) {
            mc.getSoundHandler().playSound(PositionedSoundRecord.create(new ResourceLocation("gui.button.press"), 1.0F));
        }
        return true;
    }

    /**
     * Switched on by the player: at once, so macOS puts its question while the settings are open. On from before: with
     * the first world. A level that a killed helper still owes comes back when the game starts, module on or off.
     */
    private void lifecycle(Minecraft mc, boolean enabled, long now) {
        boolean switchedOn = begun && enabled && !on;
        if (!begun && files.owesALevel()) helper.restore(now);
        if (on && !enabled) {
            helper.stop();
            started = false;
        }
        begun = true;
        on = enabled;
        if (!on) return;
        if (switchedOn || !started && mc.theWorld != null) {
            started = true;
            start(switchedOn && mac, now);
        } else if (started && mac && ask.due(song.permission, calm(mc), now)) {
            start(true, now);
        }
    }

    private void start(boolean mayAsk, long now) {
        helper.start(mayAsk, now);
        if (mayAsk) ask.asked(now);
    }

    /** Not in play: the settings or the game menu are open. */
    private static boolean calm(Minecraft mc) {
        return mc.currentScreen instanceof SettingsGui || mc.currentScreen instanceof GuiIngameMenu;
    }

    // ----- what the card shows -----

    public SongState song() {
        return song;
    }

    public int[] cover(long now) {
        return covers.current(now);
    }

    public int volume(long now) {
        return controls.volume(song, now);
    }

    public boolean quiet(long now) {
        return controls.quiet(song, now);
    }

    /** Buttons and slider show: the chat is open, and the helper offers something. */
    public boolean open(Minecraft mc, SongState s) {
        return mc.currentScreen instanceof GuiChat && s.controls();
    }

    /** What the mouse is on this frame, or null; a held slider follows the mouse wherever it goes. */
    public SpotifyCard.Part pointer(Minecraft mc) {
        ScaledResolution r = new ScaledResolution(mc);
        float mx = Mouse.getX() * r.getScaledWidth() / (float) mc.displayWidth;
        float my = r.getScaledHeight() - (Mouse.getY() + 1) * r.getScaledHeight() / (float) mc.displayHeight;
        float[] at = BedwarsHudRenderer.spotifyPoint(mc, mx, my);
        if (at == null) return null;
        if (controls.held()) {
            controls.drag(SpotifyCard.volumeAt(at[0]));
            return SpotifyCard.Part.VOLUME;
        }
        return SpotifyCard.at(at[0], at[1], song);
    }
}

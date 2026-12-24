package com.bedwarsqol.spotify;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.settings.KeyBinding;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.lwjgl.input.Keyboard;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** TASK A1, A2, A4, A13, A17: when the helper runs and what a key sends, against {@link FakeSpotifyHelper}. */
public class SpotifyTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final List<List<String>> starts = Collections.synchronizedList(new ArrayList<List<String>>());
    private final List<Process> processes = Collections.synchronizedList(new ArrayList<Process>());
    private ClientSettings before;
    private Minecraft mc;
    private WorldClient world;
    private Spotify spotify;
    private File log;

    @Before
    public void aModuleWithAFakeHelper() throws Exception {
        before = BedwarsQol.config;
        BedwarsQol.config = new ClientSettings();
        mc = (Minecraft) allocate(Mc.class);
        world = (WorldClient) allocate(WorldClient.class);
        log = tmp.newFile("log");
        for (KeyBinding k : Spotify.KEYS) {
            while (k.isPressed()) {
                // left over from another test
            }
        }
        make("mac os x");
    }

    @After
    public void end() {
        BedwarsQol.config = before;
        for (Process p : processes) {
            p.destroyForcibly();
        }
        for (KeyBinding k : Spotify.KEYS) {
            k.setKeyCode(Keyboard.KEY_NONE);
        }
        KeyBinding.resetKeyBindingArrayAndHash();
    }

    static final class Mc extends Minecraft {
        Mc() {
            super(null); // never run
        }
    }

    private static Object allocate(Class<?> type) throws Exception {
        Class<?> u = Class.forName("sun.misc.Unsafe");
        Field f = u.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return u.getMethod("allocateInstance", Class.class).invoke(f.get(null), type);
    }

    private void make(String os) throws Exception {
        make(os, "good");
    }

    private void make(String os, final String mode) throws Exception {
        spotify = new Spotify(os, tmp.getRoot());
        final String java = new File(System.getProperty("java.home"), "bin/java").getAbsolutePath();
        Field helper = Spotify.class.getDeclaredField("helper");
        helper.setAccessible(true);
        helper.set(spotify, new SpotifyHelper(
                () -> Arrays.asList(java, "-Xshare:auto", "-cp", System.getProperty("java.class.path"),
                        FakeSpotifyHelper.class.getName(), mode, log.getAbsolutePath()),
                command -> {
                    starts.add(new ArrayList<String>(command.subList(7, command.size())));
                    Process p = new ProcessBuilder(command).start();
                    processes.add(p);
                    return p;
                }));
    }

    private void tick() {
        spotify.onClientTick(mc);
    }

    private void until(String what, Callable<Boolean> done) throws Exception {
        long end = System.nanoTime() + 15_000_000_000L;
        while (!done.call()) {
            assertTrue(what, System.nanoTime() < end);
            tick();
            Thread.sleep(5);
        }
    }

    private void press(int key, int code) {
        Spotify.KEYS[key].setKeyCode(code);
        KeyBinding.resetKeyBindingArrayAndHash();
        KeyBinding.onTick(code);
    }

    private List<String> commands() throws Exception {
        List<String> out = new ArrayList<String>(Files.readAllLines(log.toPath()));
        out.removeIf(l -> l.startsWith("start"));
        return out;
    }

    @Test
    public void theKeysInMinecraftsControls() {
        List<String> names = new ArrayList<String>();
        for (KeyBinding k : Spotify.KEYS) {
            names.add(k.getKeyDescription());
            assertEquals("Cobblify", k.getKeyCategory());
            assertEquals("unbound", Keyboard.KEY_NONE, k.getKeyCodeDefault());
        }
        assertEquals(Arrays.asList("Spotify Previous Song", "Spotify Play/Pause", "Spotify Next Song", "Spotify Quiet"), names);
        assertEquals("a key for each button", SpotifyCard.BUTTONS.length, names.size());
    }

    @Test
    public void offItNeverStarts() throws Exception {
        mc.theWorld = world;
        for (int i = 0; i < 20; i++) {
            tick();
            Thread.sleep(2);
        }
        assertEquals(Collections.emptyList(), starts);
        assertFalse(spotify.song().visible());
    }

    @Test
    public void onFromBeforeItStartsWithTheFirstWorldAndDoesNotAsk() throws Exception {
        BedwarsQol.config.spotifyEnabled = true;
        tick();
        tick();
        Thread.sleep(50);
        assertEquals("not in the main menu", Collections.emptyList(), starts);
        mc.theWorld = world;
        until("the song", () -> spotify.song().visible());
        mc.theWorld = null; // a change of server
        tick();
        mc.theWorld = world;
        tick();
        assertEquals("once", Collections.singletonList(Collections.<String>emptyList()), starts);
        BedwarsQol.config.spotifyEnabled = false;
        tick();
        assertFalse(spotify.song().visible());
        until("it ends", () -> !processes.get(0).isAlive());
    }

    @Test
    public void switchedOnItStartsAtOnceAndOnlyTheMacAsksInAMenuWithoutLosingTheSong() throws Exception {
        for (String os : new String[] {"mac os x", "windows 11"}) {
            starts.clear();
            make(os, "undecided");
            tick();
            BedwarsQol.config.spotifyEnabled = true;
            mc.currentScreen = null;
            until("the song", () -> spotify.song().visible());
            for (int i = 0; i < 20; i++) {
                tick();
                Thread.sleep(2);
            }
            assertEquals("not in play", Collections.emptyList(), commands());
            mc.currentScreen = new GuiIngameMenu();
            boolean mac = os.startsWith("mac");
            if (mac) until("the buttons", () -> spotify.song().controls());
            for (int i = 0; i < 20; i++) {
                assertTrue("the song stays", spotify.song().visible());
                tick();
                Thread.sleep(2);
            }
            assertEquals(mac ? Collections.singletonList("ask") : Collections.emptyList(), commands());
            assertEquals("never started again", Collections.singletonList(Collections.<String>emptyList()), starts);
            BedwarsQol.config.spotifyEnabled = false;
            until("it ends", () -> commands().contains("end"));
            assertTrue(log.delete());
        }
    }

    @Test
    public void aSongThatPlayedBeforeTheModuleWentOnIsNeverAnEmptyScreen() throws Exception {
        make("mac os x", "blocked");
        tick();
        BedwarsQol.config.spotifyEnabled = true;
        until("the card", () -> spotify.song().visible());
        assertTrue("it says what is missing", spotify.song().blocked());
        mc.currentScreen = new GuiIngameMenu();
        until("the song, once allowed", () -> spotify.song().controls());
        assertFalse(spotify.song().blocked());
        assertEquals(FakeSpotifyHelper.TITLE, SpotifyCard.title(spotify.song()));
    }

    @Test
    public void aLevelStillOwedComesBackWithTheModuleOff() throws Exception {
        assertTrue(new File(tmp.getRoot(), "quiet").createNewFile());
        until("started", () -> !starts.isEmpty());
        assertEquals(Collections.singletonList("--restore"), starts.get(0));
    }

    @Test
    public void theKeysAndWhichPressesCount() throws Exception {
        BedwarsQol.config.spotifyEnabled = true;
        mc.theWorld = world;
        press(2, Keyboard.KEY_N);
        until("the song", () -> spotify.song().visible());
        assertEquals("pressed before there was a song", Collections.emptyList(), commands());

        press(2, Keyboard.KEY_N);
        KeyBinding.onTick(Keyboard.KEY_N);
        press(0, Keyboard.KEY_B);
        press(1, Keyboard.KEY_M);
        press(3, Keyboard.KEY_COMMA);
        until("sent", () -> commands().size() == 5);
        assertEquals(Arrays.asList("previous", "toggle", "next", "next", "quiet on"), commands());

        until("quiet", () -> spotify.song().quiet);
        KeyBinding.onTick(Keyboard.KEY_N);
        Thread.sleep(1100); // a recording plays: no tick, but the keys are counted
        for (int i = 0; i < 20; i++) {
            tick();
            Thread.sleep(5);
        }
        assertEquals("forgotten", 5, commands().size());
    }
}

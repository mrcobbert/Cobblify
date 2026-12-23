package com.bedwarsqol.spotify;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** {@link SpotifyHelper} against {@link FakeSpotifyHelper}, a real child process (TASK A2, A12, A14, A15, A19). */
public class SpotifyHelperTest {

    private static final long SECOND = 1_000_000_000L;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final List<Process> processes = Collections.synchronizedList(new ArrayList<Process>());
    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();
    private PrintStream out;
    private PrintStream err;
    private File log;
    private SpotifyHelper helper;

    @Before
    public void listen() throws IOException {
        log = tmp.newFile("log");
        out = System.out;
        err = System.err;
        System.setOut(new PrintStream(printed, true));
        System.setErr(new PrintStream(printed, true));
    }

    @After
    public void noSongTextLeftTheHelper() {
        System.setOut(out);
        System.setErr(err);
        if (helper != null) {
            helper.stop();
        }
        for (Process p : processes) {
            p.destroyForcibly();
        }
        assertFalse("a title in the game's log", printed.toString().contains("Marker"));
    }

    private SpotifyHelper with(final String mode) {
        final String java = new File(System.getProperty("java.home"), "bin/java").getAbsolutePath();
        helper = new SpotifyHelper(
                () -> Arrays.asList(java, "-Xshare:auto", "-cp", System.getProperty("java.class.path"),
                        FakeSpotifyHelper.class.getName(), mode, log.getAbsolutePath()),
                command -> {
                    Process p = new ProcessBuilder(command).start();
                    processes.add(p);
                    return p;
                });
        return helper;
    }

    private static void until(String what, Callable<Boolean> done) throws Exception {
        long end = System.nanoTime() + 15 * SECOND;
        while (!done.call()) {
            assertTrue(what, System.nanoTime() < end);
            Thread.sleep(5);
        }
    }

    private List<String> log() throws IOException {
        return Files.readAllLines(log.toPath());
    }

    private void untilOver() throws Exception {
        final int n = processes.size() - 1;
        until("it is over", () -> !processes.get(n).isAlive());
        Thread.sleep(50); // the reader's own end
    }

    @Test
    public void aSongAndTheCommands() throws Exception {
        SpotifyHelper h = with("good");
        assertFalse(h.song().visible());
        h.start(false, System.nanoTime());
        until("the song", () -> h.song().visible());
        assertEquals(FakeSpotifyHelper.TITLE, h.song().title);
        assertEquals(70, h.song().volume);
        h.send(SpotifyProtocol.NEXT);
        h.send(SpotifyProtocol.volume(140));
        h.send(SpotifyProtocol.quiet(true));
        until("quiet", () -> h.song().quiet);
        h.stop();
        assertFalse("nothing is shown any more", h.song().visible());
        until("it ends", () -> !processes.get(0).isAlive());
        assertEquals(Arrays.asList("start []", "next", "volume 100", "quiet on", "end"), log());
    }

    @Test
    public void junkIsNothing() throws Exception {
        for (String mode : new String[]{"junk", "flood"}) {
            SpotifyHelper h = with(mode);
            h.start(false, System.nanoTime());
            until(mode, () -> h.song().visible());
            h.stop();
        }
    }

    @Test
    public void threeRestartsAndNoMore() throws Exception {
        SpotifyHelper h = with("crash");
        long now = System.nanoTime();
        h.start(false, now);
        for (long wait : new long[]{2, 10, 30}) {
            until("started", () -> !processes.isEmpty());
            int n = processes.size();
            untilOver();
            h.tick(now);
            h.tick(now + wait * SECOND - 1);
            Thread.sleep(50);
            assertEquals("not before " + wait + " s", n, processes.size());
            now += wait * SECOND;
            h.tick(now);
            until("again after " + wait + " s", () -> processes.size() == n + 1);
        }
        untilOver();
        h.tick(now);
        h.tick(now + 1000 * SECOND);
        Thread.sleep(100);
        assertEquals(4, processes.size());
        assertFalse(h.active());
    }

    @Test
    public void aSilentOneIsKilled() throws Exception {
        SpotifyHelper h = with("silent");
        long now = System.nanoTime();
        h.start(false, now);
        until("started", () -> !processes.isEmpty());
        for (int s = 1; s <= 14; s++) {
            h.tick(now + s * SECOND);
        }
        Thread.sleep(50);
        assertTrue(processes.get(0).isAlive());
        h.tick(now + 16 * SECOND);
        until("killed", () -> !processes.get(0).isAlive());
    }

    @Test
    public void aComputerThatSleptIsNotASilentHelper() throws Exception {
        SpotifyHelper h = with("silent");
        long now = System.nanoTime();
        h.start(false, now);
        until("started", () -> !processes.isEmpty());
        h.tick(now + SECOND);
        now += 8 * 3600 * SECOND;
        for (int s = 0; s <= 14; s++) {
            h.tick(now + s * SECOND);
        }
        Thread.sleep(50);
        assertTrue(processes.get(0).isAlive());
        h.tick(now + 16 * SECOND);
        until("killed after its own 15 seconds", () -> !processes.get(0).isAlive());
    }

    @Test
    public void oneThatDoesNotGoIsKilled() throws Exception {
        SpotifyHelper h = with("stays");
        h.start(false, System.nanoTime());
        until("the song", () -> h.song().visible());
        long start = System.nanoTime();
        h.stop();
        until("killed", () -> !processes.get(0).isAlive());
        assertTrue(System.nanoTime() - start < 4 * SECOND);
    }

    @Test
    public void anotherVersionIsNotStartedAgain() throws Exception {
        SpotifyHelper h = with("other");
        long now = System.nanoTime();
        h.start(false, now);
        until("started", () -> !processes.isEmpty());
        untilOver();
        h.tick(now);
        h.tick(now + 100 * SECOND);
        assertFalse(h.active());
        assertEquals(1, processes.size());
    }

    @Test
    public void noProgramAndNoStart() throws Exception {
        final int[] asked = new int[1];
        SpotifyHelper none = new SpotifyHelper(() -> {
            asked[0]++;
            return null;
        }, command -> {
            throw new AssertionError("nothing to start");
        });
        none.start(false, 0);
        until("asked", () -> {
            none.tick(0);
            return !none.active();
        });
        none.tick(100 * SECOND);
        assertEquals(1, asked[0]);

        SpotifyHelper blocked = new SpotifyHelper(() -> Collections.singletonList("x"), command -> {
            throw new IOException("access denied " + FakeSpotifyHelper.TITLE);
        });
        blocked.start(false, 0);
        blocked.send(SpotifyProtocol.NEXT);
        assertFalse(blocked.song().visible());
        assertNull(blocked.takeCover());
        blocked.stop();
    }

    @Test
    public void itsArguments() throws Exception {
        SpotifyHelper h = with("good");
        h.start(true, 0);
        until("asks", () -> log().contains("start [--ask]"));
        h.stop();
        h.restore(0);
        until("restores", () -> log().contains("start [--restore]"));
        h.tick(100 * SECOND);
        assertTrue("restoring may take long without a word", processes.get(1).isAlive());
    }

    @Test
    public void theEnvironmentIsSmall() {
        Map<String, String> all = new HashMap<String, String>();
        all.put("HOME", "h");
        all.put("SYSTEMROOT", "w");
        all.put("Path", "p");
        all.put("PATH", "p");
        all.put("DYLD_INSERT_LIBRARIES", "x");
        all.put("TOKEN", "secret");
        assertEquals(Collections.singletonMap("HOME", "h"), SpotifyHelper.environment(all, false));
        assertEquals(Collections.singletonMap("SystemRoot", "w"), SpotifyHelper.environment(all, true));
    }
}

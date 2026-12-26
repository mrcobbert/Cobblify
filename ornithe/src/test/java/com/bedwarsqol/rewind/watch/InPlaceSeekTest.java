package com.bedwarsqol.rewind.watch;

import net.minecraft.block.Block;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * A jump back that keeps the world ({@link WorldHistory}, {@link KeptWorld}) must land in the state a full replay
 * from tick 0 has there. Both run in {@link HeadlessGame} (vanilla's own world, entities, scoreboard and GUI state; no
 * renderer), one after the other, and {@link GameState} compares them at every target: blocks, block entities,
 * entities, inventory, scoreboard, tab list, chat, titles, time, border, maps, camera. What may differ is named there.
 *
 * <p>The staged recordings are player data: {@code COBBLIFY_REWIND_JUMPS=<folder of .cbr files>} runs them, and the
 * output is counts only, numbered by position. Run: {@code cd ornithe && COBBLIFY_REWIND_JUMPS=<folder> ./gradlew test
 * --no-daemon --tests '*InPlaceSeekTest'}.
 */
public class InPlaceSeekTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @BeforeClass
    public static void vanilla() {
        HeadlessGame.bootstrap();
    }

    private interface Source {
        LoadedRecording open() throws IOException;
    }

    /** What the full replay shows at each of {@code targets}. */
    private static Map<Long, GameState> replayed(Source source, TreeSet<Long> targets) throws Exception {
        Map<Long, GameState> states = new HashMap<Long, GameState>();
        try (HeadlessGame g = new HeadlessGame()) {
            g.ops.alwaysRebuild = true;
            g.open(source.open());
            for (long t : targets) { // ascending: one replay passes them all
                g.seek(t);
                states.put(t, GameState.of(g));
            }
        }
        return states;
    }

    private static LoadedRecording withHistory(LoadedRecording r) {
        r.workOutHistory(state -> Block.BLOCK_STATE_IDS.getByValue(state) != null);
        assertTrue("history", r.history() != null);
        return r;
    }

    /** Goes back to {@code target}, in place if the history has a mark for it, and compares. */
    private static boolean jump(HeadlessGame g, long target, Map<Long, GameState> want, String name) {
        long from = g.session.ticks().ticksRun();
        int kept = g.ops.worldsKept;
        int rebuilt = g.ops.newConnections;
        int cards = g.ops.cards;
        boolean can = g.ops.recording.history().markFor(target, from) >= 0;
        g.seek(target);
        String jump = name + ": " + from + " to " + target;
        assertEquals(jump + " keeps the world", can ? 1 : 0, g.ops.worldsKept - kept);
        assertEquals(jump + " rebuilds", can ? 0 : 1, g.ops.newConnections - rebuilt);
        assertEquals(jump + " shows the loading card", can ? 0 : 1, g.ops.cards - cards);
        assertEquals(jump, Collections.<String, Integer>emptyMap(), want.get(target).differences(GameState.of(g)));
        return can;
    }

    // ------------------------------------------------------------------ made-up recordings

    @Test
    public void everyJumpBackLandsInTheStateAFullReplayHas() throws Exception {
        for (long seed = 1; seed <= 6; seed++) {
            File dir = tmp.newFolder();
            long s = seed;
            LoadedRecording first = SyntheticGame.write(dir, s);
            long end = first.timeline().endTick();
            long start = first.timeline().startTick();
            Source again = () -> LoadedRecording.load(only(dir, ".cbr"), only(dir, ".json"));
            first.close();

            Random random = new Random(seed);
            TreeSet<Long> targets = new TreeSet<Long>();
            for (int i = 0; i < 14; i++) {
                targets.add(start + 1 + (long) (random.nextDouble() * (end - start - 60)));
            }
            long late = end - 40;
            for (int i = 1; i <= 6; i++) {
                targets.add(late - i);
            }
            Map<Long, GameState> want = replayed(again, targets);

            try (HeadlessGame g = new HeadlessGame()) {
                g.open(withHistory(again.open()));
                assertEquals("everything in it is understood", 0, g.ops.recording.history().unusableWorlds());
                g.seek(late);
                for (int i = 1; i <= 6; i++) { // the Down arrow, held
                    assertTrue(jump(g, late - i, want, "seed " + seed));
                }
                int kept = 0;
                List<Long> rest = new ArrayList<Long>(targets.headSet(late - 6));
                Collections.reverse(rest);
                for (long t : rest) { // some of them from a stop on the way
                    if (random.nextBoolean()) {
                        g.seek(Math.min(end, t + 30 + random.nextInt(200)));
                    }
                    if (t < g.session.ticks().ticksRun()) {
                        kept += jump(g, t, want, "seed " + seed) ? 1 : 0;
                    }
                }
                assertTrue("most jumps stay in one recorded world: " + kept, kept >= rest.size() / 2);
                assertFalse(HeadlessGame.failedParts().keySet().stream().anyMatch(p -> !(p instanceof ViewPart)));
            }
        }
    }

    private static File only(File dir, String end) {
        File[] f = dir.listFiles((d, name) -> name.endsWith(end));
        assertEquals(1, f == null ? 0 : f.length);
        return f[0];
    }

    // ------------------------------------------------------------------ real recordings, counts only

    @Test
    public void everyJumpBackInRealRecordingsLandsInTheStateAFullReplayHas() throws Exception {
        String folder = System.getenv("COBBLIFY_REWIND_JUMPS");
        Assume.assumeTrue("set COBBLIFY_REWIND_JUMPS to a folder of .cbr files to run", folder != null);
        File[] files = new File(folder).listFiles((d, name) -> name.endsWith(".cbr"));
        Assume.assumeTrue("no .cbr files", files != null && files.length > 0);
        Arrays.sort(files);
        List<String> wrong = new ArrayList<String>();
        for (int f = 0; f < files.length; f++) {
            File cbr = files[f];
            File json = new File(cbr.getPath().replace(".cbr", ".json"));
            Source source = () -> LoadedRecording.load(cbr, json);
            LoadedRecording r = source.open();
            if (r.problem() != null) {
                System.out.println("rewind jumps file " + (f + 1) + ": not playable");
                continue;
            }
            long start = r.timeline().startTick();
            long end = r.timeline().endTick();
            r.close();
            Random random = new Random(5);
            TreeSet<Long> targets = new TreeSet<Long>();
            for (int i = 0; i < 12; i++) {
                targets.add(start + (long) (random.nextDouble() * (end - start - 10)));
            }
            long late = start + (end - start) * 9 / 10;
            for (long back : new long[]{1, 2, 3, 4, 5, 100, 700}) {
                targets.add(Math.max(start, late - back));
            }
            Map<Long, GameState> want = replayed(source, targets);
            Map<Long, GameState> again = replayed(source, targets);
            int kept = 0;
            int rebuilt = 0;
            long keptMs = 0;
            long slowest = 0;
            try (HeadlessGame g = new HeadlessGame()) {
                g.open(withHistory(source.open()));
                g.seek(late);
                List<Long> order = new ArrayList<Long>(targets);
                Collections.reverse(order);
                for (long t : order) {
                    if (t >= g.session.ticks().ticksRun()) {
                        g.seek(Math.min(end, t + 50));
                    }
                    long from = g.session.ticks().ticksRun();
                    int connections = g.ops.newConnections;
                    long nanos = System.nanoTime();
                    g.seek(t);
                    long ms = (System.nanoTime() - nanos) / 1_000_000;
                    if (g.ops.newConnections > connections) {
                        rebuilt++;
                    } else {
                        kept++;
                        keptMs += ms;
                        slowest = Math.max(slowest, ms);
                    }
                    Map<String, Integer> d = want.get(t).differences(GameState.of(g),
                            want.get(t).rolled(again.get(t)));
                    if (!d.isEmpty()) {
                        wrong.add("file " + (f + 1) + ": " + from + " to " + t + " " + d);
                    }
                }
            }
            System.out.println("rewind jumps file " + (f + 1) + ": ticks=" + end + " kept=" + kept + " rebuilt="
                    + rebuilt + " meanMs=" + (kept == 0 ? 0 : keptMs / kept) + " slowestMs=" + slowest);
        }
        assertEquals(wrong.toString(), 0, wrong.size());
    }
}

package com.bedwarsqol.stats;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.harness.FakeStatsBackend;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * A5, part 1 (game seam, phase 2): a second game is described by its own {@link StatsGame} alone, with no edit to
 * a Bed Wars class. The test-only {@link SecondGame} below gets its own backend route segment (asserted against
 * the requests {@link FakeStatsBackend} recorded) and, in {@link StatsCache}, its own entries for the same player
 * and its own disk file, separate from Bed Wars' entries and {@code cobblify-stats-cache-v2.json}. A lobby batch
 * holding both games' lookups for one name goes out as one request per game, never one mixed request.
 *
 * <p>{@code StatsCache} starts threads and loads its file in a static initialiser, so the cache scenario runs in
 * fresh JVMs (as {@code StatsCacheFileTest} does): one fetches and saves, a second loads the saved files.
 */
public class StatsGameSeamTest {

    static final SecondGame SECOND = new SecondGame();
    static final String SECOND_FILE = "cobblify-test-game-cache.json";
    static final String BEDWARS_FILE = "cobblify-stats-cache-v2.json";
    static final String PLAYER = "a1b2c3d4-0000-4000-8000-0000000000aa";

    // ---- route ----

    @Test
    public void bedWarsIsDescribedByItsStatsGame() {
        assertEquals("bedwars", BedwarsStatsGame.INSTANCE.id());
        assertEquals("bedwars", BedwarsStatsGame.INSTANCE.route());
        assertEquals(BEDWARS_FILE, BedwarsStatsGame.INSTANCE.cacheFileName());
    }

    @Test
    public void aSecondGameFetchesFromItsOwnRouteAndParsesThroughItsGame() throws Exception {
        FakeStatsBackend backend = new FakeStatsBackend(0, 0);
        backend.serveRoute(SECOND.route());
        backend.start();
        try {
            String base = backend.baseUrl();
            SecondStats one = ScraperBackendClient.fetch(SECOND, "Steve", base, "tok", false, null, null, false);
            assertEquals("GET /testgame/Steve", lastLine(backend));
            assertEquals("Steve OK wins=100", one.describe());

            ScraperBackendClient.fetch(SECOND, "Steve", base, "tok", true, null, null, true);
            assertEquals("GET /testgame/Steve?fresh=1&prio=1", lastLine(backend));

            final List<String> streamed = Collections.synchronizedList(new ArrayList<String>());
            ScraperBackendClient.fetchBatchStreaming(SECOND, Arrays.asList("Alice", "Bob"), base, "tok",
                    (n, s) -> streamed.add(n + ":" + s.describe()), null, null, false);
            assertEquals("GET /testgame/batch?names=Alice,Bob", lastLine(backend));
            List<String> sorted = new ArrayList<String>(streamed);
            Collections.sort(sorted);
            assertEquals(Arrays.asList("Alice:Alice OK wins=100", "Bob:Bob OK wins=100"), sorted);

            // The same lookup through Bed Wars' game still goes to /bedwars/.
            BedwarsStats bw = ScraperBackendClient.fetch(BedwarsStatsGame.INSTANCE, "Steve", base, "tok", false,
                    null, null, false);
            assertEquals("GET /bedwars/Steve", lastLine(backend));
            assertEquals(StatsState.OK, bw.state);
            assertEquals(FakeStatsBackend.EXPECTED_FKDR, bw.fkdr, 1e-9);
        } finally {
            backend.stop();
        }
    }

    // ---- cache ----

    /** What the fetching JVM reports: each game's entry for the same player, the requests, each saved file. */
    static final List<String> EXPECTED_FETCHED = Arrays.asList(
            "bedwars " + PLAYER + " = BedwarsStats OK Steve fkdr=4.00",
            "second " + PLAYER + " = SecondStats Steve OK wins=100",
            "bedwars name:alex = BedwarsStats OK Alex fkdr=4.00",
            "second name:alex = SecondStats Alex OK wins=100",
            "request GET /bedwars/Steve?prio=1",
            "request GET /bedwars/batch?names=Alex",
            "request GET /testgame/Steve?prio=1",
            "request GET /testgame/batch?names=Alex",
            "files [" + BEDWARS_FILE + ", " + SECOND_FILE + "]",
            BEDWARS_FILE + " " + PLAYER + " [uuid, state, displayName, rankPrefix, rankCode, overall, solo, doubles,"
                    + " threes, fours, timestamp]",
            BEDWARS_FILE + " name:alex [uuid, state, displayName, rankPrefix, rankCode, overall, solo, doubles,"
                    + " threes, fours, timestamp]",
            SECOND_FILE + " " + PLAYER + " [uuid, state, displayName, wins, timestamp]",
            SECOND_FILE + " name:alex [uuid, state, displayName, wins, timestamp]");

    /** What a fresh JVM loads back from the two files, with no backend configured. */
    static final List<String> EXPECTED_LOADED = Arrays.asList(
            "bedwars " + PLAYER + " = BedwarsStats OK Steve fkdr=4.00",
            "second " + PLAYER + " = SecondStats Steve OK wins=100",
            "bedwars name:alex = BedwarsStats OK Alex fkdr=4.00",
            "second name:alex = SecondStats Alex OK wins=100");

    @Test(timeout = 120_000)
    public void aSecondGameKeepsItsOwnCacheEntriesAndFileForTheSamePlayer() throws Exception {
        File configDir = Files.createTempDirectory("cobblify-seam-test").toFile();

        File fetched = File.createTempFile("cobblify-seam-fetch", ".txt");
        runScenario(configDir, "fetch", fetched);
        assertEquals(EXPECTED_FETCHED, Files.readAllLines(fetched.toPath(), StandardCharsets.UTF_8));

        File loaded = File.createTempFile("cobblify-seam-load", ".txt");
        runScenario(configDir, "load", loaded);
        assertEquals(EXPECTED_LOADED, Files.readAllLines(loaded.toPath(), StandardCharsets.UTF_8));
    }

    private static void runScenario(File configDir, String phase, File report) throws Exception {
        List<String> cmd = new ArrayList<String>();
        cmd.add(new File(System.getProperty("java.home"), "bin/java").getAbsolutePath());
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add("-Dcobblify.test.configDir=" + configDir.getAbsolutePath());
        cmd.add(Scenario.class.getName());
        cmd.add(phase);
        cmd.add(report.getAbsolutePath());
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        StringBuilder all = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) all.append(line).append('\n');
        }
        int exit = p.waitFor();
        assertEquals(phase + " scenario (exit " + exit + "):\n" + all, 0, exit);
        assertTrue(all.toString(), all.toString().contains("SCENARIO OK"));
    }

    private static String lastLine(FakeStatsBackend backend) {
        List<FakeStatsBackend.RecordedRequest> all = backend.recordedRequests();
        return all.get(all.size() - 1).line();
    }

    /** Runs in a fresh JVM: {@code fetch} looks the same player up in both games and saves; {@code load} reads back. */
    public static final class Scenario {
        public static void main(String[] args) throws Exception {
            FakeStatsBackend backend = null;
            try {
                UUID player = UUID.fromString(PLAYER);
                List<String> out = new ArrayList<String>();
                if ("fetch".equals(args[0])) {
                    backend = new FakeStatsBackend(0, 0);
                    backend.serveRoute(SECOND.route());
                    backend.start();
                    ClientSettings cfg = new ClientSettings();
                    cfg.statsBackendUrl = backend.baseUrl();
                    cfg.statsBackendToken = "scenario";
                    BedwarsQol.config = cfg;

                    StatsCache.fetchNow(player, "Steve", false);
                    StatsCache.fetchNow(SECOND, player, "Steve", false);
                    // Both background lookups for one name, coalesced into one drain by the dispatcher.
                    StatsCache.ensureFetchedByName(SECOND, "Alex", StatsCache.PRIORITY_TAB);
                    StatsCache.ensureFetchedByName("Alex", StatsCache.PRIORITY_TAB);
                    long until = System.currentTimeMillis() + 20_000;
                    while (StatsCache.getCachedByName("Alex") == null
                            || StatsCache.getCachedByName(SECOND, "Alex") == null) {
                        if (System.currentTimeMillis() > until) throw new AssertionError("Alex never resolved");
                        Thread.sleep(5);
                    }
                    describeEntries(out, player);
                    List<String> requests = new ArrayList<String>();
                    for (FakeStatsBackend.RecordedRequest r : backend.recordedRequests()) {
                        requests.add("request " + r.line());
                    }
                    Collections.sort(requests);
                    out.addAll(requests);

                    Method flush = StatsCache.class.getDeclaredMethod("flush");
                    flush.setAccessible(true);
                    flush.invoke(null);
                    File dir = new File(System.getProperty("cobblify.test.configDir"));
                    String[] files = dir.list();
                    Arrays.sort(files);
                    out.add("files " + Arrays.asList(files));
                    describeFile(out, new File(dir, BEDWARS_FILE));
                    describeFile(out, new File(dir, SECOND_FILE));
                } else {
                    describeEntries(out, player);
                }
                write(new File(args[1]), String.join("\n", out) + "\n");
                System.out.println("SCENARIO OK");
                System.exit(0);
            } catch (Throwable t) {
                System.out.println("SCENARIO FAILED " + t);
                t.printStackTrace(System.out);
                System.exit(1);
            } finally {
                if (backend != null) backend.stop();
            }
        }

        private static void describeEntries(List<String> out, UUID player) {
            out.add("bedwars " + PLAYER + " = " + describe(StatsCache.getCached(player)));
            out.add("second " + PLAYER + " = " + describe(StatsCache.getCached(SECOND, player)));
            out.add("bedwars name:alex = " + describe(StatsCache.getCachedByName("Alex")));
            out.add("second name:alex = " + describe(StatsCache.getCachedByName(SECOND, "Alex")));
        }

        /** Each entry's key and its JSON field names, in file order, sorted by key. */
        private static void describeFile(List<String> out, File file) throws Exception {
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            JsonArray arr = new JsonParser().parse(text).getAsJsonArray();
            List<String> lines = new ArrayList<String>();
            for (JsonElement el : arr) {
                JsonObject o = el.getAsJsonObject();
                List<String> fields = new ArrayList<String>();
                for (Map.Entry<String, JsonElement> f : o.entrySet()) fields.add(f.getKey());
                lines.add(file.getName() + " " + o.get("uuid").getAsString() + " " + fields);
            }
            Collections.sort(lines);
            out.addAll(lines);
        }

        private static String describe(Object s) {
            if (s == null) return "MISSING";
            if (s instanceof BedwarsStats) {
                BedwarsStats b = (BedwarsStats) s;
                return "BedwarsStats " + b.state + " " + b.displayName
                        + " fkdr=" + String.format(Locale.US, "%.2f", b.fkdr);
            }
            if (s instanceof SecondStats) return "SecondStats " + ((SecondStats) s).describe();
            return s.getClass().getName();
        }
    }

    private static void write(File f, String text) throws Exception {
        try (Writer w = new OutputStreamWriter(new java.io.FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(text);
        }
    }

    // ---- the test-only second game ----

    /** A game the seam has never heard of: its own route, its own stats shape, its own cache file. */
    public static final class SecondGame implements StatsGame<SecondStats> {
        @Override public String id() { return "second"; }
        @Override public String route() { return "testgame"; }
        @Override public String cacheFileName() { return SECOND_FILE; }
        @Override public SecondStats nicked() { return new SecondStats(StatsState.NICKED, null, 0, null); }
        @Override public SecondStats error() { return new SecondStats(StatsState.ERROR, null, 0, null); }

        @Override
        public SecondStats parse(JsonObject po, String requestedName) {
            if (!po.has("state") || !"OK".equals(po.get("state").getAsString())) return error();
            String name = po.has("displayName") ? po.get("displayName").getAsString() : requestedName;
            JsonObject overall = po.has("overall") ? po.getAsJsonObject("overall") : null;
            int wins = overall != null && overall.has("wins") ? overall.get("wins").getAsInt() : 0;
            return new SecondStats(StatsState.OK, name, wins, null);
        }

        @Override
        public JsonObject toDisk(SecondStats s) {
            JsonObject o = new JsonObject();
            o.addProperty("state", s.state.name());
            if (s.displayName != null) o.addProperty("displayName", s.displayName);
            o.addProperty("wins", s.wins);
            return o;
        }

        @Override
        public SecondStats fromDisk(JsonObject o) {
            if (!o.has("state")) return null;
            String name = o.has("displayName") ? o.get("displayName").getAsString() : null;
            int wins = o.has("wins") ? o.get("wins").getAsInt() : 0;
            return new SecondStats(StatsState.valueOf(o.get("state").getAsString()), name, wins, null);
        }
    }

    /** The second game's stats: identity plus one counter. */
    public static final class SecondStats implements PlayerStats {
        final StatsState state;
        final String displayName;
        final int wins;
        final List<UrchinTag> tags;

        SecondStats(StatsState state, String displayName, int wins, List<UrchinTag> tags) {
            this.state = state;
            this.displayName = displayName;
            this.wins = wins;
            this.tags = tags == null ? Collections.<UrchinTag>emptyList()
                    : Collections.unmodifiableList(new ArrayList<UrchinTag>(tags));
        }

        String describe() {
            return displayName + " " + state + " wins=" + wins;
        }

        @Override public StatsState state() { return state; }
        @Override public String displayName() { return displayName; }
        @Override public String rankPrefix() { return ""; }
        @Override public String rankCode() { return null; }
        @Override public RankProvenance rankProvenance() { return RankProvenance.UNKNOWN; }
        @Override public List<UrchinTag> urchinTags() { return tags; }
        @Override public SecondStats withUrchinTags(List<UrchinTag> t) {
            return new SecondStats(state, displayName, wins, t);
        }
        @Override public UrchinTag priorityUrchinTag(long nowMs) { return UrchinTag.priority(tags, nowMs); }
    }
}

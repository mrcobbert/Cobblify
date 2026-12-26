package com.bedwarsqol.harness;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.stats.BedwarsStats;
import com.bedwarsqol.stats.BedwarsStatsGame;
import com.bedwarsqol.stats.DuelsStats;
import com.bedwarsqol.stats.DuelsStatsGame;
import com.bedwarsqol.stats.ScraperBackendClient;
import com.bedwarsqol.stats.StatsCache;
import com.bedwarsqol.stats.StatsState;
import com.bedwarsqol.stats.UrchinResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * TASK A3 and A10 (Duels cycle 2, phase 3): a Duels lookup reaches the stats Worker as a Bed Wars lookup does, with
 * only the route segment changed ({@code /duels/<name>}, {@code /duels/batch}); a {@code 404} from a Worker that has
 * no Duels route reads as a failed lookup (ERROR, retried later), never as nicked and never as an exception thrown
 * at a drawing surface; and Duels entries live in their own store and file, {@code cobblify-duels-cache-v1.json},
 * apart from Bed Wars' entries for the same player and from {@code cobblify-stats-cache-v2.json}.
 *
 * <p>Each Duels request is compared with the same call through Bed Wars against the same server, and the plain
 * ones with the frozen literals of {@link BackendTrafficTest}. {@code StatsCache} loads in a static initialiser,
 * so its scenarios run in fresh JVMs, as {@code StatsGameSeamTest} does.
 */
public class DuelsBackendTrafficTest {

    private static final String UUID_HEX = "0123456789abcdef0123456789abcdef";
    /** {@link BackendTrafficTest}'s frozen header literals, for the plain requests. */
    private static final String SINGLE_HEADERS_TOKEN =
            "{accept=application/json, connection=keep-alive, user-agent=BedwarsQol/0.1 ScraperBackendClient,"
                    + " x-bedwarsqol-token=tok}";
    private static final String BATCH_HEADERS =
            "{accept=application/x-ndjson, accept-encoding=identity, connection=keep-alive,"
                    + " user-agent=BedwarsQol/0.1 ScraperBackendClient, x-bedwarsqol-token=tok}";

    /** What a Worker without the Duels route answers for any path it does not know (worker.js before cycle 2). */
    static final String OLD_WORKER_404 = "Not found. Try GET /bedwars/PlayerName";

    static final String PLAYER = "a1b2c3d4-0000-4000-8000-0000000000dd";
    static final String DUELS_FILE = "cobblify-duels-cache-v1.json";
    static final String BEDWARS_FILE = "cobblify-stats-cache-v2.json";

    private FakeStatsBackend backend;
    private String base;

    private final Consumer<UrchinResult> onUrchin = r -> { };
    private final BiConsumer<String, UrchinResult> onBatchUrchin = (n, r) -> { };

    @Before
    public void setUp() throws Exception {
        backend = new FakeStatsBackend(0, 0);
        backend.serveRoute(DuelsStatsGame.INSTANCE.route());
        backend.start();
        base = backend.baseUrl();
    }

    @After
    public void tearDown() {
        backend.stop();
    }

    // ---- A10: the requests ----

    @Test
    public void theDuelsGameUsesTheDuelsRoute() {
        assertEquals("duels", DuelsStatsGame.INSTANCE.route());
        assertEquals(DUELS_FILE, DuelsStatsGame.INSTANCE.cacheFileName());
    }

    @Test
    public void aPlainDuelsLookupIsTheBedWarsRequestOnTheDuelsRoute() throws Exception {
        DuelsStats s = ScraperBackendClient.fetch(DuelsStatsGame.INSTANCE, "Steve", base, "tok", false, null, null,
                false);
        assertEquals("GET /duels/Steve " + SINGLE_HEADERS_TOKEN, last());
        assertEquals(StatsState.OK, s.state);
        assertEquals("Steve", s.displayName);
        assertEquals(100, s.wins);
        assertEquals(50, s.losses);
        assertEquals(400, s.kills);
        assertEquals(200, s.deaths);
    }

    @Test
    public void everySingleLookupVariantMatchesBedWarsButForTheRoute() throws Exception {
        Object[][] variants = {
                // name, base suffix, token, fresh, uuid, urchin consumer, priority
                {"Steve", "", "tok", false, null, null, false},
                {"Steve", "", "tok", true, null, null, false},
                {"Steve", "", "tok", false, UUID_HEX, onUrchin, false},
                {"Steve", "", "tok", true, UUID_HEX, onUrchin, true},
                {"Steve", "", "tok", false, UUID_HEX, null, false},
                {"Steve", "", "tok", false, null, null, true},
                {"Steve", "", "tok", true, "", onUrchin, false},
                {"  Steve  ", "//", null, false, null, null, false},
                {"Steve", "", "  tok  ", false, null, null, false},
                {"Steve", "", "   ", false, null, null, false},
        };
        for (Object[] v : variants) {
            @SuppressWarnings("unchecked") Consumer<UrchinResult> c = (Consumer<UrchinResult>) v[5];
            ScraperBackendClient.fetch(BedwarsStatsGame.INSTANCE, (String) v[0], base + v[1], (String) v[2],
                    (Boolean) v[3], (String) v[4], c, (Boolean) v[6]);
            String bedwars = last();
            ScraperBackendClient.fetch(DuelsStatsGame.INSTANCE, (String) v[0], base + v[1], (String) v[2],
                    (Boolean) v[3], (String) v[4], c, (Boolean) v[6]);
            String duels = last();
            assertTrue(Arrays.toString(v) + " " + bedwars, bedwars.startsWith("GET /bedwars/"));
            assertEquals(Arrays.toString(v), bedwars.replaceFirst("^GET /bedwars/", "GET /duels/"), duels);
        }
    }

    @Test
    public void aPlainDuelsBatchIsTheBedWarsRequestOnTheDuelsRoute() throws Exception {
        final List<String> streamed = Collections.synchronizedList(new ArrayList<String>());
        ScraperBackendClient.fetchBatchStreaming(DuelsStatsGame.INSTANCE, Arrays.asList("Alice", "Bob"), base, "tok",
                (n, s) -> streamed.add(n + ":" + s.state + ":" + s.wins), null, null, false);
        assertEquals("GET /duels/batch?names=Alice,Bob " + BATCH_HEADERS, last());
        List<String> sorted = new ArrayList<String>(streamed);
        Collections.sort(sorted);
        assertEquals(Arrays.asList("Alice:OK:100", "Bob:OK:100"), sorted);
    }

    @Test
    public void everyBatchVariantMatchesBedWarsButForTheRoute() throws Exception {
        Object[][] variants = {
                // names, base suffix, uuids, urchin consumer, priority
                {Arrays.asList("Alice", "Bob"), "", null, null, false},
                {Arrays.asList(" Carol ", null, "", "  ", "Dave"), "/", null, null, false},
                {Arrays.asList("Alice", "Bob"), "", UUID_HEX + ",-", onBatchUrchin, false},
                {Arrays.asList("Alice", "Bob"), "", UUID_HEX + ",-", null, false},
                {Arrays.asList("Alice", "Bob"), "", "", onBatchUrchin, false},
                {Arrays.asList("Alice", "Bob"), "", null, null, true},
                {Arrays.asList("Alice", "Bob"), "", UUID_HEX + ",-", onBatchUrchin, true},
        };
        for (Object[] v : variants) {
            @SuppressWarnings("unchecked") List<String> names = (List<String>) v[0];
            @SuppressWarnings("unchecked") BiConsumer<String, UrchinResult> c =
                    (BiConsumer<String, UrchinResult>) v[3];
            ScraperBackendClient.fetchBatchStreaming(BedwarsStatsGame.INSTANCE, names, base + v[1], "tok",
                    (n, s) -> { }, (String) v[2], c, (Boolean) v[4]);
            String bedwars = last();
            ScraperBackendClient.fetchBatchStreaming(DuelsStatsGame.INSTANCE, names, base + v[1], "tok",
                    (n, s) -> { }, (String) v[2], c, (Boolean) v[4]);
            String duels = last();
            assertTrue(Arrays.toString(v) + " " + bedwars, bedwars.startsWith("GET /bedwars/batch?"));
            assertEquals(Arrays.toString(v), bedwars.replaceFirst("^GET /bedwars/", "GET /duels/"), duels);
        }
    }

    @Test
    public void anEmptyDuelsBatchSendsNothing() throws Exception {
        ScraperBackendClient.fetchBatchStreaming(DuelsStatsGame.INSTANCE, Collections.<String>emptyList(), base,
                "tok", (n, s) -> { }, null, null, false);
        ScraperBackendClient.fetchBatchStreaming(DuelsStatsGame.INSTANCE, Arrays.asList(null, " "), base, "tok",
                (n, s) -> { }, null, null, false);
        assertEquals(0, backend.recordedRequests().size());
    }

    // ---- A10: a Worker without the Duels route ----

    @Test
    public void anOldWorkers404IsAFailedLookupNotANickedPlayer() throws Exception {
        HttpServer old = oldWorker();
        try {
            String oldBase = "http://127.0.0.1:" + old.getAddress().getPort();
            try {
                DuelsStats s = ScraperBackendClient.fetch(DuelsStatsGame.INSTANCE, "Steve", oldBase, "tok", false,
                        null, null, false);
                fail("a 404 must not parse as a player: " + s.state);
            } catch (ScraperBackendClient.BackendException expected) {
                assertEquals("Stats backend returned 404", expected.getMessage());
            }
            final List<String> streamed = Collections.synchronizedList(new ArrayList<String>());
            try {
                ScraperBackendClient.fetchBatchStreaming(DuelsStatsGame.INSTANCE, Arrays.asList("Alice", "Bob"),
                        oldBase, "tok", (n, s) -> streamed.add(n + ":" + s.state), null, null, false);
                fail("a 404 batch must fail");
            } catch (ScraperBackendClient.BackendException expected) {
                assertEquals("Stats backend returned 404", expected.getMessage());
            }
            assertEquals(Collections.<String>emptyList(), streamed);
        } finally {
            old.stop(0);
        }
    }

    /** What the cache does with the 404: background lookups store ERROR; {@code /bw}'s lookup throws to its catch. */
    static final List<String> EXPECTED_404 = Arrays.asList(
            "batch name:alex = DuelsStats ERROR",
            "single name:steve = DuelsStats ERROR",
            "fetchNow BackendException Stats backend returned 404",
            "bedwars name:alex = MISSING",
            "files []");

    @Test(timeout = 120_000)
    public void throughTheCacheAnOldWorkers404StoresAnErrorAndNothingOnDisk() throws Exception {
        File configDir = Files.createTempDirectory("cobblify-duels-404").toFile();
        File report = File.createTempFile("cobblify-duels-404", ".txt");
        runScenario(configDir, "old404", report);
        assertEquals(EXPECTED_404, Files.readAllLines(report.toPath(), StandardCharsets.UTF_8));
    }

    // ---- A3: separate entries and files ----

    static final List<String> EXPECTED_FETCHED = Arrays.asList(
            "bedwars " + PLAYER + " = BedwarsStats OK Steve",
            "duels " + PLAYER + " = DuelsStats OK Steve wins=100",
            "bedwars name:alex = BedwarsStats OK Alex",
            "duels name:alex = DuelsStats OK Alex wins=100",
            "request GET /bedwars/Steve?prio=1",
            "request GET /bedwars/batch?names=Alex",
            "request GET /duels/Steve?prio=1",
            "request GET /duels/batch?names=Alex",
            "files [" + DUELS_FILE + ", " + BEDWARS_FILE + "]",
            BEDWARS_FILE + " " + PLAYER + " [uuid, state, displayName, rankPrefix, rankCode, overall, solo, doubles,"
                    + " threes, fours, timestamp]",
            BEDWARS_FILE + " name:alex [uuid, state, displayName, rankPrefix, rankCode, overall, solo, doubles,"
                    + " threes, fours, timestamp]",
            DUELS_FILE + " " + PLAYER + " [uuid, state, displayName, rankPrefix, rankCode, wins, losses, kills,"
                    + " deaths, timestamp]",
            DUELS_FILE + " name:alex [uuid, state, displayName, rankPrefix, rankCode, wins, losses, kills, deaths,"
                    + " timestamp]");

    static final List<String> EXPECTED_LOADED = Arrays.asList(
            "bedwars " + PLAYER + " = BedwarsStats OK Steve",
            "duels " + PLAYER + " = DuelsStats OK Steve wins=100",
            "bedwars name:alex = BedwarsStats OK Alex",
            "duels name:alex = DuelsStats OK Alex wins=100");

    @Test(timeout = 120_000)
    public void duelsEntriesHaveTheirOwnStoreAndFileForTheSamePlayer() throws Exception {
        File configDir = Files.createTempDirectory("cobblify-duels-cache").toFile();
        File fetched = File.createTempFile("cobblify-duels-fetch", ".txt");
        runScenario(configDir, "fetch", fetched);
        assertEquals(EXPECTED_FETCHED, Files.readAllLines(fetched.toPath(), StandardCharsets.UTF_8));

        File loaded = File.createTempFile("cobblify-duels-load", ".txt");
        runScenario(configDir, "load", loaded);
        assertEquals(EXPECTED_LOADED, Files.readAllLines(loaded.toPath(), StandardCharsets.UTF_8));
    }

    // ---- helpers ----

    /** The newest request as {@code METHOD /path?query {headers except host}}. */
    private String last() {
        List<FakeStatsBackend.RecordedRequest> all = backend.recordedRequests();
        FakeStatsBackend.RecordedRequest r = all.get(all.size() - 1);
        Map<String, String> headers = new TreeMap<String, String>(r.headers);
        headers.remove("host");
        return r.line() + " " + headers;
    }

    /** A Worker that predates the Duels route: every path it does not know is a plain-text 404. */
    static HttpServer oldWorker() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            byte[] body = OLD_WORKER_404.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/plain;charset=UTF-8");
            ex.sendResponseHeaders(404, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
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

    /**
     * Runs in a fresh JVM. {@code fetch}: the same player through both games, then a save; {@code load}: a fresh
     * cache reads both files back; {@code old404}: every lookup path against a Worker with no Duels route.
     */
    public static final class Scenario {
        public static void main(String[] args) throws Exception {
            FakeStatsBackend fake = null;
            HttpServer old = null;
            try {
                UUID player = UUID.fromString(PLAYER);
                List<String> out = new ArrayList<String>();
                File dir = new File(System.getProperty("cobblify.test.configDir"));
                if ("fetch".equals(args[0])) {
                    fake = new FakeStatsBackend(0, 0);
                    fake.serveRoute(DuelsStatsGame.INSTANCE.route());
                    fake.start();
                    configure(fake.baseUrl());
                    StatsCache.fetchNow(player, "Steve", false);
                    StatsCache.fetchNow(DuelsStatsGame.INSTANCE, player, "Steve", false);
                    StatsCache.ensureFetchedByName(DuelsStatsGame.INSTANCE, "Alex", StatsCache.PRIORITY_TAB);
                    StatsCache.ensureFetchedByName("Alex", StatsCache.PRIORITY_TAB);
                    long until = System.currentTimeMillis() + 20_000;
                    while (StatsCache.getCachedByName("Alex") == null
                            || StatsCache.getCachedByName(DuelsStatsGame.INSTANCE, "Alex") == null) {
                        if (System.currentTimeMillis() > until) throw new AssertionError("Alex never resolved");
                        Thread.sleep(5);
                    }
                    describeEntries(out, player);
                    List<String> requests = new ArrayList<String>();
                    for (FakeStatsBackend.RecordedRequest r : fake.recordedRequests()) {
                        requests.add("request " + r.line());
                    }
                    Collections.sort(requests);
                    out.addAll(requests);
                    flush();
                    out.add("files " + files(dir));
                    describeFile(out, new File(dir, BEDWARS_FILE));
                    describeFile(out, new File(dir, DUELS_FILE));
                } else if ("load".equals(args[0])) {
                    describeEntries(out, player);
                } else {
                    old = oldWorker();
                    configure("http://127.0.0.1:" + old.getAddress().getPort());
                    // Background (tab, nametag) lookups: batch route.
                    StatsCache.ensureFetchedByName(DuelsStatsGame.INSTANCE, "Alex", StatsCache.PRIORITY_TAB);
                    out.add("batch name:alex = " + describe(awaitDuels("Alex")));
                    // A lookup the player waits on (hover): single route.
                    StatsCache.ensureFetchedByName(DuelsStatsGame.INSTANCE, "Steve", StatsCache.PRIORITY_USER);
                    out.add("single name:steve = " + describe(awaitDuels("Steve")));
                    // /bw's lookup throws to the command, which catches every Throwable and prints its error line.
                    try {
                        Object s = StatsCache.fetchNow(DuelsStatsGame.INSTANCE, player, "Carol", true);
                        out.add("fetchNow returned " + describe(s));
                    } catch (Exception e) {
                        out.add("fetchNow " + e.getClass().getSimpleName() + " " + e.getMessage());
                    }
                    out.add("bedwars name:alex = " + describe(StatsCache.getCachedByName("Alex")));
                    flush();
                    out.add("files " + files(dir));
                }
                write(new File(args[1]), String.join("\n", out) + "\n");
                System.out.println("SCENARIO OK");
                System.exit(0);
            } catch (Throwable t) {
                System.out.println("SCENARIO FAILED " + t);
                t.printStackTrace(System.out);
                System.exit(1);
            } finally {
                if (fake != null) fake.stop();
                if (old != null) old.stop(0);
            }
        }

        private static void configure(String url) {
            ClientSettings cfg = new ClientSettings();
            cfg.statsBackendUrl = url;
            cfg.statsBackendToken = "scenario";
            BedwarsQol.config = cfg;
        }

        private static DuelsStats awaitDuels(String name) throws Exception {
            long until = System.currentTimeMillis() + 20_000;
            DuelsStats s;
            while ((s = StatsCache.getCachedByName(DuelsStatsGame.INSTANCE, name)) == null) {
                if (System.currentTimeMillis() > until) throw new AssertionError(name + " never resolved");
                Thread.sleep(5);
            }
            return s;
        }

        private static void flush() throws Exception {
            Method flush = StatsCache.class.getDeclaredMethod("flush");
            flush.setAccessible(true);
            flush.invoke(null);
        }

        private static List<String> files(File dir) {
            String[] files = dir.list();
            if (files == null) files = new String[0];
            Arrays.sort(files);
            return Arrays.asList(files);
        }

        private static void describeEntries(List<String> out, UUID player) {
            out.add("bedwars " + PLAYER + " = " + describe(StatsCache.getCached(player)));
            out.add("duels " + PLAYER + " = " + describe(StatsCache.getCached(DuelsStatsGame.INSTANCE, player)));
            out.add("bedwars name:alex = " + describe(StatsCache.getCachedByName("Alex")));
            out.add("duels name:alex = " + describe(StatsCache.getCachedByName(DuelsStatsGame.INSTANCE, "Alex")));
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
                return "BedwarsStats " + b.state + (b.displayName == null ? "" : " " + b.displayName);
            }
            if (s instanceof DuelsStats) {
                DuelsStats d = (DuelsStats) s;
                if (d.state != StatsState.OK) return "DuelsStats " + d.state;
                return "DuelsStats " + d.state + " " + d.displayName + " wins=" + d.wins;
            }
            return s.getClass().getName();
        }
    }

    private static void write(File f, String text) throws Exception {
        try (Writer w = new OutputStreamWriter(new java.io.FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(text);
        }
    }
}

package com.bedwarsqol.stats;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Pins the on-disk stats cache, {@code cobblify-stats-cache-v2.json} in the config dir: a file in today's
 * format loads with every entry intact (OK with per-mode blocks, OK overall only, an OK entry from before
 * {@code rankCode} was persisted, never played under a {@code name:} key, nicked), and a save writes the same
 * file name and exactly the same JSON, entry for entry (field order, omitted nulls, compact array).
 *
 * <p>{@code StatsCache} loads in its static initialiser and has no reset path, so it runs in its own JVM
 * (as {@code PlaybackNetworkGateTest} does) with a temp {@code cobblify.test.configDir}. The save is reached
 * through the private {@code dirty} flag and {@code flush()} by reflection, so no product code changes.
 *
 * <p>The fixture {@code golden/cobblify-stats-cache-v2.json} is in the shape {@code main} @ 95ff7f8 writes;
 * the round trip below is what proves that: {@code main}'s own {@code flush()} reproduces it. Its timestamps
 * are rewritten to "seconds ago" before the load so no entry is past its TTL.
 */
public class StatsCacheFileTest {

    static final String FILE_NAME = "cobblify-stats-cache-v2.json";
    static final String FIXTURE = "/golden/" + FILE_NAME;

    static final String[] UUID_KEYS = {
            "a1b2c3d4-0000-4000-8000-000000000001",
            "a1b2c3d4-0000-4000-8000-000000000002",
            "a1b2c3d4-0000-4000-8000-000000000003",
            "a1b2c3d4-0000-4000-8000-000000000005",
    };

    /** What each fixture entry must load as (see {@link Scenario#describe}). */
    static final List<String> EXPECTED_LOADED = Arrays.asList(
            "a1b2c3d4-0000-4000-8000-000000000001|OK|RealName|§b[MVP§c+§b]|mvp_plus|level=0|tags=0"
                    + "|overall=12345/1234/2345/678/23456/12000|solo=500/300/120/200/900/1000"
                    + "|doubles=3000/1000/800/300/5000/4000|threes=700/100/60/20/300/150|fours=2500/0/400/0/1200/0",
            "a1b2c3d4-0000-4000-8000-000000000002|OK|OverallOnly|||level=0|tags=0"
                    + "|overall=42/50/3/9/77/80|solo=0/0/0/0/0/0"
                    + "|doubles=0/0/0/0/0/0|threes=0/0/0/0/0/0|fours=0/0/0/0/0/0",
            "a1b2c3d4-0000-4000-8000-000000000003|OK|OldEntry|§a[VIP]|null|level=0|tags=0"
                    + "|overall=900/400/150/140/2000/1900|solo=100/90/20/30/400/420"
                    + "|doubles=0/0/0/0/0/0|threes=0/0/0/0/0/0|fours=800/310/130/110/1600/1480",
            "a1b2c3d4-0000-4000-8000-000000000005|NICKED|null||null|level=0|tags=0"
                    + "|overall=0/0/0/0/0/0|solo=0/0/0/0/0/0"
                    + "|doubles=0/0/0/0/0/0|threes=0/0/0/0/0/0|fours=0/0/0/0/0/0",
            "name:freshaccount|NEVER_PLAYED|FreshAccount||null|level=0|tags=0"
                    + "|overall=0/0/0/0/0/0|solo=0/0/0/0/0/0"
                    + "|doubles=0/0/0/0/0/0|threes=0/0/0/0/0/0|fours=0/0/0/0/0/0",
            "size=5");

    @Test(timeout = 90_000)
    public void todaysCacheFileLoadsIntactAndSavesTheSameShape() throws Exception {
        File configDir = Files.createTempDirectory("cobblify-cache-file-test").toFile();
        File report = File.createTempFile("cobblify-cache-file-report", ".txt");
        String fixture = withRecentTimestamps(BedwarsTextGoldenTest.readResource(FIXTURE));
        write(new File(configDir, FILE_NAME), fixture);

        List<String> cmd = new ArrayList<String>();
        cmd.add(new File(System.getProperty("java.home"), "bin/java").getAbsolutePath());
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add("-Dcobblify.test.configDir=" + configDir.getAbsolutePath());
        cmd.add(Scenario.class.getName());
        cmd.add(report.getAbsolutePath());
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        StringBuilder all = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) all.append(line).append('\n');
        }
        int exit = p.waitFor();
        assertEquals("cache scenario (exit " + exit + "):\n" + all, 0, exit);

        // Load: every entry intact, nothing extra.
        List<String> loaded = Files.readAllLines(report.toPath(), StandardCharsets.UTF_8);
        assertEquals(EXPECTED_LOADED, loaded);

        // Save: the same single file name...
        String[] files = configDir.list();
        assertEquals(Collections.singletonList(FILE_NAME), Arrays.asList(files));
        String saved = new String(Files.readAllBytes(new File(configDir, FILE_NAME).toPath()), StandardCharsets.UTF_8);

        // ...a compact JSON array (no whitespace between entries)...
        JsonArray savedArray = new JsonParser().parse(saved).getAsJsonArray();
        List<String> savedEntries = new ArrayList<String>();
        for (JsonElement el : savedArray) savedEntries.add(el.toString());
        assertEquals("compact array", "[" + String.join(",", savedEntries) + "]", saved);

        // ...holding exactly the fixture's entries, field for field (the cache map's order is not kept).
        List<String> fixtureEntries = new ArrayList<String>();
        for (JsonElement el : new JsonParser().parse(fixture).getAsJsonArray()) fixtureEntries.add(el.toString());
        Collections.sort(savedEntries);
        Collections.sort(fixtureEntries);
        assertEquals(fixtureEntries, savedEntries);
        assertTrue("fixture really is compact", fixture.equals("[" + joinInFileOrder(fixture) + "]"));
    }

    private static String joinInFileOrder(String json) {
        List<String> out = new ArrayList<String>();
        for (JsonElement el : new JsonParser().parse(json).getAsJsonArray()) out.add(el.toString());
        return String.join(",", out);
    }

    /** {@code "timestamp":17651000000NN} becomes {@code now - NN seconds}, keeping the fixture's order. */
    static String withRecentTimestamps(String json) {
        long now = System.currentTimeMillis();
        Matcher m = Pattern.compile("\"timestamp\":17651000000(\\d\\d)").matcher(json);
        StringBuffer sb = new StringBuffer();
        int n = 0;
        while (m.find()) {
            long ts = now - Long.parseLong(m.group(1)) * 1000L;
            m.appendReplacement(sb, "\"timestamp\":" + ts);
            n++;
        }
        m.appendTail(sb);
        assertEquals("fixture timestamps rewritten", 5, n);
        return sb.toString();
    }

    private static void write(File f, String text) throws Exception {
        try (Writer w = new OutputStreamWriter(new java.io.FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(text);
        }
    }

    /**
     * Runs in a fresh JVM: the first {@code StatsCache} call loads the fixture; each entry is described into
     * the report file (UTF-8, so colour codes survive); then the file is deleted and {@code flush()} writes
     * it again from the loaded entries.
     */
    public static final class Scenario {
        public static void main(String[] args) throws Exception {
            try {
                List<String> out = new ArrayList<String>();
                for (String k : UUID_KEYS) {
                    out.add(describe(k, StatsCache.getCached(UUID.fromString(k))));
                }
                out.add(describe("name:freshaccount", StatsCache.getCachedByName("FreshAccount")));
                out.add("size=" + ((Map<?, ?>) storeField("entries")).size());
                write(new File(args[0]), String.join("\n", out) + "\n");

                File file = new File(System.getProperty("cobblify.test.configDir"), FILE_NAME);
                if (!file.delete()) throw new AssertionError("could not delete the loaded file");
                Object store = bedwarsStore();
                Field dirty = store.getClass().getDeclaredField("dirty");
                dirty.setAccessible(true);
                dirty.setBoolean(store, true);
                Method flush = StatsCache.class.getDeclaredMethod("flush");
                flush.setAccessible(true);
                flush.invoke(null);
                if (!file.isFile()) throw new AssertionError("flush wrote no file");
                System.out.println("SCENARIO OK");
                System.exit(0);
            } catch (Throwable t) {
                System.out.println("SCENARIO FAILED " + t);
                t.printStackTrace(System.out);
                System.exit(1);
            }
        }

        static String describe(String key, BedwarsStats s) {
            if (s == null) return key + "|MISSING";
            return key + "|" + s.state + "|" + s.displayName + "|" + s.rankPrefix + "|" + s.rankCode
                    + "|level=" + s.bedwarsLevel + "|tags=" + s.urchinTags.size()
                    + "|overall=" + mode(s.overall) + "|solo=" + mode(s.solo) + "|doubles=" + mode(s.doubles)
                    + "|threes=" + mode(s.threes) + "|fours=" + mode(s.fours);
        }

        private static String mode(BedwarsStats.ModeStats m) {
            return m.finalKills + "/" + m.finalDeaths + "/" + m.wins + "/" + m.losses + "/" + m.kills + "/" + m.deaths;
        }

        private static Object staticField(String name) throws Exception {
            Field f = StatsCache.class.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(null);
        }

        /** Bed Wars' store in {@code StatsCache} (one store per game since the game seam). */
        private static Object bedwarsStore() throws Exception {
            return ((Map<?, ?>) staticField("STORES")).get("bedwars");
        }

        private static Object storeField(String name) throws Exception {
            Object store = bedwarsStore();
            Field f = store.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(store);
        }
    }
}

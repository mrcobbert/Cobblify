package com.bedwarsqol.gui;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.gui.sheet.SheetSchema;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.math.BigDecimal;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.Assert.fail;

/**
 * Characterisation of {@link SettingsBindings}: for every toggle (rows and module switches, Background rows
 * included), choice, slider and colour row in {@link SheetSchema#CATS}, what each read and write returns, what it does
 * to the live settings and to the saved {@code cobblify.json}, compared with the golden file
 * {@code src/test/resources/golden/settings-bindings.txt}.
 *
 * <p>After every call the record holds: the value returned (or {@code throws <class>}), the live settings' keys that
 * differ from a fresh sanitized default (plain Gson dump), and the saved file's keys that differ from that default (or
 * {@code absent}), read with no extra save. Sliders and colours are written by {@code save()}, so after each of their
 * writes {@code save()} is called and both are recorded again.
 *
 * <p>To regenerate after an intended change: {@code COBBLIFY_GOLDEN_WRITE=1 ./gradlew cleanTest test --tests
 * '*SettingsBindingsGoldenTest'} from {@code ornithe/}. It writes the file into the source tree and then fails, so
 * writer mode never passes by accident. Always use {@code cleanTest}: Gradle does not track the variable.
 */
public class SettingsBindingsGoldenTest {

    private static final String GOLDEN = "golden/settings-bindings.txt";
    private static final String SELF = "src/test/java/com/bedwarsqol/gui/SettingsBindingsGoldenTest.java";
    private static final String WRITE_ENV = "COBBLIFY_GOLDEN_WRITE";

    /**
     * The second pass's settings: a named-token accent, non-default labels, a TNT radius between two steps, a
     * Block Overlay opacity of 0x4D (30%), and other values off their defaults. Stamped at the current settings
     * version, so the one-time migrations leave it as written.
     */
    private static final String NON_DEFAULT_JSON = "{"
            + "\"settingsVersion\":6,"
            + "\"guiAccent\":\"teal\","
            + "\"guiFont\":\"modern\","
            + "\"guiSize\":0,"
            + "\"defaultTextSize\":2,"
            + "\"fpsLabel\":1,"
            + "\"cpsLabel\":2,"
            + "\"pingLabel\":1,"
            + "\"pingUpdate\":1,"
            + "\"tntFuseRadius\":13,"
            + "\"blockOverlayColor\":1295216383,"
            + "\"blockOverlayStyle\":0,"
            + "\"teamUpgradesLayout\":1,"
            + "\"ptMultiplier\":2,"
            + "\"mbStrength\":3,"
            + "\"handPosX\":0.25,"
            + "\"handScale\":1.5,"
            + "\"chatStackWindowSec\":7.5,"
            + "\"potionStatusEnabled\":true,"
            + "\"chatParty\":false,"
            + "\"chatGlobal\":true,"
            + "\"hudBackgrounds\":{\"potion\":false}"
            + "}";

    private String savedDir;
    private ClientSettings savedConfig;
    private final List<File> tempDirs = new ArrayList<File>();

    private File dir;
    private JsonObject defaults;
    private SettingsBindings values;
    private List<String> out;

    @Before
    public void isolate() {
        savedDir = System.getProperty("cobblify.test.configDir");
        savedConfig = BedwarsQol.config;
    }

    @After
    public void restore() {
        if (savedDir == null) System.clearProperty("cobblify.test.configDir");
        else System.setProperty("cobblify.test.configDir", savedDir);
        BedwarsQol.config = savedConfig;
        for (File d : tempDirs) deleteTree(d);
    }

    @Test
    public void everySheetRowReadsAndWritesAsRecorded() throws Exception {
        String actual = record();
        File source = sourceGolden();
        if ("1".equals(System.getenv(WRITE_ENV))) {
            if (source == null) fail("writer mode: cannot find the source tree (no " + SELF + " under the working dir)");
            File parent = source.getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs()) fail("writer mode: cannot create " + parent);
            Files.write(source.toPath(), actual.getBytes(StandardCharsets.UTF_8));
            fail("golden file written (" + (actual.split("\n", -1).length - 1) + " lines) to " + source
                    + "; unset " + WRITE_ENV + " and run again to compare");
        }
        String expected = readGolden(source);
        if (expected == null) {
            fail("golden file " + GOLDEN + " is missing; generate it with " + WRITE_ENV
                    + "=1 ./gradlew cleanTest test --tests '*SettingsBindingsGoldenTest'");
        }
        expected = expected.replace("\r\n", "\n");
        if (!expected.equals(actual)) fail(firstDifference(expected, actual));
    }

    // ------------------------------------------------------------------ the record

    private String record() {
        out = new ArrayList<String>();
        values = new SettingsBindings();
        defaults = dump(freshDefaults());

        out.add("# SettingsBindings golden record. Regenerate only for an intended change (see the test's javadoc).");
        out.add("# Each call: value returned | live keys differing from the sanitized defaults | saved cobblify.json keys");
        out.add("# differing from the sanitized defaults (absent = no file), read straight after the call.");
        out.add("");
        out.add("## pass 1: reads and writes, each id from fresh sanitized defaults in an empty config dir");
        for (SheetSchema.Category cat : SheetSchema.CATS) {
            for (SheetSchema.Module m : cat.modules) {
                begin("module " + m.id + (m.hudItem() != null ? " (background " + m.hudItem() + ")" : ""), null);
                toggleCycle(m.id);
                for (SheetSchema.Row r : m.rows) rowCycle(r);
            }
            for (SheetSchema.Section s : cat.sections) {
                for (SheetSchema.Row r : s.rows) rowCycle(r);
            }
        }

        // From the defaults (Party on, Global off) the master switch only ever changes Party; its read is "either
        // channel on" and its write "both off, or Party on when both were off", so cycle it from every channel state.
        out.add("");
        out.add("## pass 1b: the Cobblify Chat master switch from each channel state, each fresh");
        for (boolean party : new boolean[]{false, true}) {
            for (boolean global : new boolean[]{false, true}) {
                String json = "{\"settingsVersion\":6,\"chatParty\":" + party + ",\"chatGlobal\":" + global + "}";
                begin("module cobblifyChat from " + json, json);
                toggleCycle("cobblifyChat");
            }
        }

        out.add("");
        out.add("## pass 2: initial reads on the non-default settings literal, each id fresh");
        out.add("# literal: " + NON_DEFAULT_JSON);
        for (SheetSchema.Category cat : SheetSchema.CATS) {
            for (SheetSchema.Module m : cat.modules) {
                begin("module " + m.id, NON_DEFAULT_JSON);
                call(m.id, "on", () -> bool(values.on(m.id)));
                for (SheetSchema.Row r : m.rows) initialRead(r, NON_DEFAULT_JSON);
            }
            for (SheetSchema.Section s : cat.sections) {
                for (SheetSchema.Row r : s.rows) initialRead(r, NON_DEFAULT_JSON);
            }
        }

        out.add("");
        out.add("## pass 3: an unknown id and a null id through the eight value methods, each id fresh");
        allEight("nonsense");
        allEight(null);

        StringBuilder sb = new StringBuilder();
        for (String line : out) sb.append(line).append('\n');
        return sb.toString();
    }

    private void rowCycle(SheetSchema.Row r) {
        switch (r.kind) {
            case TOGGLE:
                begin("toggle " + r.id + (r.hudItem() != null ? " (background " + r.hudItem() + ")" : ""), null);
                toggleCycle(r.id);
                break;
            case SEG:
                begin("seg " + r.id, null);
                call(r.id, "choice", () -> str(values.choice(r.id)));
                for (String opt : r.options()) {
                    call(r.id, "setChoice(" + str(opt) + ")", () -> {
                        values.setChoice(r.id, opt);
                        return "ok";
                    });
                    call(r.id, "choice", () -> str(values.choice(r.id)));
                }
                break;
            case SLIDER:
                begin("slider " + r.id, null);
                call(r.id, "number", () -> num(values.number(r.id)));
                double mid = r.min() + Math.round((r.max() - r.min()) / 2 / r.step()) * r.step();
                double[] writes = {r.min(), r.max(), mid, r.min() - r.step(), r.max() + r.step()};
                for (double v : writes) {
                    call(r.id, "setNumber(" + num(v) + ")", () -> {
                        values.setNumber(r.id, v);
                        return "ok";
                    });
                    saveCall(r.id);
                    call(r.id, "number", () -> num(values.number(r.id)));
                }
                break;
            case COLOR:
                begin("color " + r.id, null);
                call(r.id, "color", () -> hex(values.color(r.id)));
                for (int rgb : new int[]{0x123456, 0xFFFFFF}) {
                    call(r.id, "setColor(" + hex(rgb) + ")", () -> {
                        values.setColor(r.id, rgb);
                        return "ok";
                    });
                    saveCall(r.id);
                    call(r.id, "color", () -> hex(values.color(r.id)));
                }
                break;
            default:
                // KEY and ACTION rows are out of scope
                break;
        }
    }

    /** Read; write the opposite; read; write the original; read. */
    private void toggleCycle(String id) {
        boolean[] first = new boolean[1];
        call(id, "on", () -> {
            first[0] = values.on(id);
            return bool(first[0]);
        });
        boolean original = first[0];
        call(id, "setOn(" + !original + ")", () -> {
            values.setOn(id, !original);
            return "ok";
        });
        call(id, "on", () -> bool(values.on(id)));
        call(id, "setOn(" + original + ")", () -> {
            values.setOn(id, original);
            return "ok";
        });
        call(id, "on", () -> bool(values.on(id)));
    }

    private void initialRead(SheetSchema.Row r, String json) {
        switch (r.kind) {
            case TOGGLE:
                begin("toggle " + r.id, json);
                call(r.id, "on", () -> bool(values.on(r.id)));
                break;
            case SEG:
                begin("seg " + r.id, json);
                call(r.id, "choice", () -> str(values.choice(r.id)));
                break;
            case SLIDER:
                begin("slider " + r.id, json);
                call(r.id, "number", () -> num(values.number(r.id)));
                break;
            case COLOR:
                begin("color " + r.id, json);
                call(r.id, "color", () -> hex(values.color(r.id)));
                break;
            default:
                break;
        }
    }

    private void allEight(String id) {
        String label = id == null ? "null" : str(id);
        begin("id " + label, null);
        call(label, "on", () -> bool(values.on(id)));
        call(label, "setOn(true)", () -> {
            values.setOn(id, true);
            return "ok";
        });
        call(label, "choice", () -> str(values.choice(id)));
        call(label, "setChoice(\"Small\")", () -> {
            values.setChoice(id, "Small");
            return "ok";
        });
        call(label, "number", () -> num(values.number(id)));
        call(label, "setNumber(1)", () -> {
            values.setNumber(id, 1.0);
            return "ok";
        });
        saveCall(label);
        call(label, "color", () -> hex(values.color(id)));
        call(label, "setColor(0x123456)", () -> {
            values.setColor(id, 0x123456);
            return "ok";
        });
        saveCall(label);
    }

    private void saveCall(String label) {
        call(label, "save()", () -> {
            values.save();
            return "ok";
        });
    }

    // ------------------------------------------------------------------ one call, four observations

    private interface Call {
        String run();
    }

    /** A fresh empty config dir and fresh settings: sanitized defaults, or {@code json} loaded and sanitized. */
    private void begin(String header, String json) {
        dir = newTempDir();
        System.setProperty("cobblify.test.configDir", dir.getAbsolutePath());
        ClientSettings c;
        if (json == null) {
            c = freshDefaults();
        } else {
            c = new Gson().fromJson(json, ClientSettings.class);
            c.sanitize();
        }
        BedwarsQol.config = c;
        out.add("[" + header + "]");
    }

    private void call(String label, String what, Call call) {
        String result;
        try {
            result = call.run();
        } catch (Throwable t) {
            result = "throws " + t.getClass().getName();
        }
        out.add("  " + label + " " + what + " -> " + result
                + " | live " + diff(dump(BedwarsQol.config))
                + " | saved " + savedDiff());
    }

    private static ClientSettings freshDefaults() {
        ClientSettings c = new ClientSettings();
        c.sanitize();
        return c;
    }

    private static JsonObject dump(ClientSettings c) {
        return new Gson().toJsonTree(c).getAsJsonObject();
    }

    private String savedDiff() {
        File file = new File(dir, "cobblify.json");
        if (!file.exists()) return "absent";
        try (Reader r = new InputStreamReader(new java.io.FileInputStream(file), StandardCharsets.UTF_8)) {
            JsonElement e = new JsonParser().parse(r);
            if (!e.isJsonObject()) return "not-an-object " + canonical(e);
            return diff(e.getAsJsonObject());
        } catch (Exception e) {
            return "unreadable " + e.getClass().getName();
        }
    }

    /** {@code {key=value, ...}}: the keys of {@code o} whose value differs from the defaults, sorted. */
    private String diff(JsonObject o) {
        TreeSet<String> keys = new TreeSet<String>();
        for (Map.Entry<String, JsonElement> e : o.entrySet()) keys.add(e.getKey());
        for (Map.Entry<String, JsonElement> e : defaults.entrySet()) keys.add(e.getKey());
        StringBuilder sb = new StringBuilder("{");
        boolean firstKey = true;
        for (String k : keys) {
            String now = o.has(k) ? canonical(o.get(k)) : "<absent>";
            String was = defaults.has(k) ? canonical(defaults.get(k)) : "<absent>";
            if (now.equals(was)) continue;
            if (!firstKey) sb.append(", ");
            firstKey = false;
            sb.append(k).append('=').append(now);
        }
        return sb.append('}').toString();
    }

    /** JSON with sorted object keys and numbers in a fixed form, so equal values print the same everywhere. */
    private static String canonical(JsonElement e) {
        if (e == null || e.isJsonNull()) return "null";
        if (e.isJsonObject()) {
            TreeMap<String, JsonElement> sorted = new TreeMap<String, JsonElement>();
            for (Map.Entry<String, JsonElement> m : e.getAsJsonObject().entrySet()) sorted.put(m.getKey(), m.getValue());
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, JsonElement> m : sorted.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(new JsonPrimitive(m.getKey()).toString()).append(':').append(canonical(m.getValue()));
            }
            return sb.append('}').toString();
        }
        if (e.isJsonArray()) {
            JsonArray a = e.getAsJsonArray();
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < a.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(canonical(a.get(i)));
            }
            return sb.append(']').toString();
        }
        JsonPrimitive p = e.getAsJsonPrimitive();
        if (p.isNumber()) {
            try {
                return plain(new BigDecimal(p.getAsString()));
            } catch (NumberFormatException nan) {
                return p.getAsString();
            }
        }
        return p.toString();
    }

    // ------------------------------------------------------------------ value formatting

    private static String bool(boolean b) {
        return String.valueOf(b);
    }

    private static String str(String s) {
        return s == null ? "null" : new JsonPrimitive(s).toString();
    }

    private static String hex(int rgb) {
        return String.format("0x%06X", rgb);
    }

    /** The exact binary value of {@code d}, so the record does not depend on a JDK's shortest-decimal printing. */
    private static String num(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) return String.valueOf(d);
        if (d == 0) return (1 / d < 0) ? "-0" : "0";
        return plain(new BigDecimal(d));
    }

    private static String plain(BigDecimal b) {
        if (b.signum() == 0) return "0";
        return b.stripTrailingZeros().toPlainString();
    }

    // ------------------------------------------------------------------ golden file

    /** The golden file in the source tree, found from the working dir (Gradle runs tests in {@code ornithe/}). */
    private static File sourceGolden() {
        List<File> bases = new ArrayList<File>();
        File cwd = new File(System.getProperty("user.dir")).getAbsoluteFile();
        bases.add(cwd);
        bases.add(new File(cwd, "ornithe"));
        try {
            // fall back to walking up from the compiled test classes (build/classes/java/test)
            File f = new File(SettingsBindingsGoldenTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            for (; f != null; f = f.getParentFile()) bases.add(f);
        } catch (URISyntaxException | RuntimeException ignored) {
        }
        for (File base : bases) {
            if (new File(base, SELF).isFile()) return new File(base, "src/test/resources/" + GOLDEN);
        }
        return null;
    }

    private static String readGolden(File source) throws IOException {
        if (source != null && source.isFile()) {
            return new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);
        }
        try (InputStream in = SettingsBindingsGoldenTest.class.getResourceAsStream("/" + GOLDEN)) {
            if (in == null) return null;
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) buf.write(b, 0, n);
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String firstDifference(String expected, String actual) {
        String[] e = expected.split("\n");
        String[] a = actual.split("\n");
        int n = Math.min(e.length, a.length);
        int i = 0;
        while (i < n && e[i].equals(a[i])) i++;
        StringBuilder sb = new StringBuilder("settings bindings differ from " + GOLDEN + " at line " + (i + 1) + "\n");
        // the nearest header above, to name the id
        for (int h = Math.min(i, a.length - 1); h >= 0; h--) {
            if (h < a.length && a[h].startsWith("[")) {
                sb.append("in ").append(a[h]).append('\n');
                break;
            }
        }
        sb.append("expected: ").append(i < e.length ? e[i] : "<end of file>").append('\n');
        sb.append("actual:   ").append(i < a.length ? a[i] : "<end of file>").append('\n');
        int changed = 0;
        for (int k = 0; k < Math.max(e.length, a.length); k++) {
            String ek = k < e.length ? e[k] : null, ak = k < a.length ? a[k] : null;
            if (ek == null ? ak != null : !ek.equals(ak)) changed++;
        }
        sb.append(changed).append(" line(s) differ (expected ").append(e.length).append(" lines, actual ")
                .append(a.length).append(')');
        return sb.toString();
    }

    private File newTempDir() {
        try {
            File d = Files.createTempDirectory("cobblify-settings-golden").toFile();
            tempDirs.add(d);
            return d;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}

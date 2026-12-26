package com.bedwarsqol.stats;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * Pins, as literal text, what the Bed Wars tab cell, nametag line and chat hover card draw today
 * ({@link BedwarsStats#formatForTab}, {@link BedwarsStats#formatForNametag},
 * {@link BedwarsStats#formatForHoverCard}) for a fixed set of stats: OK with all four modes, OK with
 * two modes, OK overall only, never played, nicked and error, each with and without a level
 * ({@link BedwarsStats#withLevel}), crossed with every {@link BedwarsMode}, {@code showRank} and
 * {@code labelMode}. The 2-argument overloads are checked to equal {@code labelMode=false}.
 *
 * <p>The expected text in {@code golden/bedwars-text-surfaces.txt} was produced once by the code on
 * {@code main} @ 95ff7f8 and frozen (game seam cycle, phase 1). Format: a {@code == <case>} line, then
 * the returned lines; {@code <null>} for a null return, no lines for an empty list. On a mismatch the
 * rendering is written to {@code build/golden/bedwars-text-surfaces.actual.txt} for diffing.
 */
public class BedwarsTextGoldenTest {

    static final String FIXTURE = "/golden/bedwars-text-surfaces.txt";
    public static final int LEVEL = 245;

    /** The stats inputs, by case name, in rendering order. */
    static Map<String, BedwarsStats> inputs() {
        Map<String, BedwarsStats> in = new LinkedHashMap<String, BedwarsStats>();
        in.put("okAllModes", BedwarsStats.ok("RealName", "§b[MVP§c+§b]", "mvp_plus",
                new BedwarsStats.ModeStats(12345, 1234, 2345, 678, 23456, 12000),
                new BedwarsStats.ModeStats(500, 300, 120, 200, 900, 1000),
                new BedwarsStats.ModeStats(3000, 1000, 800, 300, 5000, 4000),
                new BedwarsStats.ModeStats(700, 100, 60, 20, 300, 150),
                new BedwarsStats.ModeStats(2500, 0, 400, 0, 1200, 0)));
        in.put("okTwoModes", BedwarsStats.ok("TwoModes", "§a[VIP]", "vip",
                new BedwarsStats.ModeStats(900, 400, 150, 140, 2000, 1900),
                new BedwarsStats.ModeStats(100, 90, 20, 30, 400, 420),
                null,
                null,
                new BedwarsStats.ModeStats(800, 310, 130, 110, 1600, 1480)));
        in.put("okOverallOnly", BedwarsStats.ok("OverallOnly", "", "",
                new BedwarsStats.ModeStats(42, 50, 3, 9, 77, 80),
                null, null, null, null));
        in.put("neverPlayed", BedwarsStats.neverPlayed("FreshAccount"));
        in.put("nicked", BedwarsStats.nicked());
        in.put("error", BedwarsStats.error());
        return in;
    }

    /** The same inputs, for the command card's golden test in the ornithe tree. */
    public static Map<String, BedwarsStats> inputsForCard() {
        return inputs();
    }

    /** Today's rendering of every case, in the fixture's format. */
    static String render() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, BedwarsStats> e : inputs().entrySet()) {
            for (int level : new int[]{0, LEVEL}) {
                BedwarsStats s = level == 0 ? e.getValue() : e.getValue().withLevel(level);
                for (BedwarsMode mode : BedwarsMode.values()) {
                    for (boolean showRank : new boolean[]{false, true}) {
                        for (boolean labelMode : new boolean[]{false, true}) {
                            String c = e.getKey() + " level=" + level + " mode=" + mode
                                    + " showRank=" + showRank + " labelMode=" + labelMode;
                            appendCase(sb, "tab " + c, one(s.formatForTab(mode, showRank, labelMode)));
                            appendCase(sb, "nametag " + c, one(s.formatForNametag(mode, showRank, labelMode)));
                            appendCase(sb, "hover " + c, s.formatForHoverCard(mode, showRank, labelMode));
                        }
                    }
                }
            }
        }
        return sb.toString();
    }

    @Test
    public void tabNametagAndHoverTextMatchTheFrozenOutput() throws IOException {
        assertGolden(FIXTURE, render(), "bedwars-text-surfaces.actual.txt");
    }

    /**
     * TASK A2 through the game seam: the Bed Wars {@link StatText} ({@link BedwarsStatText}, which
     * {@code BedwarsGame.text(cfg)} hands every surface) renders the same frozen fixture, for every mode,
     * {@code showRank} and forced ({@code labelMode}) value the surfaces can pass.
     */
    @Test
    public void seamTextMatchesTheFrozenOutput() throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, BedwarsStats> e : inputs().entrySet()) {
            for (int level : new int[]{0, LEVEL}) {
                PlayerStats s = level == 0 ? e.getValue() : e.getValue().withLevel(level);
                for (BedwarsMode mode : BedwarsMode.values()) {
                    for (boolean showRank : new boolean[]{false, true}) {
                        for (boolean labelMode : new boolean[]{false, true}) {
                            StatText text = BedwarsStatText.fixed(mode, showRank, labelMode);
                            String c = e.getKey() + " level=" + level + " mode=" + mode
                                    + " showRank=" + showRank + " labelMode=" + labelMode;
                            appendCase(sb, "tab " + c, one(text.tab(s)));
                            appendCase(sb, "nametag " + c, one(text.nametag(s)));
                            appendCase(sb, "hover " + c, text.hoverCard(s));
                        }
                    }
                }
            }
        }
        assertGolden(FIXTURE, sb.toString(), "bedwars-text-surfaces.seam.actual.txt");
    }

    @Test
    public void twoArgumentOverloadsAreLabelModeOff() {
        for (BedwarsStats base : inputs().values()) {
            for (BedwarsStats s : new BedwarsStats[]{base, base.withLevel(LEVEL)}) {
                for (BedwarsMode mode : BedwarsMode.values()) {
                    for (boolean showRank : new boolean[]{false, true}) {
                        assertEquals(s.formatForTab(mode, showRank, false), s.formatForTab(mode, showRank));
                        assertEquals(s.formatForNametag(mode, showRank, false), s.formatForNametag(mode, showRank));
                        assertEquals(s.formatForHoverCard(mode, showRank, false), s.formatForHoverCard(mode, showRank));
                    }
                }
            }
        }
    }

    // ---- shared golden helpers (also used by the command card's golden test) ----

    public static List<String> one(String s) {
        List<String> out = new ArrayList<String>();
        out.add(s == null ? "<null>" : s);
        return out;
    }

    public static void appendCase(StringBuilder sb, String name, List<String> lines) {
        sb.append("== ").append(name).append('\n');
        for (String l : lines) sb.append(l == null ? "<null>" : l).append('\n');
    }

    /**
     * Compares {@code actual} with the fixture case by case, so a failure names the first case that
     * differs. On a mismatch the full rendering goes to {@code build/golden/<actualFile>}.
     */
    public static void assertGolden(String fixture, String actual, String actualFile) throws IOException {
        String expected = readResource(fixture);
        if (expected.equals(actual)) return;
        File out = new File("build/golden", actualFile);
        out.getParentFile().mkdirs();
        try (Writer w = new OutputStreamWriter(new java.io.FileOutputStream(out), StandardCharsets.UTF_8)) {
            w.write(actual);
        }
        String[] e = expected.split("\n", -1);
        String[] a = actual.split("\n", -1);
        String lastCase = "(start)";
        for (int i = 0; i < Math.min(e.length, a.length); i++) {
            if (e[i].startsWith("== ")) lastCase = e[i];
            if (!e[i].equals(a[i])) {
                assertEquals("first difference at line " + (i + 1) + " in case " + lastCase
                        + " (full rendering: " + out.getAbsolutePath() + ")", e[i], a[i]);
            }
        }
        assertEquals("line count (full rendering: " + out.getAbsolutePath() + ")", e.length, a.length);
    }

    public static String readResource(String path) throws IOException {
        try (InputStream in = BedwarsTextGoldenTest.class.getResourceAsStream(path)) {
            assertNotNull("missing fixture " + path, in);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) buf.write(b, 0, n);
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}

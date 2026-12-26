package com.bedwarsqol.command;

import com.bedwarsqol.stats.BedwarsStatText;
import com.bedwarsqol.stats.BedwarsStats;
import com.bedwarsqol.stats.BedwarsMode;
import com.bedwarsqol.stats.StatText;
import org.junit.Test;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static com.bedwarsqol.stats.BedwarsTextGoldenTest.appendCase;
import static com.bedwarsqol.stats.BedwarsTextGoldenTest.assertGolden;

/**
 * Pins, as literal text, the {@code /bw stats} card ({@link BedwarsStatText#cardLines}, moved out of
 * {@code BedwarsStatsCommand} in phase 4 of the game seam) for the same
 * stats set as the surface golden test ({@code com.bedwarsqol.stats.BedwarsTextGoldenTest}) plus the two
 * cases where the card falls back to the requested name (never played and OK with no display name). Every
 * case is printed for two requested names, so the name's presence on the nicked and error cards (and its
 * absence where the display name wins) is pinned.
 *
 * <p>The expected text in {@code golden/bedwars-stats-card.txt} was produced once by the card code on
 * {@code main} @ 95ff7f8, extracted unchanged into {@code cardLines}, and frozen (game seam cycle, phase 1).
 */
public class BedwarsTextGoldenTest {

    static final String FIXTURE = "/golden/bedwars-stats-card.txt";
    static final String[] REQUESTED = {"Steve", "xX_Nick_Xx"};

    static Map<String, BedwarsStats> inputs() {
        Map<String, BedwarsStats> in = new LinkedHashMap<String, BedwarsStats>(
                com.bedwarsqol.stats.BedwarsTextGoldenTest.inputsForCard());
        in.put("neverPlayedNoDisplayName", BedwarsStats.neverPlayed(null));
        in.put("okNoDisplayName", BedwarsStats.ok(null, "§6[MVP§0++§6]", "superstar",
                new BedwarsStats.ModeStats(10, 20, 1, 2, 30, 40),
                null, new BedwarsStats.ModeStats(10, 20, 1, 2, 30, 40), null, null));
        return in;
    }

    static String render() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, BedwarsStats> e : inputs().entrySet()) {
            for (int level : new int[]{0, com.bedwarsqol.stats.BedwarsTextGoldenTest.LEVEL}) {
                BedwarsStats s = level == 0 ? e.getValue() : e.getValue().withLevel(level);
                for (String name : REQUESTED) {
                    appendCase(sb, "card " + e.getKey() + " level=" + level + " requested=" + name,
                            BedwarsStatText.cardLines(name, s));
                }
            }
        }
        return sb.toString();
    }

    @Test
    public void statsCardTextMatchesTheFrozenOutput() throws IOException {
        assertGolden(FIXTURE, render(), "bedwars-stats-card.actual.txt");
    }

    /**
     * TASK A2 through the game seam: the card the command prints now comes from the Bed Wars {@link StatText}
     * ({@code commandCard}), and equals the same frozen fixture whatever mode the text was built for.
     */
    @Test
    public void seamCommandCardMatchesTheFrozenOutput() throws IOException {
        for (BedwarsMode mode : BedwarsMode.values()) {
            for (boolean flag : new boolean[]{false, true}) {
                StatText text = BedwarsStatText.fixed(mode, flag, flag);
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, BedwarsStats> e : inputs().entrySet()) {
                    for (int level : new int[]{0, com.bedwarsqol.stats.BedwarsTextGoldenTest.LEVEL}) {
                        BedwarsStats s = level == 0 ? e.getValue() : e.getValue().withLevel(level);
                        for (String name : REQUESTED) {
                            appendCase(sb, "card " + e.getKey() + " level=" + level + " requested=" + name,
                                    text.commandCard(name, s));
                        }
                    }
                }
                assertGolden(FIXTURE, sb.toString(), "bedwars-stats-card.seam.actual.txt");
            }
        }
    }

    /** The line the command printed before the lookup, literal from {@code main} @ 95ff7f8, now game text. */
    @Test
    public void seamFetchingLineIsTodaysLine() {
        for (String name : REQUESTED) {
            assertEquals("\u00a77Fetching Bedwars stats for \u00a7f" + name + "\u00a77...",
                    BedwarsStatText.fixed(BedwarsMode.UNKNOWN, true, false).commandFetching(name));
        }
    }
}

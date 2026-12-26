package com.bedwarsqol.bedwars;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * The running game's event countdown on the sidebar, on lines taken from the user's recordings (2026-12-14, PLAN
 * "Solution 1"), and the measured event schedule per mode.
 */
public class BedwarsEventClockTest {

    private static BedwarsEventClock.Reading parse(String... lines) {
        return BedwarsEventClock.parse(Arrays.asList(lines));
    }

    @Test
    public void readsTheRealEventLines() {
        BedwarsEventClock.Reading r = parse("Diamond II in 6:00");
        assertEquals("Diamond II", r.event);
        assertEquals(360, r.secondsLeft);
        r = parse("Emerald II in 0:01");
        assertEquals("Emerald II", r.event);
        assertEquals(1, r.secondsLeft);
        r = parse("Bed gone in 4:59");
        assertEquals("Bed gone", r.event);
        assertEquals(299, r.secondsLeft);
        r = parse("Sudden Death in 10:00");
        assertEquals("Sudden Death", r.event);
        assertEquals(600, r.secondsLeft);
    }

    @Test
    public void takesTheFirstMatchingLineAmongTheOthers() {
        BedwarsEventClock.Reading r = parse("12/20/26 m81K", "", "Diamond II in 5:32", "",
                "R Red: ✔ YOU", "Emerald II in 9:00", "www.hypixel.net");
        assertEquals("Diamond II", r.event);
        assertEquals(332, r.secondsLeft);
        r = parse("  Diamond III in 1:05  ");                          // trimmed
        assertEquals("Diamond III", r.event);
        assertEquals(65, r.secondsLeft);
    }

    /** As the client builds the line: team prefix + the score's name (an emoji) + suffix. */
    @Test
    public void readsTheLineWithHypixelsEmojiInIt() {
        String alien = "\uD83D\uDC7D";
        for (String line : new String[]{"Diamond II in " + alien + "5:32",
                "\u00a7fDiamond II in \u00a7a" + alien + "\u00a7a5:32"}) {
            BedwarsEventClock.Reading r = parse("", line, "");
            assertEquals("Diamond II", r.event);
            assertEquals(332, r.secondsLeft);
        }
    }

    @Test
    public void noEventLineIsNull() {
        assertNull(BedwarsEventClock.parse(null));
        assertNull(BedwarsEventClock.parse(Collections.<String>emptyList()));
        assertNull(parse((String) null));
        assertNull(parse("Mode: 8v2", "Map: Lighthouse", "Starting in 0:10s"));
        assertNull(parse("Players: 7/8", "Waiting..."));
        assertNull(parse("Diamond II in 5:3"));                          // seconds are two digits
        assertNull(parse("Diamond II in 5:321"));
        assertNull(parse(" in 5:32"));                                   // no event name
        assertNull(parse("Diamond II in :32"));
    }

    @Test
    public void measuredOffsetsOnlyForTheModesTheyWereMeasuredIn() {
        String two = "BEDWARS_EIGHT_TWO";
        String fours = "BEDWARS_FOUR_FOUR";
        String threes = "BEDWARS_FOUR_THREE";
        for (String mode : new String[]{two, fours, threes}) {
            assertEquals(mode, 360, BedwarsEventClock.offsetSeconds(mode, "Diamond II"));
            assertEquals(mode, 720, BedwarsEventClock.offsetSeconds(mode, "Emerald II"));
        }
        assertEquals(1080, BedwarsEventClock.offsetSeconds(two, "Diamond III"));
        assertEquals(1080, BedwarsEventClock.offsetSeconds(fours, "Diamond III"));
        assertEquals(-1, BedwarsEventClock.offsetSeconds(threes, "Diamond III"));
        assertEquals(1440, BedwarsEventClock.offsetSeconds(two, "Emerald III"));
        assertEquals(1800, BedwarsEventClock.offsetSeconds(two, "Bed gone"));
        assertEquals(2400, BedwarsEventClock.offsetSeconds(two, "Sudden Death"));
        for (String mode : new String[]{fours, threes}) {
            assertEquals(mode, -1, BedwarsEventClock.offsetSeconds(mode, "Emerald III"));
            assertEquals(mode, -1, BedwarsEventClock.offsetSeconds(mode, "Bed gone"));
            assertEquals(mode, -1, BedwarsEventClock.offsetSeconds(mode, "Sudden Death"));
        }
    }

    @Test
    public void unmeasuredModesAndEventsHaveNoOffset() {
        assertEquals(-1, BedwarsEventClock.offsetSeconds("BEDWARS_EIGHT_ONE", "Diamond II"));
        assertEquals(-1, BedwarsEventClock.offsetSeconds("BEDWARS_TWO_ONE_DUELS_RUSH", "Diamond II"));
        assertEquals(-1, BedwarsEventClock.offsetSeconds(null, "Diamond II"));
        assertEquals(-1, BedwarsEventClock.offsetSeconds("BEDWARS_EIGHT_TWO", null));
        assertEquals(-1, BedwarsEventClock.offsetSeconds("BEDWARS_EIGHT_TWO", "Game End"));
        assertEquals(-1, BedwarsEventClock.offsetSeconds("BEDWARS_EIGHT_TWO", "diamond ii"));
    }
}

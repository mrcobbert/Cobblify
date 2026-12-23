package com.bedwarsqol.rewind;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** The Games Kept setting: its stops, what a hand-edited value becomes, and when a new limit applies. */
public class GamesKeptTest {

    @Test
    public void everyStopKeepsItsNumberAndTheLastKeepsEverything() {
        for (int s = 10; s <= 100; s += 10) {
            assertEquals(s, GamesKept.clean(s));
            assertEquals(s, GamesKept.limit(s));
        }
        assertEquals(110, GamesKept.UNLIMITED);
        assertEquals(GamesKept.UNLIMITED, GamesKept.clean(110));
        assertEquals(PruneRules.KEEP_ALL, GamesKept.limit(110));
        assertEquals(50, RewindDefaults.DEFAULT_GAMES_KEPT);
    }

    /** A value no slider writes never keeps fewer games than the smallest stop. */
    @Test
    public void valuesOffTheSliderAreMadeValid() {
        assertEquals(GamesKept.UNLIMITED, GamesKept.clean(101));
        assertEquals(PruneRules.KEEP_ALL, GamesKept.limit(5000));
        assertEquals(50, GamesKept.clean(9));
        assertEquals(50, GamesKept.clean(0));
        assertEquals(50, GamesKept.limit(-1));
    }

    @Test
    public void whileTheMenuIsOpenTheLimitOnlyGoesUp() {
        assertEquals("a drag down waits", 100, GamesKept.next(100, 20, true));
        assertEquals("until the menu closes", 20, GamesKept.next(100, 20, false));
        assertEquals("a drag up counts at once", 60, GamesKept.next(10, 60, true));
        assertEquals(PruneRules.KEEP_ALL, GamesKept.next(10, GamesKept.UNLIMITED, true));
        assertEquals("a slip put right changes nothing", 100,
                GamesKept.next(GamesKept.next(100, 10, true), 100, false));
    }
}

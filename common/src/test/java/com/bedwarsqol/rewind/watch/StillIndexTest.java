package com.bedwarsqol.rewind.watch;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StillIndexTest {

    private static final int PLACES = 128;

    /** A rebuild from the start to {@code to}: the ticks it stopped at for a still. */
    private static int pass(StillIndex x, long to) {
        int taken = 0;
        for (long t = 0; t <= to; t++) {
            if (x.wants(t, to)) {
                x.put(t, to);
                taken++;
            }
            assertFalse("a still taken is not asked for again", x.wants(t, to));
        }
        return taken;
    }

    /** The recording begins before the game does: a still from there showed the last picture of another moment. */
    @Test
    public void noStillIsTakenBeforeTheGameStarts() {
        StillIndex x = new StillIndex(PLACES);
        x.open(20);
        pass(x, 400);
        assertFalse(x.wants(19, 0));
        assertEquals("the first is at the start", 0, x.nearest(20));
        x.clear();
        assertFalse("still so after another camera", x.wants(0, 0));
        assertTrue(x.wants(20, 0));
    }

    /** 29 minutes on 955 px and on 3,840 px: no position of a handle dragged back is without a picture. */
    @Test
    public void onePassLeavesNoPartOfTheGameWithoutAPicture() {
        for (int px : new int[]{955, 1900, 3840}) {
            long end = 35_000;
            StillIndex x = new StillIndex(PLACES);
            x.step(end / px);
            int taken = pass(x, end);
            assertTrue(px + " px: " + taken, taken <= PLACES);
            for (long t = 0; t <= end; t++) assertTrue(px + " px, tick " + t, x.nearest(t) >= 0);
            assertEquals("and the next one stops for none", 0, pass(x, end));
        }
    }

    /** Near the moment looked at the picture shown is close to exact; far from it, close for the distance. */
    @Test
    public void stillsLieCloserTheNearerTheyAre() {
        StillIndex x = new StillIndex(PLACES);
        x.step(19);
        long[] tickOf = new long[PLACES];
        for (long t = 0; t <= 18_000; t++) {
            if (x.wants(t, 18_000)) tickOf[x.put(t, 18_000)] = t;
        }
        for (long t = 0; t <= 18_000; t++) {
            long off = Math.abs(tickOf[x.nearest(t)] - t);
            assertTrue("tick " + t + " shows one " + off + " off", off <= Math.max(19, (18_000 - t) / 18 + 1));
        }
    }

    /** Handles let go here and there: each rebuild takes few new stills and every place still has a picture. */
    @Test
    public void anotherMomentTakesOnlyWhatIsMissingAroundIt() {
        StillIndex x = new StillIndex(PLACES);
        x.step(19);
        pass(x, 18_000);
        for (long to : new long[]{17_800, 12_000, 12_300, 4_000, 17_000, 900, 17_900}) {
            int taken = pass(x, to);
            assertTrue(to + ": " + taken, taken <= 70);
            assertTrue(x.size() <= PLACES);
            for (long t = Math.max(0, to - 400); t <= to; t++) assertTrue(to + ", tick " + t, x.nearest(t) >= 0);
            int without = 0;
            for (long t = 0; t <= to; t++) if (x.nearest(t) < 0) without++;
            assertTrue(to + ": " + without + " ticks without a picture", without <= to / 50);
        }
    }

    @Test
    public void theNearestStillIsShown() {
        StillIndex x = new StillIndex(10);
        int a = x.put(100, 100), b = x.put(105, 100);
        assertEquals(a, x.nearest(101));
        assertEquals(b, x.nearest(104));
        assertEquals(b, x.nearest(110));
        assertEquals(-1, x.nearest(111));
        assertFalse(x.wants(109, 110));
        assertTrue(x.wants(110, 110));
        x.clear();
        assertEquals(-1, x.nearest(100));
        assertTrue(x.wants(100, 100));
    }

    @Test
    public void whenFullTheOneMissedLeastGoes() {
        StillIndex x = new StillIndex(4);
        Set<Integer> places = new HashSet<Integer>();
        for (long t : new long[]{1000, 1005, 1010, 0}) places.add(x.put(t, 1000));
        assertEquals(4, places.size());
        int kept = x.nearest(0), added = x.put(500, 0);
        assertTrue("one of the three close together, far from the picture", added != kept);
        assertEquals(kept, x.nearest(0));
        assertTrue("which the other two make up for", x.nearest(1005) >= 0);
        assertEquals(4, x.size());
        assertEquals("the same tick keeps its place", x.nearest(500), x.put(500, 0));
        assertEquals(4, x.size());
    }
}

package com.bedwarsqol.rewind.watch;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StillIndexTest {

    /** A pass that stops where a still is wanted leaves none of what it passed without one. */
    @Test
    public void aPassCoversEveryTickOfWhatItPlaysThrough() {
        StillIndex x = new StillIndex(100);
        x.put(1013, 1013); // one the player happened to look at
        for (long t = 1000; t <= 1200; t++) {
            if (x.wants(t, 1200)) x.put(t, 1200);
        }
        assertTrue("about one in five: " + x.size(), x.size() <= 43);
        for (long t = 1000; t <= 1200; t++) assertTrue("tick " + t, x.nearest(t) >= 0);
        assertEquals(-1, x.nearest(990));
        assertEquals(-1, x.nearest(1210));
        x.clear();
        assertEquals(-1, x.nearest(1100));
        assertTrue(x.wants(1100, 1200));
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
    }

    /** A long clip: only what the places can hold around the picture is stopped for, each time. */
    @Test
    public void aLongPassTakesOnlyWhatItCanKeep() {
        StillIndex x = new StillIndex(20);
        for (int pass = 0; pass < 2; pass++) {
            int taken = 0;
            for (long t = 0; t <= 5000; t++) {
                if (x.wants(t, 5000)) {
                    x.put(t, 5000);
                    taken++;
                }
            }
            assertTrue("pass " + pass + ": " + taken, taken <= (pass == 0 ? 21 : 0));
        }
        assertTrue(x.nearest(5000) >= 0);
        assertTrue(x.nearest(4910) >= 0);
        assertFalse("full of nearer ones", x.wants(4900, 5000));
        assertTrue("the picture moved there", x.wants(4900, 4890));
    }

    @Test
    public void whenFullTheFarthestFromThePictureGoes() {
        StillIndex x = new StillIndex(4);
        Set<Integer> places = new HashSet<Integer>();
        for (long t = 0; t < 40; t += 10) places.add(x.put(t, 0));
        assertEquals(4, places.size());
        int freed = x.nearest(0);
        assertEquals("its place is used again", freed, x.put(40, 40));
        assertEquals(-1, x.nearest(0));
        assertEquals(4, x.size());
        x.put(5, 5);
        assertEquals("now the late end is the far one", -1, x.nearest(40));
        assertEquals("the same tick keeps its place", x.nearest(5), x.put(5, 5));
        assertEquals(4, x.size());
    }
}

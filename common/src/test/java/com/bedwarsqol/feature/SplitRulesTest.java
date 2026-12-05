package com.bedwarsqol.feature;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SplitRulesTest {

    @Test
    public void forgeLocksOnFirstInRangeResourceAndStays() {
        SplitRules r = new SplitRules();
        assertFalse(r.hasForge());
        // 3-D distance: 10, 10, 10 is ~17.3 blocks away, out of range even though each axis is within 16
        assertFalse(r.offerResource(true, 0, 64, 0, 10, 74, 10));
        assertFalse(r.hasForge());
        assertFalse(r.offerResource(true, 0, 64, 0, 16.01, 64, 0));
        assertFalse(r.hasForge());
        assertEquals(16.0, SplitRules.LEARN_RANGE, 0);
        // exactly 16 blocks is in range
        assertTrue(r.offerResource(true, 0, 64, 0, 0, 64, 16));
        assertTrue(r.hasForge());
        assertEquals(0, r.forgeX(), 0);
        assertEquals(64, r.forgeY(), 0);
        assertEquals(16, r.forgeZ(), 0);
        // a later offer elsewhere does not move it
        assertFalse(r.offerResource(true, 100, 64, 100, 101, 64, 100));
        assertEquals(0, r.forgeX(), 0);
        assertEquals(64, r.forgeY(), 0);
        assertEquals(16, r.forgeZ(), 0);
    }

    @Test
    public void forgeIsNotLearnedWhileThePlayerCannotLearn() {
        SplitRules r = new SplitRules();
        assertFalse(r.offerResource(false, 0, 64, 0, 1, 64, 1));
        assertFalse(r.hasForge());
        assertTrue(r.offerResource(true, 0, 64, 0, 2.5, 63.5, -1));
        assertTrue(r.hasForge());
        assertEquals(2.5, r.forgeX(), 0);
        assertEquals(63.5, r.forgeY(), 0);
        assertEquals(-1, r.forgeZ(), 0);
    }

    @Test
    public void resetForgetsTheForge() {
        SplitRules r = new SplitRules();
        r.offerResource(true, 0, 64, 0, 1, 64, 1);
        assertTrue(r.hasForge());
        r.reset();
        assertFalse(r.hasForge());
        // learns again after a reset
        assertTrue(r.offerResource(true, 0, 64, 0, 5, 64, 5));
        assertEquals(5, r.forgeX(), 0);
    }

    @Test
    public void leadingColourReadsTheFirstTeamCode() {
        assertEquals('c', SplitRules.leadingColour("\u00a7r\u00a7cSteve \u00a7r\u00a77was killed by \u00a7r\u00a79Alex\u00a7r\u00a77."));
        assertEquals('c', SplitRules.leadingColour("\u00a7r\u00a7CSteve \u00a7r\u00a77was killed by Alex."));
        assertEquals('9', SplitRules.leadingColour("\u00a7l\u00a79Steve fell into the void."));
        assertEquals(0, SplitRules.leadingColour("Steve fell into the void."));
        assertEquals(0, SplitRules.leadingColour("\u00a7r\u00a7lSteve"));
        assertEquals(0, SplitRules.leadingColour("trailing \u00a7"));
        assertEquals(0, SplitRules.leadingColour(""));
        assertEquals(0, SplitRules.leadingColour(null));
    }
}

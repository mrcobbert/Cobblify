package com.bedwarsqol.feature;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ComboPopTest {

    private static final long T0 = 1_798_000_000_000L;

    private final float[] xy = new float[4 * ComboPop.MAX_SPARKS];
    private final int[] argb = new int[ComboPop.MAX_SPARKS];

    @Test
    public void itSlamsInHangsAndIsGone() {
        ComboPop p = new ComboPop(1, T0, 1);
        assertEquals("1x", p.text());
        assertTrue("starts big", p.scale(T0) > 2f);
        assertEquals("settles", 1f, p.scale(T0 + 200), 0f);
        assertEquals(1f, p.scale(T0 + 1000), 0f);
        assertTrue("shrinks away", p.scale(T0 + 1250) < 0.6f);
        assertEquals(0f, p.scale(T0 + ComboPop.LIFE_MS), 0f);
        assertTrue(p.alive(T0 + ComboPop.LIFE_MS - 1));
        assertFalse(p.alive(T0 + ComboPop.LIFE_MS));
        assertFalse("a clock set back ends it", p.alive(T0 - 1));
        float last = -1f;
        for (long t = 0; t <= ComboPop.LIFE_MS; t += 20) {
            float d = p.drift(T0 + t);
            assertTrue(d >= last && d >= 0f && d <= 1f);
            last = d;
        }
    }

    @Test
    public void everyStepIsBiggerWithMoreSparks() {
        for (int level = 1; level < 6; level++) {
            ComboPop a = new ComboPop(level, T0, 1), b = new ComboPop(level + 1, T0, 1);
            assertTrue(b.scale(T0 + 300) > a.scale(T0 + 300));
            assertTrue(b.sparks(T0 + 50, xy, argb) > a.sparks(T0 + 50, xy, argb));
        }
        for (int level = 1; level < ComboPop.RAINBOW; level++) {
            for (int other = level + 1; other < ComboPop.RAINBOW; other++) {
                assertTrue(new ComboPop(level, T0, 1).rgb(T0) != new ComboPop(other, T0, 1).rgb(T0));
            }
        }
        ComboPop hot = new ComboPop(ComboPop.RAINBOW, T0, 1);
        assertTrue("runs through colours", hot.rgb(T0) != hot.rgb(T0 + 200));
    }

    @Test
    public void aHugeComboStaysWithinItsRoom() {
        for (int level : new int[]{1, 5, 6, 40, 999}) {
            ComboPop p = new ComboPop(level, T0, -1);
            assertTrue(p.scale(T0 + 300) <= 2.1f);
            for (long t = 0; t < ComboPop.LIFE_MS; t += 10) {
                int n = p.sparks(T0 + t, xy, argb);
                assertTrue(n >= 0 && n <= ComboPop.MAX_SPARKS);
                for (int i = 0; i < 4 * n; i++) assertTrue(Math.abs(xy[i]) < 100f);
                assertEquals("no alpha in the colour", 0, p.rgb(T0 + t) >>> 24);
            }
            assertEquals(0, p.sparks(T0 + 700, xy, argb));
        }
    }

    @Test
    public void aSparkKeepsItsPathFromFrameToFrame() {
        ComboPop p = new ComboPop(3, T0, 1);
        int n = p.sparks(T0 + 100, xy, argb);
        float[] first = xy.clone();
        p.sparks(T0 + 101, xy, argb);
        for (int i = 0; i < 4 * n; i++) assertEquals(first[i], xy[i], 0.3f);
    }
}

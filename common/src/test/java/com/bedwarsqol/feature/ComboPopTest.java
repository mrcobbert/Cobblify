package com.bedwarsqol.feature;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ComboPopTest {

    private static final long T0 = 1_798_000_000_000L;

    private final float[] xy = new float[4 * ComboPop.MOST];
    private final int[] argb = new int[ComboPop.MOST];

    @Test
    public void itIsThereAtOnceStandsStillAndIsGone() {
        assertTrue("lands large", ComboPop.pop(0f) > 1.3f);
        for (int age = 260; age < 800; age += 20) assertEquals("still", 1f, ComboPop.pop(age), 0.01f);
        ComboPop p = new ComboPop(1, T0, true);
        assertTrue("drawn in the first frame", p.squares(T0, xy, argb) > 0);
        assertEquals("a clock set back ends it", 0, p.squares(T0 - 1, xy, argb));
        assertTrue(p.alive(T0 + ComboPop.LIFE_MS - 1));
        assertFalse(p.alive(T0 + ComboPop.LIFE_MS));
        assertEquals(0, p.squares(T0 + ComboPop.LIFE_MS, xy, argb));
        assertTrue("shrinks away", width(p, T0 + ComboPop.LIFE_MS - 20) < 0.5f * width(p, T0 + 600));
    }

    @Test
    public void theNextStepSendsItOffAtOnce() {
        ComboPop p = new ComboPop(2, T0, true);
        p.replaced(T0 + 500);
        assertTrue(p.alive(T0 + 530));
        assertFalse(p.alive(T0 + 560));
        p.replaced(T0 + 540);
        assertFalse("a later step does not keep it", p.alive(T0 + 560));

        ComboPop leaving = new ComboPop(2, T0, true);
        leaving.replaced(T0 + ComboPop.LIFE_MS - 10);
        assertFalse("nor when it was leaving already", leaving.alive(T0 + ComboPop.LIFE_MS));
    }

    @Test
    public void everyStepIsBiggerWithMoreSparksAndItsOwnColour() {
        for (int step = 1; step < 6; step++) {
            ComboPop a = new ComboPop(step, T0, false), b = new ComboPop(step + 1, T0, false);
            assertTrue(b.size() > a.size());
            if (step < 5) assertTrue(sparks(b) > sparks(a));
            a.squares(T0 + 600, xy, argb);
            int[] one = argb.clone();
            b.squares(T0 + 600, xy, argb);
            assertFalse(Arrays.equals(one, argb));
        }
        assertEquals("and stops growing", new ComboPop(8, T0, false).size(), new ComboPop(50, T0, false).size(), 0f);
    }

    @Test
    public void onlyAWTapHasItsKeyAndItStandsOnTheFarSide() {
        for (int step : new int[]{1, 5, 12}) {
            int plain = new ComboPop(step, T0, false).squares(T0 + 600, xy, argb);
            float[] number = Arrays.copyOf(xy, 4 * plain);
            ComboPop tap = new ComboPop(step, T0, true);
            int n = tap.squares(T0 + 600, xy, argb);
            assertTrue(n > plain);
            assertArrayEquals("the number stays where it is", number, Arrays.copyOf(xy, 4 * plain), 0f);
            for (int i = plain; i < n; i++) assertTrue("clear of the number", xy[4 * i + 2] < -tap.halfWidth());
        }
    }

    @Test
    public void theKeyIsPressedOnce() {
        ComboPop p = new ComboPop(2, T0, true);
        int changes = 0, last = p.squares(T0 + 60, xy, argb) - new ComboPop(2, T0, false).squares(T0 + 60, xy, argb);
        for (int t = 65; t < 800; t += 5) {
            int key = p.squares(T0 + t, xy, argb) - new ComboPop(2, T0, false).squares(T0 + t, xy, argb);
            if (key != last) changes++;
            last = key;
        }
        assertEquals("down and up", 2, changes);
    }

    @Test
    public void aHugeComboStaysWithinItsRoom() {
        for (int step : new int[]{1, 5, 8, 10, 88, 888, 5000}) {
            ComboPop p = new ComboPop(step, T0, true);
            for (long t = 0; t < ComboPop.LIFE_MS; t += 10) {
                int n = p.squares(T0 + t, xy, argb);
                assertTrue(step + " needs " + n, n > 0 && n <= ComboPop.MOST);
                for (int i = 0; i < n; i++) {
                    assertEquals("solid", 0xFF, argb[i] >>> 24);
                    assertTrue(xy[4 * i] <= xy[4 * i + 2] && xy[4 * i + 1] <= xy[4 * i + 3]);
                }
            }
        }
    }

    /** The side towards the hit player: at rest the number ends where {@link ComboPop#halfWidth} says, sparks included. */
    @Test
    public void nothingReachesTowardsThePlayer() {
        for (int step = 1; step <= 12; step++) {
            ComboPop p = new ComboPop(step, T0, true);
            for (int t = 200; t < 700; t += 10) {
                int n = p.squares(T0 + t, xy, argb);
                for (int i = 0; i < n; i++) assertTrue(step + "x at " + t, xy[4 * i + 2] <= p.halfWidth() * 1.03f + 0.5f);
            }
        }
    }

    @Test
    public void theSameMomentIsTheSamePicture() {
        ComboPop p = new ComboPop(3, T0, true);
        int n = p.squares(T0 + 120, xy, argb);
        float[] first = Arrays.copyOf(xy, 4 * n);
        p.squares(T0 + 500, xy, argb);
        assertEquals(n, new ComboPop(3, T0, true).squares(T0 + 120, xy, argb));
        assertArrayEquals(first, Arrays.copyOf(xy, 4 * n), 0f);
    }

    @Test
    public void itOnlyMovesOnAndUp() {
        ComboPop p = new ComboPop(1, T0, true);
        float forward = -1f, up = -1f;
        for (long t = 0; t < ComboPop.LIFE_MS; t += 10) {
            assertTrue(p.forward(T0 + t) >= forward && p.up(T0 + t) >= up);
            forward = p.forward(T0 + t);
            up = p.up(T0 + t);
        }
    }

    private float width(ComboPop p, long now) {
        int n = p.squares(now, xy, argb);
        float min = 1e9f, max = -1e9f;
        for (int i = 0; i < n; i++) {
            min = Math.min(min, xy[4 * i]);
            max = Math.max(max, xy[4 * i + 2]);
        }
        return max - min;
    }

    private int sparks(ComboPop p) {
        return p.squares(T0 + 270, xy, argb) - p.squares(T0 + 290, xy, argb);
    }
}

package com.bedwarsqol.feature;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class MotionBlurDiagTest {

    private static final long MS = 1000000L;

    @Test
    public void summarisesOneTurnWhenThePassTurnsOff() {
        MotionBlurDiag d = new MotionBlurDiag();
        assertNull(d.onFrame(false, 0, 0, 0, 5, 1920, 1080, 240, 1000, 1.0));
        long t = 0;
        double[] smears = {10, 30, 50, 30, 10};
        for (double s : smears) {
            assertNull(d.onFrame(true, s, 4, t, 5, 1920, 1080, 240, 1000, 1.0));
            t += 10 * MS;
        }
        String line = d.onFrame(false, 0, 0, t, 5, 1920, 1080, 240, 1000, 1.0);
        assertEquals("motion-blur: turn 40ms frames=5 fps=100 smearMax=50.0px smearMean=26.0px tapsMax=4 str=5"
                + " size=1920x1080 hz=240 fpsSmoothed=1000 f=1.00", line);
        assertNull(d.onFrame(false, 0, 0, t + MS, 5, 1920, 1080, 240, 1000, 1.0));
    }

    @Test
    public void skipsTwitchesShorterThanMinFrames() {
        MotionBlurDiag d = new MotionBlurDiag();
        for (int i = 0; i < MotionBlurDiag.MIN_FRAMES - 1; i++) d.onFrame(true, 5, 2, i * MS, 5, 800, 600, 240, 1000, 1.0);
        assertNull(d.onFrame(false, 0, 0, 10 * MS, 5, 800, 600, 240, 1000, 1.0));
    }

    @Test
    public void stopsAfterMaxTurns() {
        MotionBlurDiag d = new MotionBlurDiag();
        long t = 0;
        for (int turn = 0; turn <= MotionBlurDiag.MAX_TURNS; turn++) {
            for (int i = 0; i < MotionBlurDiag.MIN_FRAMES; i++) d.onFrame(true, 5, 2, t += MS, 5, 800, 600, 240, 1000, 1.0);
            String line = d.onFrame(false, 0, 0, t += MS, 5, 800, 600, 240, 1000, 1.0);
            if (turn < MotionBlurDiag.MAX_TURNS) assertNotNull(line);
            else assertNull(line);
        }
    }
}

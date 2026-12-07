package com.bedwarsqol.feature;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Motion Blur's exposure follows the displayed frame rate (cycle 2026-12-04-motion-blur-mac, PLAN rev 2 + amendment):
 * the factor {@code f = 240 / displayedHz}, displayedHz = min(refresh, smoothed real FPS) held to 60..240, unknown
 * refresh = 240; the cap is {@code maxSmear x f} up to 0.08 of the screen, the most taps {@code maxTaps x f} up to 32.
 * At f = 1 every number the rules produce and every value sent to the shader is bit-identical to the formulas before
 * the change (A3, "Windows unchanged"); the reference values here are those formulas, copied literally.
 */
public class MotionBlurDisplayHzTest {

    // ------------------------------------------------------------------ the formulas before the change, literally

    private static double oldPw(int s) {
        int c = s < 1 ? 1 : Math.min(9, s);
        return 3.0 * Math.pow(10.0 / 3.0, (c - 5) / 4.0);
    }

    private static double oldMaxSmear(int s) {
        return 0.008 * oldPw(s);
    }

    private static double oldExposure(int s) {
        return (1.0 / 240.0) * (1.0 + Math.max(0.0, oldPw(s) - 3.0) * 3.0 / 7.0);
    }

    private static int oldMaxTaps(int s) {
        return (int) Math.floor(4.0 + 1.2 * oldPw(s));
    }

    private static void assertBits(String what, double expected, double actual) {
        assertEquals(what, Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual));
    }

    /** Refresh rates (and unknown) that must read as factor 1. */
    private static final int[] F1_REFRESH = {240, 241, 360, 500, 1000, 0, -1};

    // ------------------------------------------------------------------ displayed Hz and the factor

    @Test
    public void displayedHzIsRefreshCappedBySmoothedFpsHeldTo60To240() {
        assertEquals(240.0, MotionBlurRules.displayedHz(240, 1000), 0);
        assertEquals(240.0, MotionBlurRules.displayedHz(360, 1000), 0);
        assertEquals("unknown refresh counts as 240", 240.0, MotionBlurRules.displayedHz(0, 1000), 0);
        assertEquals(240.0, MotionBlurRules.displayedHz(-3, 1000), 0);
        assertEquals(120.0, MotionBlurRules.displayedHz(120, 1000), 0);
        assertEquals(60.0, MotionBlurRules.displayedHz(60, 1000), 0);
        assertEquals(144.0, MotionBlurRules.displayedHz(144, 1000), 0);
        assertEquals("held to 60 at the bottom", 60.0, MotionBlurRules.displayedHz(30, 1000), 0);
        // The real frame rate counts when it is under the refresh.
        assertEquals(60.0, MotionBlurRules.displayedHz(240, 60), 0);
        assertEquals(100.0, MotionBlurRules.displayedHz(144, 100), 0);
        assertEquals(120.0, MotionBlurRules.displayedHz(120, 144), 0);
        assertEquals(60.0, MotionBlurRules.displayedHz(0, 60), 0);
        assertEquals(60.0, MotionBlurRules.displayedHz(240, 10), 0);
        assertEquals("capped at the refresh, measured a hair under it: exactly the refresh", 240.0,
                MotionBlurRules.displayedHz(240, 236.5), 0);
        assertEquals(240.0, MotionBlurRules.displayedHz(240, 239.9), 0);
        assertEquals(120.0, MotionBlurRules.displayedHz(120, 119.2), 0);
        assertEquals("clearly under the refresh: the frame rate", 200.0, MotionBlurRules.displayedHz(240, 200), 0);
        assertEquals("an unknown frame rate (0) leaves the refresh", 120.0, MotionBlurRules.displayedHz(120, 0), 0);
        assertEquals(240.0, MotionBlurRules.displayedHz(0, 0), 0);
    }

    @Test
    public void factorIs240OverHz() {
        assertBits("240 Hz", 1.0, MotionBlurRules.exposureFactor(240));
        assertBits("360 Hz is held to 240", 1.0, MotionBlurRules.exposureFactor(360));
        assertBits("unknown", 1.0, MotionBlurRules.exposureFactor(0));
        assertBits("unknown", 1.0, MotionBlurRules.exposureFactor(-1));
        assertEquals(2.0, MotionBlurRules.exposureFactor(120), 0);
        assertEquals(4.0, MotionBlurRules.exposureFactor(60), 0);
        assertEquals("held to 60 at the bottom", 4.0, MotionBlurRules.exposureFactor(30), 0);
        assertEquals(240.0 / 144.0, MotionBlurRules.exposureFactor(144), 0);
    }

    // ------------------------------------------------------------------ A3: factor 1 is today, bit for bit

    @Test
    public void factorOneGivesTodaysExactNumbers() {
        for (int hz : F1_REFRESH) {
            for (double fps : new double[]{240, 240.5, 1000, 5000, 0}) {
                double f = MotionBlurRules.exposureFactor(MotionBlurRules.displayedHz(hz, fps));
                assertBits(hz + " Hz, " + fps + " FPS", 1.0, f);
                for (int s = 0; s <= 10; s++) {
                    String what = "s " + s + " at " + hz + " Hz, " + fps + " FPS";
                    assertBits("exposure " + what, oldExposure(s), MotionBlurRules.exposureSeconds(s, f));
                    assertBits("max smear " + what, oldMaxSmear(s), MotionBlurRules.maxSmear(s, f));
                    assertEquals("max taps " + what, oldMaxTaps(s), MotionBlurRules.maxTaps(s, f));
                    assertBits("max smear px " + what, oldMaxSmear(s) * 2560,
                            MotionBlurRules.maxSmearPx(s, 2560, 1440, f));
                    // The one-argument forms stay today's too.
                    assertBits("exposure " + what, oldExposure(s), MotionBlurRules.exposureSeconds(s));
                    assertBits("max smear " + what, oldMaxSmear(s), MotionBlurRules.maxSmear(s));
                    assertEquals("max taps " + what, oldMaxTaps(s), MotionBlurRules.maxTaps(s));
                }
            }
        }
    }

    // ------------------------------------------------------------------ below 240 Hz

    @Test
    public void sixtyHzQuadruplesExposureCapUnderTheCeilingTapsUnderTheLoopBound() {
        double f = MotionBlurRules.exposureFactor(MotionBlurRules.displayedHz(60, 1000));
        assertEquals(4.0, f, 0);
        assertEquals(0.08, MotionBlurRules.MAX_SMEAR_CEILING, 0);
        for (int s = 1; s <= 9; s++) {
            assertEquals("exposure " + s, 4 * oldExposure(s), MotionBlurRules.exposureSeconds(s, f), 1e-15);
            assertEquals("max smear " + s, Math.min(0.08, 4 * oldMaxSmear(s)), MotionBlurRules.maxSmear(s, f), 1e-15);
            assertTrue(MotionBlurRules.maxSmear(s, f) <= 0.08);
            int taps = MotionBlurRules.maxTaps(s, f);
            assertEquals("max taps " + s, Math.min(MotionBlurShaders.LOOP_TAPS, 4 * oldMaxTaps(s)), taps);
            assertTrue(taps <= MotionBlurShaders.LOOP_TAPS);
        }
        assertEquals("Strength 1: 4 x 0.0072", 4 * oldMaxSmear(1), MotionBlurRules.maxSmear(1, f), 1e-15);
        assertEquals("Strength 5 hits the ceiling", 0.08, MotionBlurRules.maxSmear(5, f), 0);
        assertEquals(32, MotionBlurRules.maxTaps(9, f));
        assertEquals(28, MotionBlurRules.maxTaps(5, f));
    }

    @Test
    public void oneTwentyHzDoubles() {
        double f = MotionBlurRules.exposureFactor(MotionBlurRules.displayedHz(120, 1000));
        assertEquals(2.0, f, 0);
        for (int s = 1; s <= 9; s++) {
            assertEquals("exposure " + s, 2 * oldExposure(s), MotionBlurRules.exposureSeconds(s, f), 1e-15);
            assertEquals("max smear " + s, Math.min(0.08, 2 * oldMaxSmear(s)), MotionBlurRules.maxSmear(s, f), 1e-15);
            assertEquals("max taps " + s, Math.min(MotionBlurShaders.LOOP_TAPS, 2 * oldMaxTaps(s)),
                    MotionBlurRules.maxTaps(s, f));
        }
        assertEquals(0.048, MotionBlurRules.maxSmear(5, f), 1e-15);
        assertEquals(0.08, MotionBlurRules.maxSmear(9, f), 0);
        assertEquals(32, MotionBlurRules.maxTaps(9, f));
        assertEquals(14, MotionBlurRules.maxTaps(5, f));
    }

    @Test
    public void sixtyFpsOnA240HzDisplayQuadruples() {
        double f = MotionBlurRules.exposureFactor(MotionBlurRules.displayedHz(240, 60));
        assertEquals(4.0, f, 0);
        assertEquals(4 * oldExposure(5), MotionBlurRules.exposureSeconds(5, f), 1e-15);
        assertEquals(0.08, MotionBlurRules.maxSmear(5, f), 0);
    }

    @Test
    public void loopBoundIs32AndCoversEveryFactor() {
        assertEquals(32, MotionBlurShaders.LOOP_TAPS);
        for (int hz = 1; hz <= 400; hz++) {
            for (int s = 1; s <= 9; s++) {
                int taps = MotionBlurRules.maxTaps(s, MotionBlurRules.exposureFactor(hz));
                assertTrue(hz + " Hz s " + s, taps >= MotionBlurRules.maxTaps(s) && taps <= MotionBlurShaders.LOOP_TAPS);
            }
        }
    }

    // ------------------------------------------------------------------ the frame state: same uniforms at f = 1

    /** Today's {@code MotionBlurFrame.update} on the no-reset path, copied literally: the reference for A3. */
    private static final class OldFrame {
        boolean seeded, active;
        long lastNanos;
        double lastYaw, lastPitch, speedYaw, speedPitch, smearX, smearY, smearPx;
        int taps;

        void update(long nanos, double yaw, double pitch, int strength, int width, int height, double fov) {
            if (!seeded) {
                seeded = true;
                lastNanos = nanos;
                lastYaw = yaw;
                lastPitch = pitch;
                return;
            }
            double dtSeconds = Math.max(MotionBlurRules.MIN_DT_SECONDS, (nanos - lastNanos) / 1e9);
            double rawYaw = MotionBlurRules.wrapDegrees(yaw - lastYaw) / dtSeconds;
            double rawPitch = (pitch - lastPitch) / dtSeconds;
            double keep = MotionBlurRules.keep(dtSeconds);
            speedYaw = keep * speedYaw + (1 - keep) * rawYaw;
            speedPitch = keep * speedPitch + (1 - keep) * rawPitch;
            double exposure = oldExposure(strength);
            double aspect = (double) width / height;
            double fx = yawSmear(speedYaw, exposure, fov, aspect);
            double fy = speedPitch * exposure / fov;
            double length = Math.sqrt(fx * fx + fy * fy);
            double max = oldMaxSmear(strength);
            if (length > max) {
                double scale = max / length;
                speedYaw *= scale;
                speedPitch *= scale;
                fx = yawSmear(speedYaw, exposure, fov, aspect);
                fy = speedPitch * exposure / fov;
            }
            double x = fx * width;
            double y = fy * height;
            double px = Math.sqrt(x * x + y * y);
            if (!active && px >= 1.0) {
                active = true;
            } else if (active && px < 0.1) {
                active = false;
                speedYaw = 0;
                speedPitch = 0;
                fx = 0;
                fy = 0;
                px = 0;
            }
            smearX = fx;
            smearY = fy;
            smearPx = px;
            if (active) {
                int t = (int) Math.ceil(px / 6.0);
                taps = Math.max(2, Math.min(Math.max(2, oldMaxTaps(strength)), t));
            } else {
                taps = 0;
            }
            lastNanos = nanos;
            lastYaw = yaw;
            lastPitch = pitch;
        }

        private static double yawSmear(double speed, double exposure, double fov, double aspect) {
            return speed * exposure / (fov * aspect);
        }
    }

    /** A turn that speeds up past the cap, slows down, reverses, adds pitch and stops; uneven frame times. */
    private static double[][] turnScript() {
        int n = 900;
        double[][] out = new double[n][3];
        double t = 0, yaw = 170, pitch = 0;
        for (int i = 0; i < n; i++) {
            // Every frame at most 4.0 ms (250 FPS or more), so the smoothed frame rate stays above 240.
            double dt = (i % 7 == 0) ? 0.0040 : (i % 3 == 0 ? 0.0011 : 0.0023);
            t += dt;
            double rate = i < 200 ? i * 12.0 : i < 400 ? 2400 - (i - 200) * 11.0 : i < 600 ? -150 : 0;
            yaw += rate * dt;
            if (i > 300 && i < 500) pitch += 90 * dt;
            out[i][0] = t;
            out[i][1] = yaw;
            out[i][2] = pitch;
        }
        return out;
    }

    @Test
    public void frameAtFactorOneSendsTodaysExactUniforms() {
        double[][] script = turnScript();
        int[][] sizes = {{2560, 1440}, {1920, 1080}, {1488, 894}};
        for (int[] size : sizes) {
            for (int s = 1; s <= 9; s++) {
                for (int hz : F1_REFRESH) {
                    OldFrame old = new OldFrame();
                    MotionBlurFrame frame = new MotionBlurFrame();
                    MotionBlurFrame.Sample sample = new MotionBlurFrame.Sample();
                    sample.strength = s;
                    sample.width = size[0];
                    sample.height = size[1];
                    sample.fov = 70;
                    sample.refreshHz = hz;
                    int ran = 0;
                    for (int i = 0; i < script.length; i++) {
                        long nanos = Math.round(script[i][0] * 1e9);
                        sample.nanos = nanos;
                        sample.yaw = script[i][1];
                        sample.pitch = script[i][2];
                        frame.update(sample);
                        old.update(nanos, script[i][1], script[i][2], s, size[0], size[1], 70);
                        String what = size[0] + "x" + size[1] + " s " + s + " at " + hz + " Hz, frame " + i;
                        assertEquals(what, old.active, frame.active());
                        assertBits("smearX " + what, old.smearX, frame.smearX());
                        assertBits("smearY " + what, old.smearY, frame.smearY());
                        assertBits("smearPx " + what, old.smearPx, frame.smearPx());
                        assertEquals("taps " + what, old.taps, frame.taps());
                        // The floats the GL helper sends.
                        assertEquals(Float.floatToRawIntBits((float) MotionBlurRules.textureAxisU(old.smearX)),
                                Float.floatToRawIntBits((float) MotionBlurRules.textureAxisU(frame.smearX())));
                        assertEquals(Float.floatToRawIntBits((float) MotionBlurRules.textureAxisV(old.smearY, 0)),
                                Float.floatToRawIntBits((float) MotionBlurRules.textureAxisV(frame.smearY(), 0)));
                        if (i > 0) assertBits("factor " + what, 1.0, frame.factor());
                        if (frame.active()) ran++;
                    }
                    assertTrue("the script turns the pass on", ran > 100);
                }
            }
        }
    }

    /** The steady smear in px of a constant 100 deg/s turn on a {@code refreshHz} display at {@code fps}. */
    private static double steadySmearPx(int strength, int refreshHz, int fps) {
        MotionBlurFrame frame = new MotionBlurFrame();
        MotionBlurFrame.Sample s = new MotionBlurFrame.Sample();
        s.strength = strength;
        s.width = 1920;
        s.height = 1080;
        s.fov = 70;
        s.refreshHz = refreshHz;
        for (int i = 0; i <= fps / 2; i++) {
            double t = (double) i / fps;
            s.nanos = Math.round(t * 1e9);
            s.yaw = 100 * t;
            frame.update(s);
        }
        assertTrue(frame.active());
        return frame.smearPx();
    }

    @Test
    public void sameTurnSmearsFTimesLongerBelow240Hz() {
        for (int s : new int[]{5, 9}) {
            double base = steadySmearPx(s, 240, 1000);
            assertEquals("unknown refresh", base, steadySmearPx(s, 0, 1000), 0);
            assertEquals("360 Hz", base, steadySmearPx(s, 360, 1000), 0);
            assertEquals("120 Hz", 2 * base, steadySmearPx(s, 120, 1000), base * 1e-9);
            assertEquals("60 Hz", 4 * base, steadySmearPx(s, 60, 1000), base * 1e-9);
            assertEquals("60 FPS on a 240 Hz display", 4 * base, steadySmearPx(s, 240, 60), base * 1e-6);
            assertEquals("120 FPS on a 240 Hz display", 2 * base, steadySmearPx(s, 240, 120), base * 1e-6);
            assertEquals("unknown refresh at 60 FPS", 4 * base, steadySmearPx(s, 0, 60), base * 1e-6);
        }
    }

    @Test
    public void factorRaisesTapsOnAFlickAndTheCapStopsAtTheCeiling() {
        MotionBlurFrame frame = new MotionBlurFrame();
        MotionBlurFrame.Sample s = new MotionBlurFrame.Sample();
        s.strength = 9;
        s.width = 2560;
        s.height = 1440;
        s.fov = 70;
        s.refreshHz = 60;
        for (int i = 0; i <= 300; i++) {
            double t = i / 1000.0;
            s.nanos = Math.round(t * 1e9);
            s.yaw = 3000 * t;
            frame.update(s);
        }
        assertEquals("capped at the 0.08 ceiling", 0.08 * 2560, frame.smearPx(), 1e-6);
        assertEquals(32, frame.taps());
        assertEquals(4.0, frame.factor(), 0);
        assertEquals(60.0, frame.displayHz(), 0);
    }

    /** The smoothed frame rate follows the real one over about half a second, so f does not flicker. */
    @Test
    public void smoothedFpsMovesSlowlyAndOneHitchBarelyMovesIt() {
        MotionBlurFrame frame = new MotionBlurFrame();
        MotionBlurFrame.Sample s = new MotionBlurFrame.Sample();
        s.width = 1920;
        s.height = 1080;
        s.fov = 70;
        s.refreshHz = 240;
        long nanos = 0;
        for (int i = 0; i < 3000; i++) { // 3 s at 1,000 FPS
            s.nanos = nanos += 1000000L;
            frame.update(s);
        }
        assertEquals(1000.0, frame.fpsSmoothed(), 1e-6);
        assertBits("f", 1.0, frame.factor());
        // One 50 ms hitch: the rate over the last half second hardly changes.
        s.nanos = nanos += 50000000L;
        frame.update(s);
        assertTrue("" + frame.fpsSmoothed(), frame.fpsSmoothed() > 800);
        assertBits("f after a hitch", 1.0, frame.factor());
        for (int i = 0; i < 1000; i++) {
            s.nanos = nanos += 1000000L;
            frame.update(s);
        }
        // Down to 100 FPS: f rises over about half a second, not in one frame.
        s.nanos = nanos += 10000000L;
        frame.update(s);
        assertTrue("one slow frame: " + frame.factor(), frame.factor() < 1.05);
        double at100ms = 0, at1500ms = 0;
        for (int i = 1; i < 500; i++) { // 5 s at 100 FPS
            s.nanos = nanos += 10000000L;
            frame.update(s);
            if (i == 10) at100ms = frame.factor();
            if (i == 150) at1500ms = frame.factor();
        }
        // 1,000 -> 100 FPS: the smoothed rate is 100 + 900 e^(-t / 0.5 s); it crosses 240 after about 0.9 s.
        assertBits("after 0.1 s still 1", 1.0, at100ms);
        assertEquals("after 1.5 s", 240.0 / (100 + 900 * Math.exp(-3.0)), at1500ms, 0.02);
        assertEquals(100.0, frame.fpsSmoothed(), 0.1);
        assertEquals(2.4, frame.factor(), 0.01);
        // A pause (a gap over 100 ms) is not a frame rate.
        s.nanos = nanos += 2000000000L;
        frame.update(s);
        assertEquals(100.0, frame.fpsSmoothed(), 0.5);
    }

    // ------------------------------------------------------------------ diag

    @Test
    public void turnLineCarriesHzAndFactor() {
        MotionBlurDiag d = new MotionBlurDiag();
        long t = 0;
        for (int i = 0; i < 5; i++) {
            d.onFrame(true, 20, 4, t, 5, 1488, 894, 120, 118.4, 2.0);
            t += 10000000L;
        }
        String line = d.onFrame(false, 0, 0, t, 5, 1488, 894, 120, 118.4, 2.03);
        assertTrue(line, line.endsWith(" size=1488x894 hz=120 fpsSmoothed=118 f=2.03"));
    }
}

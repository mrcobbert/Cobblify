package com.bedwarsqol.feature.ping;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The Ping prober's schedule on a fake clock (PLAN 2026-12-04-ping, hard rules 2-4, 9). */
public class PingScheduleTest {

    private static final int C1 = 1, C2 = 2;

    @Test
    public void intervalsAreTenAndFiveSeconds() {
        assertEquals(10_000L, PingSchedule.base(false));
        assertEquals(5_000L, PingSchedule.base(true));
        assertEquals(3_000L, PingSchedule.FIRST_MS);
        assertEquals(120_000L, PingSchedule.MAX_BACKOFF_MS);
    }

    @Test
    public void firstProbeThreeSecondsAfterTheConnectionIsSeen() {
        PingSchedule s = new PingSchedule();
        assertFalse(s.tick(1_000, true, C1, false));
        assertFalse(s.tick(3_999, true, C1, false));
        assertTrue(s.tick(4_000, true, C1, false));
    }

    @Test
    public void nothingStartsWhileTheGateIsClosed() {
        PingSchedule s = new PingSchedule();
        s.tick(0, false, C1, false);
        for (long t = 0; t <= 600_000; t += 50) assertFalse(s.tick(t, false, C1, false));
        assertFalse(s.inFlight());
    }

    @Test
    public void nothingStartsWithoutAConnection() {
        PingSchedule s = new PingSchedule();
        for (long t = 0; t <= 60_000; t += 50) assertFalse(s.tick(t, true, 0, false));
    }

    @Test
    public void reopeningTheGateWaitsForTheDueTime() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, false);
        assertTrue(s.tick(3_000, true, C1, false));
        s.finish(3_100, C1, true, 40);
        assertFalse(s.tick(8_000, false, C1, false));
        assertFalse(s.tick(13_099, true, C1, false));
        assertTrue(s.tick(13_100, true, C1, false));
    }

    @Test
    public void oneProbeInFlightAndTheNextIsTimedFromItsFinish() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, false);
        assertTrue(s.tick(3_000, true, C1, false));
        for (long t = 3_000; t < 9_000; t += 50) assertFalse("still in flight", s.tick(t, true, C1, false));
        s.finish(9_000, C1, true, 40); // took 6 s (a timeout would be a failure; a slow success is timed the same)
        assertFalse(s.tick(18_999, true, C1, false));
        assertTrue(s.tick(19_000, true, C1, false));
    }

    @Test
    public void fastModeIsFiveSecondsAfterEachFinish() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, true);
        assertTrue(s.tick(3_000, true, C1, true));
        s.finish(3_050, C1, true, 30);
        assertFalse(s.tick(8_049, true, C1, true));
        assertTrue(s.tick(8_050, true, C1, true));
    }

    @Test
    public void modeSwitchAppliesFromTheNextSchedule() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, false);
        assertTrue(s.tick(3_000, true, C1, false));
        s.finish(3_000, C1, true, 30);
        assertFalse(s.tick(8_000, true, C1, true)); // already scheduled at 13 s
        assertTrue(s.tick(13_000, true, C1, true));
        s.finish(13_000, C1, true, 30);
        assertTrue(s.tick(18_000, true, C1, true));
    }

    private static int probesInAnHour(boolean fast) {
        PingSchedule s = new PingSchedule();
        int n = 0;
        for (long t = 0; t <= 3_600_000; t += 50) {
            if (s.tick(t, true, C1, fast)) {
                n++;
                s.finish(t, C1, true, 20); // instant success: the fastest the schedule ever runs
            }
        }
        return n;
    }

    @Test
    public void atMost360AnHourOnNormal() {
        int n = probesInAnHour(false);
        assertTrue(n + " probes", n <= 360);
        assertTrue(n + " probes", n >= 355);
    }

    @Test
    public void atMost720AnHourOnFast() {
        int n = probesInAnHour(true);
        assertTrue(n + " probes", n <= 720);
        assertTrue(n + " probes", n >= 715);
    }

    @Test
    public void failuresDoubleTheGapUpToTwoMinutesAndStopAfterFive() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, false);
        long t = 3_000;
        assertTrue(s.tick(t, true, C1, false));
        long[] gaps = {20_000, 40_000, 80_000, 120_000};
        for (long gap : gaps) {
            s.finish(t, C1, false, -1);
            assertFalse(s.tick(t + gap - 1, true, C1, false));
            t += gap;
            assertTrue("gap " + gap, s.tick(t, true, C1, false));
        }
        s.finish(t, C1, false, -1);
        assertTrue(s.stopped());
        for (long u = t; u <= t + 3_600_000; u += 1_000) assertFalse(s.tick(u, true, C1, false));
    }

    @Test
    public void fastBackoffStartsAtTenSecondsAndIsCapped() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, true);
        assertTrue(s.tick(3_000, true, C1, true));
        s.finish(3_000, C1, false, -1);
        assertEquals(13_000, s.nextAt());
        assertEquals(PingSchedule.MAX_BACKOFF_MS, Math.min(PingSchedule.base(false) << 4, PingSchedule.MAX_BACKOFF_MS));
    }

    @Test
    public void aSuccessResetsTheBackoff() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, false);
        assertTrue(s.tick(3_000, true, C1, false));
        s.finish(3_000, C1, false, -1);
        assertTrue(s.tick(23_000, true, C1, false));
        s.finish(23_000, C1, false, -1);
        assertTrue(s.tick(63_000, true, C1, false));
        s.finish(63_000, C1, true, 50);
        assertEquals(0, s.failures());
        assertEquals(73_000, s.nextAt());
    }

    @Test
    public void aNewConnectionClearsTheStopAndTheSamples() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, false);
        long t = 3_000;
        assertTrue(s.tick(t, true, C1, false));
        s.finish(t, C1, true, 40);
        assertEquals(40, s.median());
        for (int i = 0; i < 5; i++) {
            t = s.nextAt();
            assertTrue(s.tick(t, true, C1, false));
            s.finish(t, C1, false, -1);
        }
        assertTrue(s.stopped());
        assertFalse(s.tick(t + 1, true, C2, false));
        assertFalse(s.stopped());
        assertEquals(-1, s.median());
        assertEquals(0, s.failures());
        assertTrue(s.tick(t + 1 + 10_000, true, C2, false)); // >= 3 s after C2 and >= 10 s after the last finish
    }

    @Test
    public void reconnectDuringAProbeWaitsForItAndKeepsTheSpacing() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, false);
        assertTrue(s.tick(3_000, true, C1, false));
        // C2 replaces C1 at 3.1 s while C1's probe still runs (until 8.9 s)
        assertFalse(s.tick(3_100, true, C2, false));
        for (long t = 3_100; t < 8_900; t += 50) assertFalse("old probe still in flight", s.tick(t, true, C2, false));
        s.finish(8_900, C1, true, 35);
        assertEquals("stale result adds no sample", -1, s.median());
        assertEquals("stale result adds no failure", 0, s.failures());
        assertFalse(s.tick(18_899, true, C2, false));
        assertTrue(s.tick(18_900, true, C2, false));
    }

    @Test
    public void staleFailureDoesNotCountAgainstTheNewConnection() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, false);
        assertTrue(s.tick(3_000, true, C1, false));
        s.tick(3_500, true, C2, false);
        s.finish(6_000, C1, false, -1);
        assertEquals(0, s.failures());
        assertFalse(s.stopped());
        assertEquals(16_000, s.nextAt());
    }

    @Test
    public void aFinishWithNothingInFlightIsIgnored() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, false);
        s.finish(100, C1, true, 10);
        assertEquals(-1, s.median());
        assertTrue(s.tick(3_000, true, C1, false));
    }

    @Test
    public void readingIsTheMedianOfTheLastThreeWhileFresh() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, true);
        int[] rtts = {80, 30, 50, 200};
        long t = 3_000;
        for (int r : rtts) {
            assertTrue(s.tick(t, true, C1, true));
            s.finish(t, C1, true, r);
            t = s.nextAt();
        }
        long last = t - 5_000;
        assertEquals(50, s.median()); // last three: 30, 50, 200
        assertEquals(50, s.reading(last + 29_999));
        assertEquals(-1, s.reading(last + 30_000));
    }

    @Test
    public void aLateHandOffKeepsTheSampleItsRealAge() {
        // probe starts at 3 s, completes at 3.05 s, the client thread stalls and drains it at 43.02 s (code-1 I3)
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, false);
        assertTrue(s.tick(3_000, true, C1, false));
        s.finish(43_020, 3_050, C1, true, 42);
        assertEquals(42, s.median());
        assertEquals("aged from 3.05 s: stale", -1, s.reading(43_020));
        assertEquals("next probe timed from the drain", 53_020, s.nextAt());
    }

    @Test
    public void aCompletionTimeAfterTheDrainCountsAsTheDrain() {
        PingSchedule s = new PingSchedule();
        s.tick(0, true, C1, false);
        assertTrue(s.tick(3_000, true, C1, false));
        s.finish(3_100, 9_999, C1, true, 42);
        assertEquals(42, s.reading(3_100 + 29_999));
        assertEquals(-1, s.reading(3_100 + 30_000));
    }

    @Test
    public void summaryOncePerMinuteWithCountsOnly() {
        PingSchedule s = new PingSchedule();
        assertNull(s.takeSummary(0));
        s.tick(0, true, C1, false);
        long t = 3_000;
        for (int i = 0; i < 6; i++) {
            assertTrue(s.tick(t, true, C1, false));
            s.finish(t + 40, C1, true, 40);
            t = s.nextAt();
        }
        assertNull(s.takeSummary(59_999));
        String line = s.takeSummary(60_000);
        assertEquals("PING min probes=6 ok=6 fail=0 gap=10000 median=40 inrow=0 stopped=false mode=normal", line);
        assertNull("nothing probed in the next minute", s.takeSummary(120_000));
    }

    @Test
    public void summaryLineHasOnlyFixedKeysAndNumbers() {
        String line = PingSchedule.summaryLine(12, 10, 2, 20_000, 45, 1, false, true);
        assertTrue(line, line.matches("PING min probes=\\d+ ok=\\d+ fail=\\d+ gap=\\d+ median=-?\\d+ inrow=\\d+ "
                + "stopped=(true|false) mode=(normal|fast)"));
    }
}

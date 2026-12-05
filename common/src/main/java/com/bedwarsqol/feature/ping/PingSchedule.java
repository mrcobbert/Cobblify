package com.bedwarsqol.feature.ping;

import java.util.Arrays;

/**
 * When the Ping prober starts a status ping (PLAN 2026-12-04-ping, hard rules 2-4, 9). Pure, on an injected clock in
 * ms; used only on the client thread.
 *
 * <ul>
 *   <li>At most one probe in flight, globally: a connection change does not clear it, so nothing starts until the
 *       old probe finishes.</li>
 *   <li>The next probe is due {@link #NORMAL_MS} (or {@link #FAST_MS}) after the previous one finished, and the first
 *       one on a connection {@link #FIRST_MS} after it was seen, never sooner than the base after the last finish.</li>
 *   <li>A failure doubles the gap (base &lt;&lt; failures) up to {@link #MAX_BACKOFF_MS}; a success resets it. After
 *       {@link #STOP_AFTER} failures in a row nothing starts until the connection changes.</li>
 *   <li>The reading is the median of the last {@link #SAMPLES} successes while the newest is under
 *       {@link #FRESH_MS} old.</li>
 * </ul>
 */
public final class PingSchedule {

    public static final long NORMAL_MS = 10_000L;
    public static final long FAST_MS = 5_000L;
    public static final long FIRST_MS = 3_000L;
    public static final long MAX_BACKOFF_MS = 120_000L;
    public static final long FRESH_MS = 30_000L;
    public static final long SUMMARY_EVERY_MS = 60_000L;
    public static final int STOP_AFTER = 5;
    public static final int SAMPLES = 3;

    private int connection;
    private boolean inFlight;
    private int inFlightConnection;
    private boolean finishedOnce;
    private long lastFinish;
    private long nextAt;
    private long lastGap;
    private int failures;
    private boolean stopped;
    private boolean fast;

    private final int[] samples = new int[SAMPLES];
    private int sampleCount;
    private int sampleNext;
    private long newestAt;

    private boolean summaryStarted;
    private long summaryAt;
    private int probes, oks, fails;

    public static long base(boolean fast) {
        return fast ? FAST_MS : NORMAL_MS;
    }

    /**
     * One client tick. {@code connectionId} names the current game connection (0: none); a new id resets the
     * connection's state (failures, stop, samples). Returns true exactly when a probe for {@code connectionId}
     * should start now; it is then in flight until {@link #finish}.
     */
    public boolean tick(long now, boolean gateOpen, int connectionId, boolean fast) {
        this.fast = fast;
        if (connectionId != connection) {
            connection = connectionId;
            failures = 0;
            stopped = false;
            sampleCount = 0;
            sampleNext = 0;
            nextAt = now + FIRST_MS;
            if (finishedOnce) nextAt = Math.max(nextAt, lastFinish + base(fast));
            lastGap = nextAt - now;
        }
        if (connectionId == 0 || !gateOpen || inFlight || stopped || now < nextAt) return false;
        inFlight = true;
        inFlightConnection = connectionId;
        probes++;
        return true;
    }

    /**
     * The probe started for {@code connectionId} ended at {@code now}: {@code ok} with {@code rttMs}, or failed
     * (refused, timed out, malformed). A probe for an old connection only frees the worker and sets the spacing.
     */
    public void finish(long now, int connectionId, boolean ok, int rttMs) {
        finish(now, now, connectionId, ok, rttMs);
    }

    /**
     * As {@link #finish(long, int, boolean, int)}, delivered at {@code now} for a probe that completed at
     * {@code completedAt} (the worker's clock, same timebase): a sample is aged from when it was measured, so a late
     * hand-off never makes an old reading fresh; the next probe is still timed from {@code now}.
     */
    public void finish(long now, long completedAt, int connectionId, boolean ok, int rttMs) {
        if (!inFlight || connectionId != inFlightConnection) return;
        inFlight = false;
        finishedOnce = true;
        lastFinish = now;
        long base = base(fast);
        if (connectionId != connection) {
            nextAt = Math.max(nextAt, now + base);
            return;
        }
        if (ok) {
            oks++;
            failures = 0;
            samples[sampleNext] = Math.max(0, rttMs);
            sampleNext = (sampleNext + 1) % SAMPLES;
            if (sampleCount < SAMPLES) sampleCount++;
            newestAt = Math.min(now, completedAt);
            lastGap = base;
        } else {
            fails++;
            failures++;
            if (failures >= STOP_AFTER) stopped = true;
            lastGap = Math.min(base << failures, MAX_BACKOFF_MS);
        }
        nextAt = now + lastGap;
    }

    public boolean inFlight() {
        return inFlight;
    }

    public boolean stopped() {
        return stopped;
    }

    public int failures() {
        return failures;
    }

    /** When the next probe may start (ms, same clock). */
    public long nextAt() {
        return nextAt;
    }

    /** Median of the last {@link #SAMPLES} successes on this connection, or -1. */
    public int median() {
        if (sampleCount == 0) return -1;
        int[] s = Arrays.copyOf(samples, sampleCount);
        Arrays.sort(s);
        return s[sampleCount / 2];
    }

    /** The measured value to show: the median while the newest sample is under {@link #FRESH_MS} old, else -1. */
    public int reading(long now) {
        if (sampleCount == 0 || now - newestAt >= FRESH_MS) return -1;
        return median();
    }

    /**
     * Once a minute, a DiagLog line with counts and timings only (no host or address), or null when nothing was
     * probed in that minute or the minute is not over.
     */
    public String takeSummary(long now) {
        if (!summaryStarted) {
            summaryStarted = true;
            summaryAt = now;
            return null;
        }
        if (now - summaryAt < SUMMARY_EVERY_MS) return null;
        summaryAt = now;
        String line = probes == 0 && oks == 0 && fails == 0 ? null : summaryLine(probes, oks, fails, lastGap,
                median(), failures, stopped, fast);
        probes = 0;
        oks = 0;
        fails = 0;
        return line;
    }

    /** The summary line's shape: fixed keys, numbers and booleans only. */
    public static String summaryLine(int probes, int ok, int fail, long gapMs, int medianMs, int failuresInRow,
                                     boolean stopped, boolean fast) {
        return "PING min probes=" + probes + " ok=" + ok + " fail=" + fail + " gap=" + gapMs
                + " median=" + medianMs + " inrow=" + failuresInRow + " stopped=" + stopped
                + " mode=" + (fast ? "fast" : "normal");
    }
}

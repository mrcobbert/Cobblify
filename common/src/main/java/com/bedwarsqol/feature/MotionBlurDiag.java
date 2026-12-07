package com.bedwarsqol.feature;

import java.util.Locale;

/**
 * Motion Blur's diagnostic trail: one summary line per turn (a run of frames with the pass on), so two machines'
 * {@code chat-diag.log} files can be compared: how long the turn ran, its frame rate, and the smear it drew. Plain
 * Java; {@link MotionBlur} feeds it every decided frame and writes what it returns. At most {@link #MAX_TURNS} lines a
 * session. Render thread only.
 */
public final class MotionBlurDiag {

    /** Turns logged per session at most. */
    public static final int MAX_TURNS = 200;
    /** Turns shorter than this many frames are not logged (a twitch). */
    public static final int MIN_FRAMES = 5;

    private boolean inTurn;
    private long startNanos, lastNanos;
    private int frames, maxTaps, strength, width, height;
    private double maxSmearPx, sumSmearPx;
    private int refreshHz;
    private double fpsSmoothed, factor;
    private int logged;

    /**
     * One decided frame. Returns the turn's summary line when a turn just ended (the pass went from on to off) and is
     * worth logging, else null. The display's refresh, the smoothed frame rate and the exposure factor are the last
     * turn frame's.
     */
    public String onFrame(boolean active, double smearPx, int taps, long nanos, int strength, int width, int height,
                          int refreshHz, double fpsSmoothed, double factor) {
        if (active) {
            if (!inTurn) {
                inTurn = true;
                startNanos = nanos;
                frames = 0;
                maxTaps = 0;
                maxSmearPx = 0;
                sumSmearPx = 0;
            }
            frames++;
            lastNanos = nanos;
            sumSmearPx += smearPx;
            if (smearPx > maxSmearPx) maxSmearPx = smearPx;
            if (taps > maxTaps) maxTaps = taps;
            this.strength = strength;
            this.width = width;
            this.height = height;
            this.refreshHz = refreshHz;
            this.fpsSmoothed = fpsSmoothed;
            this.factor = factor;
            return null;
        }
        if (!inTurn) return null;
        inTurn = false;
        if (frames < MIN_FRAMES || logged >= MAX_TURNS) return null;
        logged++;
        double seconds = (lastNanos - startNanos) / 1e9;
        double fps = seconds > 0 ? (frames - 1) / seconds : 0;
        return String.format(Locale.ROOT,
                "motion-blur: turn %.0fms frames=%d fps=%.0f smearMax=%.1fpx smearMean=%.1fpx tapsMax=%d str=%d size=%dx%d"
                        + " hz=%d fpsSmoothed=%.0f f=%.2f",
                seconds * 1000, frames, fps, maxSmearPx, sumSmearPx / frames, maxTaps, strength, width, height,
                refreshHz, fpsSmoothed, factor);
    }
}

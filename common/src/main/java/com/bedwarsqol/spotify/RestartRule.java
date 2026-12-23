package com.bedwarsqol.spotify;

/** A helper that stopped by itself is started again at most three times a session, each time after a longer wait. */
final class RestartRule {

    private static final long[] WAITS = {2_000_000_000L, 10_000_000_000L, 30_000_000_000L};

    private int crashes;

    /** Nanoseconds until the next start, or -1: no more. */
    long afterCrash() {
        return crashes < WAITS.length ? WAITS[crashes++] : -1;
    }
}

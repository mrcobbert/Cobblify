package com.bedwarsqol.feature.chat;

/**
 * Liveness of one chat socket (PLAN 2026-12-01 Amendments 5, 9, 18). The socket's event loop runs {@link #check}
 * every {@link #CHECK_EVERY_MS}: it pings when {@link #PING_EVERY_MS} have passed since the last ping, closes as dead
 * when nothing was read for more than {@link #DEAD_AFTER_MS} (every frame counts, a pong included), and closes while
 * a Rewind recording plays. Pure: the caller passes the time. One instance per channel, used only on that channel's
 * event loop (not thread-safe).
 */
public final class ChatLink {

    public static final long CHECK_EVERY_MS = 5_000L;
    public static final long PING_EVERY_MS = 30_000L;
    public static final long DEAD_AFTER_MS = 75_000L;

    /** What the check decided. */
    public enum Step {
        /** Nothing to do. */
        NONE,
        /** Send a protocol ping now. */
        PING,
        /** Nothing read for too long: close the channel, then back off. */
        DEAD,
        /** A recording plays: close the channel and do not connect. */
        MUTED
    }

    private long lastReadMs;
    private long lastPingMs;

    /** A link that opened at {@code now}: the open counts as a read and as a ping. */
    public ChatLink(long now) {
        this.lastReadMs = now;
        this.lastPingMs = now;
    }

    /** Any frame arrived (text, ping, pong, close). */
    public void onRead(long now) {
        lastReadMs = now;
    }

    public long lastReadMs() {
        return lastReadMs;
    }

    /** The periodic decision. Muted wins, then dead, then a due ping (which is recorded as sent). */
    public Step check(long now, boolean muted) {
        if (muted) {
            return Step.MUTED;
        }
        if (now - lastReadMs > DEAD_AFTER_MS) {
            return Step.DEAD;
        }
        if (now - lastPingMs >= PING_EVERY_MS) {
            lastPingMs = now;
            return Step.PING;
        }
        return Step.NONE;
    }
}

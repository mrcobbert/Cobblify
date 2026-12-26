package com.bedwarsqol.spotify;

/** The volume while the slider is dragged: at most ten levels a second reach Spotify, and always the last one. */
public final class SpotifySlider {

    private static final long APART = 100_000_000L;
    /** Spotify's answer needs a moment; until then the slider stays where it was let go. */
    private static final long SETTLE = 1_500_000_000L;

    private boolean held;
    private boolean moved;
    private int level;
    private int sent = -1;
    private long at;

    public boolean held() {
        return held;
    }

    public void grab(int percent, long now) {
        held = true;
        moved = true;
        level = percent;
        sent = -1;
        at = now - APART;
    }

    public void drag(int percent) {
        level = percent;
    }

    public void release() {
        held = false;
    }

    /** The level to send now, or -1. */
    public int due(long now) {
        if (!moved || level == sent || held && now - at < APART) {
            return -1;
        }
        sent = level;
        at = now;
        return level;
    }

    /** The level to draw. */
    public int shown(int spotify, long now) {
        if (moved && !held && now - at > SETTLE) {
            moved = false;
        }
        return moved ? level : spotify;
    }
}

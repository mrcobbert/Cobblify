package com.bedwarsqol.rewind.watch;

import java.util.Map;
import java.util.TreeMap;

/**
 * Which moments of the game have a small still, and in which of a fixed number of places it is kept. Going back in a
 * recording means playing it again from the start, so while the export range is trimmed the viewer keeps a still every
 * {@value #EVERY} ticks of what it plays through and shows those at once ({@link PlaybackSession#rebuildInView}). Pure.
 */
public final class StillIndex {

    /** Ticks between stills: a quarter second. */
    public static final int EVERY = 5;

    private final int places;
    private final TreeMap<Long, Integer> byTick = new TreeMap<Long, Integer>();

    public StillIndex(int places) {
        this.places = places;
    }

    /**
     * A still of {@code tick} is worth taking for a player who looks at {@code near}: none is close to it yet, it is
     * within what all places together span, and it would not push out one nearer to {@code near}.
     */
    public boolean wants(long tick, long near) {
        long d = Math.abs(tick - near);
        Long n = nearestTick(tick);
        if (n == null) return d <= (long) places * EVERY;
        if (Math.abs(n - tick) < EVERY || d > (long) places * EVERY) return false;
        return byTick.size() < places
                || d < Math.max(Math.abs(byTick.firstKey() - near), Math.abs(byTick.lastKey() - near));
    }

    /**
     * The place to keep a still of {@code tick} in: a free one, else that of the still farthest from {@code near} (what
     * the player looks at).
     */
    public int put(long tick, long near) {
        Integer had = byTick.get(tick);
        if (had != null) return had;
        int place = byTick.size();
        if (place >= places) {
            long first = byTick.firstKey(), last = byTick.lastKey();
            place = byTick.remove(Math.abs(first - near) > Math.abs(last - near) ? first : last);
        }
        byTick.put(tick, place);
        return place;
    }

    /** The place of the still nearest to {@code tick}, or -1 when none is within {@value #EVERY} ticks. */
    public int nearest(long tick) {
        Long n = nearestTick(tick);
        return n == null || Math.abs(n - tick) > EVERY ? -1 : byTick.get(n);
    }

    private Long nearestTick(long tick) {
        Map.Entry<Long, Integer> a = byTick.floorEntry(tick), b = byTick.ceilingEntry(tick);
        if (a == null) return b == null ? null : b.getKey();
        return b == null || tick - a.getKey() <= b.getKey() - tick ? a.getKey() : b.getKey();
    }

    public int size() {
        return byTick.size();
    }

    /** What was drawn no longer matches what would be drawn (another camera, another window size). */
    public void clear() {
        byTick.clear();
    }
}

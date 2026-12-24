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

    /** No still is near enough to {@code tick} to leave it out. */
    public boolean wants(long tick) {
        Long n = nearestTick(tick);
        return n == null || Math.abs(n - tick) >= EVERY;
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

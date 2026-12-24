package com.bedwarsqol.rewind.watch;

import java.util.Map;
import java.util.TreeMap;

/**
 * Which moments of the game have a small still, and in which of a fixed number of places it is kept. Going back in a
 * recording means playing it again from the start, so while the export range is trimmed the viewer keeps stills of what
 * it plays through and shows those at once ({@link PlaybackSession#rebuildInView}). They lie close together around the
 * moment looked at and farther apart the farther they are from it, so a fixed number spans the whole game. Pure.
 */
public final class StillIndex {

    /** The least ticks between stills: a quarter second. */
    public static final int EVERY = 5;
    /** Two stills lie this share of their distance to the moment looked at apart. */
    private static final int SHARE = 18;

    private final int places;
    private final TreeMap<Long, Integer> byTick = new TreeMap<Long, Integer>();
    /** The moment the stills were last taken around. */
    private long home;
    private int every = EVERY;
    private long first;

    public StillIndex(int places) {
        this.places = places;
    }

    /** Starts empty, for a game that can be watched from {@code first} on: before it there is no world to picture. */
    public void open(long first) {
        this.first = first;
        clear();
    }

    /** What one step of a dragged handle covers: closer stills than that are of no use. */
    public void step(long ticks) {
        every = (int) Math.max(EVERY, Math.min(ticks, 100_000));
    }

    private long gap(long tick, long near) {
        return Math.max(every, Math.abs(tick - near) / SHARE);
    }

    /** A still of {@code tick} is worth taking for a player who looks at {@code near}. */
    public boolean wants(long tick, long near) {
        if (tick < first) return false;
        Long a = byTick.floorKey(tick), b = byTick.ceilingKey(tick);
        long gap = gap(tick, near);
        if (a != null && tick - a < gap || b != null && b - tick < gap) return false;
        return byTick.size() < places || spare(near) != null;
    }

    /** The still that is missed least: the closest to its neighbours for where it lies; null when none is too close. */
    private Long spare(long near) {
        Long found = null, before = null, at = null;
        double least = 0.75;
        for (Long after : byTick.keySet()) {
            if (at != null) {
                double use = use(before, at, after, near);
                if (use < least) {
                    least = use;
                    found = at;
                }
            }
            before = at;
            at = after;
        }
        return at != null && use(before, at, null, near) < least ? at : found;
    }

    private double use(Long before, long at, Long after, long near) {
        if (before == null && after == null) return 1;
        long l = before == null ? after - at : at - before, r = after == null ? at - before : after - at;
        return (l + r) / 2.0 / gap(at, near);
    }

    /** The place to keep a still of {@code tick} in: a free one, else that of the one missed least. */
    public int put(long tick, long near) {
        home = near;
        Integer had = byTick.get(tick);
        if (had != null) return had;
        int place = byTick.size();
        if (place >= places) {
            Long spare = spare(near);
            if (spare == null) {
                long first = byTick.firstKey(), last = byTick.lastKey();
                spare = Math.abs(first - near) > Math.abs(last - near) ? first : last;
            }
            place = byTick.remove(spare);
        }
        byTick.put(tick, place);
        return place;
    }

    /** The place of the nearest still to {@code tick}; -1 when none is as near as stills are to lie there. */
    public int nearest(long tick) {
        Map.Entry<Long, Integer> a = byTick.floorEntry(tick), b = byTick.ceilingEntry(tick);
        if (a == null || b != null && b.getKey() - tick < tick - a.getKey()) a = b;
        return a == null || Math.abs(a.getKey() - tick) > gap(tick, home) ? -1 : a.getValue();
    }

    public int size() {
        return byTick.size();
    }

    /** What was drawn no longer matches what would be drawn (another camera, another window size). */
    public void clear() {
        byTick.clear();
    }
}

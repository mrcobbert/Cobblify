package com.bedwarsqol.spotify;

import com.bedwarsqol.rewind.watch.PlaybackGate;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Which cover belongs to the song on the card. The cover comes a moment after the title: until then the last one stays
 * for {@link #KEEP}, so the card does not blink, and after that there is none rather than a wrong one. On macOS it is
 * loaded here from its address, one at a time. Client thread, apart from the loading itself.
 */
public final class SpotifyCovers {

    /** Loads a cover ({@link SpotifyCover#load}). */
    public interface Source {
        int[] load(String address) throws IOException;
    }

    private static final class Loaded {
        final String address;
        final int[] pixels;
        /** Refused only because a recording plays. */
        final boolean later;

        Loaded(String address, int[] pixels, boolean later) {
            this.address = address;
            this.pixels = pixels;
            this.later = later;
        }
    }

    static final long KEEP = 4_000_000_000L;
    private static final long AGAIN = 5_000_000_000L;
    private static final int TRIES = 3;

    private final Source source;
    private final AtomicReference<Loaded> loaded = new AtomicReference<Loaded>();
    private SongState song = SongState.NOTHING;
    private long changedAt;
    private int[] pixels;
    /** {@link #pixels} are this song's. */
    private boolean fresh;
    /** The address {@link #pixels} came from (macOS). */
    private String from = "";
    private boolean loading;
    private int tries;
    private long tryAt;

    public SpotifyCovers(Source source) {
        this.source = source;
    }

    /** @param arrived a cover the helper sent (Windows), or null */
    public void tick(SongState now, int[] arrived, long time) {
        if (!now.sameSong(song) || !now.art.equals(song.art)) {
            changedAt = time;
            fresh = !now.art.isEmpty() && now.art.equals(from);
            tries = 0;
            tryAt = time;
        }
        song = now;
        if (arrived != null) {
            pixels = arrived;
            fresh = true;
        }
        Loaded l = loaded.getAndSet(null);
        if (l != null) {
            loading = false;
            if (l.later) {
                tries--;
            } else if (l.pixels != null && l.address.equals(now.art)) {
                pixels = l.pixels;
                from = l.address;
                fresh = true;
            }
        }
        if (!fresh && !loading && tries < TRIES && time - tryAt >= 0 && now.visible() && SpotifyCover.allowed(now.art)) {
            load(now.art);
            tries++;
            tryAt = time + AGAIN;
        }
    }

    /** The picture to draw (a new array for a new picture), or null. */
    public int[] current(long time) {
        return fresh || time - changedAt < KEEP ? pixels : null;
    }

    private void load(final String address) {
        loading = true;
        Thread t = new Thread(() -> {
            int[] got = null;
            boolean later = false;
            try {
                got = source.load(address);
            } catch (PlaybackGate.PlaybackMutedException e) {
                later = true;
            } catch (IOException | RuntimeException e) {
                // no cover
            }
            loaded.set(new Loaded(address, got, later));
        }, "cobblify-spotify-cover");
        t.setDaemon(true);
        t.start();
    }
}

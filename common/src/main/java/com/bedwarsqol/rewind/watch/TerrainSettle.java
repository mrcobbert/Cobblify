package com.bedwarsqol.rewind.watch;

/**
 * The terrain of a view the camera was just put in, complete in the frame that shows it first. A renderer finds and
 * builds what a camera sees over several frames, one step each: what is built is taken in, what is seen is looked for
 * again, what is missing is handed out. In play nobody notices; after a seek the first of those frames would show the
 * sections of the old camera, so mostly sky. {@link #run} takes the steps of those frames at once.
 */
public final class TerrainSettle {

    /** A renderer, in the frame that is drawn, after its own step. */
    public interface Renderer {

        /** One frame's step. */
        void step();

        /** Nothing is being built or waits to be; null when the renderer does not say. */
        Boolean idle();

        /** Leaves the builders a moment. */
        void rest();

        long nanoTime();
    }

    /**
     * Idle steps in a row that mean it is complete. Between two waves of sections the renderer looks idle for two: one
     * takes the built sections in and looks again at what is seen, the next collects that and hands out the rest.
     */
    static final int IDLE_STEPS = 3;
    /** What the frame a seek landed in waits at most; the near sections are built first. */
    static final long LANDED_NS = 30_000_000L;
    /** The same for each frame a seek forward flies through, with a renderer that draws a frame late. */
    static final long FLYING_NS = 1_000_000L;

    private TerrainSettle() {
    }

    /**
     * What a frame drawn now may take for {@link #run}, or -1 for a frame like any other. An export waits for its
     * terrain itself, and the trim mode has a picture up while it rebuilds.
     *
     * @param drawn {@link PlaybackSession#landings()} at the frame before
     * @param late  the renderer draws the sections it looked for in the frame before
     */
    public static long capNs(PlaybackSession s, int drawn, boolean late) {
        if (!s.active() || s.exporting()) {
            return -1;
        }
        if (s.landings() != drawn) {
            return LANDED_NS;
        }
        return late && s.state() == PlaybackSession.State.CATCHING_UP && !s.holding() ? FLYING_NS : -1;
    }

    /** Steps until the terrain is complete or {@code capNs} have gone by, at least once. @return the steps taken */
    public static int run(Renderer r, long capNs) {
        long end = r.nanoTime() + capNs;
        int steps = 0;
        int idle = 0;
        do {
            r.step();
            steps++;
            Boolean now = r.idle();
            if (now == null || now) {
                idle++;
            } else {
                idle = 0;
                if (r.nanoTime() < end) {
                    r.rest();
                }
            }
        } while (idle < IDLE_STEPS && r.nanoTime() < end);
        return steps;
    }
}

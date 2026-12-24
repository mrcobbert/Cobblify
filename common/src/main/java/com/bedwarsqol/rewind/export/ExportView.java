package com.bedwarsqol.rewind.export;

import com.bedwarsqol.gui.sheet.SheetMotion;

/**
 * The timeline's stretch of the game in export mode over time ({@link ExportWindow}): the whole game first, so the eye
 * keeps its place, then in to the range; still while a handle is held, unless it is held at an edge; then only as much
 * movement as the range needs. Times of day are milliseconds from any one clock.
 */
public final class ExportView {

    static final long OPEN_WAIT_MS = 260, OPEN_MS = 260, FIT_MS = 180, FOLLOW_MS = 160;
    /** From opening until the timeline has zoomed in. */
    public static final long OPENED_MS = OPEN_WAIT_MS + OPEN_MS;
    /** A handle held at an edge brings in this share of the stretch per second. */
    static final double PUSH = 0.6;
    /** The longest step one frame may push by. */
    private static final long PUSH_STEP_MS = 100;

    private ExportWindow from;
    private ExportWindow to;
    private long startMs;
    private long ms;
    private long pushedMs = -1;

    public ExportView(ExportRange range, long nowMs) {
        from = ExportWindow.whole(range.lengthUs());
        to = ExportWindow.fit(range);
        startMs = nowMs + OPEN_WAIT_MS;
        ms = OPEN_MS;
    }

    /** The stretch to draw now. */
    public ExportWindow at(long nowMs) {
        return from.toward(to, SheetMotion.KNOB.at((nowMs - startMs) / (double) ms));
    }

    /** The stretch it stands at once nothing moves. */
    public ExportWindow target() {
        return to;
    }

    private void move(ExportWindow w, long nowMs, long lasts) {
        if (w.same(to)) return;
        from = at(nowMs);
        to = w;
        startMs = nowMs;
        ms = lasts;
    }

    /** A handle was taken hold of: the timeline stands still under it. */
    public void hold(long nowMs) {
        from = to = at(nowMs);
        pushedMs = -1;
    }

    /** A frame with a handle held: {@code side} is the edge it is held against (-1, 1) or 0. @return true if it grew */
    public boolean push(int side, long nowMs) {
        long last = pushedMs;
        pushedMs = side == 0 ? -1 : nowMs;
        if (side == 0 || last < 0) return false;
        long dt = Math.max(0, Math.min(PUSH_STEP_MS, nowMs - last));
        ExportWindow w = to.grow(side, (long) (to.spanUs() * PUSH * dt / 1000.0));
        if (w.same(to)) return false;
        from = to = w;
        return true;
    }

    /** The range was set (a handle let go, or a key). */
    public void settle(ExportRange range, long nowMs) {
        pushedMs = -1;
        move(to.settle(range), nowMs, FIT_MS);
    }

    /** The playhead stands at {@code us}: the timeline goes with it when it leaves the stretch. */
    public void follow(long us, long nowMs) {
        move(to.follow(us), nowMs, FOLLOW_MS);
    }
}

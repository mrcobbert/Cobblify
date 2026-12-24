package com.bedwarsqol.rewind.export;

/**
 * The stretch of the game the timeline shows in export mode. On the whole game a 15 s range is a few pixels wide and
 * its handles overlap, so export mode shows {@value #TIMES} times the range (at least {@value #MIN_SPAN_US} us) around
 * it. Times are microseconds from the game start.
 *
 * <ul>
 *   <li>{@link #settle}: after an end moved, a new stretch only when the range fills too little or too much of this one
 *       or stands at its edge, so most drags end with nothing moving.</li>
 *   <li>{@link #grow}: a handle held against an edge brings in more of the game on that side.</li>
 *   <li>{@link #follow}: the playhead left the stretch.</li>
 * </ul>
 *
 * Immutable.
 */
public final class ExportWindow {

    public static final long MIN_SPAN_US = 10_000_000L;
    public static final int TIMES = 3;
    /** The range's share of the stretch below or above which {@link #settle} fits again. */
    private static final double LEAST = 0.2, MOST = 0.62;
    /** A range end nearer an edge than this share of the stretch fits again (not at the game's own ends). */
    private static final double MARGIN = 0.08;

    private final long lengthUs;
    private final long fromUs;
    private final long toUs;

    private ExportWindow(long lengthUs, long fromUs, long toUs) {
        this.lengthUs = lengthUs;
        this.fromUs = fromUs;
        this.toUs = toUs;
    }

    /** The whole game, as outside export mode. */
    public static ExportWindow whole(long lengthUs) {
        long len = Math.max(0L, lengthUs);
        return new ExportWindow(len, 0, len);
    }

    /** {@code span} long from {@code from}, moved inside the game. */
    private static ExportWindow at(long len, long from, long span) {
        if (span >= len) return whole(len);
        long f = Math.max(0L, Math.min(len - span, from));
        return new ExportWindow(len, f, f + span);
    }

    /** The stretch around {@code r}, the range in its middle. */
    public static ExportWindow fit(ExportRange r) {
        long span = Math.max(MIN_SPAN_US, TIMES * (r.endUs() - r.startUs()));
        return at(r.lengthUs(), r.startUs() + (r.endUs() - r.startUs()) / 2 - span / 2, span);
    }

    public long fromUs() {
        return fromUs;
    }

    public long toUs() {
        return toUs;
    }

    public long spanUs() {
        return toUs - fromUs;
    }

    public boolean shows(long us) {
        return us >= fromUs && us <= toUs;
    }

    /** This stretch, or one that fits {@code r} when this one shows it too small, too large or at an edge. */
    public ExportWindow settle(ExportRange r) {
        double share = (r.endUs() - r.startUs()) / (double) Math.max(1L, spanUs());
        long margin = (long) (spanUs() * MARGIN);
        boolean left = r.startUs() < fromUs + (fromUs > 0 ? margin : 0);
        boolean right = r.endUs() > toUs - (toUs < lengthUs ? margin : 0);
        return share < LEAST || share > MOST || left || right ? fit(r) : this;
    }

    /** {@code us} more of the game on the left ({@code side < 0}) or on the right. */
    public ExportWindow grow(int side, long us) {
        long by = Math.max(0L, us);
        return side < 0 ? new ExportWindow(lengthUs, Math.max(0L, fromUs - by), toUs)
                : new ExportWindow(lengthUs, fromUs, Math.min(lengthUs, toUs + by));
    }

    /** This stretch, or as long a one with {@code us} a third in when this one does not show it. */
    public ExportWindow follow(long us) {
        return shows(us) ? this : at(lengthUs, us - spanUs() / 3, spanUs());
    }

    /** The stretch {@code f} (0 to 1) of the way from this one to {@code o}. */
    public ExportWindow toward(ExportWindow o, float f) {
        if (f >= 1f) return o;
        if (f <= 0f) return this;
        return new ExportWindow(lengthUs, fromUs + (long) ((o.fromUs - fromUs) * (double) f),
                toUs + (long) ((o.toUs - toUs) * (double) f));
    }

    public boolean same(ExportWindow o) {
        return o != null && o.fromUs == fromUs && o.toUs == toUs;
    }
}

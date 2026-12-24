package com.bedwarsqol.rewind.export;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** The stretch of the game the timeline shows in export mode, at rest ({@link ExportWindow}) and moving. */
public class ExportWindowTest {

    private static final long S = 1_000_000L, LEN = 600 * S;

    private static ExportRange range(long a, long b) {
        return new ExportRange(LEN, a * S, b * S);
    }

    private static void assertWindow(double from, double to, ExportWindow w) {
        assertEquals(from, w.fromUs() / 1e6, 1e-3);
        assertEquals(to, w.toUs() / 1e6, 1e-3);
    }

    @Test
    public void itShowsThreeTimesTheRangeInsideTheGame() {
        assertWindow(85, 130, ExportWindow.fit(range(100, 115)));
        assertWindow(95.5, 105.5, ExportWindow.fit(range(100, 101))); // never less than 10 s
        assertWindow(0, 45, ExportWindow.fit(range(0, 15)));
        assertWindow(555, 600, ExportWindow.fit(range(585, 600)));
        assertWindow(0, 600, ExportWindow.fit(range(100, 400)));
        assertWindow(0, 5, ExportWindow.fit(new ExportRange(5 * S, 0, 2 * S)));
    }

    @Test
    public void itMovesOnlyWhenTheRangeNeedsIt() {
        ExportWindow w = ExportWindow.fit(range(100, 115)); // 85 to 130
        assertSame(w, w.settle(range(95, 115)));
        assertSame(w, w.settle(range(100, 125)));
        assertNotSame("at the right edge", w, w.settle(range(112, 128)));
        assertNotSame("at the left edge", w, w.settle(range(86, 100)));
        assertNotSame("too small to trim", w, w.settle(range(100, 105)));
        assertNotSame("too large to see around", w, w.settle(range(92, 124)));
        ExportWindow first = ExportWindow.fit(range(0, 15));
        assertSame("the game's own start is no edge", first, first.settle(range(0, 15)));
    }

    @Test
    public void itGrowsToTheGamesEndsAndFollowsThePlayhead() {
        ExportWindow w = ExportWindow.fit(range(100, 115));
        assertWindow(80, 130, w.grow(-1, 5 * S));
        assertWindow(85, 135, w.grow(1, 5 * S));
        assertWindow(0, 130, w.grow(-1, 500 * S));
        assertWindow(85, 600, w.grow(1, 5000 * S));
        assertSame(w, w.follow(130 * S));
        assertWindow(185, 230, w.follow(200 * S));
        assertWindow(555, 600, w.follow(600 * S));
    }

    @Test
    public void openingItZoomsFromTheWholeGameToTheRange() {
        ExportView v = new ExportView(range(100, 115), 1000);
        assertWindow(0, 600, v.at(1000));
        assertWindow(0, 600, v.at(1000 + ExportView.OPEN_WAIT_MS));
        ExportWindow half = v.at(1000 + ExportView.OPEN_WAIT_MS + ExportView.OPEN_MS / 2);
        assertTrue(half.fromUs() > 0 && half.fromUs() < 85 * S && half.toUs() > 130 * S && half.toUs() < LEN);
        assertWindow(85, 130, v.at(1000 + ExportView.OPENED_MS));
        assertWindow(85, 130, v.at(999_999));
    }

    @Test
    public void aHeldHandleStopsItAndAnEdgeBringsInMore() {
        ExportView v = new ExportView(range(100, 115), 0);
        long mid = ExportView.OPEN_WAIT_MS + 100;
        ExportWindow then = v.at(mid);
        v.hold(mid);
        assertTrue(then.same(v.at(mid + 5000)));

        v = new ExportView(range(100, 115), 0);
        v.hold(1000);
        assertFalse("not at an edge", v.push(0, 1000));
        assertFalse("the first frame there only starts the clock", v.push(-1, 1010));
        assertTrue(v.push(-1, 1110)); // 0.1 s: 6 % of 45 s
        assertWindow(85 - 2.7, 130, v.at(1110));
        assertTrue("a slow frame pushes no further than 0.1 s", v.push(-1, 9000));
        assertWindow(85 - 2.7 - 0.06 * 47.7, 130, v.at(9000));
        for (int i = 0; i < 400; i++) v.push(-1, 9000 + i * 100);
        assertFalse("the game's start", v.push(-1, 99_000));
        assertEquals(0, v.at(99_000).fromUs());
    }

    @Test
    public void lettingGoFitsAgainAndMovesFromWhereItStands() {
        ExportView v = new ExportView(range(100, 115), 0);
        v.hold(1000);
        v.settle(range(100, 120), 2000);
        assertWindow(85, 130, v.at(2500));
        v.settle(range(112, 128), 3000);
        assertWindow(85, 130, v.at(3000));
        assertWindow(96, 144, v.at(3000 + ExportView.FIT_MS));
        v.follow(300 * S, 4000);
        assertWindow(96, 144, v.at(4000));
        assertWindow(284, 332, v.at(4000 + ExportView.FOLLOW_MS));
        assertTrue(v.target().shows(300 * S));
    }
}

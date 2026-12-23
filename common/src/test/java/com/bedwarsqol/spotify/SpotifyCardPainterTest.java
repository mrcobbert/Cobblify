package com.bedwarsqol.spotify;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** TASK A3, A8: what the card draws, in the accepted design's numbers. */
public class SpotifyCardPainterTest {

    private static final int FILL = 0x6F000000;
    private static final int ACCENT = 0xFFC0DCFF;

    private static final class Paper implements SpotifyCardPainter.Pen {
        final List<String> all = new ArrayList<String>();
        /** The colour on top at each pixel's middle. */
        final int[][] top = new int[SpotifyCard.HEIGHT][SpotifyCard.WIDTH];

        @Override
        public void rect(float x1, float y1, float x2, float y2, int argb) {
            assertTrue("inside the card", x1 >= 0 && y1 >= 0 && x2 <= SpotifyCard.WIDTH && y2 <= SpotifyCard.HEIGHT);
            assertTrue("not empty", x1 < x2 && y1 < y2);
            all.add("rect " + Integer.toHexString(argb));
            for (int y = 0; y < top.length; y++) {
                for (int x = 0; x < top[y].length; x++) {
                    if (x + 0.5f >= x1 && x + 0.5f < x2 && y + 0.5f >= y1 && y + 0.5f < y2) {
                        top[y][x] = argb;
                    }
                }
            }
        }

        @Override
        public void cover(float x, float y, float size) {
            all.add("cover " + x + " " + y + " " + size);
        }

        @Override
        public void text(String s, float x, float y, int argb) {
            all.add("text " + s + " " + x + " " + y + " " + Integer.toHexString(argb));
        }

        boolean has(String line) {
            return all.contains(line);
        }

        boolean anywhere(int argb) {
            for (int[] row : top) {
                for (int c : row) {
                    if (c == argb) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    private static SpotifyCardPainter.Look look(String state, int volume, boolean quiet, boolean open) {
        SpotifyCardPainter.Look l = new SpotifyCardPainter.Look();
        l.song = SpotifyProtocol.parse(FakeSpotifyHelper.song(state, volume, quiet), 0).song;
        l.title = "Title";
        l.artist = "Artist";
        l.progress = 0.5f;
        l.volume = volume;
        l.quiet = quiet;
        l.open = open;
        l.cover = true;
        l.background = true;
        l.accent = ACCENT;
        return l;
    }

    private static Paper draw(SpotifyCardPainter.Look l) {
        Paper p = new Paper();
        SpotifyCardPainter.draw(p, l, FILL);
        return p;
    }

    @Test
    public void aSongWithChatClosed() {
        Paper p = draw(look("playing", 50, false, false));
        assertEquals("two rectangles for the bar, one for the panel, one picture, two texts",
                Arrays.asList("rect 6f000000", "rect 40ffffff", "rect ffc0dcff", "cover 4.0 4.0 28.0",
                        "text Title 37.0 4.0 ffffffff", "text Artist 37.0 15.0 ffc0dcff"), p.all);
        assertEquals(ACCENT, p.top[30][37]);
        assertEquals(ACCENT, p.top[31][37 + 54]);
        assertEquals("half of 111", 0x40FFFFFF, p.top[30][37 + 56]);
    }

    @Test
    public void pausedIsDimAndMarked() {
        Paper p = draw(look("paused", 50, false, false));
        assertTrue(p.has("text Title 37.0 4.0 ffaaaaaa"));
        assertTrue(p.has("text Artist 37.0 15.0 ffaaaaaa"));
        assertEquals("the picture is darkened after it is drawn", p.all.indexOf("cover 4.0 4.0 28.0") + 1,
                p.all.indexOf("rect 99000000"));
        assertFalse("no accent", p.anywhere(ACCENT));
        assertEquals("the pause mark", 0xFFAAAAAA, p.top[15][143]);
        assertEquals(FILL, p.top[15][145]);
        assertEquals(0xFFAAAAAA, p.top[21][147]);
    }

    @Test
    public void quietIsMarkedAndTheArtistMakesRoom() {
        Paper p = draw(look("playing", 14, true, false));
        assertEquals(ACCENT, p.top[18][143]);
        Paper both = draw(look("paused", 14, true, false));
        assertEquals("left of the pause mark", ACCENT, both.top[18][143 - SpotifyCard.MARK_WIDTH]);
        int all = SpotifyCard.TEXT_WIDTH;
        assertEquals(all, SpotifyCardPainter.artistWidth(false, false));
        assertEquals(all - 9, SpotifyCardPainter.artistWidth(true, false));
        assertEquals(all - 18, SpotifyCardPainter.artistWidth(true, true));
    }

    @Test
    public void openChatShowsWhatIsOffered() {
        SpotifyCardPainter.Look l = look("playing", 50, false, true);
        Paper p = draw(l);
        for (String line : p.all) {
            assertFalse("the artist's row is the buttons", line.startsWith("text Artist"));
        }
        for (SpotifyCard.Part b : SpotifyCard.BUTTONS) {
            assertEquals(b.name(), 0x26FFFFFF, p.top[SpotifyCard.ROW_Y][b.x]);
        }
        int handle = SpotifyCard.SLIDER_X + Math.round(SpotifyCard.SLIDER_WIDTH / 2f);
        assertEquals(0xFFE6E6E6, p.top[SpotifyCard.ROW_Y + 2][handle]);
        assertEquals(0xFFFFFFFF, p.top[SpotifyCard.ROW_Y + 5][SpotifyCard.SLIDER_X]);

        l.hover = SpotifyCard.Part.NEXT;
        p = draw(l);
        assertEquals(0x59FFFFFF, p.top[SpotifyCard.ROW_Y][SpotifyCard.Part.NEXT.x]);
        assertEquals(0x26FFFFFF, p.top[SpotifyCard.ROW_Y][SpotifyCard.Part.PREVIOUS.x]);

        l = look("playing", 14, true, true);
        assertEquals("quiet is on", ACCENT, draw(l).top[SpotifyCard.ROW_Y][SpotifyCard.Part.QUIET.x]);

        l = look("playing", -1, false, true);
        p = draw(l);
        assertEquals("no level, no slider", FILL, p.top[SpotifyCard.ROW_Y + 5][SpotifyCard.SLIDER_X]);
        assertEquals(FILL, p.top[SpotifyCard.ROW_Y][SpotifyCard.Part.QUIET.x]);
        assertEquals(0x26FFFFFF, p.top[SpotifyCard.ROW_Y][SpotifyCard.Part.TOGGLE.x]);
    }

    @Test
    public void theSliderStaysOnTheCardAtBothEnds() {
        for (int v : new int[] {0, 1, 99, 100}) {
            draw(look("playing", v, false, true));
        }
    }

    @Test
    public void withoutACoverANoteAndWithoutABackgroundNoPanel() {
        SpotifyCardPainter.Look l = look("playing", 50, false, false);
        l.cover = false;
        Paper p = draw(l);
        assertEquals(0xFF1A1A1A, p.top[4][4]);
        assertTrue(p.anywhere(0xFF7A7A7A));
        for (String line : p.all) {
            assertFalse(line.startsWith("cover"));
        }
        l.background = false;
        assertFalse(draw(l).has("rect 6f000000"));
    }
}

package com.bedwarsqol.spotify;

import org.junit.Test;

import java.util.EnumSet;
import java.util.Set;

import static com.bedwarsqol.spotify.SpotifyCard.Part;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** TASK A3, A4, A5, A8, A17: the card's places, the slider and when the Mac may ask. */
public class SpotifyCardTest {

    private static final long SECOND = 1_000_000_000L;
    private static final SongState ALL = SpotifyProtocol.parse(FakeSpotifyHelper.song("playing", 50, false), 0).song;
    private static final SongState NONE = SpotifyProtocol.parse(FakeSpotifyHelper.song("playing", -1, false)
            .replace("\"previous\":true,\"toggle\":true,\"next\":true", "\"previous\":false,\"toggle\":false,\"next\":false"), 0).song;

    private static Set<Part> parts(SongState s) {
        Set<Part> out = EnumSet.noneOf(Part.class);
        for (int y = -2; y < SpotifyCard.HEIGHT + 2; y++) {
            for (int x = -2; x < SpotifyCard.WIDTH + 2; x++) {
                Part p = SpotifyCard.at(x, y, s);
                boolean inside = x >= 0 && y >= 0 && x < SpotifyCard.WIDTH && y < SpotifyCard.HEIGHT;
                assertEquals("the whole card takes the click, and nothing beside it", inside, p != null);
                if (p != null) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    @Test
    public void whatIsUnderTheMouse() {
        assertEquals(EnumSet.allOf(Part.class), parts(ALL));
        assertEquals("a card that only shows the song", EnumSet.of(Part.CARD), parts(NONE));
        assertFalse(NONE.controls());
        for (Part b : SpotifyCard.BUTTONS) {
            assertEquals(b, SpotifyCard.at(b.x + 6, 20, ALL));
            assertTrue("inside the text's column", b.x + SpotifyCard.BUTTON_WIDTH <= SpotifyCard.SLIDER_X - 2);
        }
        assertNull(SpotifyCard.at(-0.1f, 5, ALL));
        assertEquals(SpotifyCard.WIDTH - SpotifyCard.PAD - 2, SpotifyCard.SLIDER_X + SpotifyCard.SLIDER_WIDTH);
    }

    @Test
    public void theSlidersLevels() {
        assertEquals(0, SpotifyCard.volumeAt(0));
        assertEquals(0, SpotifyCard.volumeAt(SpotifyCard.SLIDER_X));
        assertEquals(51, SpotifyCard.volumeAt(SpotifyCard.SLIDER_X + 25));
        assertEquals(100, SpotifyCard.volumeAt(SpotifyCard.SLIDER_X + SpotifyCard.SLIDER_WIDTH));
        assertEquals(100, SpotifyCard.volumeAt(900));
    }

    @Test
    public void aDragSendsTenASecondAndTheLast() {
        SpotifySlider s = new SpotifySlider();
        assertEquals(-1, s.due(0));
        assertEquals(50, s.shown(50, 0));
        s.grab(10, 0);
        int sent = 0;
        int last = -1;
        for (int ms = 0; ms < 1000; ms += 5) {
            s.drag(10 + ms / 20);
            int n = s.due(ms * 1_000_000L);
            if (n >= 0) {
                sent++;
                last = n;
            }
        }
        assertTrue("" + sent, sent == 10);
        s.drag(77);
        s.release();
        assertTrue(last != 77);
        assertEquals(77, s.due(SECOND));
        assertEquals(-1, s.due(SECOND));
        assertEquals("until Spotify answers", 77, s.shown(50, SECOND));
        assertEquals(76, s.shown(76, 3 * SECOND));
    }

    @Test
    public void longTextIsCut() {
        SpotifyCard.Measure six = s -> 6 * s.length();
        assertEquals("short", SpotifyCard.fit("short", 30, six));
        assertEquals("a lon...", SpotifyCard.fit("a long title", 48, six));
        assertEquals("a...", SpotifyCard.fit("a long title", 30, six));
        assertEquals("", SpotifyCard.fit("a long title", 5, six));
    }

    @Test
    public void aCardWithoutThePermissionSaysSo() {
        SongState asked = SpotifyProtocol.parse(FakeSpotifyHelper.BLOCKED, 0).song;
        SongState refused = SpotifyProtocol.parse(FakeSpotifyHelper.BLOCKED.replace("undecided", "denied"), 0).song;
        for (SongState s : new SongState[] {asked, refused}) {
            assertTrue(s.blocked());
            assertTrue("never an empty screen", s.visible());
            assertFalse(s.controls());
            assertEquals("Allow Spotify", SpotifyCard.title(s));
        }
        assertEquals("in the macOS pop-up", SpotifyCard.artist(asked));
        assertEquals("in System Settings", SpotifyCard.artist(refused));
        for (String p : new String[] {"granted", "none-needed", "unavailable"}) {
            assertFalse("no song, or no Spotify: " + p,
                    SpotifyProtocol.parse(FakeSpotifyHelper.BLOCKED.replace("undecided", p), 0).song.visible());
        }
        SongState heard = SpotifyProtocol.parse(FakeSpotifyHelper.UNDECIDED, 0).song;
        assertFalse("a song that is known shows", heard.blocked());
        assertEquals(FakeSpotifyHelper.TITLE, SpotifyCard.title(heard));
        assertEquals("Marker artist", SpotifyCard.artist(heard));
        assertFalse(SongState.NOTHING.visible());
    }

    @Test
    public void theQuestionIsPutInCalmMomentsOnly() {
        SpotifyAsk a = new SpotifyAsk();
        assertFalse("in play", a.due(SongState.Permission.UNDECIDED, false, 0));
        for (SongState.Permission p : SongState.Permission.values()) {
            if (p != SongState.Permission.UNDECIDED) {
                assertFalse(p.name(), a.due(p, true, 0));
            }
        }
        assertTrue(a.due(SongState.Permission.UNDECIDED, true, 0));
        assertFalse("while it is on screen", a.due(SongState.Permission.UNDECIDED, true, 30 * SECOND));
        assertTrue(a.due(SongState.Permission.UNDECIDED, true, 61 * SECOND));
        assertFalse("answered", a.due(SongState.Permission.DENIED, true, 61 * SECOND));
    }
}

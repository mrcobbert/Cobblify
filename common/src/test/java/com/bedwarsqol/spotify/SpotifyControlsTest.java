package com.bedwarsqol.spotify;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.bedwarsqol.spotify.SpotifyCard.Part;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** TASK A3, A5: what a key or a click sends. */
public class SpotifyControlsTest {

    private static final long SECOND = 1_000_000_000L;
    private static final SongState LOUD = song(70, false);
    private static final SongState QUIET = song(14, true);

    private final List<String> sent = new ArrayList<String>();
    private final SpotifyControls controls = new SpotifyControls(sent::add);

    private static SongState song(int volume, boolean quiet) {
        return SpotifyProtocol.parse(FakeSpotifyHelper.song("playing", volume, quiet), 0).song;
    }

    @Test
    public void eachButtonsCommand() {
        for (Part p : SpotifyCard.BUTTONS) {
            assertTrue(controls.press(p, LOUD, 0));
        }
        assertEquals(Arrays.asList("previous", "toggle", "next", "quiet on"), sent);
        assertFalse(controls.press(Part.CARD, LOUD, 0));
        assertFalse(controls.press(Part.VOLUME, LOUD, 0));
        assertEquals(4, sent.size());
    }

    @Test
    public void nothingIsSentThatIsNotOffered() {
        for (Part p : SpotifyCard.BUTTONS) {
            assertFalse(controls.press(p, SongState.NOTHING, 0));
        }
        assertFalse(controls.press(Part.QUIET, song(-1, false), 0));
        assertEquals(Collections.emptyList(), sent);
    }

    @Test
    public void twoQuickPressesOfQuietGoOnAndOff() {
        controls.press(Part.QUIET, LOUD, 0);
        assertTrue("shown at once", controls.quiet(LOUD, 1));
        controls.press(Part.QUIET, LOUD, 2);
        assertFalse(controls.quiet(LOUD, 3));
        assertEquals(Arrays.asList("quiet on", "quiet off"), sent);
    }

    @Test
    public void spotifysAnswerWins() {
        controls.press(Part.QUIET, LOUD, 0);
        assertTrue(controls.quiet(QUIET, 1));
        assertFalse("ended elsewhere, just after", controls.quiet(LOUD, 2));
        controls.press(Part.QUIET, LOUD, 3);
        assertFalse("no answer came", controls.quiet(LOUD, 2 * SECOND));
    }

    @Test
    public void movingTheSliderIsTheNewLevelAndEndsQuiet() {
        controls.press(Part.QUIET, LOUD, 0);
        sent.clear();
        controls.grab(40, 1);
        assertFalse(controls.quiet(LOUD, 2));
        controls.tick(2);
        assertEquals(Collections.singletonList("volume 40"), sent);
        controls.drag(60);
        assertEquals(60, controls.volume(QUIET, 3));
        controls.release();
        controls.drag(90);
        controls.tick(4);
        assertEquals("the last one is always sent", Arrays.asList("volume 40", "volume 60"), sent);
        assertEquals(60, controls.volume(LOUD, 5));
        assertEquals("then Spotify's own", 70, controls.volume(LOUD, 3 * SECOND));
    }
}

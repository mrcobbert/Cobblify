package com.bedwarsqol.spotify;

import org.junit.Test;

import java.util.Base64;
import java.util.Random;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** TASK A2, A14, A18: what the mod takes from the helper. */
public class SpotifyProtocolTest {

    private static final String SONG = FakeSpotifyHelper.song("paused", 40, true);

    private static SpotifyProtocol.Line parse(String s) {
        return SpotifyProtocol.parse(s, 0);
    }

    @Test
    public void theLines() {
        assertEquals(1, parse("{\"ready\":true,\"protocol\":1}").ready);
        assertNotNull(parse("{\"alive\":true}"));
        SongState s = parse(SONG).song;
        assertEquals(SongState.Play.PAUSED, s.play);
        assertEquals(40, s.volume);
        assertTrue(s.quiet && s.previous && s.toggle && s.next && s.visible() && s.controls());
        assertEquals(1 / 60f, s.progress(50_000_000_000L), 1e-6); // paused: it stands still
        SongState p = parse(SONG.replace("paused", "playing")).song;
        assertEquals(11 / 60f, p.progress(10_000_000_000L), 1e-6);
        assertEquals(1f, p.progress(900_000_000_000L), 0f);
        assertFalse(parse(SONG.replace("paused", "none")).song.visible());
        assertFalse(parse(SONG.replace(FakeSpotifyHelper.TITLE, " \\u200b")).song.visible());
    }

    @Test
    public void anythingElseIsNoLine() {
        String[] bad = {
            "", " ", "null", "[]", "1", "\"x\"", "{", "{}", SONG + SONG, SONG + ",", "[" + SONG + "]",
            SONG.replace("40", "\"40\""), SONG.replace("40", "101"), SONG.replace("40", "-2"), SONG.replace("40", "4.5"),
            SONG.replace("40", "1e99"), SONG.replace("40", "NaN"), SONG.replace("40", "null"), SONG.replace("40", "[40]"),
            SONG.replace("60000", "99999999999"), SONG.replace("1000,", "-1,"), SONG.replace("paused", "stopped"),
            SONG.replace("none-needed", "yes"), SONG.replace("\"quiet\":true,", ""), SONG.replace("true", "1"),
            SONG.replace("\"art\":\"\"", "\"art\":{}"), SONG.replace("}", ",\"volume\":3}"), SONG.replace('"', '\''),
            "{\"cover\":1,\"part\":0,\"rgb\":\"AAAA\"}", "{\"cover\":1,\"part\":0,\"rgb\":\"!\"}", "{\"cover\":1}",
        };
        for (String s : bad) {
            assertNull(s, parse(s));
        }
        Random r = new Random(5);
        for (int i = 0; i < 20_000; i++) {
            StringBuilder b = new StringBuilder(SONG);
            for (int k = r.nextInt(4); k >= 0; k--) {
                b.setCharAt(r.nextInt(b.length()), (char) r.nextInt(300));
            }
            parse(b.toString()); // never throws
        }
    }

    private static String part(int cover, int part, byte[] rgb) {
        return "{\"cover\":" + cover + ",\"part\":" + part + ",\"rgb\":\"" + Base64.getEncoder().encodeToString(rgb) + "\"}";
    }

    @Test
    public void aCoverInOrder() {
        SpotifyProtocol.CoverParts parts = new SpotifyProtocol.CoverParts();
        int[] want = new int[128 * 128];
        int[] got = null;
        Random r = new Random(1);
        for (int p = 0; p < 32; p++) {
            byte[] rgb = new byte[4 * 128 * 3];
            r.nextBytes(rgb);
            for (int i = 0; i < 4 * 128; i++) {
                want[p * 4 * 128 + i] = 0xFF000000 | (rgb[3 * i] & 255) << 16 | (rgb[3 * i + 1] & 255) << 8 | rgb[3 * i + 2] & 255;
            }
            assertNull(got);
            got = parts.add(parse(part(9, p, rgb)).part);
        }
        assertArrayEquals(want, got);
    }

    @Test
    public void aCoverWithALineMissingIsNone() {
        byte[] rgb = new byte[4 * 128 * 3];
        for (int missing = 0; missing < 32; missing++) {
            SpotifyProtocol.CoverParts parts = new SpotifyProtocol.CoverParts();
            for (int p = 0; p < 32; p++) {
                if (p != missing) {
                    assertNull(parts.add(parse(part(1, p, rgb)).part));
                }
            }
        }
        SpotifyProtocol.CoverParts mixed = new SpotifyProtocol.CoverParts();
        for (int p = 0; p < 32; p++) {
            assertNull(mixed.add(parse(part(p < 9 ? 1 : 2, p, rgb)).part));
        }
        assertNull(parse(part(1, 32, rgb)));
    }

    @Test
    public void titlesAreClean() {
        String[][] table = {
            {null, ""},
            {"  Two   words ", "Two words"},
            {"\u00a7cRed \u00a7kmagic", "cRed kmagic"},
            {"a\u202eb\u200bc\u0007d\ne", "abcd e"},
            {"Bjo\u0308rk", "Bj\u00f6rk"},
            {"\u591c\u306b\u99c6\u3051\u308b", "\u591c\u306b\u99c6\u3051\u308b"},
            {"party \ud83c\udf89 time", "party time"},
            {"x\u0316\u0317\u0318\u0319\u031ay", "x\u0316\u0317y"},
            {"\u0316\u0317lone", "lone"},
        };
        for (String[] row : table) {
            assertEquals(row[1], SongText.clean(row[0]));
        }
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            longText.append('m');
        }
        assertEquals(64, SongText.clean(longText.toString()).length());
    }
}

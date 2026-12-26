package com.bedwarsqol.hud;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** TASK A8 and D7: names in Arabic and Hebrew, and nothing of a song for Rewind. */
public class SpotifyHudTest {

    @Test
    public void rightToLeftNamesReadRight() {
        assertEquals("Hebrew, last letter first", "\u05DD\u05D5\u05DC\u05E9",
                SpotifyHud.ordered("\u05E9\u05DC\u05D5\u05DD"));
        String arabic = SpotifyHud.ordered("\u0633\u0644\u0627\u0645");
        assertTrue("joined letters", arabic.chars().allMatch(c -> c >= 0xFE70));
        assertEquals("a Latin word keeps its place and order", "Live \u05DD\u05D5\u05DC\u05E9",
                SpotifyHud.ordered("Live \u05E9\u05DC\u05D5\u05DD"));
        String latin = "Bj\u00F6rk - \u65E5\u672C\u8A9E";
        assertSame("everything else is left alone", latin, SpotifyHud.ordered(latin));
    }

    @Test
    public void theCardIsNeverHandedToTheRecorder() throws Exception {
        String hud = "src/main/java/com/bedwarsqol/hud/";
        String card = new String(Files.readAllBytes(Paths.get(hud + "SpotifyHud.java")), StandardCharsets.UTF_8);
        assertFalse(card.contains("HudCapture"));
        String all = new String(Files.readAllBytes(Paths.get(hud + "BedwarsHudRenderer.java")), StandardCharsets.UTF_8);
        int from = all.indexOf("// ----- Spotify (");
        int to = all.indexOf("// ----- Keystrokes (WASD");
        assertTrue(from > 0 && to > from);
        assertFalse(all.substring(from, to).contains("HudCapture"));
    }
}

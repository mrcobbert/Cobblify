package com.bedwarsqol.rewind.watch;

import com.bedwarsqol.rewind.export.ExportWindow;
import com.bedwarsqol.rewind.RecordingMeta;
import com.bedwarsqol.rewind.RewindFormat;
import com.bedwarsqol.rewind.export.ExportRange;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * TASK A9, A10: the viewer bar's geometry (mockup {@code drawBar}), time and x, marker hit rects, seek on release.
 * The bar sits at the bottom edge (the user's call after dev.102, replacing parity B11/Q1's top bar); its camera menu
 * opens upward and the flight-speed bar and the ridden name sit at the top. Rewind Export TASK U3: the export range's
 * two handles on the timeline.
 */
public class ViewerLayoutTest {

    static final long LEN = 406_600_000L;
    static final int D = RewindFormat.MARKER_DEATH, F = RewindFormat.MARKER_FINAL_KILL, K = RewindFormat.MARKER_KEY;

    static ViewerLayout layout(float w, long len, long[] us, int[] kinds) {
        return ViewerLayout.of(w, 540, GalleryModelTest.MC, len, us, kinds);
    }

    static ViewerLayout plain(float w) {
        return layout(w, LEN, new long[]{60_000_000L, 200_000_000L}, new int[]{D, F});
    }

    static float right(float[] r) {
        return r[0] + r[2];
    }

    @Test
    public void geometryAtNineSixtyMatchesTheMockupAtTheBottomEdge() {
        ViewerLayout l = plain(960);
        float by = 540 - 2 - 26;
        assertArrayEquals(new float[]{2, by, 956, 26}, l.bar, 0f);
        assertArrayEquals(new float[]{7, by + 5, 16, 16}, l.play, 0f);
        // camera key: 7 + widest (icon 14 + "Free camera") + 6 + 6 + 7
        float camW = 7 + (14 + GalleryModelTest.MC.width("Free camera", ViewerLayout.FONT)) + 6 + 6 + 7;
        assertArrayEquals(new float[]{2 + 956 - 5 - camW, by + 5, camW, 16}, l.camera, 0f);
        float spW = GalleryModelTest.MC.width("0.25x", ViewerLayout.FONT) + 12;
        assertArrayEquals(new float[]{l.camera[0] - 4 - spW, by + 5, spW, 16}, l.speed, 0f);
        assertEquals(l.speed[0] - 9, l.timeRight, 0f);
        float wMax = GalleryModelTest.MC.width("0:00", ViewerLayout.FONT)
                + GalleryModelTest.MC.width(" / 6:47", ViewerLayout.FONT);
        assertEquals(l.timeRight - wMax, l.timeLeft, 0f);
        assertEquals(2 + 5 + 16 + 7, l.stripX, 0f);
        assertEquals(l.timeLeft - 9 - l.stripX, l.stripW, 0f);
        assertEquals(by + 8, l.stripY, 0f);
        assertEquals(10, l.stripH, 0f);
        assertEquals(" / 6:47", l.totalLabel());
    }

    @Test
    public void everyWidthFromThreeTwentyToNineSixtyKeepsPartsInOrder() {
        for (int w = 320; w <= 960; w++) {
            ViewerLayout l = plain(w);
            assertTrue(right(l.bar) <= w - 2 + 1e-3f);
            assertTrue("w " + w, right(l.play) < l.stripX - 1);
            assertTrue("w " + w, l.stripW >= 40);
            assertTrue("w " + w, l.stripX + l.stripW < l.timeLeft);
            assertTrue("w " + w, l.timeRight < l.speed[0]);
            assertTrue("w " + w, right(l.speed) < l.camera[0]);
            assertTrue("w " + w, right(l.camera) <= right(l.bar) - 5 + 1e-3f);
        }
    }

    @Test
    public void timeAndXRoundTripWithinOnePixel() {
        for (int w : new int[]{320, 427, 641, 683, 960}) {
            ViewerLayout l = plain(w);
            float inner = l.stripW - 2;
            for (int x = (int) Math.ceil(l.stripX + 1); x <= l.stripX + 1 + inner; x++) {
                assertEquals("w " + w + " x " + x, x, l.xOf(l.timeAt(x)), 1f);
            }
            long perPixel = (long) Math.ceil(LEN / inner);
            for (long t = 0; t <= LEN; t += 1_234_567L) {
                assertEquals(t, l.timeAt(l.xOf(t)), perPixel);
            }
            assertEquals(l.stripX + 1, l.xOf(0), 0f);
            assertEquals(l.stripX + 1 + inner, l.xOf(LEN), 1e-3f);
            assertEquals(0, l.timeAt(l.stripX - 50));
            assertEquals(LEN, l.timeAt(l.stripX + l.stripW + 50));
        }
    }

    @Test
    public void zeroLengthDoesNotDivideByZero() {
        ViewerLayout l = layout(427, 0, new long[0], new int[0]);
        assertEquals(l.stripX + 1, l.xOf(0), 0f);
        assertEquals(0, l.timeAt(l.stripX + 30));
    }

    @Test
    public void markerIconsSitOnTheirTimeAndTheirHitRectsClickThem() {
        ViewerLayout l = plain(960);
        assertEquals(2, l.markerCount());
        for (int i = 0; i < 2; i++) {
            float[] icon = l.markerIcon(i), hit = l.markerHit(i);
            long t = i == 0 ? 60_000_000L : 200_000_000L;
            assertEquals(Math.round(l.xOf(t) - 7 / 2f), icon[0], 0f);
            assertEquals(l.stripY + 1, icon[1], 0f);
            assertArrayEquals(new float[]{icon[0] - 1, l.stripY - 1, 9, 12}, hit, 0f);
            ViewerLayout.Hit h = l.hit(icon[0] + 3, icon[1] + 3, false);
            assertSame(ViewerLayout.Part.MARKER, h.part);
            assertEquals(i, h.index);
        }
        // the key marker is 5 wide
        ViewerLayout k = layout(960, LEN, new long[]{100_000_000L}, new int[]{K});
        assertEquals(5, k.markerIcon(0)[2], 0f);
    }

    @Test
    public void markersOnTheSamePixelStayClickable() {
        long t = 100_000_000L;
        ViewerLayout l = layout(427, LEN, new long[]{t, t, t + 30_000, t}, new int[]{D, F, D, K});
        assertEquals(4, l.markerCount());
        // a deterministic fan: each icon starts STEP px right of the one drawn before it
        for (int i = 1; i < 4; i++) {
            assertEquals(l.markerIcon(i - 1)[0] + ViewerLayout.MARKER_STEP, l.markerIcon(i)[0], 0f);
        }
        assertEvery(l, 4);
    }

    @Test
    public void markersCrowdedAtTheEndFanInsideTheStrip() {
        ViewerLayout l = layout(427, LEN, new long[]{LEN, LEN, LEN}, new int[]{D, D, D});
        for (int i = 0; i < 3; i++) {
            float[] icon = l.markerIcon(i);
            assertTrue(icon[0] >= l.stripX + 1);
            assertTrue(icon[0] + icon[2] <= l.stripX + l.stripW - 1 + 1e-3f);
        }
        assertEvery(l, 3);
        ViewerLayout s = layout(427, LEN, new long[]{0, 0, 0}, new int[]{D, D, D});
        assertTrue(s.markerIcon(0)[0] >= s.stripX + 1);
        assertEvery(s, 3);
    }

    /** Scanning the strip finds every marker on top somewhere. */
    private static void assertEvery(ViewerLayout l, int n) {
        Set<Integer> seen = new HashSet<Integer>();
        for (float x = l.stripX - 2; x < l.stripX + l.stripW + 2; x += 0.5f) {
            ViewerLayout.Hit h = l.hit(x, l.stripY + 5, false);
            if (h.part == ViewerLayout.Part.MARKER) seen.add(h.index);
        }
        assertEquals(n, seen.size());
    }

    @Test
    public void hitPartsOfTheBar() {
        ViewerLayout l = plain(640);
        assertSame(ViewerLayout.Part.PLAY, l.hit(l.play[0] + 2, l.play[1] + 2, false).part);
        assertSame(ViewerLayout.Part.SPEED, l.hit(l.speed[0] + 2, l.speed[1] + 2, false).part);
        assertSame(ViewerLayout.Part.CAMERA, l.hit(l.camera[0] + 2, l.camera[1] + 2, false).part);
        // between markers on the timeline, and on its recess edge
        float x = (l.markerIcon(0)[0] + 10 + l.markerIcon(1)[0]) / 2f;
        assertSame(ViewerLayout.Part.STRIP, l.hit(x, l.stripY + 2, false).part);
        assertSame(ViewerLayout.Part.STRIP, l.hit(l.stripX - 0.5f, l.bar[1] + 4.5f, false).part);
        // the time text sits on the bar but is no control
        assertSame(ViewerLayout.Part.BAR, l.hit(l.timeRight - 2, l.bar[1] + 12, false).part);
        assertSame(ViewerLayout.Part.NONE, l.hit(300, 100, false).part);
        assertFalse(l.over(300, 100));
        assertTrue(l.over(l.bar[0] + 1, l.bar[1] + 1));
    }

    @Test
    public void cameraDropdownOpensUpwardAboveTheKey() {
        ViewerLayout l = plain(640);
        float[] dd = l.dropdown();
        assertEquals(l.camera[0], dd[0], 0f);
        assertEquals(l.camera[2], dd[2], 0f);
        assertEquals(1 + 3 + 2 * 14 + 3 + 1, dd[3], 0f);
        assertEquals(l.bar[1] - 3, dd[1] + dd[3], 0f);
        for (int i = 0; i < 2; i++) {
            float[] r = l.dropdownRow(i);
            assertArrayEquals(new float[]{dd[0] + 1, dd[1] + 4 + 14 * i, dd[2] - 2, 14}, r, 0f);
            ViewerLayout.Hit h = l.hit(r[0] + 5, r[1] + 5, true);
            assertSame(ViewerLayout.Part.CAMERA_OPTION, h.part);
            assertEquals(i, h.index);
            assertSame("closed: no dropdown", ViewerLayout.Part.NONE, l.hit(r[0] + 5, r[1] + 5, false).part);
        }
        assertSame(ViewerLayout.Part.DROPDOWN, l.hit(dd[0] + 1, dd[1] + 1, true).part);
        assertEquals("the free camera is the menu's first row", Arrays.asList("Free camera", "You"),
                Arrays.asList(ViewerLayout.CAMERA_LABELS));
        assertEquals(0, ViewerLayout.FREE);
        assertEquals(1, ViewerLayout.YOU);
        assertEquals("a bar without a chosen camera shows your view", ViewerLayout.YOU, l.camera());
    }

    private static boolean intersects(float[] a, float[] b) {
        return a[0] < b[0] + b[2] && b[0] < a[0] + a[2] && a[1] < b[1] + b[3] && b[1] < a[1] + a[3];
    }

    /** The bar hugs the bottom edge on every display and GUI scale; the speed bar and the menu stay on screen. */
    @Test
    public void theBarSitsAtTheBottomEdgeOnEveryDisplay() {
        int[][] displays = {{1920, 1080}, {1280, 720}, {854, 480}, {2560, 1440}, {1366, 768}};
        for (int[] d : displays) {
            for (int scale = 1; scale <= 4; scale++) {
                float w = (float) Math.ceil(d[0] / (double) scale), h = (float) Math.ceil(d[1] / (double) scale);
                if (w < 320 || h < 240) {
                    continue; // vanilla never picks a scale that small
                }
                ViewerLayout l = ViewerLayout.of(w, h, GalleryModelTest.MC, LEN, new long[]{60_000_000L},
                        new int[]{D});
                String at = (int) w + "x" + (int) h + " scale " + scale;
                assertEquals(at, h - ViewerLayout.GAP, l.bar[1] + l.bar[3], 0f);
                assertEquals(at, ViewerLayout.BAR_H, l.bar[3], 0f);
                float[] dd = l.dropdown();
                assertTrue(at + ": the menu ends above the bar", dd[1] + dd[3] <= l.bar[1]);
                assertTrue(at + ": the menu starts on screen", dd[1] >= 0);
                float[] fly = {w / 2f - 46, ViewerLayout.flySpeedTop() - 1, 92, 10};
                assertTrue(at + ": the speed bar is on screen, clear of the bar and the menu",
                        fly[1] >= 0 && !intersects(fly, l.bar));
            }
        }
    }

    // ------------------------------------------------------------------ Phase 14: players in the camera menu (D1, D3)

    static ViewerLayout withPlayers(float w, float h, String[] players, int camera) {
        return ViewerLayout.of(w, h, GalleryModelTest.MC, LEN, new long[]{60_000_000L, 200_000_000L},
                new int[]{D, F}, players, camera);
    }

    @Test
    public void theCameraMenuListsFreeCameraYouAndEveryPlayer() {
        ViewerLayout l = withPlayers(640, 540, new String[]{"Alice", "Bob"}, ViewerLayout.YOU);
        assertEquals(4, l.cameraOptionCount());
        assertEquals(Arrays.asList("Free camera", "You", "Alice", "Bob"), Arrays.asList(l.cameraLabel(0),
                l.cameraLabel(1), l.cameraLabel(2), l.cameraLabel(3)));
        assertEquals(2, ViewerLayout.FIRST_PLAYER);
        float[] dd = l.dropdown();
        assertEquals("short names: one column as wide as the key", l.camera[0], dd[0], 0f);
        assertEquals(l.camera[2], dd[2], 0f);
        assertEquals(1 + 3 + 4 * 14 + 3 + 1, dd[3], 0f);
        for (int i = 0; i < 4; i++) {
            float[] r = l.dropdownRow(i);
            assertArrayEquals(new float[]{dd[0] + 1, dd[1] + 4 + 14 * i, dd[2] - 2, 14}, r, 0f);
            ViewerLayout.Hit h = l.hit(r[0] + 5, r[1] + 5, true);
            assertSame(ViewerLayout.Part.CAMERA_OPTION, h.part);
            assertEquals(i, h.index);
        }
        // picking a player's row asks for that option (the viewer rides player option - FIRST_PLAYER)
        ViewerLayout.Pointer p = new ViewerLayout.Pointer();
        float[] bob = l.dropdownRow(3);
        p.down(l, bob[0] + 2, bob[1] + 2, true, false);
        ViewerLayout.Action a = p.up(l, bob[0] + 3, bob[1] + 3);
        assertSame(ViewerLayout.Action.Kind.CAMERA, a.kind);
        assertEquals(3, a.index);
        // no players: Free camera and You only
        assertEquals(2, withPlayers(640, 540, new String[0], ViewerLayout.YOU).cameraOptionCount());
        assertEquals(2, withPlayers(640, 540, null, ViewerLayout.YOU).cameraOptionCount());
    }

    @Test
    public void aLongNameWidensTheMenuNotTheKey() {
        String longName = "Abcdefghijklmnop";
        ViewerLayout plain = plain(640);
        ViewerLayout l = withPlayers(640, 540, new String[]{longName}, ViewerLayout.YOU);
        assertArrayEquals("the bar does not move", plain.camera, l.camera, 0f);
        assertEquals(plain.stripW, l.stripW, 0f);
        float[] dd = l.dropdown();
        float need = 7 + ViewerLayout.CAMERA_ICON + GalleryModelTest.MC.width(longName, ViewerLayout.FONT) + 7;
        assertTrue("the menu fits the name: " + dd[2] + " >= " + need, dd[2] >= need);
        assertEquals("right-aligned over the key", right(l.camera), right(dd), 1e-3f);
    }

    @Test
    public void theKeyShowsTheRiddenPlayerWithTheNameTrimmedToFit() {
        ViewerLayout you = withPlayers(640, 540, new String[]{"Bob", "Abcdefghijklmnop"}, ViewerLayout.YOU);
        assertEquals(ViewerLayout.YOU, you.camera());
        assertEquals("You", you.cameraKeyLabel());
        assertEquals("Free camera", withPlayers(640, 540, new String[]{"Bob"}, ViewerLayout.FREE).cameraKeyLabel());
        ViewerLayout bob = withPlayers(640, 540, new String[]{"Bob", "Abcdefghijklmnop"}, 2);
        assertEquals(2, bob.camera());
        assertEquals("Bob", bob.cameraKeyLabel());
        assertArrayEquals(you.camera, bob.camera, 0f);
        ViewerLayout longOne = withPlayers(640, 540, new String[]{"Bob", "Abcdefghijklmnop"}, 3);
        assertArrayEquals("riding a long name keeps the key's width", you.camera, longOne.camera, 0f);
        String shown = longOne.cameraKeyLabel();
        assertTrue(shown, "Abcdefghijklmnop".startsWith(shown) && shown.length() >= 3 && shown.length() < 16);
        assertTrue(GalleryModelTest.MC.width(shown, ViewerLayout.FONT)
                <= GalleryModelTest.MC.width("Free camera", ViewerLayout.FONT));
        assertTrue(GalleryModelTest.MC.width(shown + "Abcdefghijklmnop".charAt(shown.length()), ViewerLayout.FONT)
                > GalleryModelTest.MC.width("Free camera", ViewerLayout.FONT));
        assertEquals("an option that does not exist shows your view", "You",
                withPlayers(640, 540, new String[]{"Bob"}, 7).cameraKeyLabel());
    }

    /** A full lobby: the menu opens more columns instead of running off the top of the screen. */
    @Test
    public void aFullLobbyOpensColumnsThatStayOnScreen() {
        String[] players = new String[15];
        for (int i = 0; i < players.length; i++) players[i] = "Player_" + (char) ('a' + i) + "name";
        int[][] displays = {{1920, 1080}, {1280, 720}, {854, 480}, {2560, 1440}, {1366, 768}, {640, 480}};
        boolean sawColumns = false;
        for (int[] d : displays) {
            for (int scale = 1; scale <= 4; scale++) {
                float w = (float) Math.ceil(d[0] / (double) scale), h = (float) Math.ceil(d[1] / (double) scale);
                if (w < 320 || h < 240) continue;
                ViewerLayout l = withPlayers(w, h, players, ViewerLayout.YOU);
                assertEquals(17, l.cameraOptionCount());
                String at = (int) w + "x" + (int) h + " scale " + scale;
                float[] dd = l.dropdown();
                assertTrue(at, dd[0] >= 0 && right(dd) <= w);
                assertTrue(at, dd[1] >= ViewerLayout.GAP && dd[1] + dd[3] <= l.bar[1]);
                if (dd[2] > l.camera[2] + 1) sawColumns = true;
                for (int i = 0; i < 17; i++) {
                    float[] r = l.dropdownRow(i);
                    assertTrue(at + " row " + i + " inside the card", r[0] >= dd[0] && right(r) <= right(dd)
                            && r[1] >= dd[1] && r[1] + r[3] <= dd[1] + dd[3]);
                    ViewerLayout.Hit hit = l.hit(r[0] + r[2] / 2, r[1] + r[3] / 2, true);
                    assertSame(at, ViewerLayout.Part.CAMERA_OPTION, hit.part);
                    assertEquals(at, i, hit.index);
                    for (int j = 0; j < i; j++) assertFalse(at + " rows overlap", intersects(r, l.dropdownRow(j)));
                }
            }
        }
        assertTrue("short windows get a second column", sawColumns);
    }

    @Test
    public void theRiddenPlayersNameSitsAtTheTop() {
        ViewerLayout l = plain(427);
        assertTrue(ViewerLayout.riddenNameTop() >= 0 && ViewerLayout.riddenNameTop() + 9 < l.bar[1]);
    }

    @Test
    public void timeLabels() {
        ViewerLayout l = plain(960);
        assertEquals("1:05", l.timeLabel(65_900_000L));
        assertEquals("6:47", l.timeLabel(LEN));
        float tw = GalleryModelTest.MC.width(" / 6:47", ViewerLayout.FONT);
        assertEquals(l.timeRight - tw - GalleryModelTest.MC.width("1:05", ViewerLayout.FONT),
                l.timeX(65_900_000L), 0f);
        assertEquals(l.timeRight - tw, l.totalX(), 0f);
    }

    @Test
    public void speedLabels() {
        assertEquals("0.25x", ViewerLayout.speedLabel(0.25f));
        assertEquals("0.5x", ViewerLayout.speedLabel(0.5f));
        assertEquals("1x", ViewerLayout.speedLabel(1f));
        assertEquals("2x", ViewerLayout.speedLabel(2f));
        assertEquals("4x", ViewerLayout.speedLabel(4f));
    }

    @Test
    public void knobIsCentredOnThePlayhead() {
        ViewerLayout l = plain(640);
        float x = l.xOf(100_000_000L);
        assertArrayEquals(new float[]{x - 4, l.bar[1] + 5, 8, 16}, l.knob(100_000_000L), 0f);
    }

    @Test
    public void fromATimelineMarkersCountFromTheGameStart() {
        long start = 30_000_000L, end = start + LEN;
        RecordingMeta meta = new RecordingMeta();
        meta.gameStartUs = start;
        meta.endUs = end;
        Timeline tl = Timeline.build(1_000_000L, end, Timeline.NONE, 0,
                Arrays.asList(new Timeline.Marker(start + 60_000_000L, D)), meta);
        ViewerLayout l = ViewerLayout.of(960, 540, GalleryModelTest.MC, tl);
        assertEquals(1, l.markerCount());
        assertEquals(D, l.markerKind(0));
        assertEquals(Math.round(l.xOf(60_000_000L) - 3.5f), l.markerIcon(0)[0], 0f);
        assertEquals(" / 6:47", l.totalLabel());
    }

    // ------------------------------------------------------------------ pointer: clicks, marker jumps, seek on release

    @Test
    public void dragOnTheTimelinePreviewsAndSeeksOnRelease() {
        ViewerLayout l = plain(640);
        ViewerLayout.Pointer p = new ViewerLayout.Pointer();
        float x1 = l.xOf(10_000_000L) + 0.2f, x2 = l.xOf(300_000_000L);
        ViewerLayout.Action a = p.down(l, x1, l.stripY + 2, false, false);
        assertSame(ViewerLayout.Action.Kind.NONE, a.kind);
        assertTrue(p.dragging());
        assertEquals(l.timeAt(x1), p.previewUs());
        p.move(l, x2);
        assertEquals(l.timeAt(x2), p.previewUs());
        a = p.up(l, x2 + 400, l.bar[1] - 50);
        assertSame(ViewerLayout.Action.Kind.SEEK, a.kind);
        assertEquals(LEN, a.timeUs);
        assertFalse(p.dragging());
        assertSame(ViewerLayout.Action.Kind.NONE, p.up(l, x2, l.stripY).kind);
    }

    @Test
    public void aClickOnTheTimelineSeeksThere() {
        ViewerLayout l = plain(640);
        ViewerLayout.Pointer p = new ViewerLayout.Pointer();
        float x = (l.markerIcon(0)[0] + 10 + l.markerIcon(1)[0]) / 2f;
        p.down(l, x, l.stripY + 2, false, false);
        ViewerLayout.Action a = p.up(l, x, l.stripY + 2);
        assertSame(ViewerLayout.Action.Kind.SEEK, a.kind);
        assertEquals(l.timeAt(x), a.timeUs);
    }

    @Test
    public void markerClicksJump() {
        ViewerLayout l = plain(640);
        ViewerLayout.Pointer p = new ViewerLayout.Pointer();
        float[] icon = l.markerIcon(1);
        p.down(l, icon[0] + 2, icon[1] + 2, false, false);
        assertFalse(p.dragging());
        ViewerLayout.Action a = p.up(l, icon[0] + 3, icon[1] + 3);
        assertSame(ViewerLayout.Action.Kind.MARKER, a.kind);
        assertEquals(1, a.index);
        // released elsewhere: nothing
        p.down(l, icon[0] + 2, icon[1] + 2, false, false);
        assertSame(ViewerLayout.Action.Kind.NONE, p.up(l, l.play[0] + 2, l.play[1] + 2).kind);
    }

    @Test
    public void keysOnTheBar() {
        ViewerLayout l = plain(640);
        ViewerLayout.Pointer p = new ViewerLayout.Pointer();
        p.down(l, l.play[0] + 2, l.play[1] + 2, false, false);
        assertSame(ViewerLayout.Part.PLAY, p.pressed().part);
        assertSame(ViewerLayout.Action.Kind.PLAY_PAUSE, p.up(l, l.play[0] + 3, l.play[1] + 3).kind);
        assertSame(null, p.pressed());
        p.down(l, l.speed[0] + 2, l.speed[1] + 2, false, false);
        assertSame(ViewerLayout.Action.Kind.SPEED_UP, p.up(l, l.speed[0] + 2, l.speed[1] + 2).kind);
        // right-click steps the speed down at once
        assertSame(ViewerLayout.Action.Kind.SPEED_DOWN, p.down(l, l.speed[0] + 2, l.speed[1] + 2, false, true).kind);
        p.down(l, l.camera[0] + 2, l.camera[1] + 2, false, false);
        assertSame(ViewerLayout.Action.Kind.CAMERA_MENU, p.up(l, l.camera[0] + 2, l.camera[1] + 2).kind);
        float[] free = l.dropdownRow(1);
        p.down(l, free[0] + 2, free[1] + 2, true, false);
        ViewerLayout.Action a = p.up(l, free[0] + 2, free[1] + 2);
        assertSame(ViewerLayout.Action.Kind.CAMERA, a.kind);
        assertEquals(1, a.index);
    }

    @Test
    public void aPressOutsideAnOpenDropdownClosesIt() {
        ViewerLayout l = plain(640);
        ViewerLayout.Pointer p = new ViewerLayout.Pointer();
        // on the bar's empty part: closes and does nothing else
        ViewerLayout.Action a = p.down(l, l.timeRight - 2, l.bar[1] + 12, true, false);
        assertSame(ViewerLayout.Action.Kind.CLOSE_MENU, a.kind);
        assertSame(ViewerLayout.Action.Kind.NONE, p.up(l, l.timeRight - 2, l.bar[1] + 12).kind);
        // in the world: closes
        assertSame(ViewerLayout.Action.Kind.CLOSE_MENU, p.down(l, 300, 100, true, false).kind);
        // on the play key: closes the menu and the key still works on release
        assertSame(ViewerLayout.Action.Kind.CLOSE_MENU, p.down(l, l.play[0] + 2, l.play[1] + 2, true, false).kind);
        assertSame(ViewerLayout.Action.Kind.PLAY_PAUSE, p.up(l, l.play[0] + 2, l.play[1] + 2).kind);
    }

    // ------------------------------------------------------------------ export handles (Rewind Export TASK U3)

    @Test
    public void withExportModeOffTheLayoutIsTodays() {
        ViewerLayout l = plain(640);
        assertFalse(l.exportMode());
        assertSame(l, l.export(100_000_000L, null, null));
        ViewerLayout e = l.export(100_000_000L, ExportRange.around(LEN, 100_000_000L), null);
        assertTrue(e.exportMode());
        assertArrayEquals(l.bar, e.bar, 0f);
        assertArrayEquals(l.play, e.play, 0f);
        assertArrayEquals(l.speed, e.speed, 0f);
        assertArrayEquals(l.camera, e.camera, 0f);
        assertEquals(l.stripX, e.stripX, 0f);
        assertEquals(l.stripW, e.stripW, 0f);
        assertArrayEquals(l.markerHit(1), e.markerHit(1), 0f);
        assertArrayEquals(l.dropdown(), e.dropdown(), 0f);
        // away from the handles and the knob every point hits the same part
        for (float x = 0; x < 640; x += 3) {
            for (float y = l.bar[1] - 4; y < l.bar[1] + 30; y += 2) {
                boolean nearExport = false;
                for (int h = 0; h < 2; h++) {
                    float[] r = e.handle(h);
                    nearExport |= x >= r[0] - 1 && x < r[0] + r[2] + 1;
                }
                float[] k = l.knob(100_000_000L);
                nearExport |= x >= k[0] - 1 && x < k[0] + k[2] + 1;
                if (nearExport) continue;
                assertEquals(x + "," + y, l.hit(x, y, false).toString(), e.hit(x, y, false).toString());
            }
        }
    }

    @Test
    public void theHandlesSitOnTheRangeEndsOfTheTimeline() {
        ViewerLayout l = plain(640).export(0, ExportRange.around(LEN, 100_000_000L), null);
        float xa = l.xOf(90_000_000L), xb = l.xOf(105_000_000L);
        assertArrayEquals(new float[]{xa - 7, l.stripY - 5, 11, l.stripH + 10}, l.handle(0), 0f);
        assertArrayEquals(new float[]{xb - 4, l.stripY - 5, 11, l.stripH + 10}, l.handle(1), 0f);
        assertEquals(90_000_000L, l.range().startUs());
        assertEquals(105_000_000L, l.range().endUs());
    }

    @Test
    public void aHandleWinsOverTheKnobAndTheKnobOverAMarker() {
        long[] us = {60_000_000L, 200_000_000L};
        ViewerLayout base = layout(640, LEN, us, new int[]{D, F});
        float[] icon = base.markerIcon(0);
        float mx = icon[0] + 3, my = icon[1] + 3;
        assertSame(ViewerLayout.Part.MARKER, base.hit(mx, my, false).part);
        // the playhead on the marker, the range far away: the knob wins (a press drags the playhead)
        ViewerLayout knob = base.export(base.timeAt(mx), ExportRange.around(LEN, 300_000_000L), null);
        assertSame(ViewerLayout.Part.STRIP, knob.hit(mx, my, false).part);
        // a handle on the marker and the playhead: the handle wins
        ViewerLayout handle = base.export(base.timeAt(mx), new ExportRange(LEN, base.timeAt(mx), 250_000_000L), null);
        ViewerLayout.Hit h = handle.hit(mx, my, false);
        assertSame(ViewerLayout.Part.HANDLE, h.part);
        assertEquals(0, h.index);
        float[] end = handle.handle(1);
        ViewerLayout.Hit he = handle.hit(end[0] + 4, end[1] + 1, false);
        assertSame(ViewerLayout.Part.HANDLE, he.part);
        assertEquals(1, he.index);
        // an open camera menu stays on top of everything
        float[] row = handle.dropdownRow(0);
        assertSame(ViewerLayout.Part.CAMERA_OPTION, handle.hit(row[0] + 2, row[1] + 2, true).part);
    }

    @Test
    public void draggingAHandleMovesTheRangeAndDoesNotSeek() {
        ViewerLayout.Pointer p = new ViewerLayout.Pointer();
        p.range(ExportRange.around(LEN, 100_000_000L));
        ViewerLayout l = plain(640).export(20_000_000L, p.range(), null);
        float[] a = l.handle(0);
        ViewerLayout.Action act = p.down(l, l.xOf(p.range().startUs()), a[1] + 6, false, false);
        assertSame(ViewerLayout.Action.Kind.NONE, act.kind);
        assertEquals(0, p.handle());
        assertFalse("not a timeline drag", p.dragging());
        float x = l.xOf(50_000_000L);
        p.move(l, x);
        assertEquals(l.timeAt(x), p.range().startUs());
        assertEquals(105_000_000L, p.range().endUs());
        act = p.up(l, l.xOf(70_000_000L), l.bar[1] - 40);
        assertSame("no seek", ViewerLayout.Action.Kind.NONE, act.kind);
        assertEquals(l.timeAt(l.xOf(70_000_000L)), p.range().startUs());
        assertEquals(-1, p.handle());

        // the end handle dragged before the start stops 1 s after it
        l = plain(640).export(20_000_000L, p.range(), null);
        float[] b = l.handle(1);
        p.down(l, b[0] + 4, b[1] + 6, false, false);
        assertEquals(1, p.handle());
        p.move(l, l.stripX);
        assertEquals(p.range().startUs() + 1_000_000L, p.range().endUs());
        p.up(l, l.stripX, b[1] + 6);
        assertEquals(p.range().startUs() + 1_000_000L, p.range().endUs());
        // cancel forgets the drag
        p.down(l, plain(640).export(0, p.range(), null).handle(0)[0] + 4, b[1] + 6, false, false);
        p.cancel();
        assertEquals(-1, p.handle());
    }

    // ------------------------------------------------------------------ the zoomed timeline of export mode

    private static ViewerLayout zoomed(ExportRange r, long playhead) {
        return layout(640, LEN, new long[]{60_000_000L, 100_000_000L, 300_000_000L}, new int[]{D, F, D})
                .export(playhead, r, ExportWindow.fit(r));
    }

    @Test
    public void theZoomedTimelineShowsOnlyItsStretch() {
        ExportRange r = new ExportRange(LEN, 90_000_000L, 105_000_000L);
        ViewerLayout l = zoomed(r, 97_000_000L);
        ExportWindow w = ExportWindow.fit(r);
        assertEquals(l.stripX + 1, l.xOf(w.fromUs()), 1e-3f);
        assertEquals(l.stripX + l.stripW - 1, l.xOf(w.toUs()), 1e-3f);
        assertEquals("before it: the near edge", l.xOf(w.fromUs()), l.xOf(0), 0f);
        assertEquals(w.fromUs(), l.timeAt(l.stripX - 50));
        assertEquals(w.toUs(), l.timeAt(l.stripX + l.stripW + 50));
        for (long t = w.fromUs(); t <= w.toUs(); t += 777_777L) {
            assertEquals(t, l.timeAt(l.xOf(t)), w.spanUs() / (l.stripW - 2));
        }
        // the range takes a third of the timeline and its handles stand well apart
        assertEquals((l.stripW - 2) / 3, l.xOf(r.endUs()) - l.xOf(r.startUs()), 1f);
        assertTrue(right(l.handle(0)) < l.handle(1)[0]);
        // only the marker inside the stretch is there, at its own time
        assertFalse(l.markerShown(0));
        assertTrue(l.markerShown(1));
        assertFalse(l.markerShown(2));
        assertEquals(Math.round(l.xOf(100_000_000L) - 7 / 2f), l.markerIcon(1)[0], 0f);
        for (float x = l.stripX; x < l.stripX + l.stripW; x += 0.5f) {
            ViewerLayout.Hit h = l.hit(x, l.stripY + 5, false);
            if (h.part == ViewerLayout.Part.MARKER) assertEquals(1, h.index);
        }
    }

    @Test
    public void anEndOutsideTheStretchHasNoHandleToHit() {
        ExportRange fitted = new ExportRange(LEN, 90_000_000L, 105_000_000L);
        ExportRange r = new ExportRange(LEN, 20_000_000L, 105_000_000L);
        ViewerLayout l = plain(640).export(300_000_000L, r, ExportWindow.fit(fitted));
        assertFalse(l.handleShown(0));
        assertTrue(l.handleShown(1));
        for (float x = l.stripX - 8; x < l.stripX + 12; x += 0.5f) {
            assertFalse(l.hit(x, l.stripY + 5, false).part == ViewerLayout.Part.HANDLE);
        }
    }

    @Test
    public void takingHoldOfAHandleOffItsCentreMovesNothing() {
        ExportRange r = new ExportRange(LEN, 90_000_000L, 105_000_000L);
        ViewerLayout l = zoomed(r, 97_000_000L);
        for (int h = 0; h < 2; h++) {
            for (float dx = 0.5f; dx < 11; dx++) {
                ViewerLayout.Pointer p = new ViewerLayout.Pointer();
                p.range(r);
                float x = l.handle(h)[0] + dx;
                p.down(l, x, l.stripY + 5, false, false);
                assertEquals(h, p.handle());
                p.up(l, x, l.stripY + 5);
                assertEquals(r.startUs(), p.range().startUs());
                assertEquals(r.endUs(), p.range().endUs());
            }
        }
        // and it stays under the pointer as far off as it was taken
        ViewerLayout.Pointer p = new ViewerLayout.Pointer();
        p.range(r);
        float x = l.handle(0)[0] + 2;
        p.down(l, x, l.stripY + 5, false, false);
        p.move(l, x + 20);
        assertEquals(l.timeAt(l.xOf(r.startUs()) + 20), p.range().startUs(), 2);
        assertEquals(p.range().startUs(), p.handleUs());
    }

    @Test
    public void theTimeOverAHandleStaysOnTheScreenAndTheEdgesAreKnown() {
        ExportRange r = new ExportRange(LEN, 0, 15_000_000L);
        ViewerLayout l = zoomed(r, 0);
        float[] tag = l.handleTag(0, 300);
        assertEquals(l.bar[0], tag[0], 0f);
        assertTrue(tag[1] + tag[3] < l.bar[1]);
        tag = l.handleTag(1, 30);
        assertEquals("centred over its handle", l.xOf(r.endUs()), tag[0] + tag[2] / 2f, 1f);
        assertEquals(-1, l.edge(l.stripX - 40));
        assertEquals(0, l.edge(l.stripX + l.stripW / 2));
        assertEquals(1, l.edge(l.stripX + l.stripW));
    }
}

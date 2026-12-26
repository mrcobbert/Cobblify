package com.bedwarsqol.spotify;

import com.bedwarsqol.rewind.watch.PlaybackGate;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** TASK A10: the one request of the feature, and the picture it brings. */
public class SpotifyCoverTest {

    private static final String GOOD = "https://i.scdn.co/image/ab67616d0000b273c5649add07ed3720be9d5526";
    private static final String OTHER = "https://i.scdn.co/image/ab67616d0000b273c5649add07ed3720be9d5527";

    private HttpServer server;
    private final AtomicInteger followed = new AtomicInteger();

    @Before
    public void serve() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/moved", x -> {
            x.getResponseHeaders().add("Location", "/followed");
            x.sendResponseHeaders(302, -1);
            x.close();
        });
        server.createContext("/followed", x -> {
            followed.incrementAndGet();
            x.sendResponseHeaders(200, -1);
            x.close();
        });
        server.createContext("/big", x -> answer(x, 2 << 20, true));
        server.createContext("/endless", x -> answer(x, 2 << 20, false));
        server.createContext("/ok", x -> answer(x, 1000, true));
        server.start();
    }

    private static void answer(com.sun.net.httpserver.HttpExchange x, int bytes, boolean length) {
        try {
            x.sendResponseHeaders(200, length ? bytes : 0);
            x.getResponseBody().write(new byte[bytes]);
        } catch (IOException e) {
            // the client hung up
        } finally {
            x.close();
        }
    }

    @After
    public void close() {
        server.stop(0);
    }

    private byte[] get(String path) throws IOException {
        return SpotifyCover.download(new URL("http://127.0.0.1:" + server.getAddress().getPort() + path));
    }

    @Test
    public void onlySpotifysPictures() throws IOException {
        assertTrue(SpotifyCover.allowed(GOOD));
        String[] bad = {
            null, "", "http://i.scdn.co/image/ab", "https://i.scdn.co.evil.com/image/ab", "https://evil.com/image/ab",
            "https://i.scdn.co:8443/image/ab", "https://me@i.scdn.co/image/ab", "https://i.scdn.co@evil.com/image/ab",
            "https://i.scdn.co/image/../x", "https://i.scdn.co/image/ab?x=1", "https://i.scdn.co/image/ab#x", "https://i.scdn.co/",
            "https://i.scdn.co/image/ab\n", " " + GOOD, "file:///etc/passwd", "jar:file:x!/", "https://I.SCDN.CO/image/ab",
            "https://127.0.0.1/image/ab", "https://i.scdn.co\\@evil.com/image/ab",
        };
        for (String s : bad) {
            assertFalse(s, SpotifyCover.allowed(s));
            try {
                SpotifyCover.load(s);
                fail(s);
            } catch (IOException expected) {
                assertEquals("not a cover's address", expected.getMessage());
            }
        }
    }

    @Test
    public void theAnswer() throws IOException {
        assertEquals(1000, get("/ok").length);
        for (String path : new String[]{"/moved", "/big", "/endless", "/none"}) {
            try {
                get(path);
                fail(path);
            } catch (IOException expected) {
                // refused
            }
        }
        assertEquals("a redirect is not followed", 0, followed.get());
    }

    private static byte[] picture(int w, int h, String format) throws IOException {
        BufferedImage i = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                i.setRGB(x, y, 0x4080C0);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(i, format, out));
        return out.toByteArray();
    }

    /** A PNG that says it is 12,000 x 12,000 (576 MB decoded) in 60 bytes. */
    private static byte[] bomb() throws IOException {
        byte[] png = picture(1, 1, "png");
        for (int at : new int[]{16, 20}) {
            png[at] = 0;
            png[at + 1] = 0;
            png[at + 2] = 0x2E;
            png[at + 3] = (byte) 0xE0;
        }
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(png, 12, 17);
        for (int i = 0; i < 4; i++) {
            png[29 + i] = (byte) (crc.getValue() >> 24 - 8 * i);
        }
        return png;
    }

    @Test
    public void pictures() throws IOException {
        for (int side : new int[]{1, 64, 128, 300, 640}) {
            int[] p = SpotifyCover.decode(picture(side, side, "png"));
            assertEquals(128 * 128, p.length);
            for (int c : p) {
                assertEquals(0xFF4080C0, c);
            }
        }
        assertEquals(128 * 128, SpotifyCover.decode(picture(640, 640, "jpg")).length);
        byte[] cut = java.util.Arrays.copyOf(picture(640, 640, "png"), 60);
        for (byte[] bad : new byte[][]{new byte[0], new byte[500], picture(641, 640, "png"), picture(8, 8, "bmp"),
            picture(8, 8, "gif"), bomb(), cut}) {
            try {
                SpotifyCover.decode(bad);
                fail(bad.length + " bytes");
            } catch (IOException expected) {
                // no cover
            }
        }
    }

    @Test
    public void theMiddleSquareOverBlack() {
        int[] wide = new int[300 * 200];
        for (int i = 0; i < wide.length; i++) {
            int x = i % 300;
            wide[i] = x >= 50 && x < 250 ? 0x80FFFFFF : 0xFFFF0000;
        }
        for (int c : SpotifyCover.small(wide, 300, 200, SpotifyProtocol.COVER)) {
            assertEquals(0xFF808080, c);
        }
    }

    // ------------------------------------------------------------------ whose cover it is

    private static SongState song(String title, String art) {
        return SpotifyProtocol.parse(FakeSpotifyHelper.song("playing", 1, false).replace(FakeSpotifyHelper.TITLE, title)
                .replace("\"art\":\"\"", "\"art\":\"" + art + "\""), 0).song;
    }

    private static final long SECOND = 1_000_000_000L;

    @Test
    public void onWindowsTheCoverFollowsTheTitle() {
        SpotifyCovers c = new SpotifyCovers(address -> {
            throw new AssertionError("no address, no request");
        });
        int[] one = new int[1];
        int[] two = new int[1];
        c.tick(song("one", ""), null, 0);
        assertNull(c.current(0));
        c.tick(song("one", ""), one, SECOND);
        assertSame(one, c.current(100 * SECOND));
        c.tick(song("two", ""), null, 100 * SECOND);
        assertSame("no blink", one, c.current(101 * SECOND));
        assertNull("but not for long", c.current(104 * SECOND));
        c.tick(song("two", ""), two, 105 * SECOND);
        assertSame(two, c.current(500 * SECOND));
    }

    private static void settle(SpotifyCovers c, SongState s, AtomicInteger loads, int n, long at) throws InterruptedException {
        for (int i = 0; i < 400 && loads.get() < n; i++) {
            c.tick(s, null, at);
            Thread.sleep(5);
        }
        Thread.sleep(30);
        c.tick(s, null, at);
        assertEquals(n, loads.get());
    }

    @Test
    public void onTheMacItIsLoadedOnceAndTriedThreeTimes() throws Exception {
        final AtomicInteger loads = new AtomicInteger();
        SpotifyCovers c = new SpotifyCovers(address -> {
            loads.incrementAndGet();
            if (address.equals(GOOD)) {
                return new int[]{7};
            }
            throw new IOException("none");
        });
        settle(c, song("one", GOOD), loads, 1, 0);
        assertArrayEquals(new int[]{7}, c.current(100 * SECOND));
        settle(c, song("one", GOOD), loads, 1, 100 * SECOND);
        settle(c, song("same album", GOOD), loads, 1, 200 * SECOND);
        assertArrayEquals(new int[]{7}, c.current(300 * SECOND));
        for (int i = 0; i < 3; i++) {
            settle(c, song("two", OTHER), loads, 2 + i, (400 + 6 * i) * SECOND);
        }
        settle(c, song("two", OTHER), loads, 4, 900 * SECOND);
        assertNull(c.current(900 * SECOND));
        settle(c, song("three", "https://evil.com/image/a"), loads, 4, 1000 * SECOND);
    }

    @Test
    public void whileARecordingPlaysItWaits() throws Exception {
        final AtomicInteger loads = new AtomicInteger();
        SpotifyCovers c = new SpotifyCovers(address -> {
            if (loads.incrementAndGet() < 6) {
                throw new PlaybackGate.PlaybackMutedException("muted");
            }
            return new int[]{7};
        });
        for (int i = 0; i < 6; i++) {
            settle(c, song("one", GOOD), loads, i + 1, 6 * i * SECOND);
        }
        assertArrayEquals(new int[]{7}, c.current(100 * SECOND));
    }

    @Test
    public void theCoverAtTheSizeItIsDrawn() {
        int full = SpotifyProtocol.COVER;
        int[] halves = new int[full * full];
        for (int i = 0; i < halves.length; i++) {
            halves[i] = i % full < full / 2 ? 0xFF000000 : 0xFFFFFFFF;
        }
        int[] at = SpotifyCover.at(halves, 56);
        assertEquals(56 * 56, at.length);
        assertEquals(0xFF000000, at[0]);
        assertEquals(0xFFFFFFFF, at[55]);
        assertTrue("never made larger than it is", halves == SpotifyCover.at(halves, 168));
    }
}

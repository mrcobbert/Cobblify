package com.bedwarsqol.spotify;

import com.bedwarsqol.rewind.watch.PlaybackGate;
import com.bedwarsqol.stats.Tls;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The cover on macOS, where Spotify gives its address and not the picture (TASK A10). The only request the Spotify
 * module makes: {@code https}, exactly Spotify's picture host, no redirects, cookies or credentials, at most 1 MB and
 * 640 x 640, both checked before anything is decoded. Kept in memory only. Runs off the client thread, under a Rewind
 * gate permit ({@link PlaybackGate}): never while a recording plays.
 */
public final class SpotifyCover {

    private static final Pattern ADDRESS = Pattern.compile("https://i\\.scdn\\.co/image/[0-9A-Za-z]{1,80}");
    static final int MOST_BYTES = 1 << 20;
    static final int MOST_PIXELS = 640;
    private static final int TIMEOUT_MS = 5000;

    private SpotifyCover() {}

    /** The one kind of address that is ever opened. */
    public static boolean allowed(String address) {
        return address != null && ADDRESS.matcher(address).matches();
    }

    /** The cover, {@link SpotifyProtocol#COVER} pixels a side, 0xFFRRGGBB. */
    public static int[] load(String address) throws IOException {
        if (!allowed(address)) {
            throw new IOException("not a cover's address");
        }
        return decode(download(new URL(address)));
    }

    static byte[] download(URL url) throws IOException {
        PlaybackGate.Permit permit = PlaybackGate.global().admit();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) url.openConnection();
            permit.attach(conn);
            Tls.apply(conn);
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "Cobblify");
            conn.setRequestProperty("Accept", "image/jpeg, image/png");
            conn.setRequestProperty("Accept-Encoding", "identity");
            permit.check(); // the request starts in getResponseCode
            int status = conn.getResponseCode();
            if (status != 200) {
                throw new IOException("HTTP " + status);
            }
            if (conn.getContentLengthLong() > MOST_BYTES) {
                throw new IOException("too big");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            try (InputStream in = conn.getInputStream()) {
                for (int n; (n = in.read(b)) >= 0; ) {
                    out.write(b, 0, n);
                    if (out.size() > MOST_BYTES) {
                        throw new IOException("too big");
                    }
                }
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw permit.failure(e);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
            permit.end();
        }
    }

    /** JPEG or PNG; the size comes from the header, before a pixel is decoded. */
    static int[] decode(byte[] file) throws IOException {
        try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(file))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new IOException("not a picture");
            }
            ImageReader reader = readers.next();
            try {
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!format.equals("jpeg") && !format.equals("png")) {
                    throw new IOException("not a JPEG or PNG");
                }
                reader.setInput(in, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w < 1 || h < 1 || w > MOST_PIXELS || h > MOST_PIXELS) {
                    throw new IOException("size");
                }
                BufferedImage image = reader.read(0);
                return small(image.getRGB(0, 0, w, h, null, 0, w), w, h, SpotifyProtocol.COVER);
            } finally {
                reader.dispose();
            }
        } catch (RuntimeException e) {
            throw new IOException("not readable"); // the JDK's readers throw these for broken files
        }
    }

    /** A cover ({@link SpotifyProtocol#COVER} wide) at {@code n} pixels a side, no larger than it is. */
    public static int[] at(int[] cover, int n) {
        int full = SpotifyProtocol.COVER;
        return n >= full ? cover : small(cover, full, full, n);
    }

    /** The middle square, each pixel the mean of what it covers, over black. */
    static int[] small(int[] argb, int w, int h, int n) {
        int side = Math.min(w, h);
        int left = (w - side) / 2;
        int top = (h - side) / 2;
        int[] out = new int[n * n];
        for (int y = 0; y < n; y++) {
            int y0 = y * side / n;
            int y1 = Math.max(y0 + 1, ((y + 1) * side + n - 1) / n);
            for (int x = 0; x < n; x++) {
                int x0 = x * side / n;
                int x1 = Math.max(x0 + 1, ((x + 1) * side + n - 1) / n);
                int r = 0;
                int g = 0;
                int b = 0;
                for (int v = y0; v < y1; v++) {
                    for (int u = x0; u < x1; u++) {
                        int p = argb[(top + v) * w + left + u];
                        int a = p >>> 24;
                        r += (p >> 16 & 255) * a / 255;
                        g += (p >> 8 & 255) * a / 255;
                        b += (p & 255) * a / 255;
                    }
                }
                int c = (y1 - y0) * (x1 - x0);
                out[y * n + x] = 0xFF000000 | (r + c / 2) / c << 16 | (g + c / 2) / c << 8 | (b + c / 2) / c;
            }
        }
        return out;
    }
}

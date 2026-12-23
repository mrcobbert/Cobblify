package com.bedwarsqol.spotify;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/**
 * The helper's lines (PLAN "The helper"). One flat JSON object each; anything nested, broken or out of range is no
 * line at all. Never throws and never repeats a line's text.
 */
public final class SpotifyProtocol {

    /** Must equal {@code PROTOCOL} in {@code media/src/engine.rs}. */
    public static final int PROTOCOL = 1;
    /** One side of a cover, in pixels. */
    public static final int COVER = 128;
    private static final int ROWS = 4;
    private static final int PARTS = COVER / ROWS;
    private static final long DAY_MS = 86_400_000L;

    public static final String PREVIOUS = "previous";
    public static final String TOGGLE = "toggle";
    public static final String NEXT = "next";
    /** macOS may put its permission question now, if it is still open. */
    public static final String ASK = "ask";

    /** One understood line. */
    public static final class Line {
        /** The ready line's protocol, else -1. */
        public final int ready;
        /** The song line's content, else null. */
        public final SongState song;
        /** The cover line, else null. */
        final Part part;

        Line(int ready, SongState song, Part part) {
            this.ready = ready;
            this.song = song;
            this.part = part;
        }
    }

    static final class Part {
        final long cover;
        final int index;
        final byte[] rgb;

        Part(long cover, int index, byte[] rgb) {
            this.cover = cover;
            this.index = index;
            this.rgb = rgb;
        }
    }

    private SpotifyProtocol() {}

    public static String volume(int percent) {
        return "volume " + Math.max(0, Math.min(100, percent));
    }

    public static String quiet(boolean on) {
        return on ? "quiet on" : "quiet off";
    }

    /** The line's meaning, or null. */
    public static Line parse(String line, long now) {
        try {
            Map<String, Object> m = flat(line);
            if (m.containsKey("ready")) {
                return new Line((int) number(m, "protocol", 0, 1000), null, null);
            }
            if (m.containsKey("alive")) {
                return new Line(-1, null, null);
            }
            if (m.containsKey("cover")) {
                byte[] rgb = Base64.getDecoder().decode((String) m.get("rgb"));
                if (rgb.length != ROWS * COVER * 3) {
                    return null;
                }
                return new Line(-1, null, new Part(number(m, "cover", 0, Long.MAX_VALUE),
                        (int) number(m, "part", 0, PARTS - 1), rgb));
            }
            return new Line(-1, song(m, now), null);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static SongState song(Map<String, Object> m, long now) {
        long duration = number(m, "duration", 0, DAY_MS);
        return new SongState(
                play((String) m.get("state")),
                SongText.clean((String) m.get("title")),
                SongText.clean((String) m.get("artist")),
                number(m, "position", 0, DAY_MS), duration,
                (int) number(m, "volume", -1, 100),
                (Boolean) m.get("quiet"), (Boolean) m.get("previous"), (Boolean) m.get("toggle"),
                (Boolean) m.get("next"),
                permission((String) m.get("permission")), (String) m.get("art"), now);
    }

    private static SongState.Play play(String s) {
        switch (s) {
            case "playing":
                return SongState.Play.PLAYING;
            case "paused":
                return SongState.Play.PAUSED;
            case "none":
                return SongState.Play.NONE;
            default:
                throw new IllegalArgumentException("state");
        }
    }

    private static SongState.Permission permission(String s) {
        switch (s) {
            case "none-needed":
                return SongState.Permission.NONE_NEEDED;
            case "granted":
                return SongState.Permission.GRANTED;
            case "undecided":
                return SongState.Permission.UNDECIDED;
            case "denied":
                return SongState.Permission.DENIED;
            case "unavailable":
                return SongState.Permission.UNAVAILABLE;
            default:
                throw new IllegalArgumentException("permission");
        }
    }

    private static long number(Map<String, Object> m, String key, long least, long most) {
        long n = (Long) m.get(key);
        if (n < least || n > most) {
            throw new IllegalArgumentException(key);
        }
        return n;
    }

    /** The object's members: String, Long or Boolean. A second member of the same name is an error. */
    private static Map<String, Object> flat(String line) throws IOException {
        Map<String, Object> out = new HashMap<String, Object>();
        JsonReader r = new JsonReader(new StringReader(line));
        r.beginObject();
        while (r.hasNext()) {
            String name = r.nextName();
            JsonToken t = r.peek();
            Object value;
            if (t == JsonToken.STRING) {
                value = r.nextString();
            } else if (t == JsonToken.NUMBER) {
                value = r.nextLong();
            } else if (t == JsonToken.BOOLEAN) {
                value = r.nextBoolean();
            } else {
                throw new IllegalArgumentException("nested");
            }
            if (out.put(name, value) != null) {
                throw new IllegalArgumentException("twice");
            }
        }
        r.endObject();
        if (r.peek() != JsonToken.END_DOCUMENT) {
            throw new IllegalArgumentException("more");
        }
        return out;
    }

    /** Puts a cover together from its lines, which come in order; a cover with a line missing is dropped. */
    static final class CoverParts {
        private long cover = -1;
        private int next;
        private int[] pixels;

        /** The whole cover (0xFFRRGGBB, {@link #COVER} rows) with its last line, else null. */
        int[] add(Part p) {
            if (p.index == 0) {
                cover = p.cover;
                next = 0;
                pixels = new int[COVER * COVER];
            }
            if (pixels == null || p.cover != cover || p.index != next) {
                pixels = null;
                return null;
            }
            int at = p.index * ROWS * COVER;
            for (int i = 0; i < p.rgb.length; i += 3) {
                pixels[at++] = 0xFF000000 | (p.rgb[i] & 255) << 16 | (p.rgb[i + 1] & 255) << 8 | p.rgb[i + 2] & 255;
            }
            if (++next < PARTS) {
                return null;
            }
            int[] whole = pixels;
            pixels = null;
            return whole;
        }
    }
}

package com.bedwarsqol.spotify;

/**
 * Where everything on the card is, in GUI pixels from its top left corner (the design the owner accepted on
 * 2026-12-23). One size for every song. While chat is open the artist's row is the buttons and the volume slider.
 */
public final class SpotifyCard {

    public static final int WIDTH = 152;
    public static final int HEIGHT = 36;
    public static final int PAD = 4;
    public static final int COVER = 28;
    public static final int TEXT_X = PAD + COVER + 5;
    public static final int TEXT_WIDTH = WIDTH - TEXT_X - PAD;
    public static final int TITLE_Y = 4;
    public static final int ARTIST_Y = 15;
    public static final int BAR_Y = 30;
    public static final int BAR_HEIGHT = 2;
    public static final int ROW_Y = 14;
    public static final int BUTTON_WIDTH = 13;
    public static final int BUTTON_HEIGHT = 12;
    public static final int SLIDER_X = TEXT_X + 60;
    public static final int SLIDER_WIDTH = TEXT_WIDTH - 62;
    /** A mark (paused, quiet) at the right of the artist's row, with its gap. */
    public static final int MARK_WIDTH = 9;

    /** What can be under the mouse. */
    public enum Part {
        PREVIOUS(TEXT_X), TOGGLE(TEXT_X + 14), NEXT(TEXT_X + 28), QUIET(TEXT_X + 44), VOLUME(SLIDER_X), CARD(0);

        public final int x;

        Part(int x) {
            this.x = x;
        }

        /** The helper says it can be used now. */
        public boolean offered(SongState s) {
            switch (this) {
                case PREVIOUS:
                    return s.previous;
                case TOGGLE:
                    return s.toggle;
                case NEXT:
                    return s.next;
                case QUIET:
                case VOLUME:
                    return s.volume >= 0;
                default:
                    return false;
            }
        }
    }

    public static final Part[] BUTTONS = {Part.PREVIOUS, Part.TOGGLE, Part.NEXT, Part.QUIET};

    /** Pixel pictures, one string a row. */
    public static final String[] ICON_PREVIOUS = {"#...#", "#..##", "#.###", "#####", "#.###", "#..##", "#...#"};
    public static final String[] ICON_NEXT = {"#...#", "##..#", "###.#", "#####", "###.#", "##..#", "#...#"};
    public static final String[] ICON_PLAY = {"#....", "##...", "###..", "####.", "###..", "##...", "#...."};
    public static final String[] ICON_PAUSE = {"##.##", "##.##", "##.##", "##.##", "##.##", "##.##", "##.##"};
    public static final String[] ICON_LOUD =
            {"...#...", "..##.#.", "####..#", "####..#", "####..#", "..##.#.", "...#..."};
    public static final String[] ICON_LOW = {"...#.", "..##.", "####.", "####.", "####.", "..##.", "...#."};
    public static final String[] ICON_NOTE =
            {"..#####", "..#...#", "..#...#", "..#...#", ".##..##", "###.###", "##..##."};

    /** Measures a text in the font it will be drawn in. */
    public interface Measure {
        int width(String s);
    }

    private SpotifyCard() {}

    /** What is at a point of the card while chat is open; null outside. The whole card is {@link Part#CARD} at least. */
    public static Part at(float x, float y, SongState s) {
        if (x < 0 || y < 0 || x >= WIDTH || y >= HEIGHT) {
            return null;
        }
        if (y >= ROW_Y && y < ROW_Y + BUTTON_HEIGHT) {
            for (Part b : BUTTONS) {
                if (x >= b.x && x < b.x + BUTTON_WIDTH && b.offered(s)) {
                    return b;
                }
            }
            if (x >= SLIDER_X - 2 && x < SLIDER_X + SLIDER_WIDTH + 2 && Part.VOLUME.offered(s)) {
                return Part.VOLUME;
            }
        }
        return Part.CARD;
    }

    /** The slider's level at a point of the card, 0 to 100. */
    public static int volumeAt(float x) {
        return Math.max(0, Math.min(100, Math.round((x - SLIDER_X) / SLIDER_WIDTH * 100)));
    }

    /** The upper row: the song, or what is missing. */
    public static String title(SongState s) {
        return s.blocked() ? "Allow Spotify" : s.title;
    }

    /** The lower row: the artist, or where the player gives the permission. */
    public static String artist(SongState s) {
        if (!s.blocked()) {
            return s.artist;
        }
        return s.permission == SongState.Permission.DENIED ? "in System Settings" : "in the macOS pop-up";
    }

    /** The text, cut with three dots where it is too wide. */
    public static String fit(String s, int width, Measure font) {
        if (font.width(s) <= width) {
            return s;
        }
        for (int n = s.length() - 1; n > 0; n--) {
            String cut = s.substring(0, n).trim() + "...";
            if (font.width(cut) <= width) {
                return cut;
            }
        }
        return "";
    }
}

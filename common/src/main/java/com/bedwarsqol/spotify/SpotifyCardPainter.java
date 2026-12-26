package com.bedwarsqol.spotify;

/**
 * Draws the card (the design the owner accepted on 2026-12-23) with a pen that works in the card's own pixels. All
 * rectangles under the cover come first and all texts last, so the game can send each group at once.
 */
public final class SpotifyCardPainter {

    /** The game's drawing, in card pixels from the card's top left corner. */
    public interface Pen {
        void rect(float x1, float y1, float x2, float y2, int argb);

        void cover(float x, float y, float size);

        void text(String s, float x, float y, int argb);
    }

    /** What the card shows this frame. */
    public static final class Look {
        public SongState song = SongState.NOTHING;
        /** As drawn: already cut to {@link SpotifyCard#TEXT_WIDTH} and {@link #artistWidth}. */
        public String title = "";
        public String artist = "";
        public float progress;
        public int volume;
        public boolean quiet;
        /** Chat is open and something can be used: buttons and slider instead of the artist. */
        public boolean open;
        /** What the mouse is on, or null. */
        public SpotifyCard.Part hover;
        public boolean cover;
        public boolean background;
        public int accent;

        boolean paused() {
            return song.play == SongState.Play.PAUSED;
        }
    }

    private static final int WHITE = 0xFFFFFFFF;
    private static final int SECOND = 0xFFAAAAAA;
    private static final int DIM = 0xFF7A7A7A;
    private static final int DARK = 0xFF121212;
    private static final int TILE = 0xFF1A1A1A;
    private static final int TRACK = 0x40FFFFFF;
    private static final int FACE = 0x26FFFFFF;
    private static final int FACE_HOVER = 0x59FFFFFF;
    private static final int HANDLE = 0xFFE6E6E6;
    private static final int COVER_PAUSED = 0x99000000;
    private static final int MARK_Y = 15;

    private SpotifyCardPainter() {}

    /** The room for the artist's name beside the marks. */
    public static int artistWidth(boolean paused, boolean quiet) {
        return SpotifyCard.TEXT_WIDTH - (paused ? SpotifyCard.MARK_WIDTH : 0) - (quiet ? SpotifyCard.MARK_WIDTH : 0);
    }

    public static void draw(Pen pen, Look l, int fill) {
        int pad = SpotifyCard.PAD;
        int cover = SpotifyCard.COVER;
        if (l.background) {
            pen.rect(0, 0, SpotifyCard.WIDTH, SpotifyCard.HEIGHT, fill);
        }
        if (!l.cover) {
            pen.rect(pad, pad, pad + cover, pad + cover, TILE);
            icon(pen, SpotifyCard.ICON_NOTE, pad + 10, pad + 10, DIM);
        }
        bar(pen, l);
        if (l.open) {
            buttons(pen, l);
            if (SpotifyCard.Part.VOLUME.offered(l.song)) {
                slider(pen, l);
            }
        } else {
            marks(pen, l);
        }
        if (l.cover) {
            pen.cover(pad, pad, cover);
            if (l.paused()) {
                pen.rect(pad, pad, pad + cover, pad + cover, COVER_PAUSED);
            }
        }
        pen.text(l.title, SpotifyCard.TEXT_X, SpotifyCard.TITLE_Y, l.paused() ? SECOND : WHITE);
        if (!l.open && !l.artist.isEmpty()) {
            pen.text(l.artist, SpotifyCard.TEXT_X, SpotifyCard.ARTIST_Y, l.paused() ? SECOND : l.accent);
        }
    }

    private static void bar(Pen pen, Look l) {
        int x = SpotifyCard.TEXT_X;
        int y = SpotifyCard.BAR_Y;
        pen.rect(x, y, x + SpotifyCard.TEXT_WIDTH, y + SpotifyCard.BAR_HEIGHT, TRACK);
        if (l.progress > 0f) {
            pen.rect(x, y, x + SpotifyCard.TEXT_WIDTH * l.progress, y + SpotifyCard.BAR_HEIGHT,
                    l.paused() ? DIM : l.accent);
        }
    }

    private static void buttons(Pen pen, Look l) {
        int y = SpotifyCard.ROW_Y;
        for (SpotifyCard.Part b : SpotifyCard.BUTTONS) {
            if (!b.offered(l.song)) {
                continue;
            }
            boolean on = b == SpotifyCard.Part.QUIET && l.quiet;
            pen.rect(b.x, y, b.x + SpotifyCard.BUTTON_WIDTH, y + SpotifyCard.BUTTON_HEIGHT,
                    on ? l.accent : l.hover == b ? FACE_HOVER : FACE);
            String[] icon = picture(b, l);
            float x = b.x + (SpotifyCard.BUTTON_WIDTH - icon[0].length()) / 2f;
            icon(pen, icon, icon == SpotifyCard.ICON_PLAY ? x + 0.5f : x, y + 2, on ? DARK : WHITE);
        }
    }

    private static String[] picture(SpotifyCard.Part b, Look l) {
        switch (b) {
            case PREVIOUS:
                return SpotifyCard.ICON_PREVIOUS;
            case NEXT:
                return SpotifyCard.ICON_NEXT;
            case TOGGLE:
                return l.paused() ? SpotifyCard.ICON_PLAY : SpotifyCard.ICON_PAUSE;
            default:
                return l.quiet ? SpotifyCard.ICON_LOW : SpotifyCard.ICON_LOUD;
        }
    }

    private static void slider(Pen pen, Look l) {
        int x = SpotifyCard.SLIDER_X;
        int y = SpotifyCard.ROW_Y + 5;
        int at = Math.round(SpotifyCard.SLIDER_WIDTH * l.volume / 100f);
        pen.rect(x, y, x + SpotifyCard.SLIDER_WIDTH, y + 2, TRACK);
        if (at > 0) {
            pen.rect(x, y, x + at, y + 2, WHITE);
        }
        pen.rect(x + at - 1, y - 3, x + at + 2, y + 5, l.hover == SpotifyCard.Part.VOLUME ? WHITE : HANDLE);
    }

    private static void marks(Pen pen, Look l) {
        int right = SpotifyCard.WIDTH - SpotifyCard.PAD;
        if (l.paused()) {
            icon(pen, SpotifyCard.ICON_PAUSE, right - 5, MARK_Y, SECOND);
            right -= SpotifyCard.MARK_WIDTH;
        }
        if (l.quiet) {
            icon(pen, SpotifyCard.ICON_LOW, right - 5, MARK_Y, l.accent);
        }
    }

    private static void icon(Pen pen, String[] rows, float x, float y, int argb) {
        for (int j = 0; j < rows.length; j++) {
            String row = rows[j];
            for (int i = row.indexOf('#'); i >= 0; ) {
                int end = i;
                while (end < row.length() && row.charAt(end) == '#') {
                    end++;
                }
                pen.rect(x + i, y + j, x + end, y + j + 1, argb);
                i = row.indexOf('#', end);
            }
        }
    }
}

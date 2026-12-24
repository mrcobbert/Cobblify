package com.bedwarsqol.spotify;

/** What the helper said last: the song, Spotify's level, and what can be pressed. Immutable. */
public final class SongState {

    public enum Play { PLAYING, PAUSED, NONE }

    /** macOS' answer to "may this program control Spotify"; {@code NONE_NEEDED} on Windows, and while Spotify is closed. */
    public enum Permission { NONE_NEEDED, GRANTED, UNDECIDED, DENIED, UNAVAILABLE }

    public static final SongState NOTHING = new SongState(Play.NONE, "", "", 0, 0, -1, false, false, false, false,
            Permission.NONE_NEEDED, "", 0);
    /** Edit HUD's card while no song plays. */
    public static final SongState EXAMPLE = new SongState(Play.PLAYING, "Song title", "Artist", 0, 0, -1, false, false,
            false, false, Permission.NONE_NEEDED, "", 0);

    public final Play play;
    /** Cleaned ({@link SongText}). */
    public final String title;
    public final String artist;
    public final long durationMs;
    /** Percent, or -1: unknown, so there is no slider. */
    public final int volume;
    public final boolean quiet;
    public final boolean previous;
    public final boolean toggle;
    public final boolean next;
    public final Permission permission;
    /** The cover's address (macOS), unchecked; "" when there is none. */
    public final String art;
    private final long positionMs;
    private final long nanos;

    SongState(Play play, String title, String artist, long positionMs, long durationMs, int volume, boolean quiet,
              boolean previous, boolean toggle, boolean next, Permission permission, String art, long nanos) {
        this.play = play;
        this.title = title;
        this.artist = artist;
        this.positionMs = positionMs;
        this.durationMs = durationMs;
        this.volume = volume;
        this.quiet = quiet;
        this.previous = previous;
        this.toggle = toggle;
        this.next = next;
        this.permission = permission;
        this.art = art;
        this.nanos = nanos;
    }

    /**
     * D4: paused stays on screen; no song, or a song without a name, is no card. Except where macOS keeps the song from
     * us: then the card says that, because an empty screen looks broken.
     */
    public boolean visible() {
        return known() || blocked();
    }

    private boolean known() {
        return play != Play.NONE && !title.isEmpty();
    }

    /** Spotify runs, but macOS has not allowed reading it, and no change of song was heard yet. */
    public boolean blocked() {
        return !known() && (permission == Permission.UNDECIDED || permission == Permission.DENIED);
    }

    /** Anything on the card can be used. */
    public boolean controls() {
        return previous || toggle || next || volume >= 0;
    }

    /** How far the song is, 0 to 1; it moves on between two messages while playing. */
    public float progress(long now) {
        if (durationMs <= 0) {
            return 0f;
        }
        long at = positionMs + (play == Play.PLAYING ? Math.max(0, now - nanos) / 1_000_000L : 0);
        return Math.max(0f, Math.min(1f, at / (float) durationMs));
    }

    public boolean sameSong(SongState other) {
        return title.equals(other.title) && artist.equals(other.artist);
    }
}

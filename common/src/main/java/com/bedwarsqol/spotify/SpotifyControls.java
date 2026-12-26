package com.bedwarsqol.spotify;

/**
 * What the player's keys and clicks ask Spotify for. Only what the helper offers is sent. Quiet and the slider show
 * the player's own choice until Spotify's answer had time to come. Client thread.
 */
public final class SpotifyControls {

    /** Takes the protocol's commands ({@link SpotifyHelper#send}). */
    public interface Commands {
        void send(String command);
    }

    private static final long SETTLE = 1_500_000_000L;

    private final Commands commands;
    private final SpotifySlider slider = new SpotifySlider();
    private boolean askedQuiet;
    private boolean quietPending;
    private long quietAt;

    public SpotifyControls(Commands commands) {
        this.commands = commands;
    }

    /** A key, or a button of the card. False when it is not offered now. */
    public boolean press(SpotifyCard.Part part, SongState song, long now) {
        if (!part.offered(song)) {
            return false;
        }
        switch (part) {
            case PREVIOUS:
                commands.send(SpotifyProtocol.PREVIOUS);
                return true;
            case TOGGLE:
                commands.send(SpotifyProtocol.TOGGLE);
                return true;
            case NEXT:
                commands.send(SpotifyProtocol.NEXT);
                return true;
            case QUIET:
                askedQuiet = !quiet(song, now);
                quietPending = true;
                quietAt = now;
                commands.send(SpotifyProtocol.quiet(askedQuiet));
                return true;
            default:
                return false;
        }
    }

    /** The slider is pressed at this level. It ends quiet: the player chose a level. */
    public void grab(int percent, long now) {
        quietPending = false;
        slider.grab(percent, now);
    }

    public boolean held() {
        return slider.held();
    }

    public void drag(int percent) {
        if (slider.held()) {
            slider.drag(percent);
        }
    }

    public void release() {
        slider.release();
    }

    /** Every tick: sends the slider's level when it is time. */
    public void tick(long now) {
        int level = slider.due(now);
        if (level >= 0) {
            commands.send(SpotifyProtocol.volume(level));
        }
    }

    /** The level to draw. */
    public int volume(SongState song, long now) {
        return slider.shown(song.volume, now);
    }

    /** Whether quiet is on, as far as the player knows. */
    public boolean quiet(SongState song, long now) {
        if (quietPending && (song.quiet == askedQuiet || now - quietAt > SETTLE)) {
            quietPending = false;
        }
        return quietPending ? askedQuiet : song.quiet;
    }
}

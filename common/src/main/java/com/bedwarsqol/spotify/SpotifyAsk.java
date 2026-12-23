package com.bedwarsqol.spotify;

/**
 * When macOS may be made to ask "allow Cobblify Music Helper to control Spotify?" (TASK A17). Switching the module on in
 * the settings asks at once. If Spotify was closed then, the question is still open; it is put again only while the
 * settings or the game menu are on screen, never in play and never after an answer.
 */
public final class SpotifyAsk {

    private static final long APART = 60_000_000_000L;

    private boolean asked;
    private long at;

    /** Whether to ask now; it counts as asked then. @param calm the settings or the game menu are open */
    public boolean due(SongState.Permission p, boolean calm, long now) {
        // UNDECIDED is only ever said while Spotify runs.
        if (p != SongState.Permission.UNDECIDED || !calm || asked && now - at <= APART) return false;
        asked = true;
        at = now;
        return true;
    }
}

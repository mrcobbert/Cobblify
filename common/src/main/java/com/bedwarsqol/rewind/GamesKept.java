package com.bedwarsqol.rewind;

/**
 * Rewind's Games Kept setting: how many unstarred, unmarked games stay on disk ({@link PruneRules}). The stored value
 * is the slider's: 10 to 100 in tens, then one more stop, {@link #UNLIMITED}, that never deletes a game.
 */
public final class GamesKept {

    public static final int MIN = 10;
    public static final int MAX = 100;
    public static final int STEP = 10;
    /** The slider's last stop, one step past {@link #MAX}: every game is kept. */
    public static final int UNLIMITED = MAX + STEP;

    private GamesKept() {
    }

    /** A stored value made valid: anything above {@link #MAX} is unlimited, anything below {@link #MIN} the default. */
    public static int clean(int setting) {
        if (setting > MAX) return UNLIMITED;
        return setting < MIN ? RewindDefaults.DEFAULT_GAMES_KEPT : setting;
    }

    /** The number of games to keep for a stored value: {@link PruneRules#KEEP_ALL} when unlimited. */
    public static int limit(int setting) {
        int s = clean(setting);
        return s == UNLIMITED ? PruneRules.KEEP_ALL : s;
    }

    /**
     * The limit the recorder prunes with from now on. While the settings menu is open it only goes up: a game that
     * ends in the middle of a drag, or before a slip is put right, deletes nothing the player still wants.
     */
    public static int next(int current, int setting, boolean menuOpen) {
        int limit = limit(setting);
        return menuOpen ? Math.max(current, limit) : limit;
    }
}

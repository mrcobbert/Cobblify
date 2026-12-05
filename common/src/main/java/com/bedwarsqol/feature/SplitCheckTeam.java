package com.bedwarsqol.feature;

/**
 * Who the Teammate Returning ({@code CHECK}, {@link SplitInbound}) scan treats as a teammate. With Split's latched own
 * colour known ({@link SplitEngine#ownColour}), a player whose live board colour equals it and whom the engine's latch
 * agrees on, so the player's own grey prefix while dead hides no one. While the latch is unknown (after a mid-game
 * reconnect, for a real Gray-team player it never becomes known), the live own colour is used exactly as CHECK did
 * before the engine ({@code SessionStatsWatch.ownTeamCode}): a live board colour equal to it. Colours are compared
 * case-insensitively; 0 means none.
 */
public final class SplitCheckTeam {

    private SplitCheckTeam() {
    }

    /** The own colour the scan matches (lower-case): {@code latched} when known, else {@code live}; 0 when neither. */
    public static char ownColour(char latched, char live) {
        return Character.toLowerCase(latched != 0 ? latched : live);
    }

    /**
     * Whether a player with live board colour {@code code} is scanned. {@code latchAgrees} is whether the engine's
     * latch has them on the player's team; it is consulted only while {@code latched} is known.
     */
    public static boolean scans(char code, char latched, char live, boolean latchAgrees) {
        char own = ownColour(latched, live);
        if (own == 0 || code == 0 || Character.toLowerCase(code) != own) return false;
        return latched == 0 || latchAgrees;
    }
}

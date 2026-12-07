package com.bedwarsqol.game;

/**
 * Where the player is in one game: not in it, in its lobby, in a pre-game queue, or in a running match. Each
 * game works out its own phase; {@link GameSelector} picks the game a stats surface asks from these.
 */
public enum GamePhase {
    /** Not in this game. */
    NONE,
    /** In the game's lobby (hub). */
    LOBBY,
    /** In a pre-game queue: the waiting lobby on a game server. */
    QUEUE,
    /** In a running match: stats surfaces that draw only during a match may draw. */
    MATCH
}

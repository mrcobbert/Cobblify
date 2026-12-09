package com.bedwarsqol.game;

import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.stats.PlayerStats;
import com.bedwarsqol.stats.StatText;
import com.bedwarsqol.stats.StatsGame;

import java.util.UUID;

/**
 * One game the stats surfaces can work in. {@link Games} holds them in order; the surfaces ask {@link Games} which
 * one applies now ({@link SurfaceGate}) and then use its stats and text, so a second game is a second module and
 * not an edit to the surfaces or to Bed Wars. {@link BedwarsGame} is the first.
 */
public interface GameModule {

    /** Stable identifier, e.g. {@code bedwars}. */
    String id();

    /** Where the player is in this game now, read live. */
    GamePhase phase();

    /**
     * {@code phase() == MATCH}. A game whose full phase costs more to read than its match check may answer this
     * directly; the two must always agree. Match-only surfaces ask it per player per frame.
     */
    default boolean inMatch() {
        return phase() == GamePhase.MATCH;
    }

    /** The game's stats: backend route, parser and cache file. */
    StatsGame<? extends PlayerStats> stats();

    /** The text every surface draws for this game's stats, for the mode the settings show now. */
    StatText text(ClientSettings cfg);

    /** Whether the Urchin chat alert may run in this game's current match. */
    default boolean alertsAllowed() {
        return true;
    }

    /** Whether the server masks players' pings in this game's matches, so the tab list hides its ping column. */
    default boolean hidesTabPing() {
        return false;
    }

    /**
     * Whether a surface may start a stats lookup for {@code name}, whose tab entry has {@code tabUuid}, or null when
     * the name has no tab entry ({@link LookupGuard.Rule}). True by default: every name is looked up.
     */
    default boolean looksUp(String name, UUID tabUuid) {
        return true;
    }
}

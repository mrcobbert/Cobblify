package com.bedwarsqol.stats;

import com.google.gson.JsonObject;

/**
 * One game's stats, described in one place: the backend route its lookups use, how a backend player object
 * becomes its stats, its nicked and error results, and the file its cache entries are saved to with their
 * disk form. {@link ScraperBackendClient} and {@code StatsCache} work through it, so a second game is a
 * second implementation, not an edit to Bed Wars code. {@link BedwarsStatsGame} is the first.
 *
 * @param <S> the game's stats type
 */
public interface StatsGame<S extends PlayerStats> {

    /** Stable identifier, e.g. {@code bedwars}. */
    String id();

    /** The backend URL segment: lookups go to {@code <base>/<route>/<name>} and {@code <base>/<route>/batch}. */
    String route();

    /** The stats in one backend player object (a single body, or one line of a batch). */
    S parse(JsonObject playerObject, String requestedName);

    /** The result for a player who is nicked or does not exist. */
    S nicked();

    /** The result for a lookup that failed. */
    S error();

    /** The file name, in the config dir, this game's cache entries are saved to. */
    String cacheFileName();

    /**
     * The stats fields of one saved cache entry. The cache writes its own {@code uuid} (the entry key) before
     * these fields and {@code timestamp} after them.
     */
    JsonObject toDisk(S stats);

    /** The stats in one saved cache entry, or null when it cannot be used. */
    S fromDisk(JsonObject entry);
}

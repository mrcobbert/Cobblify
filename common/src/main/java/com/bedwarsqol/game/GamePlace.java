package com.bedwarsqol.game;

import com.bedwarsqol.feature.HypixelLocationCodec;

/**
 * Where the server says the player is: the game type, mode, map and lobby name of the last Hypixel Mod API
 * location event, as {@link PlaceTracker} keeps it for the current world. Immutable; any field may be null.
 * {@link #NONE} is "no location known for this world".
 */
public final class GamePlace {

    /** No location for the current world (not on Hypixel, before the first event, or after a world change). */
    public static final GamePlace NONE = new GamePlace(null, null, null, null);

    private final String serverType;
    private final String mode;
    private final String map;
    private final String lobbyName;

    public GamePlace(String serverType, String mode, String map, String lobbyName) {
        this.serverType = serverType;
        this.mode = mode;
        this.map = map;
        this.lobbyName = lobbyName;
    }

    /** The place a decoded location event names; {@link #NONE} for null. */
    public static GamePlace of(HypixelLocationCodec.Location loc) {
        if (loc == null) return NONE;
        return new GamePlace(loc.serverType, loc.mode, loc.map, loc.lobbyName);
    }

    /** Hypixel's server type, e.g. {@code BEDWARS} or {@code DUELS}. */
    public String serverType() {
        return serverType;
    }

    /** The game mode, e.g. {@code BEDWARS_EIGHT_TWO}; null in a lobby. */
    public String mode() {
        return mode;
    }

    /** The map name; null in a lobby. */
    public String map() {
        return map;
    }

    /** The lobby name, e.g. {@code bedwarslobby3}; null in a game. */
    public String lobbyName() {
        return lobbyName;
    }

    /** True for a known place with no mode: a lobby. {@link #NONE} (no place known) is not a lobby. */
    public boolean isLobby() {
        return mode == null && !equals(NONE);
    }

    /** Whether the server type is exactly {@code type}. */
    public boolean isType(String type) {
        return type != null && type.equals(serverType);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof GamePlace)) return false;
        GamePlace p = (GamePlace) o;
        return eq(serverType, p.serverType) && eq(mode, p.mode) && eq(map, p.map) && eq(lobbyName, p.lobbyName);
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    @Override
    public int hashCode() {
        int h = 17;
        for (String s : new String[]{serverType, mode, map, lobbyName}) {
            h = 31 * h + (s == null ? 0 : s.hashCode());
        }
        return h;
    }

    @Override
    public String toString() {
        return "GamePlace{type=" + serverType + ", mode=" + mode + ", map=" + map + ", lobby=" + lobbyName + "}";
    }
}

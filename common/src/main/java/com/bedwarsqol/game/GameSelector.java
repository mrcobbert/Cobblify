package com.bedwarsqol.game;

import java.util.List;

/**
 * Which of the registered games, in registration order, a stats surface asks. Pure: the games are read through a
 * {@link Reader}, each only as far as the answer needs.
 * <ul>
 *   <li>{@link #matchGame}: the first game in a match, else null. For surfaces that draw only during a match.</li>
 *   <li>{@link #inMatch}: whether there is a match game.</li>
 *   <li>{@link #lookupGame}: the first game the player is anywhere in, else the first registered (the default
 *       game, Bed Wars). Never null. For surfaces that work anywhere.</li>
 * </ul>
 * {@link SurfaceGate} says which of these each surface uses.
 */
public final class GameSelector {

    private GameSelector() {}

    /** How the selector reads one game. */
    public interface Reader<G> {
        GamePhase phase(G game);

        /** Must equal {@code phase(game) == MATCH}; a game may answer it faster than its full phase. */
        boolean inMatch(G game);

        /** Whether the game lets the Urchin chat alert run now. */
        boolean alertsAllowed(G game);
    }

    /** The first game in a match, or null. */
    public static <G> G matchGame(List<? extends G> games, Reader<? super G> reader) {
        for (G g : games) {
            if (reader.inMatch(g)) return g;
        }
        return null;
    }

    /** Whether any registered game is in a match. */
    public static <G> boolean inMatch(List<? extends G> games, Reader<? super G> reader) {
        return matchGame(games, reader) != null;
    }

    /**
     * The first game whose phase is not {@link GamePhase#NONE}, else the first registered game.
     *
     * @throws IllegalArgumentException when no game is registered
     */
    public static <G> G lookupGame(List<? extends G> games, Reader<? super G> reader) {
        if (games.isEmpty()) throw new IllegalArgumentException("no game registered");
        for (G g : games) {
            if (reader.phase(g) != GamePhase.NONE) return g;
        }
        return games.get(0);
    }
}

package com.bedwarsqol.game;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * When each stats surface may run, and which game it asks: the per-surface table of the game seam. Each surface
 * keeps the gate it had when Bed Wars was the only game.
 *
 * <pre>
 * Surface             | Gate                                        | Game
 * TAB, NAMETAG        | on Hypixel and a match game                 | {@link GameSelector#matchGame}
 * URCHIN_ALERT        | a match game that allows alerts             | {@link GameSelector#matchGame}
 * CHAT_HOVER          | on Hypixel                                  | {@link GameSelector#lookupGame}
 * STATS_COMMAND       | none                                        | {@link GameSelector#lookupGame}
 * SESSION, IN_GAME_ONLY | a match game                              | {@link GameSelector#matchGame}
 * </pre>
 *
 * Pure: whether the player is on Hypixel and each game are read through the arguments, in the order the surfaces
 * always asked them.
 */
public final class SurfaceGate {

    private SurfaceGate() {}

    public enum Surface {
        /** Tab-list stats and Urchin badge. */
        TAB,
        /** Nametag stats and Urchin badge. */
        NAMETAG,
        /** The Urchin chat alert. */
        URCHIN_ALERT,
        /** Stats on the chat hover card. */
        CHAT_HOVER,
        /** {@code /bw stats}. */
        STATS_COMMAND,
        /** The game-session id and the eligibility snapshot's active-game flag. */
        SESSION,
        /** Block Overlay and HUD "In Game Only". */
        IN_GAME_ONLY
    }

    /** The game {@code surface} asks now, or null when the surface may not run. */
    public static <G> G gameFor(Surface surface, BooleanSupplier onHypixel, List<? extends G> games,
                                GameSelector.Reader<? super G> reader) {
        switch (surface) {
            case TAB:
            case NAMETAG:
                return onHypixel.getAsBoolean() ? GameSelector.matchGame(games, reader) : null;
            case URCHIN_ALERT:
                return alertGame(games, reader);
            case CHAT_HOVER:
                return onHypixel.getAsBoolean() ? GameSelector.lookupGame(games, reader) : null;
            case STATS_COMMAND:
                return GameSelector.lookupGame(games, reader);
            case SESSION:
            case IN_GAME_ONLY:
                return GameSelector.matchGame(games, reader);
            default:
                throw new IllegalArgumentException("no rule for " + surface);
        }
    }

    /** Whether {@code surface} may run now. */
    public static <G> boolean eligible(Surface surface, BooleanSupplier onHypixel, List<? extends G> games,
                                       GameSelector.Reader<? super G> reader) {
        return gameFor(surface, onHypixel, games, reader) != null;
    }

    /**
     * The match game when it allows alerts, else null. Each game's permission is read before its match check:
     * Bed Wars' permission ({@code isSupportedBedwarsSurface}) also refreshes the overlay's eligibility memory,
     * and the alert has always asked it first, on every tick it gets this far.
     */
    private static <G> G alertGame(List<? extends G> games, GameSelector.Reader<? super G> reader) {
        for (G g : games) {
            boolean allowed = reader.alertsAllowed(g);
            if (reader.inMatch(g)) return allowed ? g : null;
        }
        return null;
    }
}

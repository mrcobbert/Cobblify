package com.bedwarsqol.game;

import com.bedwarsqol.stats.HypixelContext;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The registered games, in order ({@link BedwarsGame}, then {@link DuelsGame}), and the stats surfaces' way to
 * ask which one applies now. The rules are the pure {@link GameSelector} and {@link SurfaceGate}; each answer reads
 * the games live, when it is asked.
 */
public final class Games {

    private static final Games REGISTERED = new Games(
            Arrays.<GameModule>asList(BedwarsGame.INSTANCE, DuelsGame.INSTANCE), HypixelContext::isOnHypixel);

    private static final GameSelector.Reader<GameModule> READER = new GameSelector.Reader<GameModule>() {
        @Override
        public GamePhase phase(GameModule game) {
            return game.phase();
        }

        @Override
        public boolean inMatch(GameModule game) {
            return game.inMatch();
        }

        @Override
        public boolean alertsAllowed(GameModule game) {
            return game.alertsAllowed();
        }
    };

    private final List<GameModule> modules;
    private final BooleanSupplier onHypixel;

    /** A registry of {@code modules} in order; package-private so a test can register a game of its own. */
    Games(List<GameModule> modules, BooleanSupplier onHypixel) {
        this.modules = Collections.unmodifiableList(new ArrayList<GameModule>(modules));
        this.onHypixel = onHypixel;
    }

    /** The registered games in order. */
    public static List<GameModule> all() {
        return REGISTERED.modules;
    }

    /** The first game in a match, or null. */
    public static GameModule matchGame() {
        return REGISTERED.matchGameNow();
    }

    /** Whether any game is in a match. */
    public static boolean inMatch() {
        return REGISTERED.inMatchNow();
    }

    /** The first game the player is anywhere in, else Bed Wars. Never null. */
    public static GameModule lookupGame() {
        return REGISTERED.lookupGameNow();
    }

    /** The game {@code surface} asks now, or null when it may not run (see {@link SurfaceGate}). */
    public static GameModule forSurface(SurfaceGate.Surface surface) {
        return REGISTERED.gameFor(surface);
    }

    GameModule matchGameNow() {
        return GameSelector.matchGame(modules, READER);
    }

    boolean inMatchNow() {
        return GameSelector.inMatch(modules, READER);
    }

    GameModule lookupGameNow() {
        return GameSelector.lookupGame(modules, READER);
    }

    GameModule gameFor(SurfaceGate.Surface surface) {
        return SurfaceGate.gameFor(surface, onHypixel, modules, READER);
    }
}

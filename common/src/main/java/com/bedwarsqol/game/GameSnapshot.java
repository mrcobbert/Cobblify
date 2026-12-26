package com.bedwarsqol.game;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * What the client knows about where the player is, as plain values: on Hypixel or not, the server's last
 * location ({@link GamePlace}), the sidebar's title and lines, and the four Bed Wars checks the mod has always
 * used. Immutable. It is the input the pure game rules are tested on ({@link #bedwarsPhase()},
 * {@link GameSelector}, {@link SurfaceGate}); a later game's phase rule is a function of it.
 *
 * <p>The live Bed Wars game does not read a stored snapshot: its checks keep a time-based grace, so it asks them
 * at the moment a surface needs the answer, through {@link #bedwarsPhase(BooleanSupplier, BooleanSupplier,
 * BooleanSupplier)}, exactly as the surfaces did before the seam.
 */
public final class GameSnapshot {

    private final boolean onHypixel;
    private final GamePlace place;
    private final String sidebarTitle;
    private final List<String> sidebarLines;
    private final boolean inBedwars;
    private final boolean inBedwarsQueue;
    private final boolean inActiveBedwarsGame;
    private final boolean supportedBedwarsSurface;

    /**
     * @param place        null reads as {@link GamePlace#NONE}
     * @param sidebarLines copied; null reads as no lines
     */
    public GameSnapshot(boolean onHypixel, GamePlace place, String sidebarTitle, List<String> sidebarLines,
                        boolean inBedwars, boolean inBedwarsQueue, boolean inActiveBedwarsGame,
                        boolean supportedBedwarsSurface) {
        this.onHypixel = onHypixel;
        this.place = place == null ? GamePlace.NONE : place;
        this.sidebarTitle = sidebarTitle;
        this.sidebarLines = sidebarLines == null || sidebarLines.isEmpty()
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(sidebarLines));
        this.inBedwars = inBedwars;
        this.inBedwarsQueue = inBedwarsQueue;
        this.inActiveBedwarsGame = inActiveBedwarsGame;
        this.supportedBedwarsSurface = supportedBedwarsSurface;
    }

    /** Connected to the exact Hypixel host. */
    public boolean onHypixel() {
        return onHypixel;
    }

    /** The server's last location for this world; {@link GamePlace#NONE} when there is none. */
    public GamePlace place() {
        return place;
    }

    /** The sidebar title without formatting, or null when there is no sidebar. */
    public String sidebarTitle() {
        return sidebarTitle;
    }

    /** The sidebar lines without formatting, top to bottom; unmodifiable, never null. */
    public List<String> sidebarLines() {
        return sidebarLines;
    }

    /** The sidebar says Bed Wars (with its short grace). */
    public boolean inBedwars() {
        return inBedwars;
    }

    /** A Bed Wars pre-game queue: a Bed Wars sidebar with a {@code Mode:} line and no match running. */
    public boolean inBedwarsQueue() {
        return inBedwarsQueue;
    }

    /** A Bed Wars match is running (the below-name objective is shown). */
    public boolean inActiveBedwarsGame() {
        return inActiveBedwarsGame;
    }

    /** The Bed Wars hub or a supported queue or match, as the overlay and alerts define it. */
    public boolean supportedBedwarsSurface() {
        return supportedBedwarsSurface;
    }

    /** Bed Wars' phase in this snapshot, by the rule of {@link #bedwarsPhase(BooleanSupplier, BooleanSupplier,
     *  BooleanSupplier)}. */
    public GamePhase bedwarsPhase() {
        return bedwarsPhase(() -> inActiveBedwarsGame, () -> inBedwarsQueue, () -> inBedwars);
    }

    /**
     * Bed Wars' phase from its three checks, asked in this order and only as far as needed: a match running is
     * {@link GamePhase#MATCH}, else a queue is {@link GamePhase#QUEUE}, else a Bed Wars sidebar is
     * {@link GamePhase#LOBBY}, else {@link GamePhase#NONE}.
     */
    public static GamePhase bedwarsPhase(BooleanSupplier activeGame, BooleanSupplier queue,
                                         BooleanSupplier inBedwars) {
        if (activeGame.getAsBoolean()) return GamePhase.MATCH;
        if (queue.getAsBoolean()) return GamePhase.QUEUE;
        if (inBedwars.getAsBoolean()) return GamePhase.LOBBY;
        return GamePhase.NONE;
    }
}

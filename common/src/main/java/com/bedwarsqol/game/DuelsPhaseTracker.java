package com.bedwarsqol.game;

import com.bedwarsqol.stats.DuelsMode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Duels' phase and mode, fed once per client tick with the world object, the server's place for it, and the sidebar
 * title and lines (formatted, as drawn). Pure; the client thread feeds and reads it.
 *
 * <p>The rule, per tick, in this order:
 * <ol>
 *   <li>A new world object starts over: no match seen, no mode, no count.</li>
 *   <li>No world, or a known place of another game (a {@code BEDWARS} place), is {@link GamePhase#NONE}.</li>
 *   <li>A world that has shown a match stays {@link GamePhase#MATCH} until the world object changes, whatever its
 *       sidebar does later (the result screen, a rebuild, a sidebar that goes away).</li>
 *   <li>Not Duels ({@link DuelsRules#inDuels}: no place and no {@code DUELS} title) is {@link GamePhase#NONE}.</li>
 *   <li>A Duels world that is not a game world ({@link DuelsRules#isGameWorld}: a place without a mode, or with no
 *       place a {@code DUELS} title with no {@code Mode:} line and no marker) is {@link GamePhase#LOBBY}.</li>
 *   <li>A game world is {@link GamePhase#MATCH} from the first tick its sidebar shows a match marker
 *       ({@link DuelsRules#matchMarker}), and {@link GamePhase#QUEUE} until then. A match is never inferred from
 *       absence: a sidebar that is missing, empty, partly built or has lost its countdown rows is a queue, however
 *       long it lasts. A mode whose match sidebar has no marker therefore shows no stats.</li>
 * </ol>
 *
 * <p>Two reports, each once, for later modes to be mapped: a location mode string that {@link DuelsMode} does not
 * know (once per string), and a game world whose sidebar has shown neither marker for {@link #NO_MARKER_TICKS}
 * consecutive ticks (once per mode string), carrying only the label of each line ({@link DuelsRules#label}), never a
 * full line, since lines can hold player names.
 */
public final class DuelsPhaseTracker {

    /** Consecutive ticks a game world's sidebar may show neither marker before it is reported. */
    public static final int NO_MARKER_TICKS = 200;

    /** Where the tracker's two once-only reports go. */
    public interface Reports {
        /** A game world in mode {@code modeString} showed neither marker for {@link #NO_MARKER_TICKS} ticks. */
        void noMarker(String modeString, List<String> labels);

        /** The location named a mode string {@link DuelsMode} does not map. */
        void unknownMode(String modeString);
    }

    private final Reports reports;
    private final Set<String> reportedNoMarker = new HashSet<String>();
    private final Set<String> reportedUnknown = new HashSet<String>();

    private Object world;
    private GamePhase phase = GamePhase.NONE;
    private DuelsMode mode = DuelsMode.OVERALL;
    /** The last known mode of this world's game, kept when the sidebar that named it goes away. */
    private DuelsMode worldMode = DuelsMode.OVERALL;
    private boolean worldModeFromLocation;
    private boolean matchSeen;
    private int noMarkerTicks;

    public DuelsPhaseTracker(Reports reports) {
        this.reports = reports;
    }

    /**
     * One tick. {@code place} null reads as {@link GamePlace#NONE}; {@code sidebarTitle} null and {@code sidebarLines}
     * null or empty mean there is no sidebar.
     */
    public void onTick(Object world, GamePlace place, String sidebarTitle, List<String> sidebarLines) {
        if (place == null) place = GamePlace.NONE;
        List<String> lines = sidebarLines == null ? Collections.<String>emptyList() : sidebarLines;
        if (world != this.world) {
            this.world = world;
            matchSeen = false;
            worldMode = DuelsMode.OVERALL;
            worldModeFromLocation = false;
            noMarkerTicks = 0;
        }
        if (world == null || (place.serverType() != null && !place.isType(DuelsRules.TYPE))) {
            set(GamePhase.NONE, DuelsMode.OVERALL);
            matchSeen = false;
            return;
        }
        noteUnknownMode(place);
        if (matchSeen) {
            set(GamePhase.MATCH, gameMode(place, lines));
            return;
        }
        if (!DuelsRules.inDuels(place, sidebarTitle)) {
            set(GamePhase.NONE, DuelsMode.OVERALL);
            return;
        }
        if (!DuelsRules.isGameWorld(place, lines)) {
            noMarkerTicks = 0;
            set(GamePhase.LOBBY, DuelsMode.OVERALL);
            return;
        }
        DuelsMode m = gameMode(place, lines);
        if (DuelsRules.matchMarker(lines)) {
            matchSeen = true;
            set(GamePhase.MATCH, m);
            return;
        }
        countNoMarker(place, lines);
        set(GamePhase.QUEUE, m);
    }

    /** The world the current answer was computed for (null before the first tick or with no world). */
    public Object world() {
        return world;
    }

    /** Duels' phase as of the last tick. */
    public GamePhase phase() {
        return phase;
    }

    /** The mode being played as of the last tick; {@link DuelsMode#OVERALL} outside a game world or when unknown. */
    public DuelsMode mode() {
        return mode;
    }

    private void set(GamePhase phase, DuelsMode mode) {
        this.phase = phase;
        this.mode = mode;
    }

    /**
     * This tick's mode, or the world's last known one when this tick names none. A location that names a mode is
     * the answer, an unknown one included ({@link DuelsMode#OVERALL}): it replaces a mode an earlier tick read off
     * the sidebar, and from then on the sidebar label is not consulted in this world. Without a location mode the
     * sidebar's {@code Mode:} label is used, and a tick that shows none (a sidebar rebuild) keeps the last one.
     */
    private DuelsMode gameMode(GamePlace place, List<String> lines) {
        if (place != null && place.mode() != null) {
            worldMode = DuelsMode.fromLocationMode(place.mode());
            worldModeFromLocation = true;
        } else if (!worldModeFromLocation) {
            DuelsMode m = DuelsRules.mode(place, lines);
            if (m != DuelsMode.OVERALL) worldMode = m;
        }
        return worldMode;
    }

    private void noteUnknownMode(GamePlace place) {
        String s = place.mode();
        if (s == null || !place.isType(DuelsRules.TYPE)) return;
        if (DuelsMode.fromLocationMode(s) != DuelsMode.OVERALL) return;
        if (reportedUnknown.add(s)) reports.unknownMode(s);
    }

    private void countNoMarker(GamePlace place, List<String> lines) {
        if (lines.isEmpty() || DuelsRules.preGameMarker(lines)) {
            noMarkerTicks = 0;
            return;
        }
        if (++noMarkerTicks < NO_MARKER_TICKS) return;
        String modeString = place.mode() != null ? place.mode() : "sidebar:" + DuelsRules.sidebarMode(lines);
        if (!reportedNoMarker.add(modeString)) return;
        List<String> labels = new ArrayList<String>(lines.size());
        for (String line : lines) labels.add(DuelsRules.label(line));
        reports.noMarker(modeString, labels);
    }
}

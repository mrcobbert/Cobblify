package com.bedwarsqol.game;

import com.bedwarsqol.stats.DuelsMode;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.bedwarsqol.game.DuelsRulesTest.BEDWARS_GAME;
import static com.bedwarsqol.game.DuelsRulesTest.COUNTDOWN_CLASSIC;
import static com.bedwarsqol.game.DuelsRulesTest.COUNTDOWN_UHC;
import static com.bedwarsqol.game.DuelsRulesTest.DATE_UHC;
import static com.bedwarsqol.game.DuelsRulesTest.DUELS_CLASSIC;
import static com.bedwarsqol.game.DuelsRulesTest.DUELS_LOBBY;
import static com.bedwarsqol.game.DuelsRulesTest.DUELS_UHC;
import static com.bedwarsqol.game.DuelsRulesTest.FOOTER;
import static com.bedwarsqol.game.DuelsRulesTest.LOBBY;
import static com.bedwarsqol.game.DuelsRulesTest.MAP_UHC;
import static com.bedwarsqol.game.DuelsRulesTest.MATCH_CLASSIC;
import static com.bedwarsqol.game.DuelsRulesTest.MATCH_UHC;
import static com.bedwarsqol.game.DuelsRulesTest.MODE_UHC;
import static com.bedwarsqol.game.DuelsRulesTest.NO_LINES;
import static com.bedwarsqol.game.DuelsRulesTest.PLAYERS;
import static com.bedwarsqol.game.DuelsRulesTest.STARTING_5;
import static com.bedwarsqol.game.DuelsRulesTest.TITLE_GAME;
import static com.bedwarsqol.game.DuelsRulesTest.TITLE_LOBBY;
import static com.bedwarsqol.game.DuelsRulesTest.VERSION;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * TASK A6 (plan-1 B1, plan-2 B1) and A14: Duels' phase, tick by tick, on sidebar shapes from the probe log. A
 * match needs a match marker on the sidebar; nothing is inferred from a sidebar that is missing, partial or has
 * lost its countdown rows; once reached, a match lasts until the world object changes.
 */
public class DuelsPhaseTrackerTest {

    /** Collects the tracker's reports. */
    static final class Reports implements DuelsPhaseTracker.Reports {
        final List<String> noMarker = new ArrayList<String>();
        final List<String> unknownMode = new ArrayList<String>();

        public void noMarker(String modeString, List<String> labels) {
            noMarker.add(modeString + " " + labels);
        }

        public void unknownMode(String modeString) {
            unknownMode.add(modeString);
        }
    }

    private final Reports reports = new Reports();
    private final DuelsPhaseTracker tracker = new DuelsPhaseTracker(reports);

    private GamePhase tick(Object world, GamePlace place, String title, List<String> lines) {
        tracker.onTick(world, place, title, lines);
        return tracker.phase();
    }

    private static List<String> lines(String... lines) {
        return Arrays.asList(lines);
    }

    // ---- lobby, countdown, match ----

    @Test
    public void aNewTrackerIsNowhere() {
        assertEquals(GamePhase.NONE, tracker.phase());
        assertEquals(DuelsMode.OVERALL, tracker.mode());
        assertEquals(null, tracker.world());
    }

    @Test
    public void theDuelsLobbyIsLobbyWithOverallMode() {
        Object w = new Object();
        assertEquals(GamePhase.LOBBY, tick(w, DUELS_LOBBY, TITLE_LOBBY, LOBBY));
        assertEquals(DuelsMode.OVERALL, tracker.mode());
        assertSame(w, tracker.world());
        // A lobby place with no sidebar yet is still the lobby.
        assertEquals(GamePhase.LOBBY, tick(w, DUELS_LOBBY, null, NO_LINES));
    }

    @Test
    public void theCountdownIsAQueueWithTheModeOfThePlace() {
        Object w = new Object();
        for (int i = 0; i < 100; i++) assertEquals(GamePhase.QUEUE, tick(w, DUELS_UHC, TITLE_LOBBY, COUNTDOWN_UHC));
        assertEquals(DuelsMode.UHC, tracker.mode());
    }

    @Test
    public void theMatchSidebarIsAMatch() {
        Object w = new Object();
        tick(w, DUELS_UHC, TITLE_LOBBY, COUNTDOWN_UHC);
        assertEquals(GamePhase.MATCH, tick(w, DUELS_UHC, TITLE_GAME, MATCH_UHC));
        assertEquals(DuelsMode.UHC, tracker.mode());

        Object w2 = new Object();
        assertEquals(GamePhase.QUEUE, tick(w2, DUELS_CLASSIC, TITLE_LOBBY, COUNTDOWN_CLASSIC));
        assertEquals(GamePhase.MATCH, tick(w2, DUELS_CLASSIC, TITLE_GAME, MATCH_CLASSIC));
        assertEquals(DuelsMode.CLASSIC, tracker.mode());
    }

    // ---- incremental sidebar: no tick before the match rows is a match ----

    @Test
    public void aSidebarArrivingOneRowAtATimeIsNeverAMatchBeforeTheMatchRows() {
        assertIncrementalReplay(DUELS_UHC);
    }

    @Test
    public void theSameReplayWithNoLocationIsNeverAMatchBeforeTheMatchRows() {
        assertIncrementalReplay(GamePlace.NONE);
    }

    private void assertIncrementalReplay(GamePlace place) {
        Object w = new Object();
        List<List<String>> steps = new ArrayList<List<String>>();
        steps.add(NO_LINES);
        steps.add(lines(DATE_UHC));
        steps.add(lines(DATE_UHC, MAP_UHC));
        steps.add(lines(DATE_UHC, MAP_UHC, MODE_UHC));
        steps.add(lines(DATE_UHC, MAP_UHC, PLAYERS, MODE_UHC));
        steps.add(lines(DATE_UHC, MAP_UHC, PLAYERS, STARTING_5, MODE_UHC));
        steps.add(COUNTDOWN_UHC);
        // The countdown rows go, the match rows arrive one at a time; "Time Left" is the first marker.
        steps.add(lines(DATE_UHC, MODE_UHC));
        steps.add(lines(DATE_UHC, "  🔮", MODE_UHC, FOOTER));
        steps.add(lines(DATE_UHC, "  🔮", "    👾", MODE_UHC, "Overall Winstrea👹k: §a6", FOOTER));
        int t = 0;
        // No sidebar at all, then the title alone.
        for (int i = 0; i < 20; i++, t++) {
            assertNotEquals("tick " + t, GamePhase.MATCH, tick(w, place, null, NO_LINES));
        }
        for (List<String> step : steps) {
            for (int i = 0; i < 20; i++, t++) {
                GamePhase p = tick(w, place, TITLE_LOBBY, step);
                assertNotEquals("tick " + t + " " + step, GamePhase.MATCH, p);
                if (place != GamePlace.NONE) assertEquals("tick " + t, GamePhase.QUEUE, p);
            }
        }
        assertEquals(GamePhase.MATCH, tick(w, place, TITLE_GAME,
                lines(DATE_UHC, "  🔮", "Time Left: §a07:🐍§a50", MODE_UHC, FOOTER)));
        assertEquals(DuelsMode.UHC, tracker.mode());
    }

    // ---- plan-2 B1: a delayed rebuild is never a match ----

    @Test
    public void countdownRowsRemovedForElevenTicksAreNotAMatch() {
        assertDelayedRebuildIsNeverAMatch(11);
    }

    @Test
    public void countdownRowsRemovedForFourHundredTicksAreNotAMatch() {
        assertDelayedRebuildIsNeverAMatch(400);
    }

    private void assertDelayedRebuildIsNeverAMatch(int gap) {
        Object w = new Object();
        for (int i = 0; i < 30; i++) assertEquals(GamePhase.QUEUE, tick(w, DUELS_UHC, TITLE_LOBBY, COUNTDOWN_UHC));
        List<String> mapAndModeOnly = lines(DATE_UHC, "§0🐍", MAP_UHC, "§2🏀", MODE_UHC, VERSION, FOOTER);
        for (int i = 0; i < gap; i++) {
            assertEquals("gap tick " + i, GamePhase.QUEUE, tick(w, DUELS_UHC, TITLE_LOBBY, mapAndModeOnly));
        }
        for (int i = 0; i < 30; i++) assertEquals(GamePhase.QUEUE, tick(w, DUELS_UHC, TITLE_LOBBY, COUNTDOWN_UHC));
        // The same with no location: never a match either.
        Object w2 = new Object();
        for (int i = 0; i < 30; i++) tick(w2, GamePlace.NONE, TITLE_LOBBY, COUNTDOWN_UHC);
        for (int i = 0; i < gap; i++) {
            assertNotEquals(GamePhase.MATCH, tick(w2, GamePlace.NONE, TITLE_LOBBY, mapAndModeOnly));
        }
        assertEquals(GamePhase.QUEUE, tick(w2, GamePlace.NONE, TITLE_LOBBY, COUNTDOWN_UHC));
    }

    // ---- once a match, a match until the world changes ----

    @Test
    public void aMatchSurvivesAMissingSidebarARebuildAndTheResultScreen() {
        Object w = new Object();
        tick(w, DUELS_UHC, TITLE_LOBBY, COUNTDOWN_UHC);
        assertEquals(GamePhase.MATCH, tick(w, DUELS_UHC, TITLE_GAME, MATCH_UHC));
        for (int i = 0; i < 40; i++) assertEquals(GamePhase.MATCH, tick(w, DUELS_UHC, null, NO_LINES));
        assertEquals(GamePhase.MATCH, tick(w, DUELS_UHC, TITLE_GAME, lines(DATE_UHC, MODE_UHC)));
        assertEquals(GamePhase.MATCH, tick(w, DUELS_UHC, TITLE_LOBBY, COUNTDOWN_UHC));
        // After the result the sidebar does not change: still a match.
        for (int i = 0; i < 400; i++) assertEquals(GamePhase.MATCH, tick(w, DUELS_UHC, TITLE_GAME, MATCH_UHC));
        assertEquals(DuelsMode.UHC, tracker.mode());
    }

    @Test
    public void aMatchFoundWithNoLocationKeepsItsSidebarModeWhenTheSidebarGoes() {
        Object w = new Object();
        assertEquals(GamePhase.MATCH, tick(w, GamePlace.NONE, TITLE_GAME, MATCH_UHC));
        assertEquals(DuelsMode.UHC, tracker.mode());
        assertEquals(GamePhase.MATCH, tick(w, GamePlace.NONE, null, NO_LINES));
        assertEquals(DuelsMode.UHC, tracker.mode());
    }

    @Test
    public void aNewWorldObjectResetsTheMatch() {
        Object w = new Object();
        tick(w, DUELS_UHC, TITLE_GAME, MATCH_UHC);
        assertEquals(GamePhase.MATCH, tracker.phase());

        Object next = new Object();
        assertEquals(GamePhase.QUEUE, tick(next, DUELS_CLASSIC, TITLE_LOBBY, COUNTDOWN_CLASSIC));
        assertEquals(DuelsMode.CLASSIC, tracker.mode());
        assertSame(next, tracker.world());

        Object lobby = new Object();
        assertEquals(GamePhase.LOBBY, tick(lobby, DUELS_LOBBY, TITLE_LOBBY, LOBBY));
        assertEquals(DuelsMode.OVERALL, tracker.mode());

        // A world with no sidebar and no place after a match is nowhere, not a match.
        Object empty = new Object();
        assertEquals(GamePhase.NONE, tick(empty, GamePlace.NONE, null, NO_LINES));
        assertEquals(GamePhase.NONE, tick(null, GamePlace.NONE, null, NO_LINES));
    }

    // ---- no location ----

    @Test
    public void withNoLocationTheDuelsTitleGivesLobbyQueueOrMatch() {
        Object w = new Object();
        assertEquals(GamePhase.LOBBY, tick(w, GamePlace.NONE, TITLE_LOBBY, LOBBY));
        assertEquals(DuelsMode.OVERALL, tracker.mode());
        Object g = new Object();
        assertEquals(GamePhase.QUEUE, tick(g, GamePlace.NONE, TITLE_LOBBY, COUNTDOWN_CLASSIC));
        assertEquals(DuelsMode.CLASSIC, tracker.mode());
        assertEquals(GamePhase.MATCH, tick(g, GamePlace.NONE, TITLE_GAME, MATCH_CLASSIC));
        assertEquals(DuelsMode.CLASSIC, tracker.mode());
    }

    // ---- not Duels ----

    @Test
    public void aBedWarsPlaceIsNotDuelsWhateverTheSidebar() {
        Object w = new Object();
        assertEquals(GamePhase.NONE, tick(w, BEDWARS_GAME, TITLE_GAME, MATCH_UHC));
        assertEquals(DuelsMode.OVERALL, tracker.mode());
        assertEquals(GamePhase.NONE, tick(w, BEDWARS_GAME, "§b§lBED WARS", lines("Mode: §aDoubles")));
    }

    @Test
    public void noPlaceAndAnotherSidebarIsNotDuels() {
        Object w = new Object();
        assertEquals(GamePhase.NONE, tick(w, GamePlace.NONE, "§b§lBED WARS", lines(MAP_UHC, MODE_UHC)));
        assertEquals(GamePhase.NONE, tick(w, GamePlace.NONE, null, NO_LINES));
        assertEquals(GamePhase.NONE, tick(w, null, null, null));
    }

    // ---- A14 and the no-marker report ----

    @Test
    public void aGameWorldWithASidebarAndNoMarkerFor200TicksIsReportedOncePerModeWithLabelsOnly() {
        GamePlace bridge = new GamePlace("DUELS", "DUELS_BRIDGE_DUEL", "Atlantis", null);
        List<String> noMarker = lines("§712/07/26  §8m9🔮§81AB", "Map: §aAtlan👾tis", "Goals: §a0🍭",
                "⬆ §7Steve §a20🍭§c❤", "Mode: §aBridge 👹Duel", FOOTER);
        Object w = new Object();
        for (int i = 0; i < 199; i++) assertEquals(GamePhase.QUEUE, tick(w, bridge, TITLE_GAME, noMarker));
        assertTrue(reports.noMarker.isEmpty());
        tick(w, bridge, TITLE_GAME, noMarker);
        assertEquals(Collections.singletonList("DUELS_BRIDGE_DUEL [-, Map, Goals, -, Mode, -]"), reports.noMarker);
        for (int i = 0; i < 1000; i++) tick(w, bridge, TITLE_GAME, noMarker);
        // Another world in the same mode: not again.
        Object w2 = new Object();
        for (int i = 0; i < 400; i++) tick(w2, bridge, TITLE_GAME, noMarker);
        assertEquals(1, reports.noMarker.size());
        assertFalse("no full line, no name", reports.noMarker.get(0).contains("Steve"));
        assertFalse("no values", reports.noMarker.get(0).contains("Atlantis"));
        // Another mode string: reported once for itself.
        GamePlace bridge2 = new GamePlace("DUELS", "DUELS_BRIDGE_DOUBLES", "Atlantis", null);
        Object w3 = new Object();
        for (int i = 0; i < 400; i++) tick(w3, bridge2, TITLE_GAME, noMarker);
        assertEquals(2, reports.noMarker.size());
        assertTrue(reports.noMarker.get(1).startsWith("DUELS_BRIDGE_DOUBLES ["));
        assertTrue("the modes are known ones", reports.unknownMode.isEmpty());
    }

    @Test
    public void noReportWithoutASidebarOrWithAMarker() {
        Object w = new Object();
        for (int i = 0; i < 500; i++) tick(w, DUELS_UHC, null, NO_LINES);
        for (int i = 0; i < 500; i++) tick(w, DUELS_UHC, TITLE_LOBBY, COUNTDOWN_UHC);
        Object lobby = new Object();
        for (int i = 0; i < 500; i++) tick(lobby, DUELS_LOBBY, TITLE_LOBBY, LOBBY);
        Object m = new Object();
        for (int i = 0; i < 500; i++) tick(m, DUELS_UHC, TITLE_GAME, MATCH_UHC);
        assertTrue(reports.noMarker.isEmpty());
    }

    @Test
    public void theNoMarkerCountIsOfConsecutiveTicks() {
        Object w = new Object();
        List<String> mapAndMode = lines(DATE_UHC, MAP_UHC, MODE_UHC, FOOTER);
        for (int round = 0; round < 5; round++) {
            for (int i = 0; i < 150; i++) tick(w, DUELS_UHC, TITLE_LOBBY, mapAndMode);
            tick(w, DUELS_UHC, TITLE_LOBBY, COUNTDOWN_UHC);
        }
        assertTrue(reports.noMarker.isEmpty());
        for (int i = 0; i < 200; i++) tick(w, DUELS_UHC, TITLE_LOBBY, mapAndMode);
        assertEquals(Collections.singletonList("DUELS_UHC_DUEL [-, Map, Mode, -]"), reports.noMarker);
    }

    @Test
    public void anUnknownLocationModeIsReportedOncePerValueAndReadsAsOverall() {
        GamePlace unknown = new GamePlace("DUELS", "DUELS_SOMETHING_NEW", "Arena", null);
        Object w = new Object();
        for (int i = 0; i < 10; i++) tick(w, unknown, TITLE_LOBBY, COUNTDOWN_UHC);
        assertEquals(DuelsMode.OVERALL, tracker.mode());
        assertEquals(GamePhase.MATCH, tick(w, unknown, TITLE_GAME, MATCH_UHC));
        assertEquals(DuelsMode.OVERALL, tracker.mode());
        Object w2 = new Object();
        tick(w2, unknown, TITLE_LOBBY, COUNTDOWN_UHC);
        assertEquals(Collections.singletonList("DUELS_SOMETHING_NEW"), reports.unknownMode);
        tick(new Object(), new GamePlace("DUELS", "DUELS_OTHER_NEW", null, null), null, NO_LINES);
        assertEquals(Arrays.asList("DUELS_SOMETHING_NEW", "DUELS_OTHER_NEW"), reports.unknownMode);
        // Known modes and the lobby are never reported.
        tick(new Object(), DUELS_UHC, null, NO_LINES);
        tick(new Object(), DUELS_LOBBY, null, NO_LINES);
        assertEquals(2, reports.unknownMode.size());
    }

    /** Code review I1: a location that names an unknown mode overrides a mode an earlier tick read off the sidebar. */
    @Test
    public void anUnknownLocationModeArrivingAfterTheSidebarModeReadsAsOverall() {
        GamePlace unknown = new GamePlace("DUELS", "DUELS_SOMETHING_NEW", null, null);
        Object w = new Object();
        tick(w, GamePlace.NONE, TITLE_GAME, COUNTDOWN_UHC);
        assertEquals("the sidebar label stands while there is no location", DuelsMode.UHC, tracker.mode());
        tick(w, unknown, TITLE_GAME, COUNTDOWN_UHC);
        assertEquals(DuelsMode.OVERALL, tracker.mode());
        assertEquals(GamePhase.MATCH, tick(w, unknown, TITLE_GAME, MATCH_UHC));
        assertEquals(DuelsMode.OVERALL, tracker.mode());
        // A tick with no mode information at all (sidebar rebuild) keeps the explicit answer, not the sidebar's old one.
        tick(w, unknown, null, NO_LINES);
        assertEquals(DuelsMode.OVERALL, tracker.mode());
    }
}

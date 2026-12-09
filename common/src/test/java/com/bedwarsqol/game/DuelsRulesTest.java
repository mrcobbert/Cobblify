package com.bedwarsqol.game;

import com.bedwarsqol.stats.DuelsMode;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * TASK A5, A6, A9: the pure Duels rules, on sidebar lines copied from cycle 1's Duels probe log of 2026-12-07
 * (kept under {@code .ai/research/}) with their formatting codes and stray symbols kept and every player name
 * replaced by a made-up one. The fixtures here are shared with {@link DuelsPhaseTrackerTest}.
 */
public class DuelsRulesTest {

    // ---- fixtures (probe log shapes; names replaced) ----

    static final String TITLE_LOBBY = "§f§lD§6§lU§e§lELS";
    static final String TITLE_GAME = "§e§lDUELS";

    static final List<String> LOBBY = Arrays.asList(
            "§712/07/26  §8L2🍫§84H",
            "  💣",
            "§bDuel other pla👽§byers with:",
            "§e/duel <player>🔮",
            "     🐍",
            "Tokens: §289,6👾§266",
            "       🌠",
            "Overall Winstrea🍭k: §a6",
            "Best Winstreak: ⚽§a31",
            "          🏀",
            "Overall Wins: §a👹§a1,189",
            "Overall Kills: 🎁§a1,266",
            "             🎉",
            "§ewww.hypixel.ne🎂§et");

    static final String DATE_UHC = "§712/07/26  §8m6🔮§82CB";
    static final String MAP_UHC = "Map: §aSpikerock👾§a Bay";
    static final String PLAYERS = "Players: §a2/2🌠";
    static final String STARTING_5 = "Starting in §a5s⚽";
    static final String STARTING_1 = "Starting in §a1s⚽";
    static final String MODE_UHC = "Mode: §aUHC Duel👹";
    static final String VERSION = "Version: §7v1.5.🎁§72";
    static final String FOOTER = "§ewww.hypixel.ne🎂§et";

    static final List<String> COUNTDOWN_UHC = Arrays.asList(
            DATE_UHC, "§0🐍", MAP_UHC, PLAYERS, "§1🍭", STARTING_5, "§2🏀", MODE_UHC, VERSION, "🎉", FOOTER);

    static final List<String> MATCH_UHC = Arrays.asList(
            "§712/07/26  §8m6👽§82CB",
            "  🔮",
            "Time Left: §a07:🐍§a50",
            "    👾",
            "§lOpponent:🌠",
            "⬆ §7Steve §a20🍭§c❤",
            "       ⚽",
            "Mode: §aUHC Duel🏀",
            "Overall Winstrea👹k: §a6",
            "Mode Winstreak: 🎁§a6",
            "           🎉",
            FOOTER);

    static final List<String> COUNTDOWN_CLASSIC = Arrays.asList(
            "§712/07/26  §8m7🔮§88CM", "§0🐍", "Map: §aNorth Pol👾§ae", PLAYERS, "§1🍭", STARTING_5, "§2🏀",
            "Mode: §aClassic 👹§aDuel", VERSION, "🎉", FOOTER);

    static final List<String> MATCH_CLASSIC = Arrays.asList(
            "§712/07/26  §8m7👽§88CM",
            "  🔮",
            "Time Left: §a07:🐍§a50",
            "    👾",
            "§lOpponent:🌠",
            "⬆ §bAlex §a20§c🍭§c❤",
            "       ⚽",
            "Mode: §aClassic 🏀§aDuel",
            "Overall Winstrea👹k: §a0",
            "Mode Winstreak: 🎁§a0",
            "           🎉",
            FOOTER);

    static final GamePlace DUELS_LOBBY = new GamePlace("DUELS", null, null, "duelslobby1");
    static final GamePlace DUELS_UHC = new GamePlace("DUELS", "DUELS_UHC_DUEL", "Spikerock Bay", null);
    static final GamePlace DUELS_CLASSIC = new GamePlace("DUELS", "DUELS_CLASSIC_DUEL", "North Pole", null);
    static final GamePlace BEDWARS_GAME = new GamePlace("BEDWARS", "BEDWARS_EIGHT_TWO", "Lighthouse", null);

    static final List<String> NO_LINES = Collections.emptyList();

    // ---- stripping ----

    @Test
    public void strayHypixelSymbolsAndFormattingAreStrippedEvenMidWord() {
        assertEquals("Overall Winstreak: 6", DuelsRules.clean("Overall Winstrea👹k: §a6"));
        assertEquals("Time Left: 07:50", DuelsRules.clean("Time Left: §a07:🐍§a50"));
        assertEquals("Starting in 5s", DuelsRules.clean(STARTING_5));
        assertEquals("Mode: Classic Duel", DuelsRules.clean("Mode: §aClassic 👹§aDuel"));
        assertEquals("Opponent:", DuelsRules.clean("§lOpponent:🌠"));
        assertEquals("Steve 20", DuelsRules.clean("⬆ §7Steve §a20🍭§c❤"));
        assertEquals("DUELS", DuelsRules.clean(TITLE_LOBBY));
        assertEquals("", DuelsRules.clean("       ⚽"));
        assertEquals("", DuelsRules.clean(null));
    }

    @Test
    public void theLabelIsTheTextBeforeTheFirstColonAndALineWithoutOneGivesNoText() {
        assertEquals("Overall Winstreak", DuelsRules.label("Overall Winstrea👹k: §a6"));
        assertEquals("Time Left", DuelsRules.label("Time Left: §a07:🐍§a50"));
        assertEquals("Opponent", DuelsRules.label("§lOpponent:🌠"));
        assertEquals("-", DuelsRules.label("⬆ §7Steve §a20🍭§c❤"));
        assertEquals("-", DuelsRules.label("  🔮"));
    }

    // ---- presence and world kind ----

    @Test
    public void aDuelsPlaceIsDuelsWhateverTheSidebarSays() {
        assertTrue(DuelsRules.inDuels(DUELS_LOBBY, null));
        assertTrue(DuelsRules.inDuels(DUELS_UHC, "§b§lBED WARS"));
        assertTrue(DuelsRules.inDuels(DUELS_UHC, TITLE_GAME));
    }

    @Test
    public void aKnownPlaceOfAnotherGameIsNotDuelsEvenUnderADuelsTitle() {
        assertFalse(DuelsRules.inDuels(BEDWARS_GAME, TITLE_GAME));
        assertFalse(DuelsRules.inDuels(new GamePlace("SKYWARS", null, null, "skywarslobby1"), TITLE_LOBBY));
    }

    @Test
    public void withNoPlaceTheSidebarTitleDecides() {
        assertTrue(DuelsRules.inDuels(GamePlace.NONE, TITLE_LOBBY));
        assertTrue(DuelsRules.inDuels(GamePlace.NONE, TITLE_GAME));
        assertFalse(DuelsRules.inDuels(GamePlace.NONE, "§b§lBED WARS"));
        assertFalse(DuelsRules.inDuels(GamePlace.NONE, null));
        assertFalse(DuelsRules.inDuels(null, null));
    }

    @Test
    public void aDuelsPlaceWithAModeIsAGameWorldAndWithoutOneALobby() {
        assertTrue(DuelsRules.isGameWorld(DUELS_UHC, NO_LINES));
        assertTrue(DuelsRules.isGameWorld(DUELS_UHC, LOBBY));
        assertFalse(DuelsRules.isGameWorld(DUELS_LOBBY, MATCH_UHC));
        assertFalse(DuelsRules.isGameWorld(DUELS_LOBBY, NO_LINES));
    }

    @Test
    public void withNoPlaceAModeLineOrAMarkerMakesAGameWorld() {
        assertFalse(DuelsRules.isGameWorld(GamePlace.NONE, LOBBY));
        assertFalse(DuelsRules.isGameWorld(GamePlace.NONE, NO_LINES));
        assertFalse(DuelsRules.isGameWorld(GamePlace.NONE, Collections.singletonList(MAP_UHC)));
        assertTrue(DuelsRules.isGameWorld(GamePlace.NONE, Collections.singletonList(MODE_UHC)));
        assertTrue(DuelsRules.isGameWorld(GamePlace.NONE, COUNTDOWN_UHC));
        assertTrue(DuelsRules.isGameWorld(GamePlace.NONE, MATCH_CLASSIC));
        assertTrue(DuelsRules.isGameWorld(GamePlace.NONE, Collections.singletonList(PLAYERS)));
    }

    // ---- markers ----

    @Test
    public void theMatchSidebarCarriesAMatchMarkerAndTheOthersDoNot() {
        assertTrue(DuelsRules.matchMarker(MATCH_UHC));
        assertTrue(DuelsRules.matchMarker(MATCH_CLASSIC));
        assertTrue(DuelsRules.matchMarker(Collections.singletonList("Time Left: §a07:🐍§a50")));
        assertTrue(DuelsRules.matchMarker(Collections.singletonList("§lOpponent:🌠")));
        assertFalse(DuelsRules.matchMarker(COUNTDOWN_UHC));
        assertFalse(DuelsRules.matchMarker(COUNTDOWN_CLASSIC));
        assertFalse(DuelsRules.matchMarker(LOBBY));
        assertFalse(DuelsRules.matchMarker(NO_LINES));
        assertFalse(DuelsRules.matchMarker(null));
        // A marker word inside a line is not a marker: the line must start with it.
        assertFalse(DuelsRules.matchMarker(Collections.singletonList("No Time Left: 0")));
    }

    @Test
    public void theCountdownSidebarCarriesAPreGameMarker() {
        assertTrue(DuelsRules.preGameMarker(COUNTDOWN_UHC));
        assertTrue(DuelsRules.preGameMarker(COUNTDOWN_CLASSIC));
        assertTrue(DuelsRules.preGameMarker(Collections.singletonList(STARTING_1)));
        assertTrue(DuelsRules.preGameMarker(Collections.singletonList(PLAYERS)));
        assertTrue(DuelsRules.preGameMarker(Collections.singletonList("Waiting for players...🎉")));
        assertTrue(DuelsRules.preGameMarker(Collections.singletonList("Players: §a1/4🌠")));
        assertFalse(DuelsRules.preGameMarker(Collections.singletonList("Players: lots")));
        assertFalse(DuelsRules.preGameMarker(MATCH_UHC));
        assertFalse(DuelsRules.preGameMarker(LOBBY));
        assertFalse(DuelsRules.preGameMarker(Arrays.asList(MAP_UHC, MODE_UHC, VERSION)));
        assertFalse(DuelsRules.preGameMarker(null));
    }

    @Test
    public void theSidebarModeValueIsReadWithoutItsSymbols() {
        assertEquals("UHC Duel", DuelsRules.sidebarMode(COUNTDOWN_UHC));
        assertEquals("Classic Duel", DuelsRules.sidebarMode(MATCH_CLASSIC));
        assertNull(DuelsRules.sidebarMode(LOBBY));
        assertNull(DuelsRules.sidebarMode(null));
    }

    // ---- mode ----

    @Test
    public void theLocationModeDecidesTheModeBeingPlayed() {
        assertEquals(DuelsMode.UHC, DuelsRules.mode(DUELS_UHC, NO_LINES));
        assertEquals(DuelsMode.CLASSIC, DuelsRules.mode(DUELS_CLASSIC, NO_LINES));
        // The place wins over a sidebar that names another mode.
        assertEquals(DuelsMode.UHC, DuelsRules.mode(DUELS_UHC, MATCH_CLASSIC));
    }

    @Test
    public void anUnknownLocationModeIsOverallAndIsNotGuessedFromTheSidebar() {
        GamePlace unknown = new GamePlace("DUELS", "DUELS_SOMETHING_NEW", "Arena", null);
        assertEquals(DuelsMode.OVERALL, DuelsRules.mode(unknown, MATCH_UHC));
    }

    @Test
    public void withNoLocationModeTheSidebarModeLabelIsUsed() {
        assertEquals(DuelsMode.UHC, DuelsRules.mode(GamePlace.NONE, COUNTDOWN_UHC));
        assertEquals(DuelsMode.CLASSIC, DuelsRules.mode(GamePlace.NONE, MATCH_CLASSIC));
        assertEquals(DuelsMode.OVERALL, DuelsRules.mode(GamePlace.NONE, LOBBY));
        assertEquals(DuelsMode.OVERALL, DuelsRules.mode(DUELS_LOBBY, LOBBY));
        assertEquals(DuelsMode.OVERALL, DuelsRules.mode(null, null));
    }

    // ---- player entries (A9) ----

    static final UUID V4 = UUID.fromString("0f8e2c3a-1b4d-4e6f-8a9b-0c1d2e3f4a5b");
    static final UUID V2 = UUID.fromString("0f8e2c3a-1b4d-2e6f-8a9b-0c1d2e3f4a5b");

    @Test
    public void aRealPlayerHasANameOfOneToSixteenNameCharactersAndANonVersionTwoUuid() {
        assertEquals(4, V4.version());
        assertEquals(2, V2.version());
        assertTrue(DuelsRules.isPlayerEntry("Steve", V4));
        assertTrue(DuelsRules.isPlayerEntry("a", V4));
        assertTrue(DuelsRules.isPlayerEntry("Alex_1234567890a", V4)); // 16
        assertTrue(DuelsRules.isPlayerEntry("Steve", UUID.fromString("0f8e2c3a-1b4d-3e6f-8a9b-0c1d2e3f4a5b")));
    }

    @Test
    public void npcsPlaceholdersAndBadNamesAreNotPlayers() {
        assertFalse("NPC: version-2 uuid", DuelsRules.isPlayerEntry("Steve", V2));
        assertFalse("countdown placeholder", DuelsRules.isPlayerEntry("§kAbCdEf", V2));
        assertFalse("countdown placeholder name alone", DuelsRules.isPlayerEntry("§kAbCdEf", V4));
        assertFalse("17 characters", DuelsRules.isPlayerEntry("Alex_1234567890ab", V4));
        assertFalse("hyphen", DuelsRules.isPlayerEntry("bad-name", V4));
        assertFalse("space", DuelsRules.isPlayerEntry("Steve Alex", V4));
        assertFalse("empty", DuelsRules.isPlayerEntry("", V4));
        assertFalse("null name", DuelsRules.isPlayerEntry(null, V4));
        assertFalse("no uuid", DuelsRules.isPlayerEntry("Steve", null));
    }

    @Test
    public void theNameRuleAloneJudgesANameWithNoEntry() {
        assertTrue(DuelsRules.isPlayerName("Steve"));
        assertFalse(DuelsRules.isPlayerName("bad-name"));
        assertFalse(DuelsRules.isPlayerName("Alex_1234567890ab"));
        assertFalse(DuelsRules.isPlayerName(null));
    }
}

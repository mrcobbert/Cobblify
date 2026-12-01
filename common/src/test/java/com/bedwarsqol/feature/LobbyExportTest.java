package com.bedwarsqol.feature;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** Pins launcher queue/game titles against Hypixel sidebar and detector labels. */
public class LobbyExportTest {

    @Before
    public void resetTransientState() {
        LobbyExport.resetEligibilityStateForTest();
    }

    @Test
    public void mapsDemoTitles() {
        assertEquals("Solos", LobbyExport.dashboardModeLabel("Solo"));
        assertEquals("Solos", LobbyExport.dashboardModeLabel("solo"));
        assertEquals("Solos", LobbyExport.dashboardModeLabel("Solos"));
        assertEquals("Doubles", LobbyExport.dashboardModeLabel("Doubles"));
        assertEquals("3v3v3v3", LobbyExport.dashboardModeLabel("3v3v3v3"));
        assertEquals("4v4v4v4", LobbyExport.dashboardModeLabel("4v4v4v4"));
        assertEquals("4v4", LobbyExport.dashboardModeLabel("4v4"));
    }

    @Test
    public void stripsDecorativeScoreboardSuffixesFromKnownModes() {
        assertEquals("Doubles", LobbyExport.dashboardModeLabel("Doubles 😈"));
        assertEquals("Doubles", LobbyExport.dashboardModeLabel("doubles ☠"));
        assertEquals("Solos", LobbyExport.dashboardModeLabel("Solo ⚔️"));
        assertEquals("4v4v4v4", LobbyExport.dashboardModeLabel("4v4v4v4 ✦"));
        assertNull(LobbyExport.dashboardModeLabel("Overall 😈"));
    }

    @Test
    public void passesThroughUnmappedSidebarModes() {
        assertEquals("Castle", LobbyExport.dashboardModeLabel("Castle"));
        assertEquals("Rush", LobbyExport.dashboardModeLabel(" Rush "));
        assertEquals("Doubles Rush", LobbyExport.dashboardModeLabel("Doubles Rush"));
    }

    @Test
    public void blanksAreNotAMode() {
        assertNull(LobbyExport.dashboardModeLabel(null));
        assertNull(LobbyExport.dashboardModeLabel(""));
        assertNull(LobbyExport.dashboardModeLabel("  "));
        assertNull(LobbyExport.dashboardModeLabel("Overall"));
    }

    @Test
    public void supportedAllowlistIncludesFourVFourAndDecoratedSolo() {
        assertTrue(LobbyExport.isSupportedDashboardMode("Solo"));
        assertTrue(LobbyExport.isSupportedDashboardMode("Solo ⚔️"));
        assertTrue(LobbyExport.isSupportedDashboardMode("Doubles"));
        assertTrue(LobbyExport.isSupportedDashboardMode("3v3v3v3"));
        assertTrue(LobbyExport.isSupportedDashboardMode("4v4v4v4"));
        assertTrue(LobbyExport.isSupportedDashboardMode("4v4"));
        assertFalse(LobbyExport.isSupportedDashboardMode("Castle"));
        assertFalse(LobbyExport.isSupportedDashboardMode("Rush"));
        assertFalse(LobbyExport.isSupportedDashboardMode("Doubles Rush"));
        assertFalse(LobbyExport.isSupportedDashboardMode("Overall"));
        assertFalse(LobbyExport.isSupportedDashboardMode(null));
    }

    @Test
    public void skywarsShapedInputsAreNotTheBedwarsHub() {
        LobbyExport.EvalResult r = LobbyExport.evaluate(true, false, false, false, null, "Solos");
        assertEquals("LOBBY", r.context);
        assertFalse(r.eligible);
        assertFalse(r.scanFullRoster);
        assertFalse(r.autoFetch);
        assertFalse(r.readQueuePartyFromTab);
    }

    @Test
    public void sidebarRebuildGapKeepsHubEligible() {
        long t0 = 10000L;
        // Hypixel removes and re-adds the slot-1 objective when it updates the sidebar; a capture
        // inside that gap sees no objective at all and must not flip the hub to "Not Available".
        boolean held = LobbyExport.hubSidebarIsBedwars(false, false, t0, t0 + 400L);
        assertTrue(held);
        LobbyExport.EvalResult r = LobbyExport.evaluate(true, held, false, false, null, null, t0 + 400L);
        assertEquals("LOBBY", r.context);
        assertTrue(r.eligible);
    }

    @Test
    public void gapLongerThanGraceDropsHub() {
        long t0 = 10000L;
        assertFalse(LobbyExport.hubSidebarIsBedwars(false, false, t0, t0 + 2500L));
    }

    @Test
    public void presentNonBedwarsTitleIsImmediatelyIneligible() {
        long t0 = 10000L;
        // SkyWars hub: the objective is there and says something else. No grace, even right after
        // a BedWars title was seen.
        assertFalse(LobbyExport.hubSidebarIsBedwars(true, false, t0, t0 + 10L));
    }

    @Test
    public void presentBedwarsTitleIsEligible() {
        assertTrue(LobbyExport.hubSidebarIsBedwars(true, true, 0L, 10000L));
    }

    @Test
    public void clearedGraceIsIneligible() {
        // clearBedwarsGrace() on world change zeroes the timestamp; a missing objective on the new
        // world must not inherit the old hub's verdict.
        assertFalse(LobbyExport.hubSidebarIsBedwars(false, false, 0L, 10000L));
        assertFalse(LobbyExport.hubSidebarIsBedwars(false, false, 0L, 500L));
    }

    @Test
    public void bedwarsHubIsEligibleWithoutAModeButNeverAutoFetches() {
        LobbyExport.EvalResult r = LobbyExport.evaluate(true, true, false, false, null, null);
        assertEquals("LOBBY", r.context);
        assertTrue(r.eligible);
        assertTrue(r.scanFullRoster);
        // The lobby tab is the whole lobby population; listing it must not enqueue a scrape per row.
        assertFalse(r.autoFetch);
        assertNull(r.modeToRetain);
    }

    @Test
    public void offHypixelIsMenuEvenWithGameFlags() {
        LobbyExport.EvalResult r = LobbyExport.evaluate(false, true, true, true, "Solo", "Solos");
        assertEquals("MENU", r.context);
        assertFalse(r.eligible);
        assertFalse(r.scanFullRoster);
        assertFalse(r.autoFetch);
        assertNull(r.modeToRetain);
    }

    @Test
    public void castleSidebarClearsRetainedSolos() {
        LobbyExport.EvalResult r = LobbyExport.evaluate(true, true, true, false, "Castle", "Solos");
        assertEquals("QUEUE", r.context);
        assertFalse(r.eligible);
        assertFalse(r.autoFetch);
        assertTrue(r.readQueuePartyFromTab);
        assertNull(r.modeToRetain);
    }

    @Test
    public void absentModeLineKeepsRetainedSolos() {
        LobbyExport.EvalResult r = LobbyExport.evaluate(true, true, false, true, null, "Solos");
        assertEquals("GAME", r.context);
        assertTrue(r.eligible);
        assertEquals("Solos", r.modeToRetain);
        assertTrue(r.scanFullRoster);
        assertTrue(r.autoFetch);
    }

    @Test
    public void absentModeLineWithoutRetainIsIneligible() {
        LobbyExport.EvalResult r = LobbyExport.evaluate(true, true, false, true, null, null);
        assertEquals("GAME", r.context);
        assertFalse(r.eligible);
        assertNull(r.modeToRetain);
        assertFalse(r.autoFetch);
    }

    @Test
    public void ineligibleQueueCopiesTabPartyWithoutFetching() {
        LobbyExport.EvalResult r = LobbyExport.evaluate(true, true, true, false, "Castle", "Solos");
        RecordingSink sink = new RecordingSink();
        LobbyExport.Lobby lobby = new LobbyExport.Lobby();
        lobby.inHypixel = true;
        List<LobbyExport.TabRow> tab = Arrays.asList(
                new LobbyExport.TabRow("Alice"), new LobbyExport.TabRow("Bob"));
        LobbyExport.applySnapshot(lobby, r, Arrays.asList("StaleParty"), tab,
                Arrays.asList("ShouldNotAppear"), null, sink);
        assertFalse(lobby.dashboardEligible);
        assertEquals("QUEUE", lobby.context);
        assertNull(lobby.mode);
        assertEquals(2, lobby.yourParty.size());
        assertEquals("Alice", lobby.yourParty.get(0).name);
        assertEquals("Bob", lobby.yourParty.get(1).name);
        assertTrue(lobby.players.isEmpty());
        assertTrue(sink.names.isEmpty());
    }

    @Test
    public void eligibleLobbyListsTabWithoutFetchingAndIgnoresQueueTypers() {
        LobbyExport.EvalResult r = LobbyExport.evaluate(true, true, false, false, null, null);
        RecordingSink sink = new RecordingSink();
        LobbyExport.Lobby lobby = new LobbyExport.Lobby();
        List<LobbyExport.TabRow> tab = Arrays.asList(new LobbyExport.TabRow("Steve"));
        LobbyExport.applySnapshot(lobby, r, Arrays.asList("PartyPal"), tab,
                Arrays.asList("Typer"), null, sink);
        assertTrue(lobby.dashboardEligible);
        assertEquals(1, lobby.yourParty.size());
        assertEquals("PartyPal", lobby.yourParty.get(0).name);
        assertEquals(1, lobby.players.size());
        assertEquals("Steve", lobby.players.get(0).name);
        assertTrue(sink.names.isEmpty());
    }

    @Test
    public void supportedQueueStillAutoFetchesItsPartyTab() {
        LobbyExport.EvalResult r = LobbyExport.evaluate(true, true, true, false, "Solo", null);
        assertEquals("QUEUE", r.context);
        assertTrue(r.eligible);
        assertTrue(r.readQueuePartyFromTab);
        assertTrue(r.autoFetch);
    }

    @Test
    public void bedwarsHubAfterAQueueIsEligibleImmediately() {
        LobbyExport.evaluate(true, true, true, false, "Solo", null, 1000L);
        LobbyExport.EvalResult hub = LobbyExport.evaluate(true, true, false, false, null, "Solos", 1100L);
        assertEquals("LOBBY", hub.context);
        assertTrue(hub.eligible);
        assertFalse(hub.autoFetch);
        assertEquals("Solos", hub.modeToRetain);
    }

    @Test
    public void soloRetainSurvivesModeLineGapIntoTheGame() {
        LobbyExport.EvalResult queue = LobbyExport.evaluate(true, true, true, false, "Solo", null, 1000L);
        assertEquals("Solos", queue.modeToRetain);
        LobbyExport.EvalResult gap = LobbyExport.evaluate(true, true, false, false, null, "Solos", 1100L);
        assertTrue(gap.eligible);
        assertEquals("Solos", gap.modeToRetain);
        LobbyExport.EvalResult game = LobbyExport.evaluate(true, true, false, true, null, "Solos", 1200L);
        assertTrue(game.eligible);
        assertEquals("GAME", game.context);
        assertEquals("Solos", game.modeToRetain);
    }

    @Test
    public void queueTabPartySurvivesIntoUnsupportedGame() {
        LobbyExport.EvalResult queue = LobbyExport.evaluate(true, true, true, false, "Castle", null, 1000L);
        LobbyExport.applySnapshot(new LobbyExport.Lobby(), queue, Collections.<String>emptyList(),
                Arrays.asList(new LobbyExport.TabRow("Alice"), new LobbyExport.TabRow("Bob")),
                null, null, new RecordingSink());
        LobbyExport.EvalResult game = LobbyExport.evaluate(true, true, false, true, null, null, 1500L);
        assertFalse(game.eligible);
        RecordingSink sink = new RecordingSink();
        LobbyExport.Lobby lobby = new LobbyExport.Lobby();
        LobbyExport.applySnapshot(lobby, game, Collections.<String>emptyList(),
                Collections.<LobbyExport.TabRow>emptyList(), null, null, sink);
        assertEquals(2, lobby.yourParty.size());
        assertEquals("Alice", lobby.yourParty.get(0).name);
        assertEquals("Bob", lobby.yourParty.get(1).name);
        assertTrue(lobby.players.isEmpty());
        assertTrue(sink.names.isEmpty());
    }

    @Test
    public void queueTabPartySurvivesIntoUnsupportedLobby() {
        LobbyExport.EvalResult queue = LobbyExport.evaluate(true, true, true, false, "Castle", null, 1000L);
        LobbyExport.applySnapshot(new LobbyExport.Lobby(), queue, Collections.<String>emptyList(),
                Arrays.asList(new LobbyExport.TabRow("Alice"), new LobbyExport.TabRow("Bob")),
                null, null, new RecordingSink());
        LobbyExport.EvalResult skywars = LobbyExport.evaluate(true, false, false, false, null, null, 4000L);
        assertEquals("LOBBY", skywars.context);
        assertFalse(skywars.eligible);
        RecordingSink sink = new RecordingSink();
        LobbyExport.Lobby lobby = new LobbyExport.Lobby();
        LobbyExport.applySnapshot(lobby, skywars, Collections.<String>emptyList(),
                Collections.<LobbyExport.TabRow>emptyList(), null, null, sink);
        assertEquals(2, lobby.yourParty.size());
        assertEquals("Alice", lobby.yourParty.get(0).name);
        assertEquals("Bob", lobby.yourParty.get(1).name);
        assertTrue(lobby.players.isEmpty());
        assertTrue(sink.names.isEmpty());
    }

    @Test
    public void doublesRushQueueBlocksTeamShapeFallback() {
        LobbyExport.evaluate(true, true, true, false, "Doubles Rush", null, 1000L);
        assertTrue(LobbyExport.sawUnsupportedMode());
        LobbyExport.EvalResult game = LobbyExport.evaluate(true, true, false, true, null, null, 1500L);
        assertFalse(game.eligible);
        assertTrue(LobbyExport.sawUnsupportedMode());
        LobbyExport.EvalResult hubGap = LobbyExport.evaluate(true, true, false, false, null, null, 1600L);
        assertTrue(hubGap.eligible);
        assertTrue(LobbyExport.sawUnsupportedMode());
        LobbyExport.evaluate(true, true, false, false, null, null, 4000L);
        assertFalse(LobbyExport.sawUnsupportedMode());
    }

    /** A6: the roster's presence rides each game row onto the player and into the JSON. */
    @Test
    public void gameRowsCarryPresenceIntoPlayersAndTeams() {
        LobbyExport.EvalResult game = LobbyExport.evaluate(true, true, false, true, "Solo", null, 1000L);
        assertTrue(game.scanFullRoster);
        LobbyExport.Lobby lobby = new LobbyExport.Lobby();
        LobbyExport.applySnapshot(lobby, game, Collections.<String>emptyList(),
                Arrays.asList(new LobbyExport.TabRow("Alice", "Red"),
                        new LobbyExport.TabRow("Bob", "Blue", GameRoster.ELIMINATED),
                        new LobbyExport.TabRow("Carol", "Blue", null)),
                null, null, new RecordingSink());
        assertEquals(3, lobby.players.size());
        assertEquals(GameRoster.ACTIVE, lobby.players.get(0).presence);
        assertEquals(GameRoster.ELIMINATED, lobby.players.get(1).presence);
        assertEquals(GameRoster.ACTIVE, lobby.players.get(2).presence); // null row presence → ACTIVE
        assertEquals(2, lobby.teams.size());
        assertEquals("Blue", lobby.teams.get(1).name);
        assertEquals(GameRoster.ELIMINATED, lobby.teams.get(1).players.get(0).presence);
        assertSame(lobby.players.get(1), lobby.teams.get(1).players.get(0));
    }

    @Test
    public void playerJsonCarriesPresence() {
        LobbyExport.Player p = new LobbyExport.Player("Alice");
        com.google.gson.JsonObject tree = new com.google.gson.Gson().toJsonTree(p).getAsJsonObject();
        assertEquals("ACTIVE", tree.get("presence").getAsString());
        p.presence = GameRoster.MISSING;
        tree = new com.google.gson.Gson().toJsonTree(p).getAsJsonObject();
        assertEquals("MISSING", tree.get("presence").getAsString());
    }

    // ----- A4: the Mod API party roster through the leading-list overload (no RosterSource installed) -----

    private static final java.util.UUID SELF_ID = new java.util.UUID(1, 1);
    private static final java.util.UUID LEAD_ID = new java.util.UUID(2, 2);
    private static final java.util.UUID MOD_ID = new java.util.UUID(3, 3);
    private static final java.util.UUID PAL_ID = new java.util.UUID(4, 4);

    /** A fresh roster as Hypixel sends it (reply order is not role order), named like the adapter names it. */
    private static PartyRoster freshRoster(boolean inParty) {
        PartyNames names = new PartyNames();
        names.setSelf(SELF_ID, "Me");
        java.util.Map<java.util.UUID, String> tab = new java.util.HashMap<java.util.UUID, String>();
        tab.put(LEAD_ID, "Lead");
        tab.put(MOD_ID, "Moddy");
        tab.put(PAL_ID, "Pal");
        names.rememberTab(tab);
        PartyRoster roster = new PartyRoster(names);
        List<HypixelPartyCodec.Member> members = Arrays.asList(
                new HypixelPartyCodec.Member(PAL_ID, HypixelPartyCodec.Role.MEMBER),
                new HypixelPartyCodec.Member(SELF_ID, HypixelPartyCodec.Role.MEMBER),
                new HypixelPartyCodec.Member(MOD_ID, HypixelPartyCodec.Role.MOD),
                new HypixelPartyCodec.Member(LEAD_ID, HypixelPartyCodec.Role.LEADER));
        roster.onReply(HypixelPartyCodec.Reply.ok(inParty, members), 0L);
        return roster;
    }

    private static List<String> names(List<LobbyExport.Player> players) {
        List<String> out = new ArrayList<String>(players.size());
        for (int i = 0; i < players.size(); i++) out.add(players.get(i).name);
        return out;
    }

    private static List<LobbyExport.TabRow> tab(String... names) {
        List<LobbyExport.TabRow> rows = new ArrayList<LobbyExport.TabRow>();
        for (String n : names) rows.add(new LobbyExport.TabRow(n));
        return rows;
    }

    @Test
    public void rosterNamesAreYourPartyInLobbyQueueAndGame() {
        PartyRoster roster = freshRoster(true);
        LobbyExport.EvalResult lobbyCtx = LobbyExport.evaluate(true, true, false, false, null, null, 1000L);
        LobbyExport.EvalResult queueCtx = LobbyExport.evaluate(true, true, true, false, "Solo", null, 2000L);
        LobbyExport.EvalResult gameCtx = LobbyExport.evaluate(true, true, false, true, "Solo", null, 3000L);
        LobbyExport.EvalResult[] contexts = {lobbyCtx, queueCtx, gameCtx};
        String[] expectedContext = {"LOBBY", "QUEUE", "GAME"};
        for (int i = 0; i < contexts.length; i++) {
            LobbyExport.EvalResult r = contexts[i];
            assertEquals(expectedContext[i], r.context);
            List<String> party = roster.overlayNames("Me", true, r.context, 1L);
            LobbyExport.Lobby lobby = new LobbyExport.Lobby();
            LobbyExport.applySnapshot(party, lobby, r, Arrays.asList("StalePlPal"),
                    tab("Alice", "Bob"), null, null, new RecordingSink());
            // Leader, mods, members; neither the queue tab nor the /pl list is mixed in.
            assertEquals(r.context, Arrays.asList("Lead", "Moddy", "Pal", "Me"), names(lobby.yourParty));
        }
    }

    @Test
    public void rosterNotInAPartyIsJustSelf() {
        PartyRoster roster = freshRoster(false);
        LobbyExport.EvalResult r = LobbyExport.evaluate(true, true, true, false, "Solo", null, 1000L);
        LobbyExport.Lobby lobby = new LobbyExport.Lobby();
        LobbyExport.applySnapshot(roster.overlayNames("Me", true, r.context, 1L), lobby, r,
                Arrays.asList("StalePlPal"), tab("Alice", "Bob"), null, null, new RecordingSink());
        assertEquals(Collections.singletonList("Me"), names(lobby.yourParty));
    }

    @Test
    public void rosterNullNamesAreSkipped() {
        LobbyExport.EvalResult r = LobbyExport.evaluate(true, true, false, false, null, null, 1000L);
        LobbyExport.Lobby lobby = new LobbyExport.Lobby();
        LobbyExport.applySnapshot(Arrays.asList("Lead", null, "Me"), lobby, r,
                Collections.<String>emptyList(), tab("Steve"), null, null, new RecordingSink());
        assertEquals(Arrays.asList("Lead", "Me"), names(lobby.yourParty));
    }

    /** B1: the roster swaps only yourParty's source; the queue tab is still fetched exactly as before. */
    @Test
    public void rosterInQueueMakesTheSameFetchesAsTheNullPath() {
        List<LobbyExport.TabRow> rows = tab("Alice", "Bob", "Carol");
        List<String> typers = Arrays.asList("Typer");

        LobbyExport.EvalResult r = LobbyExport.evaluate(true, true, true, false, "Solo", null, 1000L);
        assertTrue(r.autoFetch);
        RecordingSink without = new RecordingSink();
        LobbyExport.Lobby before = new LobbyExport.Lobby();
        LobbyExport.applySnapshot(null, before, r, Collections.<String>emptyList(), rows, typers, null, without);

        LobbyExport.resetEligibilityStateForTest();
        r = LobbyExport.evaluate(true, true, true, false, "Solo", null, 1000L);
        RecordingSink with = new RecordingSink();
        LobbyExport.Lobby after = new LobbyExport.Lobby();
        LobbyExport.applySnapshot(Arrays.asList("Lead", "Me"), after, r, Collections.<String>emptyList(),
                rows, typers, null, with);

        assertEquals(Arrays.asList("Alice", "Bob", "Carol"), without.names);
        assertEquals(without.names, with.names);
        assertEquals(names(before.players), names(after.players));
        assertEquals(Arrays.asList("Alice", "Bob", "Carol"), names(before.yourParty));
        assertEquals(Arrays.asList("Lead", "Me"), names(after.yourParty));
    }

    /**
     * I2 / round 2 O4: the retained queue party still comes from the queue tab while a roster is shown,
     * so when the roster goes stale in the game the fallback shows that game's queue party.
     */
    @Test
    public void staleRosterInGameFallsBackToThatGamesQueueTabParty() {
        List<String> roster = Arrays.asList("Lead", "Me"); // differs from the queue tab on purpose
        LobbyExport.EvalResult queue = LobbyExport.evaluate(true, true, true, false, "Castle", null, 1000L);
        LobbyExport.applySnapshot(roster, new LobbyExport.Lobby(), queue, Collections.<String>emptyList(),
                tab("Alice", "Bob"), null, null, new RecordingSink());

        LobbyExport.EvalResult game = LobbyExport.evaluate(true, true, false, true, null, null, 1500L);
        LobbyExport.Lobby fresh = new LobbyExport.Lobby();
        LobbyExport.applySnapshot(roster, fresh, game, Collections.<String>emptyList(),
                Collections.<LobbyExport.TabRow>emptyList(), null, null, new RecordingSink());
        assertEquals(roster, names(fresh.yourParty)); // the GAME fallback is skipped while the roster is fresh

        LobbyExport.Lobby stale = new LobbyExport.Lobby();
        LobbyExport.applySnapshot(null, stale, game, Collections.<String>emptyList(),
                Collections.<LobbyExport.TabRow>emptyList(), null, null, new RecordingSink());
        assertEquals(Arrays.asList("Alice", "Bob"), names(stale.yourParty));
    }

    /** The LOBBY clear of the retained queue party still runs while a roster is shown. */
    @Test
    public void rosterInLobbyStillClearsTheRetainedQueueParty() {
        List<String> roster = Arrays.asList("Lead", "Me");
        LobbyExport.EvalResult queue = LobbyExport.evaluate(true, true, true, false, "Solo", null, 1000L);
        LobbyExport.applySnapshot(roster, new LobbyExport.Lobby(), queue, Collections.<String>emptyList(),
                tab("Alice", "Bob"), null, null, new RecordingSink());
        LobbyExport.EvalResult hub = LobbyExport.evaluate(true, true, false, false, null, null, 5000L);
        assertTrue(hub.eligible);
        LobbyExport.applySnapshot(roster, new LobbyExport.Lobby(), hub, Collections.<String>emptyList(),
                tab("Steve"), null, null, new RecordingSink());

        LobbyExport.EvalResult game = LobbyExport.evaluate(true, true, false, true, null, null, 9000L);
        LobbyExport.Lobby stale = new LobbyExport.Lobby();
        LobbyExport.applySnapshot(null, stale, game, Collections.<String>emptyList(),
                Collections.<LobbyExport.TabRow>emptyList(), null, null, new RecordingSink());
        assertTrue(stale.yourParty.isEmpty());
    }

    /**
     * Code review round 1, O5: the 7-arg overload (the one the runtime calls) asks the installed
     * {@link LobbyExport.RosterSource}, passing the lobby's self, its on-Hypixel flag and the context.
     */
    @Test
    public void sevenArgOverloadConsultsTheInstalledRosterSource() {
        final List<String> asked = new ArrayList<String>();
        LobbyExport.setRosterSource(new LobbyExport.RosterSource() {
            public List<String> overlayNames(String self, boolean onHypixel, String context) {
                asked.add(self + "|" + onHypixel + "|" + context);
                return Arrays.asList("Lead", "Me");
            }
        });
        try {
            LobbyExport.EvalResult r = LobbyExport.evaluate(true, true, true, false, "Solo", null, 1000L);
            LobbyExport.Lobby lobby = new LobbyExport.Lobby();
            lobby.self = "Me";
            lobby.inHypixel = true;
            RecordingSink sink = new RecordingSink();
            LobbyExport.applySnapshot(lobby, r, Arrays.asList("StalePlPal"), tab("Alice", "Bob"), null, null, sink);
            assertEquals(Collections.singletonList("Me|true|QUEUE"), asked);
            assertEquals(Arrays.asList("Lead", "Me"), names(lobby.yourParty));
            assertEquals(Arrays.asList("Alice", "Bob"), sink.names); // the queue tab still fetches

            LobbyExport.setRosterSource(null);                       // back to the default: no roster
            LobbyExport.resetEligibilityStateForTest();
            r = LobbyExport.evaluate(true, true, true, false, "Solo", null, 1000L);
            LobbyExport.Lobby without = new LobbyExport.Lobby();
            without.self = "Me";
            without.inHypixel = true;
            LobbyExport.applySnapshot(without, r, Collections.<String>emptyList(), tab("Alice", "Bob"),
                    null, null, new RecordingSink());
            assertEquals(Arrays.asList("Alice", "Bob"), names(without.yourParty));
            assertEquals(1, asked.size());
        } finally {
            LobbyExport.setRosterSource(null);
        }
    }

    /** One fixture step: an evaluation and the inputs applied with it. */
    private static final class Step {
        final LobbyExport.EvalResult r;
        final List<String> chatParty;
        final List<LobbyExport.TabRow> tab;
        final List<String> extra;

        Step(LobbyExport.EvalResult r, List<String> chatParty, List<LobbyExport.TabRow> tab, List<String> extra) {
            this.r = r;
            this.chatParty = chatParty;
            this.tab = tab;
            this.extra = extra;
        }
    }

    private static List<String> replay(List<Step> steps, boolean viaNewOverload) {
        LobbyExport.resetEligibilityStateForTest();
        com.google.gson.Gson gson = new com.google.gson.GsonBuilder().serializeNulls().create();
        List<String> out = new ArrayList<String>();
        for (Step s : steps) {
            LobbyExport.Lobby lobby = new LobbyExport.Lobby();
            lobby.inHypixel = true;
            lobby.self = "Me";
            RecordingSink sink = new RecordingSink();
            if (viaNewOverload) {
                LobbyExport.applySnapshot(null, lobby, s.r, s.chatParty, s.tab, s.extra, null, sink);
            } else {
                LobbyExport.applySnapshot(lobby, s.r, s.chatParty, s.tab, s.extra, null, sink);
            }
            out.add(gson.toJson(lobby) + " fetched=" + sink.names);
        }
        return out;
    }

    /** A null roster is today's code: the old overload and the new one agree on the existing fixtures. */
    @Test
    public void nullRosterMatchesTheOldOverloadOnExistingFixtures() {
        List<Step> steps = new ArrayList<Step>();
        steps.add(new Step(LobbyExport.evaluate(true, true, true, false, "Castle", "Solos", 1000L),
                Arrays.asList("StaleParty"), tab("Alice", "Bob"), Arrays.asList("ShouldNotAppear")));
        steps.add(new Step(LobbyExport.evaluate(true, true, false, true, null, null, 1500L),
                Collections.<String>emptyList(), Collections.<LobbyExport.TabRow>emptyList(), null));
        steps.add(new Step(LobbyExport.evaluate(true, false, false, false, null, null, 4000L),
                Collections.<String>emptyList(), Collections.<LobbyExport.TabRow>emptyList(), null));
        steps.add(new Step(LobbyExport.evaluate(true, true, false, false, null, null, 8000L),
                Arrays.asList("PartyPal"), tab("Steve"), Arrays.asList("Typer")));
        steps.add(new Step(LobbyExport.evaluate(true, true, true, false, "Solo", null, 9000L),
                Collections.<String>emptyList(), tab("Alice", "Bob"), Arrays.asList("Typer")));
        steps.add(new Step(LobbyExport.evaluate(true, true, false, true, "Solo", null, 9500L),
                Collections.<String>emptyList(), Arrays.asList(new LobbyExport.TabRow("Alice", "Red"),
                        new LobbyExport.TabRow("Bob", "Blue", GameRoster.ELIMINATED)), null));
        steps.add(new Step(LobbyExport.evaluate(false, true, true, true, "Solo", "Solos", 12000L),
                Arrays.asList("PartyPal"), tab("Alice"), null));

        List<String> old = replay(steps, false);
        List<String> viaNull = replay(steps, true);
        assertEquals(old, viaNull);
        // The fixtures exercise the paths that matter: queue tab, /pl list, GAME fallback, MENU.
        assertTrue(old.get(1).contains("\"name\":\"Alice\""));
        assertTrue(old.get(3).contains("\"name\":\"PartyPal\""));
    }

    private static final class RecordingSink implements LobbyExport.FetchSink {
        final List<String> names = new ArrayList<String>();

        public void fetch(LobbyExport.TabRow row) {
            names.add(row.name);
        }
    }
}

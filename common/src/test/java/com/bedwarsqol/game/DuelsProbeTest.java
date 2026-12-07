package com.bedwarsqol.game;

import com.bedwarsqol.feature.HypixelLocationCodec;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * TASK A8: the Duels diagnostic trail writes only while the place or the sidebar says Duels, at most
 * {@value DuelsProbe#LINES_PER_WORLD} lines per world, and its lines carry the location fields, the sidebar, the tab
 * entries with their UUID version and the early chat lines, in the formats pinned here.
 */
public class DuelsProbeTest {

    private static final GamePlace DUELS = new GamePlace("DUELS", "DUELS_UHC_DUEL", "Arena", null);
    private static final GamePlace DUELS_LOBBY = new GamePlace("DUELS", null, null, "duelslobby1");
    private static final GamePlace BEDWARS = new GamePlace("BEDWARS", "BEDWARS_EIGHT_TWO", "Lighthouse", null);
    private static final String DUELS_TITLE = "§e§lDUELS";
    private static final String BEDWARS_TITLE = "§e§lBED WARS";

    private final List<String> lines = new ArrayList<String>();
    private final DuelsProbe probe = new DuelsProbe(new DuelsProbe.Sink() {
        @Override
        public void line(String line) {
            lines.add(line);
        }
    });

    private static HypixelLocationCodec.Location duelsLoc() {
        return new HypixelLocationCodec.Location("mini104B", "DUELS", null, "DUELS_UHC_DUEL", "Ancient \"Ruins\"");
    }

    private static HypixelLocationCodec.Location bedwarsLoc() {
        return new HypixelLocationCodec.Location("mini12C", "BEDWARS", null, "BEDWARS_EIGHT_TWO", "Lighthouse");
    }

    private static List<DuelsProbe.TabEntry> twoPlayers() {
        return Arrays.asList(
                new DuelsProbe.TabEntry("Steve", UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5"),
                        null, "§c", ""),
                new DuelsProbe.TabEntry("Alex", UUID.fromString("1c9a2d3e-4f50-1a2b-8c3d-4e5f60718293"),
                        "§a[VIP] Alex", null, null));
    }

    // ------------------------------------------------------------------ gate

    @Test
    public void theGateNeedsThePlaceOrTheSidebarToSayDuels() {
        assertFalse(DuelsProbe.active(GamePlace.NONE, null));
        assertFalse(DuelsProbe.active(BEDWARS, BEDWARS_TITLE));
        assertFalse(DuelsProbe.active(GamePlace.NONE, "§eSKYWARS"));
        assertTrue("place alone", DuelsProbe.active(DUELS, null));
        assertTrue("lobby place alone", DuelsProbe.active(DUELS_LOBBY, BEDWARS_TITLE));
        assertTrue("other casing of the server type",
                DuelsProbe.active(new GamePlace("Duels", null, null, null), null));
        assertTrue("sidebar alone", DuelsProbe.active(GamePlace.NONE, DUELS_TITLE));
        assertTrue("sidebar, any case, codes stripped", DuelsProbe.active(BEDWARS, "§6§lUHC dU§rELS"));
        assertFalse("spaced-out letters are not DUELS",
                DuelsProbe.active(GamePlace.NONE, "DU EL S"));
    }

    @Test
    public void inactiveWritesNothing() {
        Object world = new Object();
        probe.onLocation(world, 100, bedwarsLoc(), BEDWARS_TITLE);
        assertNull(probe.dueDump(world, 0));
        String due = probe.dueDump(world, 1100);
        assertEquals("1s", due);
        probe.dump(world, 1100, due, BEDWARS, BEDWARS_TITLE, Arrays.asList("§fMap: Lighthouse"), twoPlayers());
        probe.onChat(world, 2000, BEDWARS, BEDWARS_TITLE, "§aWINNER! Steve has joined the Duel (2/2)!");
        probe.onChat(world, 30000, GamePlace.NONE, null, "VICTORY Opponent Duel has joined");
        assertEquals(Collections.<String>emptyList(), lines);
    }

    @Test
    public void eitherSignalTurnsItOn() {
        Object world = new Object();
        probe.onChat(world, 0, DUELS, null, "a");
        probe.onChat(world, 10, GamePlace.NONE, DUELS_TITLE, "b");
        probe.onLocation(world, 20, duelsLoc(), null);
        probe.onLocation(world, 30, bedwarsLoc(), DUELS_TITLE);
        assertEquals(4, lines.size());
    }

    @Test
    public void chatInANewWorldBeforeItsTickIsNotLoggedOnTheOldWorldsPlace() {
        // Code review I1, as the watch composes it: the place read for the chat line's own world.
        PlaceTracker tracker = new PlaceTracker();
        Object duelsWorld = new Object();
        Object mainLobby = new Object();
        tracker.onTick(duelsWorld);
        tracker.onLocation(duelsWorld, duelsLoc());
        probe.onChat(duelsWorld, 0, tracker.current(duelsWorld), null, "in the duel");
        assertEquals(1, lines.size());

        // World switch to the main lobby; a chat line arrives before the end-of-tick onTick and before B's location.
        probe.onChat(mainLobby, 50, tracker.current(mainLobby), "\u00a7e\u00a7lHYPIXEL", "[MVP+] Someone: hi");
        probe.onChat(mainLobby, 60, tracker.current(mainLobby), null, "Someone joined the lobby!");
        assertEquals(Collections.singletonList("duels: chat w1 +0.0s raw=\"in the duel\" plain=\"in the duel\""),
                lines);
    }

    // ------------------------------------------------------------------ line formats

    @Test
    public void locationLineCarriesEveryField() {
        Object world = new Object();
        probe.onLocation(world, 400, duelsLoc(), null);
        probe.onLocation(world, 1500, new HypixelLocationCodec.Location("dynamiclobby3", "DUELS", "duelslobby1",
                null, null), null);
        assertEquals(Arrays.asList(
                "duels: loc w1 +0.0s server=\"mini104B\" type=\"DUELS\" lobby=null mode=\"DUELS_UHC_DUEL\""
                        + " map=\"Ancient \\\"Ruins\\\"\"",
                "duels: loc w1 +1.1s server=\"dynamiclobby3\" type=\"DUELS\" lobby=\"duelslobby1\" mode=null"
                        + " map=null"), lines);
    }

    @Test
    public void sidebarAndTabDumpFormats() {
        Object world = new Object();
        probe.dueDump(world, 0);
        String due = probe.dueDump(world, 5200);
        assertEquals("1s", due);
        probe.dump(world, 5200, "5s", DUELS, DUELS_TITLE,
                Arrays.asList("§7Map: §aArena", "§ewww.hypixel.net"), twoPlayers());
        assertEquals(Arrays.asList(
                "duels: sidebar@5s w1 +5.2s title raw=\"&e&lDUELS\" plain=\"DUELS\"",
                "duels: sidebar@5s w1 +5.2s line 1 raw=\"&7Map: &aArena\" plain=\"Map: Arena\"",
                "duels: sidebar@5s w1 +5.2s line 2 raw=\"&ewww.hypixel.net\" plain=\"www.hypixel.net\"",
                "duels: tab@5s w1 +5.2s entries=2",
                "duels: tab@5s w1 +5.2s entry 1 name=\"Steve\" uuid=069a79f4-44e9-4726-a5be-fca90e38aaf5 v4"
                        + " display=null prefix=\"&c\" suffix=\"\"",
                "duels: tab@5s w1 +5.2s entry 2 name=\"Alex\" uuid=1c9a2d3e-4f50-1a2b-8c3d-4e5f60718293 v1"
                        + " display=\"&a[VIP] Alex\" prefix=null suffix=null"), lines);
    }

    @Test
    public void dumpWithNoSidebarAndOddTabRows() {
        Object world = new Object();
        probe.dueDump(world, 0);
        probe.dump(world, 1000, "1s", DUELS, null, Collections.<String>emptyList(),
                Arrays.asList(new DuelsProbe.TabEntry(null, null, null, null, null),
                        new DuelsProbe.TabEntry("!NPC", UUID.fromString("1c9a2d3e-4f50-2a2b-8c3d-4e5f60718293"),
                                "line\nbreak§k", "", "")));
        assertEquals(Arrays.asList(
                "duels: sidebar@1s w1 +1.0s none",
                "duels: tab@1s w1 +1.0s entries=2",
                "duels: tab@1s w1 +1.0s entry 1 name=null uuid=null v? display=null prefix=null suffix=null",
                "duels: tab@1s w1 +1.0s entry 2 name=\"!NPC\" uuid=1c9a2d3e-4f50-2a2b-8c3d-4e5f60718293 v2"
                        + " display=\"line\\nbreak&k\" prefix=\"\" suffix=\"\""), lines);
    }

    @Test
    public void chatLineFormat() {
        Object world = new Object();
        probe.dueDump(world, 0);
        probe.onChat(world, 3400, DUELS, DUELS_TITLE, "§eThe game starts in §c5 §eseconds!§r");
        assertEquals(Collections.singletonList(
                "duels: chat w1 +3.4s raw=\"&eThe game starts in &c5 &eseconds!&r\""
                        + " plain=\"The game starts in 5 seconds!\""), lines);
    }

    // ------------------------------------------------------------------ dump schedule

    @Test
    public void theThreeDumpsFireOnceEach() {
        Object world = new Object();
        List<String> due = new ArrayList<String>();
        for (long t = 0; t <= 60000; t += 50) {
            String d = probe.dueDump(world, t);
            if (d != null) due.add(d + "@" + t);
        }
        assertEquals(Arrays.asList("1s@1000", "5s@5000", "15s@15000"), due);
    }

    @Test
    public void timeCountsFromWhenTheWorldWasFirstSeenAndAStallFiresEachDumpOnce() {
        Object world = new Object();
        assertNull(probe.dueDump(world, 7000));
        assertNull(probe.dueDump(world, 7999));
        assertEquals("1s", probe.dueDump(world, 30000));
        assertEquals("5s", probe.dueDump(world, 30050));
        assertEquals("15s", probe.dueDump(world, 30100));
        assertNull(probe.dueDump(world, 30150));
    }

    @Test
    public void aNewWorldRestartsTheSchedule() {
        Object first = new Object();
        Object second = new Object();
        probe.dueDump(first, 0);
        assertEquals("1s", probe.dueDump(first, 1000));
        assertNull(probe.dueDump(second, 1000));
        assertEquals("1s", probe.dueDump(second, 2000));
        assertNull("no world, no schedule", probe.dueDump(null, 99000));
    }

    // ------------------------------------------------------------------ chat window and keywords

    @Test
    public void chatIsKeptForTwentySecondsThenOnlyByKeyword() {
        Object world = new Object();
        probe.dueDump(world, 0);
        probe.onChat(world, 19999, DUELS, null, "[MVP+] Someone: hi");
        probe.onChat(world, 20000, DUELS, null, "[MVP+] Someone: later");
        probe.onChat(world, 21000, DUELS, null, "§6§lWINNER! §r§7Steve");
        probe.onChat(world, 22000, DUELS, null, "§a§lvictory!");
        probe.onChat(world, 23000, DUELS, null, "Opponent: Alex");
        probe.onChat(world, 24000, DUELS, null, "UHC Duels - Arena");
        probe.onChat(world, 25000, DUELS, null, "§7Alex §ehas joined (2/2)!");
        probe.onChat(world, 26000, DUELS, null, "Steve was killed by Alex");
        probe.onChat(world, 27000, DUELS, null, "has§a joined");
        List<String> plains = new ArrayList<String>();
        for (String l : lines) plains.add(l.substring(l.indexOf("plain=")));
        assertEquals(Arrays.asList(
                "plain=\"[MVP+] Someone: hi\"",
                "plain=\"WINNER! Steve\"",
                "plain=\"victory!\"",
                "plain=\"Opponent: Alex\"",
                "plain=\"UHC Duels - Arena\"",
                "plain=\"Alex has joined (2/2)!\"",
                "plain=\"has joined\""), plains);
    }

    @Test
    public void chatOnANewWorldOpensANewWindow() {
        Object first = new Object();
        probe.dueDump(first, 0);
        probe.onChat(first, 25000, DUELS, null, "late");
        Object second = new Object();
        probe.onChat(second, 26000, DUELS, null, "early");
        assertEquals(Collections.singletonList("duels: chat w2 +0.0s raw=\"early\" plain=\"early\""), lines);
    }

    // ------------------------------------------------------------------ budget

    @Test
    public void atMostOneHundredTwentyLinesPerWorldTheLastSaysSo() {
        Object world = new Object();
        probe.dueDump(world, 0);
        for (int i = 0; i < 300; i++) probe.onChat(world, 100 + i, DUELS, null, "line " + i);
        assertEquals(DuelsProbe.LINES_PER_WORLD, lines.size());
        assertEquals(120, DuelsProbe.LINES_PER_WORLD);
        assertEquals("duels: chat w1 +0.1s raw=\"line 0\" plain=\"line 0\"", lines.get(0));
        assertEquals("duels: chat w1 +0.2s raw=\"line 118\" plain=\"line 118\"", lines.get(118));
        assertEquals("duels: budget w1 +0.2s 120 lines used, quiet until the next world", lines.get(119));

        // A dump and a location in the spent world add nothing.
        probe.dump(world, 1000, "1s", DUELS, DUELS_TITLE, Arrays.asList("x"), twoPlayers());
        probe.onLocation(world, 1000, duelsLoc(), null);
        assertEquals(120, lines.size());
    }

    @Test
    public void aNewWorldGetsAFreshBudget() {
        Object first = new Object();
        for (int i = 0; i < 200; i++) probe.onChat(first, i, DUELS, null, "a" + i);
        assertEquals(120, lines.size());
        Object second = new Object();
        for (int i = 0; i < 5; i++) probe.onChat(second, i, DUELS, null, "b" + i);
        assertEquals(125, lines.size());
        assertEquals("duels: chat w2 +0.0s raw=\"b0\" plain=\"b0\"", lines.get(120));
        // Coming back to a world object seen before is a new world as well.
        for (int i = 0; i < 5; i++) probe.onChat(first, 1000 + i, DUELS, null, "c" + i);
        assertEquals("duels: chat w3 +0.0s raw=\"c0\" plain=\"c0\"", lines.get(125));
    }

    private static List<DuelsProbe.TabEntry> lobbyTab(int n) {
        List<DuelsProbe.TabEntry> tab = new ArrayList<DuelsProbe.TabEntry>();
        for (int i = 0; i < n; i++) {
            tab.add(new DuelsProbe.TabEntry("p" + i, new UUID(0x4000L, 0x8000000000000000L | i), null, null, null));
        }
        return tab;
    }

    @Test
    public void aTabDumpListsTwelveEntriesThenCountsTheRest() {
        Object world = new Object();
        probe.dueDump(world, 0);
        probe.dump(world, 5200, "5s", DUELS_LOBBY, null, Collections.<String>emptyList(), lobbyTab(80));
        assertEquals(12, DuelsProbe.TAB_ENTRIES_PER_DUMP);
        assertEquals(15, lines.size());
        assertEquals("duels: sidebar@5s w1 +5.2s none", lines.get(0));
        assertEquals("duels: tab@5s w1 +5.2s entries=80", lines.get(1));
        assertEquals("duels: tab@5s w1 +5.2s entry 1 name=\"p0\" uuid=00000000-0000-4000-8000-000000000000 v4"
                + " display=null prefix=null suffix=null", lines.get(2));
        assertEquals("duels: tab@5s w1 +5.2s entry 12 name=\"p11\" uuid=00000000-0000-4000-8000-00000000000b v4"
                + " display=null prefix=null suffix=null", lines.get(13));
        assertEquals("duels: tab@5s w1 +5.2s more=68 (not listed)", lines.get(14));
    }

    @Test
    public void exactlyTwelveEntriesNeedNoMoreLine() {
        Object world = new Object();
        probe.dueDump(world, 0);
        probe.dump(world, 1000, "1s", DUELS, null, Collections.<String>emptyList(), lobbyTab(12));
        assertEquals(14, lines.size());
        assertTrue(lines.get(13).startsWith("duels: tab@1s w1 +1.0s entry 12 "));
    }

    @Test
    public void aFullLobbyStillGetsEverySidebarAndEveryCappedTabDump() {
        Object world = new Object();
        probe.onLocation(world, 0, new HypixelLocationCodec.Location("dynamiclobby3", "DUELS", "duelslobby1",
                null, null), DUELS_TITLE);
        List<String> sidebar = new ArrayList<String>();
        for (int i = 0; i < 10; i++) sidebar.add("\u00a77line " + i);
        for (long t = 0; t <= 20000; t += 50) {
            String due = probe.dueDump(world, t);
            if (due != null) probe.dump(world, t, due, DUELS_LOBBY, DUELS_TITLE, sidebar, lobbyTab(80));
        }
        // 1 location + 3 x (title + 10 lines + entries + 12 entries + more) = 76, inside the budget.
        assertEquals(76, lines.size());
        for (String l : lines) assertFalse(l, l.startsWith("duels: budget"));
        for (String label : new String[]{"1s", "5s", "15s"}) {
            assertTrue(label, lines.contains("duels: sidebar@" + label + " w1 +" + label.replace("s", ".0s")
                    + " title raw=\"&e&lDUELS\" plain=\"DUELS\""));
            assertTrue(label, lines.contains("duels: sidebar@" + label + " w1 +" + label.replace("s", ".0s")
                    + " line 10 raw=\"&7line 9\" plain=\"line 9\""));
            assertTrue(label, lines.contains("duels: tab@" + label + " w1 +" + label.replace("s", ".0s")
                    + " more=68 (not listed)"));
        }
    }

    @Test
    public void theBudgetCanStillCutADump() {
        // Chat first fills 110 of the world's 120 lines; the 1 s dump then gets the rest, sidebar first.
        Object world = new Object();
        probe.dueDump(world, 0);
        for (int i = 0; i < 110; i++) probe.onChat(world, 100, DUELS, null, "c" + i);
        probe.dump(world, 1000, "1s", DUELS, DUELS_TITLE, Arrays.asList("\u00a77Map: Arena"), lobbyTab(80));
        assertEquals(120, lines.size());
        assertEquals("duels: sidebar@1s w1 +1.0s title raw=\"&e&lDUELS\" plain=\"DUELS\"", lines.get(110));
        assertEquals("duels: sidebar@1s w1 +1.0s line 1 raw=\"&7Map: Arena\" plain=\"Map: Arena\"", lines.get(111));
        assertEquals("duels: tab@1s w1 +1.0s entries=80", lines.get(112));
        assertEquals("duels: tab@1s w1 +1.0s entry 6 name=\"p5\" uuid=00000000-0000-4000-8000-000000000005 v4"
                + " display=null prefix=null suffix=null", lines.get(118));
        assertEquals("duels: budget w1 +1.0s 120 lines used, quiet until the next world", lines.get(119));
    }

    @Test
    public void nullWorldOrNullLineWritesNothing() {
        probe.onChat(null, 0, DUELS, DUELS_TITLE, "x");
        probe.onLocation(null, 0, duelsLoc(), DUELS_TITLE);
        probe.dump(null, 0, "1s", DUELS, DUELS_TITLE, Collections.<String>emptyList(), twoPlayers());
        Object world = new Object();
        probe.onChat(world, 0, DUELS, DUELS_TITLE, null);
        probe.onLocation(world, 0, null, DUELS_TITLE);
        assertEquals(Collections.<String>emptyList(), lines);
    }
}

package com.bedwarsqol.command;

import com.bedwarsqol.game.DuelsRules;
import com.bedwarsqol.game.LookupGuard;
import com.bedwarsqol.stats.BedwarsMode;
import com.bedwarsqol.stats.BedwarsStatText;
import com.bedwarsqol.stats.BedwarsStats;
import com.bedwarsqol.stats.DuelsMode;
import com.bedwarsqol.stats.DuelsStatText;
import com.bedwarsqol.stats.DuelsStats;
import com.bedwarsqol.stats.PlayerStats;
import com.bedwarsqol.stats.StatText;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * TASK A9 (plan-2 I1): {@code /bw stats} and {@code /bw duels} ask the game's lookup rule before either resolution
 * path. A name the game refuses prints the not-found card and makes no Mojang and no backend request; an admitted
 * name resolves (tab UUID, else Mojang) and then fetches, as the command always did. The resolver and the backend
 * are counting fakes.
 */
public class StatsCommandFlowTest {

    static final UUID V4 = UUID.fromString("0f8e2c3a-1b4d-4e6f-8a9b-0c1d2e3f4a5b");
    static final UUID V2 = UUID.fromString("0f8e2c3a-1b4d-2e6f-8a9b-0c1d2e3f4a5b");
    static final UUID REMOTE = UUID.fromString("1a2b3c4d-5e6f-4a1b-9c2d-3e4f5a6b7c8d");

    static final LookupGuard.Rule DUELS = DuelsRules::looksUp;
    static final LookupGuard.Rule BEDWARS = (name, uuid) -> true;

    /** Records every call in order: resolver, backend and printed lines in one list. */
    static final class Recorder implements StatsCommandFlow.Resolver, StatsCommandFlow.Fetcher, StatsCommandFlow.Out {
        final List<String> calls = new ArrayList<String>();
        final List<String> lines = new ArrayList<String>();
        int resolves;
        int fetches;
        final UUID resolvesTo;
        final PlayerStats answer;

        Recorder(UUID resolvesTo, PlayerStats answer) {
            this.resolvesTo = resolvesTo;
            this.answer = answer;
        }

        @Override
        public UUID resolve(String name) {
            resolves++;
            calls.add("resolve " + name);
            return resolvesTo;
        }

        @Override
        public PlayerStats fetch(UUID uuid, String name) {
            fetches++;
            calls.add("fetch " + uuid + " " + name);
            return answer;
        }

        @Override
        public void line(String line) {
            lines.add(line);
        }
    }

    private static void runAll(StatsCommandFlow.Remote remote) throws Exception {
        if (remote != null) remote.run();
    }

    private static final StatText DUELS_TEXT = DuelsStatText.fixed(DuelsMode.OVERALL, false);
    private static final StatText BEDWARS_TEXT = BedwarsStatText.fixed(BedwarsMode.UNKNOWN, false, false);

    private static List<String> notFoundCard(StatText text, String name, PlayerStats nicked) {
        return text.commandCard(name, nicked);
    }

    @Test
    public void duelsRefusesAnInvalidNameWithNoRequestAndPrintsTheNotFoundCard() throws Exception {
        for (String name : new String[]{"bad-name", "Alex_1234567890ab"}) {
            Recorder r = new Recorder(REMOTE, DuelsStats.nicked());
            StatsCommandFlow.Remote remote = StatsCommandFlow.start(name, null, DUELS, DUELS_TEXT,
                    DuelsStats.nicked(), r, r, r);
            assertNull(name + ": nothing is left to run off-thread", remote);
            runAll(remote);
            assertEquals(name + ": no Mojang request", 0, r.resolves);
            assertEquals(name + ": no backend request", 0, r.fetches);
            assertEquals(name, notFoundCard(DUELS_TEXT, name, DuelsStats.nicked()), r.lines);
        }
    }

    @Test
    public void duelsRefusesANameWhoseTabEntryIsAnNpc() throws Exception {
        Recorder r = new Recorder(REMOTE, DuelsStats.nicked());
        StatsCommandFlow.Remote remote = StatsCommandFlow.start("Steve", V2, DUELS, DUELS_TEXT, DuelsStats.nicked(),
                r, r, r);
        assertNull(remote);
        assertEquals(0, r.resolves);
        assertEquals(0, r.fetches);
        assertEquals(notFoundCard(DUELS_TEXT, "Steve", DuelsStats.nicked()), r.lines);
    }

    @Test
    public void duelsResolvesAValidRemoteNameThroughMojangThenFetches() throws Exception {
        DuelsStats ok = DuelsStats.ok("Steve", "", null, 120, 40, 300, 100, null);
        Recorder r = new Recorder(REMOTE, ok);
        StatsCommandFlow.Remote remote = StatsCommandFlow.start("Steve", null, DUELS, DUELS_TEXT,
                DuelsStats.nicked(), r, r, r);
        assertNotNull(remote);
        assertEquals("nothing is requested on the client thread", 0, r.calls.size());
        assertEquals("the fetching line is printed first", 1, r.lines.size());
        assertEquals(DUELS_TEXT.commandFetching("Steve"), r.lines.get(0));

        remote.run();
        List<String> expectedCalls = new ArrayList<String>();
        expectedCalls.add("resolve Steve");
        expectedCalls.add("fetch " + REMOTE + " Steve");
        assertEquals(expectedCalls, r.calls);
        List<String> expectedLines = new ArrayList<String>();
        expectedLines.add(DUELS_TEXT.commandFetching("Steve"));
        expectedLines.addAll(DUELS_TEXT.commandCard("Steve", ok));
        assertEquals(expectedLines, r.lines);
    }

    @Test
    public void aRealTabEntryIsFetchedByItsUuidWithoutMojang() throws Exception {
        DuelsStats ok = DuelsStats.ok("Steve", "", null, 120, 40, 300, 100, null);
        Recorder r = new Recorder(REMOTE, ok);
        runAll(StatsCommandFlow.start("Steve", V4, DUELS, DUELS_TEXT, DuelsStats.nicked(), r, r, r));
        assertEquals(0, r.resolves);
        assertEquals(1, r.fetches);
        assertEquals("fetch " + V4 + " Steve", r.calls.get(0));
    }

    @Test
    public void aNameMojangDoesNotKnowPrintsTheNotFoundCardWithNoBackendRequest() throws Exception {
        Recorder r = new Recorder(null, DuelsStats.nicked());
        runAll(StatsCommandFlow.start("Steve", null, DUELS, DUELS_TEXT, DuelsStats.nicked(), r, r, r));
        assertEquals(1, r.resolves);
        assertEquals(0, r.fetches);
        List<String> expected = new ArrayList<String>();
        expected.add(DUELS_TEXT.commandFetching("Steve"));
        expected.addAll(notFoundCard(DUELS_TEXT, "Steve", DuelsStats.nicked()));
        assertEquals(expected, r.lines);
    }

    /** Bed Wars' rule accepts every name: today's sequence (fetching line, Mojang, backend, card) for any of them. */
    @Test
    public void bedWarsKeepsTodaysSequenceForAnyName() throws Exception {
        BedwarsStats ok = BedwarsStats.neverPlayed("Steve");
        for (String name : new String[]{"bad-name", "Alex_1234567890ab", "Steve"}) {
            Recorder r = new Recorder(REMOTE, ok);
            runAll(StatsCommandFlow.start(name, null, BEDWARS, BEDWARS_TEXT, BedwarsStats.nicked(), r, r, r));
            List<String> expectedCalls = new ArrayList<String>();
            expectedCalls.add("resolve " + name);
            expectedCalls.add("fetch " + REMOTE + " " + name);
            assertEquals(name, expectedCalls, r.calls);
            List<String> expectedLines = new ArrayList<String>();
            expectedLines.add("§7Fetching Bedwars stats for §f" + name + "§7...");
            expectedLines.addAll(BEDWARS_TEXT.commandCard(name, ok));
            assertEquals(name, expectedLines, r.lines);
        }
        // A tab entry (any version) is fetched by its UUID, as today.
        Recorder r = new Recorder(REMOTE, ok);
        runAll(StatsCommandFlow.start("Steve", V2, BEDWARS, BEDWARS_TEXT, BedwarsStats.nicked(), r, r, r));
        assertEquals(0, r.resolves);
        assertEquals("fetch " + V2 + " Steve", r.calls.get(0));
    }
}

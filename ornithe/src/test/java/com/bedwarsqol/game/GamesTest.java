package com.bedwarsqol.game;

import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.feature.LobbyExport;
import com.bedwarsqol.game.SurfaceGate.Surface;
import com.bedwarsqol.stats.BedwarsModeDetector;
import com.bedwarsqol.stats.BedwarsStatText;
import com.bedwarsqol.stats.BedwarsStats;
import com.bedwarsqol.stats.BedwarsStatsGame;
import com.bedwarsqol.stats.BedwarsTextGoldenTest;
import com.bedwarsqol.stats.PlayerStats;
import com.bedwarsqol.stats.RankProvenance;
import com.bedwarsqol.stats.StatText;
import com.bedwarsqol.stats.StatsGame;
import com.bedwarsqol.stats.StatsMode;
import com.bedwarsqol.stats.StatsState;
import com.bedwarsqol.stats.UrchinTag;
import com.google.gson.JsonObject;
import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

/**
 * TASK A5 part 2 (game seam, phase 4): a test-only game registered beside Bed Wars is the one the surfaces ask for
 * text when its phase says so, and Bed Wars is asked otherwise. Nothing here touches a Bed Wars class: the
 * {@link TestGame} below is defined in test sources only.
 *
 * <p>In a unit test there is no Minecraft client, so Bed Wars' live phase is {@link GamePhase#NONE}; every
 * combination with Bed Wars in a lobby, queue or match is covered by the pure {@code SurfaceGateTest}.
 */
public class GamesTest {

    @After
    public void resetOverlayMemory() {
        // BedwarsGame.alertsAllowed() runs LobbyExport.evaluate, which keeps a little state between calls.
        LobbyExport.resetEligibilityStateForTest();
    }

    /** A game known only to this test: its phase is set by the test; it counts how often its text is asked. */
    static final class TestGame implements GameModule {
        GamePhase phase = GamePhase.NONE;
        int textRequests;

        @Override
        public String id() {
            return "testgame";
        }

        @Override
        public GamePhase phase() {
            return phase;
        }

        @Override
        public StatsGame<TestStats> stats() {
            return TEST_STATS;
        }

        @Override
        public StatText text(ClientSettings cfg) {
            textRequests++;
            return new StatText() {
                public String tab(PlayerStats stats) {
                    return "test tab " + stats.displayName();
                }

                public String nametag(PlayerStats stats) {
                    return "test nametag " + stats.displayName();
                }

                public List<String> hoverCard(PlayerStats stats) {
                    return Collections.singletonList("test hover " + stats.displayName());
                }

                public List<String> commandCard(String requestedName, PlayerStats stats) {
                    return Collections.singletonList("test card " + requestedName);
                }

                public String commandFetching(String requestedName) {
                    return "test fetching " + requestedName;
                }

                public String hoverLoading() {
                    return "test loading";
                }
            };
        }
    }

    static final class TestStats implements PlayerStats {
        public StatsState state() { return StatsState.OK; }
        public String displayName() { return "Steve"; }
        public String rankPrefix() { return ""; }
        public String rankCode() { return ""; }
        public RankProvenance rankProvenance() { return RankProvenance.UNKNOWN; }
        public List<UrchinTag> urchinTags() { return Collections.emptyList(); }
        public PlayerStats withUrchinTags(List<UrchinTag> tags) { return this; }
        public UrchinTag priorityUrchinTag(long nowMs) { return null; }
    }

    static final StatsGame<TestStats> TEST_STATS = new StatsGame<TestStats>() {
        public String id() { return "testgame"; }
        public String route() { return "testgame"; }
        public TestStats parse(JsonObject playerObject, String requestedName) { return new TestStats(); }
        public TestStats nicked() { return new TestStats(); }
        public TestStats error() { return new TestStats(); }
        public String cacheFileName() { return "cobblify-test-game-cache.json"; }
        public JsonObject toDisk(TestStats stats) { return new JsonObject(); }
        public TestStats fromDisk(JsonObject entry) { return new TestStats(); }
    };

    private static Games withTestGame(TestGame test, boolean onHypixel) {
        return new Games(Arrays.<GameModule>asList(BedwarsGame.INSTANCE, test), () -> onHypixel);
    }

    @Test
    public void aTestGameInAMatchIsAskedForEveryMatchSurfacesText() {
        TestGame test = new TestGame();
        test.phase = GamePhase.MATCH;
        Games games = withTestGame(test, true);
        ClientSettings cfg = new ClientSettings();
        TestStats stats = new TestStats();

        assertSame(test, games.matchGameNow());
        assertEquals(true, games.inMatchNow());
        for (Surface s : Surface.values()) {
            assertSame(s.toString(), test, games.gameFor(s));
        }
        assertEquals("test tab Steve", games.gameFor(Surface.TAB).text(cfg).tab(stats));
        assertEquals("test nametag Steve", games.gameFor(Surface.NAMETAG).text(cfg).nametag(stats));
        assertEquals(Collections.singletonList("test hover Steve"),
                games.gameFor(Surface.CHAT_HOVER).text(cfg).hoverCard(stats));
        assertEquals("test fetching Steve", games.gameFor(Surface.STATS_COMMAND).text(cfg).commandFetching("Steve"));
        assertEquals(4, test.textRequests);
        assertSame(TEST_STATS, games.gameFor(Surface.TAB).stats());
    }

    @Test
    public void inItsLobbyTheTestGameIsAskedByHoverAndTheCommandOnly() {
        TestGame test = new TestGame();
        test.phase = GamePhase.LOBBY;
        Games games = withTestGame(test, true);
        assertSame(test, games.gameFor(Surface.CHAT_HOVER));
        assertSame(test, games.gameFor(Surface.STATS_COMMAND));
        for (Surface s : new Surface[]{Surface.TAB, Surface.NAMETAG, Surface.URCHIN_ALERT, Surface.SESSION,
                Surface.IN_GAME_ONLY}) {
            assertNull(s.toString(), games.gameFor(s));
        }
        assertFalse(games.inMatchNow());
    }

    @Test
    public void outsideTheTestGameBedWarsIsAskedAndItsTextIsTodays() {
        TestGame test = new TestGame();
        Games games = withTestGame(test, true);
        ClientSettings cfg = new ClientSettings();

        assertSame(BedwarsGame.INSTANCE, games.lookupGameNow());
        assertSame(BedwarsGame.INSTANCE, games.gameFor(Surface.CHAT_HOVER));
        assertSame(BedwarsGame.INSTANCE, games.gameFor(Surface.STATS_COMMAND));
        assertNull(games.gameFor(Surface.TAB));
        assertNull(games.matchGameNow());
        assertEquals("§7Fetching Bedwars stats for §fSteve§7...",
                games.gameFor(Surface.STATS_COMMAND).text(cfg).commandFetching("Steve"));
        assertEquals(0, test.textRequests);

        // Off Hypixel the hover card has no game; the command still asks Bed Wars.
        Games offline = withTestGame(test, false);
        assertNull(offline.gameFor(Surface.CHAT_HOVER));
        assertSame(BedwarsGame.INSTANCE, offline.gameFor(Surface.STATS_COMMAND));
    }

    @Test
    public void theRegistryHoldsBedWarsThenDuels() {
        assertEquals(Arrays.<GameModule>asList(BedwarsGame.INSTANCE, DuelsGame.INSTANCE), Games.all());
        // No client: neither game is anywhere, so Bed Wars (the first) answers the anywhere surfaces.
        assertSame(BedwarsGame.INSTANCE, Games.lookupGame());
        assertSame(BedwarsGame.INSTANCE, Games.forSurface(Surface.STATS_COMMAND));
        assertNull(Games.matchGame());
        assertFalse(Games.inMatch());
    }

    @Test
    public void bedWarsDescribesItselfThroughTodaysCode() {
        BedwarsGame bw = BedwarsGame.INSTANCE;
        assertEquals("bedwars", bw.id());
        assertSame(BedwarsStatsGame.INSTANCE, bw.stats());
        // No client: not in Bed Wars, and the fast match check agrees with the phase.
        assertEquals(GamePhase.NONE, bw.phase());
        assertEquals(bw.phase() == GamePhase.MATCH, bw.inMatch());
    }

    /**
     * TASK A2 through {@code BedwarsGame.text(cfg)}: for every stored {@code /bw mode} token and rank setting, the
     * game's text equals today's direct call ({@code formatFor*(displayMode(cfg), cfg.playerStatsShowRank,
     * isForced(cfg))}, as the surfaces made it), which the frozen golden fixtures pin.
     */
    @Test
    public void bedWarsTextThroughTheGameEqualsTodaysDirectCalls() {
        List<BedwarsStats> inputs = new ArrayList<BedwarsStats>();
        for (BedwarsStats s : BedwarsTextGoldenTest.inputsForCard().values()) {
            inputs.add(s);
            inputs.add(s.withLevel(BedwarsTextGoldenTest.LEVEL));
        }
        for (String token : StatsMode.OPTIONS) {
            for (boolean showRank : new boolean[]{false, true}) {
                ClientSettings cfg = new ClientSettings();
                cfg.chatStatsMode = StatsMode.normalize(token);
                cfg.playerStatsShowRank = showRank;
                StatText text = BedwarsGame.INSTANCE.text(cfg);
                for (BedwarsStats s : inputs) {
                    String c = token + " showRank=" + showRank + " " + s.state + " " + s.displayName;
                    assertEquals(c, s.formatForTab(BedwarsModeDetector.displayMode(cfg), cfg.playerStatsShowRank,
                            BedwarsModeDetector.isForced(cfg)), text.tab(s));
                    assertEquals(c, s.formatForNametag(BedwarsModeDetector.displayMode(cfg),
                            cfg.playerStatsShowRank, BedwarsModeDetector.isForced(cfg)), text.nametag(s));
                    assertEquals(c, s.formatForHoverCard(BedwarsModeDetector.displayMode(cfg),
                            cfg.playerStatsShowRank, BedwarsModeDetector.isForced(cfg)), text.hoverCard(s));
                    assertEquals(c, BedwarsStatText.cardLines("Steve", s), text.commandCard("Steve", s));
                }
            }
        }
    }

    // ---- Duels as the second game (Duels cycle 2, phase 3: A8, A9, A13) ----

    /** Bed Wars' seam answers without its live checks: it masks pings. */
    static final class FakeBedwars extends GameModuleFake {
        FakeBedwars() { super("bedwars"); }
        @Override public boolean hidesTabPing() { return true; }
    }

    /** Duels' seam answers without the client: it refuses entries that are not real players. */
    static final class FakeDuels extends GameModuleFake {
        FakeDuels() { super("duels"); }
        @Override public boolean looksUp(String name, java.util.UUID tabUuid) {
            return DuelsRules.looksUp(name, tabUuid);
        }
    }

    /** A stand-in for one registered game: its phase is set by the test, its rules are a game's defaults. */
    abstract static class GameModuleFake implements GameModule {
        final String id;
        GamePhase phase = GamePhase.NONE;

        GameModuleFake(String id) {
            this.id = id;
        }

        @Override public String id() { return id; }
        @Override public GamePhase phase() { return phase; }
        @Override public StatsGame<TestStats> stats() { return TEST_STATS; }
        @Override public StatText text(ClientSettings cfg) { return null; }
    }

    private static final Surface[] MATCH_SURFACES = {Surface.TAB, Surface.NAMETAG, Surface.URCHIN_ALERT};
    private static final Surface[] ANYWHERE_SURFACES = {Surface.CHAT_HOVER, Surface.STATS_COMMAND};

    /** A8's truth table: (Bed Wars phase, Duels phase) -> the game each surface asks. */
    @Test
    public void withBothGamesEachSurfaceAsksTheRightOne() {
        FakeBedwars bw = new FakeBedwars();
        FakeDuels duels = new FakeDuels();
        Games games = new Games(Arrays.<GameModule>asList(bw, duels), () -> true);

        // In a Duels match: tab, nametag and the alert use Duels, and so do hover and the command.
        duels.phase = GamePhase.MATCH;
        for (Surface s : MATCH_SURFACES) assertSame("duels match " + s, duels, games.gameFor(s));
        for (Surface s : ANYWHERE_SURFACES) assertSame("duels match " + s, duels, games.gameFor(s));
        assertSame(duels, games.matchGameNow());

        // In a Bed Wars match: Bed Wars everywhere.
        duels.phase = GamePhase.NONE;
        bw.phase = GamePhase.MATCH;
        for (Surface s : MATCH_SURFACES) assertSame("bedwars match " + s, bw, games.gameFor(s));
        for (Surface s : ANYWHERE_SURFACES) assertSame("bedwars match " + s, bw, games.gameFor(s));

        // In the Duels lobby: hover and the command use Duels; the match surfaces draw nothing.
        bw.phase = GamePhase.NONE;
        duels.phase = GamePhase.LOBBY;
        for (Surface s : ANYWHERE_SURFACES) assertSame("duels lobby " + s, duels, games.gameFor(s));
        for (Surface s : MATCH_SURFACES) assertNull("duels lobby " + s, games.gameFor(s));

        // During the Duels countdown: tab, nametag and the alert get no game; hover and the command use Duels.
        duels.phase = GamePhase.QUEUE;
        for (Surface s : MATCH_SURFACES) assertNull("duels countdown " + s, games.gameFor(s));
        for (Surface s : ANYWHERE_SURFACES) assertSame("duels countdown " + s, duels, games.gameFor(s));
        assertFalse(games.inMatchNow());

        // Outside every game: Bed Wars for hover and the command, nothing for the match surfaces.
        duels.phase = GamePhase.NONE;
        for (Surface s : ANYWHERE_SURFACES) assertSame("nowhere " + s, bw, games.gameFor(s));
        for (Surface s : MATCH_SURFACES) assertNull("nowhere " + s, games.gameFor(s));
    }

    /** A13: the tab list hides the ping column only when the match game says pings are masked. */
    @Test
    public void thePingColumnIsHiddenOnlyInAGameThatMasksPings() {
        FakeBedwars bw = new FakeBedwars();
        FakeDuels duels = new FakeDuels();
        Games games = new Games(Arrays.<GameModule>asList(bw, duels), () -> true);
        bw.phase = GamePhase.MATCH;
        assertEquals(true, games.matchGameNow().hidesTabPing());
        bw.phase = GamePhase.NONE;
        duels.phase = GamePhase.MATCH;
        assertEquals(false, games.matchGameNow().hidesTabPing());
    }

    /**
     * A13 through the tab mixin's rule ({@code g = matchGame(); g != null && g.hidesTabPing()}): with no game in a
     * match (a lobby, a queue or the Duels countdown, or nowhere) there is no match game, so pings show.
     */
    @Test
    public void outsideAMatchNoGameHidesThePingColumn() {
        FakeBedwars bw = new FakeBedwars();
        FakeDuels duels = new FakeDuels();
        Games games = new Games(Arrays.<GameModule>asList(bw, duels), () -> true);
        for (GamePhase bwPhase : new GamePhase[]{GamePhase.NONE, GamePhase.LOBBY, GamePhase.QUEUE}) {
            for (GamePhase duelsPhase : new GamePhase[]{GamePhase.NONE, GamePhase.LOBBY, GamePhase.QUEUE}) {
                bw.phase = bwPhase;
                duels.phase = duelsPhase;
                GameModule g = games.matchGameNow();
                assertFalse(bwPhase + "/" + duelsPhase, g != null && g.hidesTabPing());
            }
        }
        bw.phase = GamePhase.MATCH;
        GameModule g = games.matchGameNow();
        assertEquals(true, g != null && g.hidesTabPing());
    }

    @Test
    public void aGameHidesNoPingsAndLooksEveryoneUpByDefault() {
        GameModule plain = new GameModuleFake("plain") { };
        assertFalse(plain.hidesTabPing());
        assertEquals(true, plain.looksUp("bad-name", null));
        assertEquals(true, plain.looksUp("Steve", V2));
        assertEquals(true, new TestGame().looksUp("Alex_1234567890ab", null));
    }

    static final java.util.UUID V4 = java.util.UUID.fromString("0f8e2c3a-1b4d-4e6f-8a9b-0c1d2e3f4a5b");
    static final java.util.UUID V2 = java.util.UUID.fromString("0f8e2c3a-1b4d-2e6f-8a9b-0c1d2e3f4a5b");

    @Test
    public void bedWarsMasksPingsAndLooksEveryoneUpAsToday() {
        assertEquals(true, BedwarsGame.INSTANCE.hidesTabPing());
        assertEquals(true, BedwarsGame.INSTANCE.looksUp("bad-name", null));
        assertEquals(true, BedwarsGame.INSTANCE.looksUp("Steve", V2));
        assertEquals(true, BedwarsGame.INSTANCE.looksUp("Steve", V4));
    }

    /** A9 through the real module: only real player entries are looked up in Duels. */
    @Test
    public void duelsShowsPingsAndLooksUpRealPlayersOnly() {
        DuelsGame d = DuelsGame.INSTANCE;
        assertFalse(d.hidesTabPing());
        assertEquals(true, d.looksUp("Steve", V4));
        assertEquals(true, d.looksUp("Alex", null));
        assertEquals(false, d.looksUp("Steve", V2));
        assertEquals(false, d.looksUp("bad-name", null));
        assertEquals(false, d.looksUp("Alex_1234567890ab", null));
        assertEquals(false, d.looksUp("§kAbCdEf", V2));
    }

    /**
     * The real Duels module without a client: nowhere, so no match, and its text is Duels' overall text with the
     * rank setting. Its phase rule itself is the pure {@link DuelsPhaseTracker} (DuelsPhaseTrackerTest).
     */
    @Test
    public void duelsDescribesItselfAndIsNowhereWithoutAClient() {
        DuelsGame d = DuelsGame.INSTANCE;
        assertEquals("duels", d.id());
        assertSame(com.bedwarsqol.stats.DuelsStatsGame.INSTANCE, d.stats());
        assertEquals(GamePhase.NONE, d.phase());
        assertFalse(d.inMatch());
        assertEquals(com.bedwarsqol.stats.DuelsMode.OVERALL, d.mode());
        assertEquals(true, d.alertsAllowed());

        com.bedwarsqol.stats.DuelsStats s = com.bedwarsqol.stats.DuelsStats.ok("Steve", "§b[MVP§c+§b]", "mvp_plus",
                1234, 300, 2000, 900, null);
        for (boolean showRank : new boolean[]{false, true}) {
            ClientSettings cfg = new ClientSettings();
            cfg.playerStatsShowRank = showRank;
            StatText text = d.text(cfg);
            StatText expected = com.bedwarsqol.stats.DuelsStatText.fixed(com.bedwarsqol.stats.DuelsMode.OVERALL,
                    showRank);
            assertEquals(expected.tab(s), text.tab(s));
            assertEquals(expected.nametag(s), text.nametag(s));
            assertEquals(expected.hoverCard(s), text.hoverCard(s));
            assertEquals(expected.commandCard("Steve", s), text.commandCard("Steve", s));
            assertEquals(expected.hoverLoading(), text.hoverLoading());
        }
    }
}

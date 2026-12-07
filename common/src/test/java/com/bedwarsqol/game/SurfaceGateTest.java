package com.bedwarsqol.game;

import com.bedwarsqol.game.GameSelectorTest.Fake;
import com.bedwarsqol.game.SurfaceGate.Surface;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.bedwarsqol.game.GameSelectorTest.READER;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;

/**
 * TASK A10 (game seam, phase 4): each stats surface is eligible in exactly the situations it is today, and asks the
 * game the per-surface table (PLAN section 5) names:
 *
 * <pre>
 * Surface             | Gate                                        | Game
 * Tab, nametag        | on Hypixel and matchGame() != null          | matchGame()
 * Urchin alert        | matchGame() != null and it allows alerts    | matchGame()
 * Chat hover          | on Hypixel                                  | lookupGame()
 * /bw stats           | none                                        | lookupGame()
 * Session, In Game    | matchGame() != null                         | matchGame()
 * </pre>
 *
 * <p>Bed Wars' phase comes from today's predicates through {@link GameSnapshot#bedwarsPhase()}, so with Bed Wars
 * alone every surface is compared with the gate expression it had on {@code main} @ 95ff7f8, over every
 * combination of the predicates. A second game is then tried in each phase, with and without alert permission.
 */
public class SurfaceGateTest {

    private static Fake gameFor(Surface s, boolean onHypixel, List<Fake> games) {
        return SurfaceGate.gameFor(s, () -> onHypixel, games, READER);
    }

    @Test
    public void withBedWarsAloneEverySurfaceKeepsTodaysGate() {
        boolean[] tf = {false, true};
        for (boolean onHypixel : tf) for (boolean inBedwars : tf) for (boolean queue : tf)
            for (boolean active : tf) for (boolean supported : tf) {
                GameSnapshot snap = new GameSnapshot(onHypixel, GamePlace.NONE, null, null,
                        inBedwars, queue, active, supported);
                Fake bw = new Fake("bedwars", snap.bedwarsPhase(), supported, new ArrayList<String>());
                List<Fake> games = Collections.singletonList(bw);
                String c = "onHypixel=" + onHypixel + " inBedwars=" + inBedwars + " queue=" + queue
                        + " active=" + active + " supported=" + supported;

                // TabListLookup / NametagStats: isOnHypixel() && isInActiveBedwarsGame()
                assertSame("tab " + c, onHypixel && active ? bw : null, gameFor(Surface.TAB, onHypixel, games));
                assertSame("nametag " + c, onHypixel && active ? bw : null,
                        gameFor(Surface.NAMETAG, onHypixel, games));
                // UrchinAlert: isSupportedBedwarsSurface() && isInActiveBedwarsGame()
                assertSame("alert " + c, supported && active ? bw : null,
                        gameFor(Surface.URCHIN_ALERT, onHypixel, games));
                // ChatHoverStats: isOnHypixel() only; Bed Wars stats
                assertSame("hover " + c, onHypixel ? bw : null, gameFor(Surface.CHAT_HOVER, onHypixel, games));
                // BedwarsStatsCommand: no gate; Bed Wars stats
                assertSame("command " + c, bw, gameFor(Surface.STATS_COMMAND, onHypixel, games));
                // GameSessionTracker / BlockOverlayRenderer / LiveHudSource.inGame: isInActiveBedwarsGame()
                assertSame("session " + c, active ? bw : null, gameFor(Surface.SESSION, onHypixel, games));
                assertSame("in game only " + c, active ? bw : null,
                        gameFor(Surface.IN_GAME_ONLY, onHypixel, games));
            }
    }

    @Test
    public void withASecondGameEachSurfaceFollowsTheTable() {
        boolean[] tf = {false, true};
        for (boolean onHypixel : tf) for (GamePhase bwPhase : GamePhase.values())
            for (GamePhase otherPhase : GamePhase.values()) for (boolean bwAlerts : tf) for (boolean otherAlerts : tf) {
                Fake bw = new Fake("bedwars", bwPhase, bwAlerts, new ArrayList<String>());
                Fake other = new Fake("duels", otherPhase, otherAlerts, new ArrayList<String>());
                List<Fake> games = Arrays.asList(bw, other);
                String c = "onHypixel=" + onHypixel + " bedwars=" + bwPhase + "/" + bwAlerts
                        + " other=" + otherPhase + "/" + otherAlerts;

                Fake match = bwPhase == GamePhase.MATCH ? bw : otherPhase == GamePhase.MATCH ? other : null;
                Fake lookup = bwPhase != GamePhase.NONE ? bw : otherPhase != GamePhase.NONE ? other : bw;
                boolean matchAlerts = match != null && (match == bw ? bwAlerts : otherAlerts);

                assertSame("tab " + c, onHypixel ? match : null, gameFor(Surface.TAB, onHypixel, games));
                assertSame("nametag " + c, onHypixel ? match : null, gameFor(Surface.NAMETAG, onHypixel, games));
                assertSame("alert " + c, matchAlerts ? match : null,
                        gameFor(Surface.URCHIN_ALERT, onHypixel, games));
                assertSame("hover " + c, onHypixel ? lookup : null, gameFor(Surface.CHAT_HOVER, onHypixel, games));
                assertSame("command " + c, lookup, gameFor(Surface.STATS_COMMAND, onHypixel, games));
                assertSame("session " + c, match, gameFor(Surface.SESSION, onHypixel, games));
                assertSame("in game only " + c, match, gameFor(Surface.IN_GAME_ONLY, onHypixel, games));
                for (Surface s : Surface.values()) {
                    assertEquals(s + " " + c, gameFor(s, onHypixel, games) != null,
                            SurfaceGate.eligible(s, () -> onHypixel, games, READER));
                }
            }
    }

    @Test
    public void outsideEveryGameHoverAndTheCommandShowBedWars() {
        Fake bw = new Fake("bedwars", GamePhase.NONE);
        Fake other = new Fake("duels", GamePhase.NONE);
        List<Fake> games = Arrays.asList(bw, other);
        assertSame(bw, gameFor(Surface.CHAT_HOVER, true, games));
        assertSame(bw, gameFor(Surface.STATS_COMMAND, true, games));
        assertSame(bw, gameFor(Surface.STATS_COMMAND, false, games));
        for (Surface s : new Surface[]{Surface.TAB, Surface.NAMETAG, Surface.URCHIN_ALERT, Surface.SESSION,
                Surface.IN_GAME_ONLY}) {
            assertEquals(s.toString(), null, gameFor(s, true, games));
        }
    }

    @Test
    public void everySurfaceHasARule() {
        Fake bw = new Fake("bedwars", GamePhase.MATCH);
        for (Surface s : Surface.values()) {
            assertNotNull(s.toString(), gameFor(s, true, Collections.singletonList(bw)));
        }
    }

    /**
     * Today the alert asks {@code isSupportedBedwarsSurface()} before {@code isInActiveBedwarsGame()}, and the
     * first of these updates the overlay's eligibility memory ({@code LobbyExport.evaluate}) on every tick. The
     * gate keeps that: a game's alert permission is read before its match check, every time it is reached.
     */
    @Test
    public void theAlertReadsPermissionBeforeTheMatchCheck() {
        List<String> log = new ArrayList<String>();
        Fake bw = new Fake("bedwars", GamePhase.LOBBY, true, log);
        gameFor(Surface.URCHIN_ALERT, true, Collections.singletonList(bw));
        assertEquals(Arrays.asList("bedwars.alerts", "bedwars.inMatch"), log);

        log.clear();
        bw.alerts = false;
        bw.phase = GamePhase.MATCH;
        assertEquals(null, gameFor(Surface.URCHIN_ALERT, true, Collections.singletonList(bw)));
        assertEquals("bedwars.alerts", log.get(0));
    }

    /** Tab and nametag ask whether the player is on Hypixel before asking any game, as today. */
    @Test
    public void offHypixelTabAndNametagAskNoGame() {
        List<String> log = new ArrayList<String>();
        Fake bw = new Fake("bedwars", GamePhase.MATCH, true, log);
        gameFor(Surface.TAB, false, Collections.singletonList(bw));
        gameFor(Surface.NAMETAG, false, Collections.singletonList(bw));
        gameFor(Surface.CHAT_HOVER, false, Collections.singletonList(bw));
        assertEquals(Collections.<String>emptyList(), log);
    }
}

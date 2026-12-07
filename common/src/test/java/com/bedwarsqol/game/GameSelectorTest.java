package com.bedwarsqol.game;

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
import static org.junit.Assert.fail;

/**
 * Game seam, phase 4 (TASK A5, A10): which registered game a surface asks. {@code matchGame} is the first game in
 * a match, else none; {@code lookupGame} is the first game the player is anywhere in, else the first registered
 * (the default, Bed Wars), never null. Games are asked in registration order and only as far as needed.
 */
public class GameSelectorTest {

    /** A test game: a fixed phase and alert permission, counting how often each is read. */
    static final class Fake {
        final String id;
        GamePhase phase;
        boolean alerts;
        final List<String> log;

        Fake(String id, GamePhase phase, boolean alerts, List<String> log) {
            this.id = id;
            this.phase = phase;
            this.alerts = alerts;
            this.log = log;
        }

        Fake(String id, GamePhase phase) {
            this(id, phase, true, new ArrayList<String>());
        }

        @Override
        public String toString() {
            return id + "(" + phase + ")";
        }
    }

    /** Reads a {@link Fake}; the match check is {@code phase == MATCH}, as {@code GameModule.inMatch()}'s default. */
    static final GameSelector.Reader<Fake> READER = new GameSelector.Reader<Fake>() {
        @Override
        public GamePhase phase(Fake g) {
            g.log.add(g.id + ".phase");
            return g.phase;
        }

        @Override
        public boolean inMatch(Fake g) {
            g.log.add(g.id + ".inMatch");
            return g.phase == GamePhase.MATCH;
        }

        @Override
        public boolean alertsAllowed(Fake g) {
            g.log.add(g.id + ".alerts");
            return g.alerts;
        }
    };

    @Test
    public void matchGameIsTheFirstGameInAMatchElseNone() {
        for (GamePhase a : GamePhase.values()) {
            for (GamePhase b : GamePhase.values()) {
                Fake first = new Fake("a", a);
                Fake second = new Fake("b", b);
                List<Fake> games = Arrays.asList(first, second);
                Fake expected = a == GamePhase.MATCH ? first : b == GamePhase.MATCH ? second : null;
                assertSame(a + "/" + b, expected, GameSelector.matchGame(games, READER));
                assertEquals(a + "/" + b, expected != null, GameSelector.inMatch(games, READER));
            }
        }
    }

    @Test
    public void lookupGameIsTheFirstGameThePlayerIsInElseTheFirstRegistered() {
        for (GamePhase a : GamePhase.values()) {
            for (GamePhase b : GamePhase.values()) {
                Fake first = new Fake("a", a);
                Fake second = new Fake("b", b);
                List<Fake> games = Arrays.asList(first, second);
                Fake expected = a != GamePhase.NONE ? first : b != GamePhase.NONE ? second : first;
                assertSame(a + "/" + b, expected, GameSelector.lookupGame(games, READER));
            }
        }
    }

    @Test
    public void withOneGameLookupAlwaysPicksItAndMatchFollowsItsPhase() {
        for (GamePhase p : GamePhase.values()) {
            Fake only = new Fake("bedwars", p);
            List<Fake> games = Collections.singletonList(only);
            assertSame(only, GameSelector.lookupGame(games, READER));
            assertSame(p == GamePhase.MATCH ? only : null, GameSelector.matchGame(games, READER));
        }
    }

    @Test
    public void gamesAreAskedInOrderAndOnlyAsFarAsNeeded() {
        List<String> log = new ArrayList<String>();
        Fake first = new Fake("a", GamePhase.MATCH, true, log);
        Fake second = new Fake("b", GamePhase.MATCH, true, log);
        GameSelector.matchGame(Arrays.asList(first, second), READER);
        assertEquals(Collections.singletonList("a.inMatch"), log);

        log.clear();
        first.phase = GamePhase.LOBBY;
        GameSelector.lookupGame(Arrays.asList(first, second), READER);
        assertEquals(Collections.singletonList("a.phase"), log);

        log.clear();
        first.phase = GamePhase.NONE;
        second.phase = GamePhase.QUEUE;
        assertSame(second, GameSelector.lookupGame(Arrays.asList(first, second), READER));
        assertEquals(Arrays.asList("a.phase", "b.phase"), log);
    }

    @Test
    public void lookupNeedsAtLeastOneGame() {
        try {
            GameSelector.lookupGame(Collections.<Fake>emptyList(), READER);
            fail("an empty registry has no default game");
        } catch (IllegalArgumentException expected) {
            // the registry always holds Bed Wars
        }
        assertNull(GameSelector.matchGame(Collections.<Fake>emptyList(), READER));
        assertFalse(GameSelector.inMatch(Collections.<Fake>emptyList(), READER));
    }

    @Test
    public void bedWarsPhaseMapsTodaysPredicatesInOrder() {
        // active -> MATCH, else queue -> QUEUE, else in Bed Wars -> LOBBY, else NONE
        for (boolean inBedwars : new boolean[]{false, true}) {
            for (boolean queue : new boolean[]{false, true}) {
                for (boolean active : new boolean[]{false, true}) {
                    GamePhase expected = active ? GamePhase.MATCH
                            : queue ? GamePhase.QUEUE
                            : inBedwars ? GamePhase.LOBBY
                            : GamePhase.NONE;
                    GameSnapshot snap = new GameSnapshot(true, GamePlace.NONE, null, null,
                            inBedwars, queue, active, false);
                    assertEquals(inBedwars + "/" + queue + "/" + active, expected, snap.bedwarsPhase());
                }
            }
        }
    }

    @Test
    public void bedWarsPhaseStopsAtTheFirstTruePredicate() {
        final List<String> asked = new ArrayList<String>();
        GamePhase p = GameSnapshot.bedwarsPhase(
                () -> { asked.add("active"); return true; },
                () -> { asked.add("queue"); return true; },
                () -> { asked.add("inBedwars"); return true; });
        assertEquals(GamePhase.MATCH, p);
        assertEquals(Collections.singletonList("active"), asked);

        asked.clear();
        p = GameSnapshot.bedwarsPhase(
                () -> { asked.add("active"); return false; },
                () -> { asked.add("queue"); return false; },
                () -> { asked.add("inBedwars"); return true; });
        assertEquals(GamePhase.LOBBY, p);
        assertEquals(Arrays.asList("active", "queue", "inBedwars"), asked);
    }

    @Test
    public void aSnapshotIsImmutable() {
        List<String> lines = new ArrayList<String>(Arrays.asList("Mode: Doubles", "Map: Lighthouse"));
        GamePlace place = new GamePlace("BEDWARS", null, null, "bedwarslobby3");
        GameSnapshot snap = new GameSnapshot(true, place, "BED WARS", lines, true, true, false, true);
        lines.clear();
        assertEquals(Arrays.asList("Mode: Doubles", "Map: Lighthouse"), snap.sidebarLines());
        try {
            snap.sidebarLines().add("x");
            fail("sidebar lines must not be writable");
        } catch (UnsupportedOperationException expected) {
            // immutable
        }
        assertTrue(snap.onHypixel());
        assertSame(place, snap.place());
        assertEquals("BED WARS", snap.sidebarTitle());
        assertTrue(snap.inBedwars());
        assertTrue(snap.inBedwarsQueue());
        assertFalse(snap.inActiveBedwarsGame());
        assertTrue(snap.supportedBedwarsSurface());
        assertEquals(GamePhase.QUEUE, snap.bedwarsPhase());

        GameSnapshot empty = new GameSnapshot(false, null, null, null, false, false, false, false);
        assertSame(GamePlace.NONE, empty.place());
        assertEquals(Collections.<String>emptyList(), empty.sidebarLines());
        assertEquals(GamePhase.NONE, empty.bedwarsPhase());
    }
}

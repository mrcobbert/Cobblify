package com.bedwarsqol.game;

import com.bedwarsqol.feature.HypixelLocationCodec;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** TASK A7: the place tracker keeps the server's last location for the world it arrived in, and nothing longer. */
public class PlaceTrackerTest {

    private static HypixelLocationCodec.Location game() {
        return new HypixelLocationCodec.Location("mini123A", "BEDWARS", null, "BEDWARS_EIGHT_TWO", "Lighthouse");
    }

    private static HypixelLocationCodec.Location lobby() {
        return new HypixelLocationCodec.Location("dynamiclobby7", "BEDWARS", "bedwarslobby3", null, null);
    }

    @Test
    public void aNewTrackerKnowsNoPlace() {
        PlaceTracker t = new PlaceTracker();
        assertSame(GamePlace.NONE, t.current());
        assertNull(GamePlace.NONE.serverType());
        assertNull(GamePlace.NONE.mode());
        assertNull(GamePlace.NONE.map());
        assertNull(GamePlace.NONE.lobbyName());
        assertFalse(GamePlace.NONE.isType("BEDWARS"));
        assertFalse("no known place is not a lobby", GamePlace.NONE.isLobby());
        assertFalse("an all-empty place is not a lobby either",
                new GamePlace(null, null, null, null).isLobby());
    }

    @Test
    public void aLocationSetsTypeModeAndMapForTheCurrentWorld() {
        PlaceTracker t = new PlaceTracker();
        Object world = new Object();
        t.onTick(world);
        t.onLocation(world, game());
        GamePlace p = t.current();
        assertEquals("BEDWARS", p.serverType());
        assertEquals("BEDWARS_EIGHT_TWO", p.mode());
        assertEquals("Lighthouse", p.map());
        assertNull(p.lobbyName());
        assertTrue(p.isType("BEDWARS"));
        assertFalse(p.isType("DUELS"));
        assertFalse(p.isType(null));
        assertFalse(p.isLobby());

        t.onTick(world);
        t.onTick(world);
        assertEquals("the place lasts while the world does", p, t.current());
    }

    @Test
    public void aLocationBeforeTheFirstTickOfItsWorldIsKept() {
        PlaceTracker t = new PlaceTracker();
        Object world = new Object();
        t.onLocation(world, game());
        t.onTick(world);
        assertEquals("BEDWARS_EIGHT_TWO", t.current().mode());
    }

    @Test
    public void aWorldChangeClearsThePlace() {
        PlaceTracker t = new PlaceTracker();
        Object first = new Object();
        Object second = new Object();
        t.onTick(first);
        t.onLocation(first, game());
        t.onTick(second);
        assertSame(GamePlace.NONE, t.current());
        t.onTick(second);
        assertSame("a cleared place stays cleared", GamePlace.NONE, t.current());
        t.onTick(first);
        assertSame("going back to the old world object does not bring the old place back", GamePlace.NONE,
                t.current());

        t.onLocation(first, game());
        t.onTick(null);
        assertSame("leaving the server clears it too", GamePlace.NONE, t.current());
    }

    @Test
    public void aLocationForAnotherWorldIsDroppedOnTheNextTick() {
        PlaceTracker t = new PlaceTracker();
        Object old = new Object();
        Object current = new Object();
        t.onTick(current);
        t.onLocation(old, game());
        t.onTick(current);
        assertSame(GamePlace.NONE, t.current());
    }

    @Test
    public void aReadForANewWorldBeforeItsFirstTickSeesNoPlace() {
        // Code review I1: a world switch, then a read (a chat line in the new world) before the end-of-tick onTick.
        PlaceTracker t = new PlaceTracker();
        Object a = new Object();
        Object b = new Object();
        t.onTick(a);
        t.onLocation(a, game());
        assertEquals("the place's own world reads it", "BEDWARS_EIGHT_TWO", t.current(a).mode());
        assertSame("another world reads nothing, before any tick of it", GamePlace.NONE, t.current(b));
        assertSame("and the old world's place is gone for good", GamePlace.NONE, t.current(a));
        assertSame(GamePlace.NONE, t.current());
        t.onTick(b);
        assertSame(GamePlace.NONE, t.current(b));
        t.onLocation(b, lobby());
        assertTrue("a location in the new world is read normally", t.current(b).isLobby());
        assertSame("no world reads nothing", GamePlace.NONE, t.current(null));
    }

    @Test
    public void aLobbyPacketReadsAsLobby() {
        PlaceTracker t = new PlaceTracker();
        Object world = new Object();
        t.onTick(world);
        t.onLocation(world, lobby());
        GamePlace p = t.current();
        assertTrue(p.isLobby());
        assertTrue(p.isType("BEDWARS"));
        assertEquals("bedwarslobby3", p.lobbyName());
        assertNull(p.mode());
        assertNull(p.map());
    }

    @Test
    public void aLaterLocationInTheSameWorldReplacesThePlace() {
        PlaceTracker t = new PlaceTracker();
        Object world = new Object();
        t.onTick(world);
        t.onLocation(world, lobby());
        t.onLocation(world, game());
        assertFalse(t.current().isLobby());
        assertEquals("Lighthouse", t.current().map());
    }

    @Test
    public void nullOrMalformedInputChangesNothing() {
        PlaceTracker t = new PlaceTracker();
        Object world = new Object();
        Object other = new Object();
        t.onTick(world);
        t.onLocation(world, game());
        GamePlace before = t.current();

        t.onLocation(world, null);
        assertSame(before, t.current());
        t.onLocation(world, HypixelLocationCodec.decodeLocation(new byte[]{1})); // truncated
        assertSame(before, t.current());
        t.onLocation(world, HypixelLocationCodec.decodeLocation(new byte[]{0, 3})); // error frame
        assertSame(before, t.current());
        t.onLocation(world, HypixelLocationCodec.decodeLocation(new byte[]{1, 2, 0})); // unknown version
        assertSame(before, t.current());
        t.onLocation(world, HypixelLocationCodec.decodeLocation(null));
        assertSame(before, t.current());

        t.onLocation(other, null);
        t.onTick(world);
        assertSame("a dropped packet does not move the place to another world", before, t.current());
    }

    @Test
    public void placesWithTheSameFieldsAreEqual() {
        GamePlace a = GamePlace.of(game());
        GamePlace b = GamePlace.of(game());
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertFalse(a.equals(GamePlace.of(lobby())));
        assertSame(GamePlace.NONE, GamePlace.of(null));
        assertTrue(a.toString().contains("Lighthouse"));
    }
}

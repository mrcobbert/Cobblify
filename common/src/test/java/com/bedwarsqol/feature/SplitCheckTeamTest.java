package com.bedwarsqol.feature;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Who the Teammate Returning (CHECK) scan treats as a teammate (code review round 1 I2): Split's latched own colour
 * when it is known, otherwise the live board colour, as CHECK did before the Split engine (TASK D3).
 */
public class SplitCheckTeamTest {

    @Test
    public void latchedOwnColourWinsWhenKnown() {
        assertEquals('c', SplitCheckTeam.ownColour('c', '7'));   // own prefix grey while dead: latch keeps red
        assertEquals('c', SplitCheckTeam.ownColour('c', (char) 0));
        assertEquals('c', SplitCheckTeam.ownColour('C', 'c'));
    }

    @Test
    public void liveOwnColourWhenTheLatchIsUnknown() {
        assertEquals('7', SplitCheckTeam.ownColour((char) 0, '7'));   // Gray-team player after a reconnect
        assertEquals('9', SplitCheckTeam.ownColour((char) 0, '9'));
        assertEquals('b', SplitCheckTeam.ownColour((char) 0, 'B'));     // lower-cased, as before
        assertEquals(0, SplitCheckTeam.ownColour((char) 0, (char) 0));
    }

    /** The I2 scenario: reconnected as a real Gray-team player, the latch stays unknown, a Gray teammate is scanned. */
    @Test
    public void grayTeamReconnectStillScansTheGrayTeammate() {
        assertTrue(SplitCheckTeam.scans('7', (char) 0, '7', false));
        assertFalse(SplitCheckTeam.scans('9', (char) 0, '7', false));
        assertFalse(SplitCheckTeam.scans((char) 0, (char) 0, '7', false));
        assertFalse("no own colour at all: nobody", SplitCheckTeam.scans('7', (char) 0, (char) 0, false));
    }

    @Test
    public void withALatchedColourTheLatchMustAgree() {
        assertTrue(SplitCheckTeam.scans('c', 'c', '7', true));
        assertFalse("latch disagrees", SplitCheckTeam.scans('c', 'c', 'c', false));
        assertFalse("a dead teammate's grey skips them", SplitCheckTeam.scans('7', 'c', '7', true));
        assertFalse(SplitCheckTeam.scans('9', 'c', 'c', true));
        assertTrue(SplitCheckTeam.scans('C', 'c', 'c', true));
    }
}

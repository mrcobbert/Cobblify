package com.bedwarsqol.feature.ping;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** The Ping HUD's number (PLAN 2026-12-04-ping, Display; plan-2 I1). */
public class PingDisplayTest {

    @Test
    public void freshMeasuredReadingWins() {
        assertEquals("42", PingDisplay.text(false, true, 1, 42));
        assertEquals("42", PingDisplay.text(false, true, 90, 42));
        assertEquals("42", PingDisplay.text(false, false, 0, 42));
    }

    @Test
    public void aMeasuredOneIsRealAndShown() {
        assertEquals("1", PingDisplay.text(false, true, 1, 1));
    }

    @Test
    public void tabValueOnlyAboveOne() {
        assertEquals("57", PingDisplay.text(false, true, 57, -1));
        assertEquals("2", PingDisplay.text(false, true, 2, -1));
        assertEquals("--", PingDisplay.text(false, true, 1, -1));
        assertEquals("--", PingDisplay.text(false, true, 0, -1));
        assertEquals("--", PingDisplay.text(false, true, -1, -1));
        assertEquals("--", PingDisplay.text(false, false, 57, -1));
    }

    @Test
    public void singleplayerIsDashes() {
        assertEquals("--", PingDisplay.text(true, true, 57, 42));
    }
}

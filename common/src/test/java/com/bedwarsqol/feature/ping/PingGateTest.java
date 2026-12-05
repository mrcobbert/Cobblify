package com.bedwarsqol.feature.ping;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Every input of the Ping prober's gate closes it on its own (PLAN 2026-12-04-ping, hard rule 1; plan-1 B1). */
public class PingGateTest {

    private static PingGate.Inputs open() {
        return PingGate.Inputs.allOpen(100_000);
    }

    @Test
    public void allOpenPasses() {
        assertTrue(PingGate.open(open()));
    }

    @Test
    public void nullIsClosed() {
        assertFalse(PingGate.open(null));
    }

    @Test
    public void notDrawnWithinASecondCloses() {
        PingGate.Inputs i = open();
        i.lastDrawnAt = i.now - 1_000;
        assertTrue(PingGate.open(i));
        i.lastDrawnAt = i.now - 1_001;
        assertFalse(PingGate.open(i));
        i.lastDrawnAt = Long.MIN_VALUE;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void moduleOffCloses() {
        PingGate.Inputs i = open();
        i.moduleOn = false;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void f1Closes() {
        PingGate.Inputs i = open();
        i.hideGui = true;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void f3Closes() {
        PingGate.Inputs i = open();
        i.debugInfo = true;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void tabKeyDownClosesEvenBeforeTheHudNoticed() {
        PingGate.Inputs i = open();
        i.tabKeyDown = true;
        i.tabHidesHud = false; // last frame still drew with tab up
        assertFalse(PingGate.open(i));
    }

    @Test
    public void tabHidingTheHudCloses() {
        PingGate.Inputs i = open();
        i.tabHidesHud = true;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void cleanViewCloses() {
        PingGate.Inputs i = open();
        i.cleanView = true;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void menuCloses() {
        PingGate.Inputs i = open();
        i.menuOpen = true;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void noWorldCloses() {
        PingGate.Inputs i = open();
        i.inWorld = false;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void singleplayerCloses() {
        PingGate.Inputs i = open();
        i.singleplayer = true;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void lanCloses() {
        PingGate.Inputs i = open();
        i.lan = true;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void noServerDataCloses() {
        PingGate.Inputs i = open();
        i.hasServerData = false;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void closedChannelCloses() {
        PingGate.Inputs i = open();
        i.channelOpen = false;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void unresolvedAddressCloses() {
        PingGate.Inputs i = open();
        i.resolvedAddress = false;
        assertFalse(PingGate.open(i));
    }

    @Test
    public void rewindPlaybackCloses() {
        PingGate.Inputs i = open();
        i.rewindPlaying = true;
        assertFalse(PingGate.open(i));
    }
}

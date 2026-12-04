package com.bedwarsqol.feature.chat;

import org.junit.Test;

import static com.bedwarsqol.feature.chat.ChatLink.Step.DEAD;
import static com.bedwarsqol.feature.chat.ChatLink.Step.MUTED;
import static com.bedwarsqol.feature.chat.ChatLink.Step.NONE;
import static com.bedwarsqol.feature.chat.ChatLink.Step.PING;
import static org.junit.Assert.assertEquals;

/**
 * Socket liveness on a fake clock (PLAN 2026-12-01 Amendments 5, 9, 18): a protocol ping every 30 s, dead after
 * 75 s with nothing read (a pong counts), and a close while playback is muted.
 */
public class ChatLinkTest {

    @Test
    public void theCheckRunsEveryFiveSeconds() {
        assertEquals(5_000L, ChatLink.CHECK_EVERY_MS);
    }

    @Test
    public void pingsEveryThirtySecondsSinceTheLastPing() {
        ChatLink link = new ChatLink(0);
        assertEquals(NONE, link.check(25_000, false));
        assertEquals(PING, link.check(30_000, false));
        link.onRead(31_000); // the pong
        assertEquals(NONE, link.check(35_000, false));
        assertEquals(NONE, link.check(55_000, false));
        link.onRead(58_000); // reads do not push the next ping back
        assertEquals(PING, link.check(60_000, false));
        assertEquals(NONE, link.check(65_000, false));
    }

    @Test
    public void silenceForSeventyFiveSecondsIsDead() {
        ChatLink link = new ChatLink(0);
        assertEquals(PING, link.check(30_000, false));
        assertEquals(PING, link.check(60_000, false));
        assertEquals(NONE, link.check(75_000, false));
        assertEquals(DEAD, link.check(75_001, false));
    }

    @Test
    public void aPongResetsLiveness() {
        ChatLink link = new ChatLink(0);
        link.check(30_000, false);
        link.onRead(70_000);
        assertEquals(PING, link.check(80_000, false)); // 50 s since the last ping
        assertEquals(NONE, link.check(100_000, false));
        assertEquals(PING, link.check(110_000, false));
        assertEquals(PING, link.check(140_000, false));
        assertEquals("75 s after the pong", NONE, link.check(145_000, false));
        assertEquals(DEAD, link.check(145_001, false));
        assertEquals(70_000L, link.lastReadMs());
    }

    @Test
    public void mutedClosesFirst() {
        ChatLink link = new ChatLink(0);
        assertEquals(MUTED, link.check(1_000, true));
        assertEquals(MUTED, link.check(200_000, true));
    }
}

package com.bedwarsqol.feature;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PartyRefreshPolicyTest {

    private static final HypixelPartyCodec.Reply OK =
            HypixelPartyCodec.Reply.ok(false, Collections.<HypixelPartyCodec.Member>emptyList());

    private static HypixelPartyCodec.Reply err(int id) {
        return HypixelPartyCodec.Reply.error(id);
    }

    /** Ticks every 50 ms over [from, to) on Hypixel, unmuted; returns the send times. */
    private static List<Long> run(PartyRefreshPolicy p, long from, long to) {
        List<Long> sent = new ArrayList<>();
        for (long t = from; t < to; t += 50) {
            if (p.tick(t, true, false)) sent.add(t);
        }
        return sent;
    }

    private static List<Long> times(long... t) {
        List<Long> out = new ArrayList<>();
        for (long v : t) out.add(v);
        return out;
    }

    private static PartyRefreshPolicy helloAndFirstSend() {
        PartyRefreshPolicy p = new PartyRefreshPolicy();
        p.onHello();
        assertTrue(p.tick(0, true, false));
        return p;
    }

    @Test
    public void nothingIsSentBeforeHello() {
        PartyRefreshPolicy p = new PartyRefreshPolicy();
        p.onLocation();
        p.onPartyChatSignal();
        assertEquals(times(), run(p, 0, 130_000));
        p.onHello();
        assertTrue(p.tick(130_000, true, false));
    }

    @Test
    public void helloSendsAtOnceAndPollsEverySixtySeconds() {
        PartyRefreshPolicy p = new PartyRefreshPolicy();
        p.onHello();
        assertEquals(times(0, 60_000, 120_000), run(p, 0, 170_000));
    }

    @Test
    public void locationAndChatSignalEachScheduleARequest() {
        PartyRefreshPolicy p = helloAndFirstSend();
        p.onLocation();
        assertEquals(times(5_000), run(p, 50, 10_000));
        p.onPartyChatSignal();
        assertTrue(p.tick(10_000, true, false));
        // The poll counts from the last send.
        assertEquals(times(70_000), run(p, 10_050, 71_000));
    }

    @Test
    public void triggersInsideTheCooldownCoalesceIntoOneSendAtItsEnd() {
        PartyRefreshPolicy p = helloAndFirstSend();
        List<Long> sent = new ArrayList<>();
        for (long t = 50; t < 20_000; t += 50) {
            if (t == 1_000) p.onLocation();
            if (t == 2_000) p.onPartyChatSignal();
            if (t == 4_950) p.onHello();
            if (p.tick(t, true, false)) sent.add(t);
        }
        assertEquals(times(5_000), sent);
    }

    @Test
    public void nothingIsSentOffHypixelOrWhilePlaybackIsMuted() {
        PartyRefreshPolicy p = new PartyRefreshPolicy();
        p.onHello();
        for (long t = 0; t < 130_000; t += 50) {
            assertFalse(p.tick(t, false, false));
            assertFalse(p.tick(t, true, true));
        }
        // The pending trigger goes out once both clear.
        assertTrue(p.tick(130_000, true, false));
    }

    @Test
    public void retryableErrorsRetryOnceAfterTheCooldownThenWait() {
        int[] retryable = {HypixelPartyCodec.ERROR_RATE_LIMITED, HypixelPartyCodec.ERROR_INTERNAL_SERVER_ERROR,
                0, 7, 300};
        for (int id : retryable) {
            PartyRefreshPolicy p = helloAndFirstSend();
            p.onReply(err(id), 200);
            assertEquals("id " + id, times(5_000), run(p, 50, 5_100));
            p.onReply(err(id), 5_300);                      // the retry failed too: no second retry
            assertEquals("id " + id, times(65_000), run(p, 5_100, 65_100)); // next poll counts from the retry
            assertFalse(p.disabled());
        }
    }

    @Test
    public void aNewTriggerAfterAnExhaustedRetryGetsItsOwnRetry() {
        PartyRefreshPolicy p = helloAndFirstSend();
        p.onReply(err(HypixelPartyCodec.ERROR_RATE_LIMITED), 100);
        assertTrue(p.tick(5_000, true, false));
        p.onReply(err(HypixelPartyCodec.ERROR_RATE_LIMITED), 5_100);
        assertEquals(times(), run(p, 5_050, 20_000));
        p.onPartyChatSignal();
        assertTrue(p.tick(20_000, true, false));
        p.onReply(err(HypixelPartyCodec.ERROR_RATE_LIMITED), 20_100);
        assertEquals(times(25_000), run(p, 20_050, 30_000));
    }

    @Test
    public void aFailedPollIsRetriedOnce() {
        PartyRefreshPolicy p = helloAndFirstSend();
        p.onReply(OK, 100);
        assertEquals(times(60_000), run(p, 50, 60_050));
        p.onReply(err(HypixelPartyCodec.ERROR_INTERNAL_SERVER_ERROR), 60_100);
        assertEquals(times(65_000), run(p, 60_050, 70_000));
    }

    private static final int[] TERMINAL = {HypixelPartyCodec.ERROR_DISABLED,
            HypixelPartyCodec.ERROR_NO_LONGER_SUPPORTED, HypixelPartyCodec.ERROR_INVALID_PACKET_VERSION};

    @Test
    public void twoConsecutiveTerminalErrorsForOurRequestsDisableUntilReset() {
        for (int id : TERMINAL) {
            PartyRefreshPolicy p = helloAndFirstSend();
            p.onReply(err(id), 4_999);                      // still in flight (sent under 5 s ago)
            assertFalse("id " + id + ": one terminal error", p.disabled());
            assertEquals("id " + id, times(60_000), run(p, 50, 60_050)); // no retry: the poll asks again
            p.onReply(err(id), 60_100);                     // the second, for our next request
            assertTrue("id " + id, p.disabled());
            p.onLocation();
            p.onPartyChatSignal();
            p.onHello();
            assertEquals("id " + id, times(), run(p, 60_150, 200_000));
            p.reset();
            assertFalse(p.disabled());
            p.onHello();
            assertTrue(p.tick(200_000, true, false));
        }
    }

    /**
     * Code review round 1, O3: another mod asks for {@code party_info} v1 just before us and Hypixel's
     * NO_LONGER_SUPPORTED for it lands while ours is in flight. One such error must not stop us.
     */
    @Test
    public void anotherModsV1ErrorWhileOursIsInFlightDoesNotDisable() {
        PartyRefreshPolicy p = helloAndFirstSend();
        p.onReply(err(HypixelPartyCodec.ERROR_NO_LONGER_SUPPORTED), 100); // theirs, read as ours
        p.onReply(OK, 200);                                               // ours
        assertFalse(p.disabled());
        p.onLocation();
        assertEquals(times(5_000), run(p, 50, 5_050));
        // It happens again on the next trigger: still one error per request, never two in a row.
        p.onReply(err(HypixelPartyCodec.ERROR_NO_LONGER_SUPPORTED), 5_100);
        p.onReply(OK, 5_200);
        assertFalse(p.disabled());
        assertEquals(times(65_000), run(p, 5_050, 65_050));
    }

    @Test
    public void aSuccessOrANonTerminalOutcomeBetweenTerminalErrorsResetsTheCount() {
        HypixelPartyCodec.Reply[] between = {OK, err(HypixelPartyCodec.ERROR_RATE_LIMITED),
                err(HypixelPartyCodec.ERROR_INTERNAL_SERVER_ERROR), err(7)};
        for (HypixelPartyCodec.Reply mid : between) {
            String why = mid.success ? "success" : "error " + mid.errorId;
            PartyRefreshPolicy p = helloAndFirstSend();
            p.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 100);          // 1
            p.onLocation();
            assertTrue(why, p.tick(5_000, true, false));
            p.onReply(mid, 5_100);                                          // resets
            p.onLocation();
            assertTrue(why, p.tick(10_000, true, false));
            p.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 10_100);       // 1 again
            assertFalse(why, p.disabled());
            p.onLocation();
            assertTrue(why, p.tick(15_000, true, false));
            p.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 15_100);       // 2 in a row
            assertTrue(why, p.disabled());
        }
        // A success from another mod (nothing of ours in flight) resets it too.
        PartyRefreshPolicy p = helloAndFirstSend();
        p.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 100);
        p.onReply(OK, 30_000);
        assertTrue(p.tick(60_000, true, false));
        p.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 60_100);
        assertFalse(p.disabled());
    }

    @Test
    public void terminalErrorsNotOursNeitherCountNorReset() {
        PartyRefreshPolicy p = helloAndFirstSend();
        p.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 100);              // ours: 1
        p.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 200);              // answered already: ignored
        p.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 30_000);           // nothing in flight: ignored
        assertFalse(p.disabled());
        assertTrue(p.tick(60_000, true, false));
        p.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 60_100);           // ours: 2
        assertTrue(p.disabled());

        PartyRefreshPolicy q = helloAndFirstSend();
        q.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 100);
        q.reset();                                                          // a new connection
        q.onHello();
        assertTrue(q.tick(200_000, true, false));
        q.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 200_100);
        assertFalse(q.disabled());
    }

    @Test
    public void terminalErrorsWithNothingOfOursInFlightAreIgnored() {
        // Before our first send.
        PartyRefreshPolicy p = new PartyRefreshPolicy();
        p.onHello();
        p.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 0);
        assertFalse(p.disabled());
        assertTrue(p.tick(0, true, false));

        // Five seconds or more after our send.
        p.onReply(err(HypixelPartyCodec.ERROR_DISABLED), 5_000);
        assertFalse(p.disabled());

        // After a reply already answered our send.
        PartyRefreshPolicy q = helloAndFirstSend();
        q.onReply(OK, 100);
        q.onReply(err(HypixelPartyCodec.ERROR_NO_LONGER_SUPPORTED), 200);
        assertFalse(q.disabled());
        assertEquals(times(60_000), run(q, 50, 61_000));
    }

    @Test
    public void retryableErrorsWithNothingOfOursInFlightDoNotRetry() {
        PartyRefreshPolicy p = helloAndFirstSend();
        p.onReply(OK, 100);
        p.onReply(err(HypixelPartyCodec.ERROR_RATE_LIMITED), 2_000);    // another mod's request
        assertEquals(times(60_000), run(p, 50, 61_000));
    }

    @Test
    public void resetForgetsHelloAndPendingWork() {
        PartyRefreshPolicy p = helloAndFirstSend();
        p.onLocation();
        p.reset();
        assertEquals(times(), run(p, 50, 130_000));
        p.onHello();
        assertTrue(p.tick(130_000, true, false));
    }
}

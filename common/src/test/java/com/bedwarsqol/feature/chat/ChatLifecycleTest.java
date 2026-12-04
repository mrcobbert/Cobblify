package com.bedwarsqol.feature.chat;

import com.bedwarsqol.stats.ChatAuthClient;
import com.google.gson.JsonElement;
import org.junit.Before;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.function.LongSupplier;

import static com.bedwarsqol.feature.chat.ChatLifecycle.Action.AUTH;
import static com.bedwarsqol.feature.chat.ChatLifecycle.Action.CONNECT;
import static com.bedwarsqol.feature.chat.ChatLifecycle.Action.DISCONNECT;
import static com.bedwarsqol.feature.chat.ChatLifecycle.Action.IDLE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The client lifecycle (TASK C5, C6, C8; PLAN "ChatLifecycle", Amendments 8, 11, 19): when it authenticates,
 * connects and disconnects, the backoff and its jitter, and one tested row per close code, HTTP status and auth
 * outcome.
 */
public class ChatLifecycleTest {

    private static final long HOUR = 3600_000L;

    /** nextDouble() gives a fixed value: 0.5 is no jitter, 0 is -20%, just under 1 is +20%. */
    private static final class FixedRandom extends Random {
        double value = 0.5;

        @Override
        public double nextDouble() {
            return value;
        }
    }

    private long now;
    private FixedRandom random;
    private ChatLifecycle life;

    @Before
    public void setUp() {
        now = 1_000_000L;
        random = new FixedRandom();
        life = new ChatLifecycle(new LongSupplier() {
            @Override
            public long getAsLong() {
                return now;
            }
        }, random);
    }

    /** On Hypixel, in a world, 10 s after the connect, not muted, Party on, Global off. */
    private ChatLifecycle.Action tick() {
        return life.tick(true, true, 10_000, false, true, false);
    }

    private ChatAuthClient.Result okTicket() {
        return ChatAuthClient.Result.ok("ticket-abc", "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", "Alice", now + 12 * HOUR,
                12 * HOUR);
    }

    /** Drives to an open socket and returns its generation. */
    private int open() {
        assertEquals(AUTH, tick());
        life.onAuthResult(okTicket());
        assertEquals(CONNECT, tick());
        int gen = life.generation();
        life.onOpen(gen);
        assertEquals(ChatLifecycle.Socket.OPEN, life.socket());
        return gen;
    }

    // ------------------------------------------------------------------ auth timing (C5)

    @Test
    public void authRunsOnlyOnHypixelInAWorldAtLeastFiveSecondsAfterTheConnect() {
        assertEquals("off Hypixel", IDLE, life.tick(false, true, 10_000, false, true, false));
        assertEquals("no world", IDLE, life.tick(true, false, 10_000, false, true, false));
        assertEquals("4.999 s after connect", IDLE, life.tick(true, true, 4_999, false, true, false));
        assertEquals(AUTH, life.tick(true, true, 5_000, false, true, false));
        assertEquals("one attempt at a time", IDLE, tick());
        assertTrue(life.authInFlight());
    }

    @Test
    public void noAuthWhileMutedOrWithBothTogglesOff() {
        assertEquals(IDLE, life.tick(true, true, 10_000, true, true, true));
        assertEquals(IDLE, life.tick(true, true, 10_000, false, false, false));
        assertEquals("Global alone is enough", AUTH, life.tick(true, true, 10_000, false, false, true));
    }

    @Test
    public void aTicketConnectsAndTheTicketIsHandedOver() {
        assertEquals(AUTH, tick());
        life.onAuthResult(okTicket());
        assertFalse(life.authInFlight());
        assertEquals(CONNECT, tick());
        assertEquals("ticket-abc", life.ticket());
        assertEquals(ChatLifecycle.Socket.CONNECTING, life.socket());
        assertEquals("waits for the handshake", IDLE, tick());
        life.onOpen(life.generation());
        assertEquals(IDLE, tick());
    }

    @Test
    public void bothTogglesOffNeverConnects() {
        assertEquals(AUTH, tick());
        life.onAuthResult(okTicket());
        assertEquals(IDLE, life.tick(true, true, 10_000, false, false, false));
        assertEquals(ChatLifecycle.Socket.CLOSED, life.socket());
    }

    // ------------------------------------------------------------------ disconnect rules (C6, C8)

    @Test
    public void playbackDisconnectsAtOnceAndBlocksReconnects() {
        open();
        assertEquals(DISCONNECT, life.tick(true, true, 10_000, true, true, false));
        assertEquals(ChatLifecycle.Socket.CLOSED, life.socket());
        assertEquals(IDLE, life.tick(true, true, 10_000, true, true, false));
        assertEquals("resumes after playback", CONNECT, tick());
    }

    @Test
    public void bothTogglesOffDisconnectsAtOnce() {
        open();
        assertEquals(DISCONNECT, life.tick(true, true, 10_000, false, false, false));
        assertEquals(IDLE, life.tick(true, true, 10_000, false, false, false));
    }

    @Test
    public void leavingHypixelDisconnectsAfterThirtySeconds() {
        open();
        assertEquals(IDLE, life.tick(false, false, 0, false, true, false));
        now += 29_999;
        assertEquals(IDLE, life.tick(false, true, 0, false, true, false));
        now += 1;
        assertEquals(DISCONNECT, life.tick(false, true, 0, false, true, false));
        assertEquals("no reconnect off Hypixel", IDLE, life.tick(false, true, 60_000, false, true, false));
        assertEquals(CONNECT, tick());
    }

    @Test
    public void comingBackWithinThirtySecondsKeepsTheSocket() {
        open();
        assertEquals(IDLE, life.tick(false, false, 0, false, true, false));
        now += 20_000;
        assertEquals(IDLE, life.tick(true, false, 0, false, true, false));
        now += 20_000;
        assertEquals(IDLE, life.tick(false, false, 0, false, true, false));
        now += 29_000;
        assertEquals("the grace restarts at each leave", IDLE, life.tick(false, false, 0, false, true, false));
    }

    @Test
    public void ticketExpiryDisconnectsThenReAuthenticates() {
        open();
        now += 12 * HOUR - 60_001;
        assertEquals(IDLE, tick());
        now += 1;
        assertEquals("a minute before expiry", DISCONNECT, tick());
        assertNull(life.ticket());
        assertEquals(AUTH, tick());
    }

    /**
     * Code review 1, O3: the ticket's life is the relay's (12 h) measured on this clock, whatever the client's wall
     * clock says about {@code exp}. Here the client is 13 h ahead, so {@code exp} looks an hour old on arrival.
     */
    @Test
    public void aClientClockFarAheadOfTheRelayStillKeepsTheTicketForTwelveHours() {
        assertEquals(AUTH, tick());
        life.onAuthResult(ChatAuthClient.Result.ok("t", "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", "Alice", now - HOUR,
                12 * HOUR));
        assertEquals(CONNECT, tick());
        life.onOpen(life.generation());
        now += 4 * 60_000 + 1;
        assertEquals("no sign-in loop every 4 minutes", IDLE, tick());
        now += 12 * HOUR - 60_000 - (4 * 60_000 + 1) - 1;
        assertEquals(IDLE, tick());
        now += 1;
        assertEquals("a minute before the relay's 12 h", DISCONNECT, tick());
    }

    /** Code review 1, O3: a client clock behind the relay cannot stretch the ticket past the relay's 12 h either. */
    @Test
    public void aClientClockBehindTheRelayStillDropsTheTicketAtTwelveHours() {
        assertEquals(AUTH, tick());
        life.onAuthResult(ChatAuthClient.Result.ok("t", "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", "Alice",
                now + 25 * HOUR, 12 * HOUR));
        assertEquals(CONNECT, tick());
        life.onOpen(life.generation());
        now += 12 * HOUR - 60_000;
        assertEquals(DISCONNECT, tick());
    }

    /**
     * PLAN 2026-12-02 Amendment 13: the relay ends a ticket with the player certificate (min(12 h, keyExpires)) and
     * says how long it has left ({@code ttl}); the ticket is kept that long from its arrival on this clock, less the
     * 60 s margin, not a fixed 12 h.
     */
    @Test
    public void theTicketLivesTheRelaysTtlFromArrivalLessTheMargin() {
        assertEquals(AUTH, tick());
        life.onAuthResult(ChatAuthClient.Result.ok("t", "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", "Alice",
                now + 99 * HOUR, 8 * HOUR));
        assertEquals(CONNECT, tick());
        life.onOpen(life.generation());
        now += 8 * HOUR - 60_000 - 1;
        assertEquals(IDLE, tick());
        now += 1;
        assertEquals("a minute before the relay's 8 h", DISCONNECT, tick());
        assertNull(life.ticket());
        assertEquals(AUTH, tick());
    }

    /** A ttl over 12 h is held to the relay's documented maximum. */
    @Test
    public void aTtlOverTwelveHoursIsHeldToTwelve() {
        assertEquals(AUTH, tick());
        life.onAuthResult(ChatAuthClient.Result.ok("t", "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", "Alice",
                now + 99 * HOUR, 48 * HOUR));
        assertEquals(CONNECT, tick());
        life.onOpen(life.generation());
        now += 12 * HOUR - 60_000;
        assertEquals(DISCONNECT, tick());
    }

    /** A ticket with no more than the margin left is no ticket: back off (no sign-in loop), then sign in again. */
    @Test
    public void aTicketWithinTheMarginOfItsEndBacksOff() {
        assertEquals(AUTH, tick());
        life.onAuthResult(ChatAuthClient.Result.ok("t", "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", "Alice",
                now + 60_000, 60_000));
        assertNull(life.ticket());
        assertFalse(life.authInFlight());
        assertEquals(1, life.failures());
        assertEquals("backing off", IDLE, tick());
        now += 1_000;
        assertEquals(AUTH, tick());
    }

    // ------------------------------------------------------------------ backoff

    @Test
    public void backoffStartsAtOneSecondAndDoublesToFiveMinutes() {
        int gen = open();
        long[] expected = {1_000, 2_000, 4_000, 8_000, 16_000, 32_000, 64_000, 128_000, 256_000, 300_000, 300_000};
        for (long delay : expected) {
            life.onClosed(gen, 1006);
            assertEquals(IDLE, tick());
            now += delay - 1;
            assertEquals("still backing off before " + delay, IDLE, tick());
            now += 1;
            assertEquals("retries after " + delay, CONNECT, tick());
            gen = life.generation();
        }
    }

    @Test
    public void jitterIsPlusOrMinusTwentyPercent() {
        int gen = open();
        random.value = 0.0;
        life.onClosed(gen, 1006);
        assertEquals(now + 800, life.nextAttemptAt());
        now = life.nextAttemptAt();
        assertEquals(CONNECT, tick());
        random.value = 0.999_999_999;
        life.onClosed(life.generation(), 1006);
        assertEquals(now + 2_400, life.nextAttemptAt(), 1);
    }

    @Test
    public void seededJitterStaysInRange() {
        ChatLifecycle seeded = new ChatLifecycle(new LongSupplier() {
            @Override
            public long getAsLong() {
                return 0;
            }
        }, new Random(42));
        for (int failures = 1; failures <= 12; failures++) {
            long base = Math.min(1000L << (failures - 1), 300_000L);
            long d = seeded.backoffDelay(failures);
            assertTrue(failures + ": " + d, d >= base * 0.8 - 1 && d <= base * 1.2 + 1);
        }
    }

    @Test
    public void backoffResetsAfterSixtySecondsConnected() {
        int gen = open();
        for (int i = 0; i < 4; i++) {
            life.onClosed(gen, 1006);
            now = life.nextAttemptAt();
            assertEquals(CONNECT, tick());
            gen = life.generation();
            life.onOpen(gen);
        }
        assertEquals(4, life.failures());
        now += 59_999;
        tick();
        assertEquals("not yet stable", 4, life.failures());
        now += 1;
        tick();
        assertEquals(0, life.failures());
        life.onClosed(gen, 1006);
        assertEquals(now + 1_000, life.nextAttemptAt());
    }

    // ------------------------------------------------------------------ close codes (Amendment 8)

    @Test
    public void everyFixtureCloseCodeHasItsRow() {
        Map<Integer, String> expected = new HashMap<Integer, String>();
        expected.put(4001, "reauth");
        expected.put(4003, "stop:" + ChatLines.UNAVAILABLE);
        expected.put(4009, "stop:" + ChatLines.OTHER_GAME);
        expected.put(1008, "stop:");
        expected.put(1009, "stop:");
        for (Map.Entry<String, JsonElement> e : ChatFixture.object("closeCodes").entrySet()) {
            int code = Integer.parseInt(e.getKey());
            assertTrue("a row for " + code, expected.containsKey(code));
            setUp();
            int gen = open();
            life.onClosed(gen, code);
            String row = expected.get(code);
            if (row.startsWith("stop:")) {
                assertTrue(code + " stops", life.stopped());
                String notice = row.substring(5);
                assertEquals(code + " notice", notice.isEmpty() ? null : notice, life.pollNotice());
                assertNull("one notice", life.pollNotice());
                now += HOUR;
                assertEquals(code + " never reconnects", IDLE, tick());
            } else {
                assertFalse(life.stopped());
                assertNull("4001 drops the ticket", life.ticket());
                now = life.nextAttemptAt();
                assertEquals("4001 re-authenticates", AUTH, tick());
                life.onAuthResult(okTicket());
                assertEquals("then connects", CONNECT, tick());
            }
        }
    }

    @Test
    public void ordinaryClosesBackOffAndReconnectWithTheSameTicket() {
        for (int code : new int[]{1000, 1001, 1006, 1011, 4000}) {
            setUp();
            int gen = open();
            life.onClosed(gen, code);
            assertFalse(life.stopped());
            assertEquals("ticket-abc", life.ticket());
            assertEquals(IDLE, tick());
            now = life.nextAttemptAt();
            assertEquals(code + " reconnects", CONNECT, tick());
        }
    }

    @Test
    public void eventsFromAStaleChannelAreIgnored() {
        int old = open();
        assertEquals(DISCONNECT, life.tick(true, true, 10_000, true, true, false));
        life.onClosed(old, 4003);
        assertFalse("the close of the channel we dropped", life.stopped());
        assertEquals(CONNECT, tick());
        int fresh = life.generation();
        life.onOpen(old);
        assertEquals(ChatLifecycle.Socket.CONNECTING, life.socket());
        life.onRefused(old, 403);
        assertFalse(life.stopped());
        life.onOpen(fresh);
        assertEquals(ChatLifecycle.Socket.OPEN, life.socket());
    }

    // ------------------------------------------------------------------ /ws statuses (Amendment 19)

    @Test
    public void everyFixtureWsStatusHasItsRow() {
        Map<String, String> expected = new HashMap<String, String>();
        expected.put("101", "open");
        expected.put("401", "reauth");
        expected.put("403", "stop");
        expected.put("426", "backoff");
        expected.put("429", "backoff");
        expected.put("503", "backoff");
        JsonElement ws = ChatFixture.object("http").getAsJsonObject("statuses").get("ws");
        for (Map.Entry<String, JsonElement> e : ws.getAsJsonObject().entrySet()) {
            String row = expected.get(e.getKey());
            assertTrue("a row for /ws " + e.getKey(), row != null);
            if (row.equals("open")) {
                continue;
            }
            setUp();
            assertEquals(AUTH, tick());
            life.onAuthResult(okTicket());
            assertEquals(CONNECT, tick());
            life.onRefused(life.generation(), Integer.parseInt(e.getKey()));
            if (row.equals("stop")) {
                assertTrue(life.stopped());
                assertEquals(ChatLines.UNAVAILABLE, life.pollNotice());
                now += HOUR;
                assertEquals(IDLE, tick());
            } else if (row.equals("reauth")) {
                assertNull(life.ticket());
                now = life.nextAttemptAt();
                assertEquals(AUTH, tick());
            } else {
                assertEquals("ticket-abc", life.ticket());
                assertEquals(IDLE, tick());
                now = life.nextAttemptAt();
                assertEquals(CONNECT, tick());
            }
        }
    }

    @Test
    public void threeRefusalsOfFreshTicketsStopTheSession() {
        for (int i = 1; i <= 3; i++) {
            now = Math.max(now, life.nextAttemptAt());
            assertEquals("attempt " + i, AUTH, tick());
            life.onAuthResult(okTicket());
            assertEquals(CONNECT, tick());
            life.onRefused(life.generation(), 401);
            assertEquals(i == 3, life.stopped());
        }
        assertEquals(ChatLines.UNAVAILABLE, life.pollNotice());
    }

    @Test
    public void aRefusedTicketThatWorkedBeforeDoesNotCount() {
        int gen = open();
        life.onClosed(gen, 1006);
        now = life.nextAttemptAt();
        assertEquals(CONNECT, tick());
        life.onRefused(life.generation(), 401); // the key rotated: this ticket opened a socket before
        for (int i = 1; i <= 2; i++) {
            now = life.nextAttemptAt();
            assertEquals(AUTH, tick());
            life.onAuthResult(okTicket());
            assertEquals(CONNECT, tick());
            life.onRefused(life.generation(), 401);
        }
        assertFalse("only two fresh tickets were refused", life.stopped());
    }

    @Test
    public void aSuccessfulOpenResetsTheRefusalCount() {
        for (int i = 0; i < 2; i++) {
            now = Math.max(now, life.nextAttemptAt());
            assertEquals(AUTH, tick());
            life.onAuthResult(okTicket());
            assertEquals(CONNECT, tick());
            life.onRefused(life.generation(), 401);
        }
        now = life.nextAttemptAt();
        assertEquals(AUTH, tick());
        life.onAuthResult(okTicket());
        assertEquals(CONNECT, tick());
        life.onOpen(life.generation());
        life.onClosed(life.generation(), 4001);
        for (int i = 0; i < 2; i++) {
            now = life.nextAttemptAt();
            assertEquals(AUTH, tick());
            life.onAuthResult(okTicket());
            assertEquals(CONNECT, tick());
            life.onRefused(life.generation(), 401);
        }
        assertFalse(life.stopped());
    }

    // ------------------------------------------------------------------ auth outcomes (Amendments 11, 19)

    @Test
    public void everyAuthOutcomeHasItsRow() {
        Map<ChatAuthClient.Outcome, String> expected = new HashMap<ChatAuthClient.Outcome, String>();
        expected.put(ChatAuthClient.Outcome.OK, "connect");
        expected.put(ChatAuthClient.Outcome.BANNED, "stop:" + ChatLines.BANNED);
        expected.put(ChatAuthClient.Outcome.JOIN_REFUSED, "stop:" + ChatLines.ACCOUNT);
        expected.put(ChatAuthClient.Outcome.REJECTED, "backoff");
        expected.put(ChatAuthClient.Outcome.UNAVAILABLE, "backoff");
        expected.put(ChatAuthClient.Outcome.JOIN_UNAVAILABLE, "backoff");
        expected.put(ChatAuthClient.Outcome.MUTED, "retry");
        expected.put(ChatAuthClient.Outcome.DISCARDED, "retry");
        for (ChatAuthClient.Outcome o : ChatAuthClient.Outcome.values()) {
            String row = expected.get(o);
            assertTrue("a row for " + o, row != null);
            setUp();
            assertEquals(AUTH, tick());
            life.onAuthResult(o == ChatAuthClient.Outcome.OK ? okTicket() : ChatAuthClient.Result.failed(o, 0));
            assertFalse(life.authInFlight());
            if (row.equals("connect")) {
                assertEquals(CONNECT, tick());
            } else if (row.startsWith("stop:")) {
                assertTrue(o + " stops", life.stopped());
                assertEquals(row.substring(5), life.pollNotice());
                assertNull(life.pollNotice());
                now += HOUR;
                assertEquals(IDLE, tick());
            } else if (row.equals("backoff")) {
                assertEquals(o + " waits", IDLE, tick());
                assertEquals(1, life.failures());
                now = life.nextAttemptAt();
                assertEquals(AUTH, tick());
            } else {
                assertEquals(o + " retries without a penalty", 0, life.failures());
                assertEquals(AUTH, tick());
            }
        }
    }

    @Test
    public void aResultWithNoAttemptInFlightIsIgnored() {
        life.onAuthResult(okTicket());
        assertNull(life.ticket());
    }

    @Test
    public void aStoppedLifecycleOnlyEverIdles() {
        int gen = open();
        life.onClosed(gen, 4009);
        assertEquals(ChatLines.OTHER_GAME, life.pollNotice());
        for (int i = 0; i < 5; i++) {
            now += HOUR;
            assertEquals(IDLE, tick());
        }
        life.onClosed(gen, 4003);
        assertNull("a stopped lifecycle gives no second notice", life.pollNotice());
    }

    // ------------------------------------------------------------------ code review 2 O2

    /** An id-less {@code err banned} stops the session with the ban notice; the 4003 that follows adds none. */
    @Test
    public void aBanFollowedByClose4003GivesOnlyTheBanNotice() {
        int gen = open();
        life.onBanned(gen);
        assertTrue(life.stopped());
        assertEquals(DISCONNECT, tick());
        life.onClosed(gen, ChatProtocol.CLOSE_REFUSED);
        assertEquals(ChatLines.BANNED, life.pollNotice());
        assertNull("one notice", life.pollNotice());
        assertEquals(0, life.failures());

        setUp();
        gen = open();
        life.onBanned(gen);
        life.onClosed(gen, ChatProtocol.CLOSE_REFUSED); // closed before the tick saw the stop
        assertEquals(ChatLines.BANNED, life.pollNotice());
        assertNull(life.pollNotice());
    }

    @Test
    public void aBanFromAStaleSocketIsIgnored() {
        int old = open();
        assertEquals(DISCONNECT, life.tick(true, true, 10_000, true, true, false));
        life.onBanned(old);
        assertFalse(life.stopped());
        assertNull(life.pollNotice());
    }
}


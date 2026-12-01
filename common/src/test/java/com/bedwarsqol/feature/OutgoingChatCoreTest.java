package com.bedwarsqol.feature;

import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Coordinator-level policy: party scope, command bypass, sweat flight acks, Inc cooldown,
 * priority/pacing, and cancellation.
 */
public class OutgoingChatCoreTest {

    private OutgoingChatCore core;
    private OutgoingChatCore.LiveContext ctx;

    private final OutgoingChatCore.FeatureGate allOn = new OutgoingChatCore.FeatureGate() {
        public boolean enabled(OutgoingChatKind kind) { return true; }
    };

    private final OutgoingChatCore.FeatureGate sweatOff = new OutgoingChatCore.FeatureGate() {
        public boolean enabled(OutgoingChatKind kind) {
            return kind != OutgoingChatKind.SWEAT;
        }
    };

    @Before
    public void setUp() {
        core = new OutgoingChatCore();
        ctx = new OutgoingChatCore.LiveContext(1, "hypixel.net", true, 0);
    }

    @Test
    public void partyEpochOnlyInvalidatesPartyTargetedMessages() {
        // Enqueue manual first, then sweat — MANUAL enqueue would otherwise clear AUTO.
        OutgoingChatRequest pub = core.newRequest(OutgoingChatKind.MANUAL, "hello public", ctx, 100L);
        core.queue().enqueue(pub);
        core.submitSweat("/pc sweat", ctx, 0L);
        assertNotNull(core.queue().peekAuto());
        assertNotNull(core.queue().peekManual());

        OutgoingChatCore.LiveContext newParty = new OutgoingChatCore.LiveContext(1, "hypixel.net", true, 1);
        assertFalse(core.queue().peekAuto().contextMatches(
                newParty.sessionId, newParty.serverKey, newParty.activeGame, newParty.partyEpoch));
        assertTrue(pub.contextMatches(
                newParty.sessionId, newParty.serverKey, newParty.activeGame, newParty.partyEpoch));

        // Prime a recent send so the tick purges sweat but cannot flush the held manual yet.
        core.acknowledgeDelivered(core.newRequest(OutgoingChatKind.MANUAL, "x", ctx, 0L), 4000L);
        core.tick(newParty, 4100L, false, allOn);
        // Party membership ended → Sweat is finalized (not retryable under a new party).
        assertEquals(OutgoingChatCore.SweatFlight.DONE, core.sweatFlight());
        assertFalse(core.consumeSweatRetry(0L));
        assertNull(core.queue().peekAuto());
        assertNotNull(core.queue().peekManual());

        // AutoGG is not party-scoped and remains valid across the same party bump.
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 4200L);
        assertTrue(core.queue().peekAuto().contextMatches(
                newParty.sessionId, newParty.serverKey, newParty.activeGame, newParty.partyEpoch));
    }

    @Test
    public void partyEpochAdvanceFinalizesRetryableSweat() {
        core.submitSweat("/pc sweat", ctx, 0L);
        core.onUserIntent(10L);
        assertEquals(OutgoingChatCore.SweatFlight.RETRYABLE, core.sweatFlight());
        core.onPartyEpochAdvanced();
        assertEquals(OutgoingChatCore.SweatFlight.DONE, core.sweatFlight());
        assertFalse(core.consumeSweatRetry(0L));
    }

    @Test
    public void classifyStaleDistinguishesPartyFromOtherContext() {
        OutgoingChatRequest sweat = core.newRequest(OutgoingChatKind.SWEAT, "/pc s", ctx, 0L);
        assertEquals(OutgoingChatCore.SweatCancelReason.PARTY_CHANGED,
                OutgoingChatCore.classifyStale(sweat,
                        new OutgoingChatCore.LiveContext(1, "hypixel.net", true, 1)));
        assertEquals(OutgoingChatCore.SweatCancelReason.CONTEXT_STALE,
                OutgoingChatCore.classifyStale(sweat,
                        new OutgoingChatCore.LiveContext(2, "hypixel.net", true, 0)));
        assertEquals(OutgoingChatCore.SweatCancelReason.GAME_STALE,
                OutgoingChatCore.classifyStale(sweat,
                        new OutgoingChatCore.LiveContext(1, "hypixel.net", false, 0)));
        assertTrue(OutgoingChatCore.isRetryable(OutgoingChatCore.SweatCancelReason.INTERRUPTED));
        assertTrue(OutgoingChatCore.isRetryable(OutgoingChatCore.SweatCancelReason.REPLACED));
        assertFalse(OutgoingChatCore.isRetryable(OutgoingChatCore.SweatCancelReason.PARTY_CHANGED));
        assertFalse(OutgoingChatCore.isRetryable(OutgoingChatCore.SweatCancelReason.CONTEXT_STALE));
    }

    @Test
    public void slashCommandsBypassPacingAndUpdateClocks() {
        core.acknowledgeDelivered(
                core.newRequest(OutgoingChatKind.MANUAL, "prior", ctx, 0L), 1000L);
        // Only 100ms later — normal manual would hold; slash bypasses.
        OutgoingChatCore.InterceptResult r = core.interceptPlayerSend("/lobby", ctx, 1100L);
        assertTrue(r.handled);
        assertNotNull(r.decision.send);
        assertTrue(r.decision.bypassPacing);
        assertTrue(OutgoingChatCore.isSlashCommand("/lobby"));
        assertFalse(OutgoingChatCore.isSlashCommand("hello"));
        core.acknowledgeDelivered(r.decision.send, 1100L);
        // Automation must wait for gap + quiet after the command.
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 1100L);
        assertNull(core.tick(ctx, 2000L, false, allOn).send);
        long ready = 1100L + Math.max(OutgoingChatPolicy.MIN_GAP_MS, OutgoingChatPolicy.QUIET_AFTER_MANUAL_MS);
        OutgoingChatCore.Decision readyTick = core.tick(ctx, ready, false, allOn);
        assertNotNull(readyTick.send);
        assertEquals(OutgoingChatKind.AUTOGG, readyTick.send.kind);
    }

    @Test
    public void sweatRetryableAfterInterruptThenDeliveredOnce() {
        core.submitSweat("/pc sweat", ctx, 0L);
        assertEquals(OutgoingChatCore.SweatFlight.IN_FLIGHT, core.sweatFlight());
        core.onUserIntent(10L); // cancels optional → retryable
        assertEquals(OutgoingChatCore.SweatFlight.RETRYABLE, core.sweatFlight());
        assertTrue(core.consumeSweatRetry(0L));
        assertEquals(OutgoingChatCore.SweatFlight.IDLE, core.sweatFlight());
        core.submitSweat("/pc sweat", ctx, 20L);
        assertEquals(OutgoingChatCore.SweatFlight.IN_FLIGHT, core.sweatFlight());
        OutgoingChatCore.Decision send = core.tick(ctx, 5000L, false, allOn);
        assertNotNull(send.send);
        core.acknowledgeDelivered(send.send, 5000L);
        assertEquals(OutgoingChatCore.SweatFlight.DONE, core.sweatFlight());
        // No duplicate submit while DONE
        core.submitSweat("/pc again", ctx, 6000L);
        assertNull(core.queue().peekAuto());
        assertEquals(OutgoingChatCore.SweatFlight.DONE, core.sweatFlight());
    }

    @Test
    public void multiLineSweatDeliversEveryLineInOrder() {
        core.submitSweat(java.util.Arrays.asList("/pc one", "/pc two", "/pc three"), ctx, 0L);
        long now = 0L;
        java.util.List<String> sent = new java.util.ArrayList<String>();
        for (int i = 0; i < 3; i++) {
            now += OutgoingChatPolicy.MIN_GAP_MS;
            assertEquals(OutgoingChatCore.SweatFlight.IN_FLIGHT, core.sweatFlight());
            OutgoingChatCore.Decision d = core.tick(ctx, now, false, allOn);
            assertNotNull(d.send);
            sent.add(d.send.text);
            core.acknowledgeDelivered(d.send, now);
        }
        assertEquals(java.util.Arrays.asList("/pc one", "/pc two", "/pc three"), sent);
        assertEquals(OutgoingChatCore.SweatFlight.DONE, core.sweatFlight());
        assertNull(core.queue().peekAuto());
    }

    @Test
    public void reportLinesAfterTheFirstUseTheOldHalfSecondCadence() {
        // Prime a prior send so the first report line actually has a gap to wait out.
        core.acknowledgeDelivered(core.newRequest(OutgoingChatKind.INC, "/pc INC", ctx, 0L), 0L);
        core.submitSweat(java.util.Arrays.asList("/pc one", "/pc two"), ctx, 0L);

        // The first line still pays the full gap.
        assertNull(core.tick(ctx, OutgoingChatPolicy.MIN_GAP_MS - 1, false, allOn).send);
        OutgoingChatCore.Decision first = core.tick(ctx, OutgoingChatPolicy.MIN_GAP_MS, false, allOn);
        assertEquals("/pc one", first.send.text);
        core.acknowledgeDelivered(first.send, OutgoingChatPolicy.MIN_GAP_MS);

        // The rest follow at SWEAT_LINE_GAP_MS, not MIN_GAP_MS.
        long tooSoon = OutgoingChatPolicy.MIN_GAP_MS + OutgoingChatPolicy.SWEAT_LINE_GAP_MS - 1;
        assertNull(core.tick(ctx, tooSoon, false, allOn).send);
        OutgoingChatCore.Decision second = core.tick(ctx, tooSoon + 1, false, allOn);
        assertEquals("/pc two", second.send.text);
    }

    @Test
    public void interruptMidBatchResumesRemainderWithoutRepeating() {
        core.submitSweat(java.util.Arrays.asList("/pc one", "/pc two", "/pc three"), ctx, 0L);
        OutgoingChatCore.Decision first = core.tick(ctx, 2500L, false, allOn);
        assertEquals("/pc one", first.send.text);
        core.acknowledgeDelivered(first.send, 2500L);

        core.onUserIntent(2600L); // typed chat cancels the queued "/pc two"
        assertEquals(OutgoingChatCore.SweatFlight.RETRYABLE, core.sweatFlight());

        assertTrue(core.consumeSweatRetry(2700L));
        assertEquals(OutgoingChatCore.SweatFlight.IN_FLIGHT, core.sweatFlight());
        OutgoingChatCore.Decision resumed = core.tick(ctx, 9000L, false, allOn);
        assertEquals("/pc two", resumed.send.text); // resumed, not restarted
        core.acknowledgeDelivered(resumed.send, 9000L);
        OutgoingChatCore.Decision last = core.tick(ctx, 12000L, false, allOn);
        assertEquals("/pc three", last.send.text);
        core.acknowledgeDelivered(last.send, 12000L);
        assertEquals(OutgoingChatCore.SweatFlight.DONE, core.sweatFlight());
    }

    @Test
    public void interruptBeforeAnyLineSentRebuildsFromScratch() {
        core.submitSweat(java.util.Arrays.asList("/pc one", "/pc two"), ctx, 0L);
        core.onUserIntent(10L);
        assertEquals(OutgoingChatCore.SweatFlight.RETRYABLE, core.sweatFlight());
        assertTrue(core.consumeSweatRetry(20L));
        // Nothing reached the wire, so the stale batch is dropped and SweatReport may rebuild.
        assertEquals(OutgoingChatCore.SweatFlight.IDLE, core.sweatFlight());
        assertNull(core.queue().peekAuto());
        core.submitSweat(java.util.Arrays.asList("/pc fresh"), ctx, 30L);
        assertEquals("/pc fresh", core.queue().peekAuto().text);
    }

    @Test
    public void partyEndMidBatchDropsTheRemainder() {
        core.submitSweat(java.util.Arrays.asList("/pc one", "/pc two"), ctx, 0L);
        OutgoingChatCore.Decision first = core.tick(ctx, 2500L, false, allOn);
        core.acknowledgeDelivered(first.send, 2500L);
        core.onPartyEpochAdvanced();
        assertEquals(OutgoingChatCore.SweatFlight.DONE, core.sweatFlight());
        assertFalse(core.consumeSweatRetry(2600L));
        assertNull(core.queue().peekAuto());
    }

    @Test
    public void knownPartylessDropsSweatBatchTail() {
        core.submitSweat(java.util.Arrays.asList("/pc one", "/pc two", "/pc three"), ctx, 0L);
        OutgoingChatCore.Decision first = core.tick(ctx, 2500L, false, allOn);
        assertEquals("/pc one", first.send.text); // one line escapes, then Hypixel tells us
        core.acknowledgeDelivered(first.send, 2500L);

        OutgoingChatCore.LiveContext partyless =
                new OutgoingChatCore.LiveContext(1, "hypixel.net", true, 0, false);
        assertNull(core.tick(partyless, 5000L, false, allOn).send);
        assertNull(core.queue().peekAuto());
        assertEquals(OutgoingChatCore.SweatFlight.DONE, core.sweatFlight());
        assertFalse(core.consumeSweatRetry(5100L));
    }

    @Test
    public void knownPartylessDropsIncButSparesPublicAndAutoGg() {
        OutgoingChatCore.LiveContext partyless =
                new OutgoingChatCore.LiveContext(1, "hypixel.net", true, 0, false);
        assertTrue(core.submitInc("/pc INC", partyless, 0L, 0L));
        assertNull(core.tick(partyless, 5000L, false, allOn).send);
        assertNull(core.queue().peekInc());
        assertFalse(core.isIncInFlight());
        assertTrue(core.canSubmitInc(5000L, 2000L)); // cooldown not burnt

        // Non-party traffic is untouched by the gate.
        core.submit(OutgoingChatKind.AUTOGG, "gg", partyless, 5000L);
        assertNotNull(core.tick(partyless, 8000L, false, allOn).send);
    }

    @Test
    public void sweatFinalWhenToggleOff() {
        core.submitSweat("/pc sweat", ctx, 0L);
        OutgoingChatCore.Decision d = core.tick(ctx, 5000L, false, sweatOff);
        assertNull(d.send);
        assertEquals(OutgoingChatCore.SweatFlight.DONE, core.sweatFlight());
    }

    @Test
    public void worldInvalidateNoticesHeldManual() {
        // Force hold by priming last send
        core.acknowledgeDelivered(core.newRequest(OutgoingChatKind.MANUAL, "x", ctx, 0L), 1000L);
        OutgoingChatCore.InterceptResult hold = core.interceptPlayerSend("held text", ctx, 1100L);
        assertTrue(hold.handled);
        assertNotNull(core.queue().peekManual());
        OutgoingChatCore.Decision inv = core.invalidateAll();
        assertNotNull(inv.notice);
        assertEquals("world change", inv.noticeWhy);
        assertEquals("held text", inv.notice.text);
        assertTrue(core.queue().isEmpty());
    }

    @Test
    public void incCooldownOnlyBurnsOnDelivery() {
        assertTrue(core.canSubmitInc(0L, 2000L));
        assertTrue(core.submitInc("/pc INC", ctx, 0L, 2000L));
        assertTrue(core.isIncInFlight());
        assertFalse(core.canSubmitInc(100L, 2000L)); // in flight
        // Cancel without delivery
        core.cancelKind(OutgoingChatKind.INC);
        assertFalse(core.isIncInFlight());
        assertTrue(core.canSubmitInc(200L, 2000L)); // cooldown not burned
        assertTrue(core.submitInc("/pc INC", ctx, 200L, 2000L));
        OutgoingChatCore.Decision send = core.tick(ctx, 5000L, false, allOn);
        assertNotNull(send.send);
        core.acknowledgeDelivered(send.send, 5000L);
        assertFalse(core.canSubmitInc(5500L, 2000L));
        assertTrue(core.canSubmitInc(7000L, 2000L));
    }

    @Test
    public void priorityManualBeatsIncBeatsAuto() {
        core.submitSweat("/pc s", ctx, 0L);
        core.submitInc("/pc INC", ctx, 0L, 0L);
        // hold manual by priming gap
        core.acknowledgeDelivered(core.newRequest(OutgoingChatKind.MANUAL, "p", ctx, 0L), 100L);
        core.interceptPlayerSend("typed", ctx, 200L);
        // sweat interrupted by inc then manual
        assertNull(core.queue().peekAuto());
        assertEquals(OutgoingChatKind.MANUAL, core.queue().peekNext().kind);
        OutgoingChatCore.Decision d = core.tick(ctx, 5000L, false, allOn);
        assertEquals(OutgoingChatKind.MANUAL, d.send.kind);
        core.acknowledgeDelivered(d.send, 5000L);
        OutgoingChatCore.Decision d2 = core.tick(ctx, 5000L + OutgoingChatPolicy.MIN_GAP_MS, false, allOn);
        assertEquals(OutgoingChatKind.INC, d2.send.kind);
    }

    @Test
    public void chatOpenPausesAutoOnly() {
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 0L);
        assertNull(core.tick(ctx, 5000L, true, allOn).send);
        OutgoingChatCore.Decision open = core.tick(ctx, 5000L, false, allOn);
        assertNotNull(open.send);
    }

    @Test
    public void requiresPartyFlags() {
        assertTrue(OutgoingChatCore.requiresParty(OutgoingChatKind.INC));
        assertTrue(OutgoingChatCore.requiresParty(OutgoingChatKind.SWEAT));
        assertFalse(OutgoingChatCore.requiresParty(OutgoingChatKind.MANUAL));
        assertFalse(OutgoingChatCore.requiresParty(OutgoingChatKind.AUTOGG));
    }

    // ---- M1: typed chat is never dropped, and only Hypixel is paced -------------------------

    private static OutgoingChatCore.LiveContext onHypixel(boolean on) {
        return new OutgoingChatCore.LiveContext(1, "hypixel.net", true, 0, true, on);
    }

    /** Keeps the gap closed for a tick: a dummy manual line "just" went out. */
    private void closeGap(long nowMs) {
        core.acknowledgeDelivered(core.newRequest(OutgoingChatKind.MANUAL, "x", ctx, nowMs), nowMs);
    }

    @Test
    public void typedChatIsNeverDroppedInsideTheGap() {
        OutgoingChatCore.InterceptResult a = core.interceptPlayerSend("a", ctx, 1000L);
        assertTrue(a.handled);
        assertEquals("a", a.decision.send.text);
        assertTrue(a.decision.notices.isEmpty());
        core.acknowledgeDelivered(a.decision.send, 1000L);

        OutgoingChatCore.InterceptResult b = core.interceptPlayerSend("b", ctx, 1500L);
        assertTrue(b.handled);
        assertNull(b.decision.send);
        assertTrue(b.decision.notices.isEmpty());
        OutgoingChatCore.InterceptResult c = core.interceptPlayerSend("c", ctx, 2000L);
        assertTrue(c.handled);
        assertNull(c.decision.send);
        assertTrue(c.decision.notices.isEmpty());
        assertEquals(2, core.queue().heldManualCount());

        OutgoingChatCore.Decision early = core.tick(ctx, 3000L, false, allOn);
        assertNull(early.send);
        assertTrue(early.notices.isEmpty());
        OutgoingChatCore.Decision second = core.tick(ctx, 3500L, false, allOn);
        assertEquals("b", second.send.text);
        core.acknowledgeDelivered(second.send, 3500L);
        assertNull(core.tick(ctx, 5000L, false, allOn).send);
        OutgoingChatCore.Decision third = core.tick(ctx, 6000L, false, allOn);
        assertEquals("c", third.send.text);
        core.acknowledgeDelivered(third.send, 6000L);
        assertTrue(core.queue().isEmpty());
    }

    /** Review B1: a line typed after the gap re-opens must not overtake a line still held. */
    @Test
    public void typedLineArrivingWithTheGapOpenGoesBehindTheHeldOnes() {
        OutgoingChatCore.InterceptResult a = core.interceptPlayerSend("a", ctx, 1000L);
        core.acknowledgeDelivered(a.decision.send, 1000L);
        OutgoingChatCore.InterceptResult b = core.interceptPlayerSend("b", ctx, 1500L);
        assertNull(b.decision.send);
        // Gap open again, no tick has run yet: the oldest held line goes, the new one waits.
        OutgoingChatCore.InterceptResult c = core.interceptPlayerSend("c", ctx, 3500L);
        assertTrue(c.handled);
        assertEquals("b", c.decision.send.text);
        assertTrue(c.decision.notices.isEmpty());
        core.acknowledgeDelivered(c.decision.send, 3500L);
        assertEquals(1, core.queue().heldManualCount());
        OutgoingChatCore.Decision last = core.tick(ctx, 6000L, false, allOn);
        assertEquals("c", last.send.text);
        core.acknowledgeDelivered(last.send, 6000L);
        assertTrue(core.queue().isEmpty());
    }

    /** Code review G, I1: the intercept's fast path must validate the head like a tick does. */
    @Test
    public void typedLineWithGapOpenNoticesAStaleHeadInsteadOfSendingIt() {
        OutgoingChatCore.InterceptResult a = core.interceptPlayerSend("a", ctx, 1000L);
        core.acknowledgeDelivered(a.decision.send, 1000L);
        core.interceptPlayerSend("b", ctx, 1500L); // held under session 1
        OutgoingChatCore.LiveContext session2 = new OutgoingChatCore.LiveContext(2, "hypixel.net", true, 0);
        OutgoingChatCore.InterceptResult c = core.interceptPlayerSend("c", session2, 3500L);
        assertTrue(c.handled);
        assertNull(c.decision.send);
        assertEquals(1, c.decision.notices.size());
        assertEquals("b", c.decision.notices.get(0).text);
        assertEquals("context changed", c.decision.noticeWhy);
        assertEquals(1, core.queue().heldManualCount()); // c waits its turn
        OutgoingChatCore.Decision next = core.tick(session2, 3600L, false, allOn);
        assertEquals("c", next.send.text);
        core.acknowledgeDelivered(next.send, 3600L);
        assertTrue(core.queue().isEmpty());
    }

    @Test
    public void offHypixelTypedChatIsNotIntercepted() {
        OutgoingChatCore.LiveContext off = onHypixel(false);
        OutgoingChatCore.InterceptResult r = core.interceptPlayerSend("hello", off, 1000L);
        assertFalse(r.handled);
        assertNull(r.decision.send);
        assertTrue(r.decision.notices.isEmpty());
        assertTrue(core.queue().isEmpty());
        assertEquals(1000L, core.lastManualMs()); // the quiet window still opens
        OutgoingChatCore.InterceptResult slash = core.interceptPlayerSend("/pc hi", off, 1100L);
        assertFalse(slash.handled);
        assertTrue(core.queue().isEmpty());
        // And the same lines ON Hypixel are handled, as before.
        assertTrue(core.interceptPlayerSend("hello", onHypixel(true), 5000L).handled);
    }

    @Test
    public void heldManualsAreNoticedOnWorldChange() {
        OutgoingChatCore.InterceptResult a = core.interceptPlayerSend("a", ctx, 1000L);
        core.acknowledgeDelivered(a.decision.send, 1000L);
        core.interceptPlayerSend("b", ctx, 1500L);
        core.interceptPlayerSend("c", ctx, 2000L);
        OutgoingChatCore.Decision inv = core.invalidateAll();
        assertEquals(2, inv.notices.size());
        assertEquals("b", inv.notices.get(0).text);
        assertEquals("c", inv.notices.get(1).text);
        assertEquals("world change", inv.noticeWhy);
        assertEquals("b", inv.notice.text);
        assertTrue(core.queue().isEmpty());
    }

    @Test
    public void heldManualTimesOutFromWhenItReachesTheHead() {
        closeGap(1000L);
        core.interceptPlayerSend("b", ctx, 1500L);
        core.interceptPlayerSend("c", ctx, 2000L);
        long max = OutgoingChatPolicy.MANUAL_HOLD_MAX_MS;

        closeGap(2500L); // b reaches the head on this first tick
        OutgoingChatCore.Decision first = core.tick(ctx, 2500L, false, allOn);
        assertNull(first.send);
        assertTrue(first.notices.isEmpty());

        closeGap(2500L + max - 1);
        OutgoingChatCore.Decision notYet = core.tick(ctx, 2500L + max - 1, false, allOn);
        assertTrue(notYet.notices.isEmpty());

        closeGap(2500L + max);
        OutgoingChatCore.Decision timedOut = core.tick(ctx, 2500L + max, false, allOn);
        assertEquals(1, timedOut.notices.size());
        assertEquals("b", timedOut.notices.get(0).text);
        assertEquals("timed out", timedOut.noticeWhy);

        // c's clock starts when c becomes the head, not when it was typed.
        long cHead = 2500L + max + 100L;
        closeGap(cHead);
        assertTrue(core.tick(ctx, cHead, false, allOn).notices.isEmpty());
        closeGap(cHead + max - 1);
        assertTrue(core.tick(ctx, cHead + max - 1, false, allOn).notices.isEmpty());
        closeGap(cHead + max);
        OutgoingChatCore.Decision cOut = core.tick(ctx, cHead + max, false, allOn);
        assertEquals("c", cOut.notices.get(0).text);
        assertEquals("timed out", cOut.noticeWhy);
        assertTrue(core.queue().isEmpty());
    }

    @Test
    public void sixteenHeldLinesIsTheCapAndTheSeventeenthIsNoticed() {
        closeGap(1000L);
        for (int i = 1; i <= 16; i++) {
            OutgoingChatCore.InterceptResult r = core.interceptPlayerSend("m" + i, ctx, 1000L + i);
            assertTrue(r.handled);
            assertNull(r.decision.send);
            assertTrue("line " + i + " held silently", r.decision.notices.isEmpty());
        }
        assertEquals(16, core.queue().heldManualCount());
        OutgoingChatCore.InterceptResult r17 = core.interceptPlayerSend("m17", ctx, 1017L);
        assertTrue(r17.handled);
        assertNull(r17.decision.send);
        assertEquals(1, r17.decision.notices.size());
        assertEquals("m17", r17.decision.notices.get(0).text);
        assertEquals("too many held", r17.decision.noticeWhy);
        assertEquals(16, core.queue().heldManualCount());
    }

    // ---- M3: a report must never swallow the AutoGG it displaced ----------------------------

    @Test
    public void sweatDisplacingAutoGgSendsBoth() {
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 0L);
        core.submitSweat(java.util.Arrays.asList("/pc s1", "/pc s2"), ctx, 10L);
        assertEquals(OutgoingChatKind.SWEAT, core.queue().peekAuto().kind);

        OutgoingChatCore.Decision first = core.tick(ctx, 100L, false, allOn);
        assertEquals("/pc s1", first.send.text);
        core.acknowledgeDelivered(first.send, 100L);
        OutgoingChatCore.Decision second = core.tick(ctx, 700L, false, allOn);
        assertEquals("/pc s2", second.send.text);
        core.acknowledgeDelivered(second.send, 700L);
        assertEquals(OutgoingChatCore.SweatFlight.DONE, core.sweatFlight());

        // The gg waits out the normal gap after the report's last line, then goes.
        assertNull(core.tick(ctx, 800L, false, allOn).send);
        OutgoingChatCore.Decision gg = core.tick(ctx, 3300L, false, allOn);
        assertNotNull("the displaced AutoGG must still be sent", gg.send);
        assertEquals("gg", gg.send.text);
        assertEquals(OutgoingChatKind.AUTOGG, gg.send.kind);
        core.acknowledgeDelivered(gg.send, 3300L);
        assertTrue(core.queue().isEmpty());
        assertEquals(OutgoingChatCore.SweatFlight.DONE, core.sweatFlight());
    }

    @Test
    public void cancelAutoGgAlsoDropsADeferredOne() {
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 0L);
        core.submitSweat(java.util.Arrays.asList("/pc s1", "/pc s2"), ctx, 10L);
        core.cancelKind(OutgoingChatKind.AUTOGG); // AutoGG re-armed: that gg is void

        OutgoingChatCore.Decision first = core.tick(ctx, 100L, false, allOn);
        assertEquals("/pc s1", first.send.text);
        core.acknowledgeDelivered(first.send, 100L);
        OutgoingChatCore.Decision second = core.tick(ctx, 700L, false, allOn);
        assertEquals("/pc s2", second.send.text);
        core.acknowledgeDelivered(second.send, 700L);

        assertNull(core.tick(ctx, 3300L, false, allOn).send);
        assertNull(core.tick(ctx, 10000L, false, allOn).send);
        assertTrue(core.queue().isEmpty());
    }

    @Test
    public void newGameDropsADeferredGg() {
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 0L);
        core.submitSweat(java.util.Arrays.asList("/pc s1", "/pc s2"), ctx, 10L);
        core.resetSweatForNewGame();
        assertTrue(core.queue().isEmpty());

        assertNull(core.tick(ctx, 3300L, false, allOn).send);
        assertNull(core.tick(ctx, 10000L, false, allOn).send);
        assertTrue(core.queue().isEmpty());
    }

    @Test
    public void autoGgReplacingAutoGgIsNotDeferred() {
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 0L);
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 10L);

        OutgoingChatCore.Decision only = core.tick(ctx, 2600L, false, allOn);
        assertEquals("gg", only.send.text);
        core.acknowledgeDelivered(only.send, 2600L);
        assertTrue(core.queue().isEmpty());
        // One gg was queued twice, not two ggs: nothing is owed afterwards.
        assertNull(core.tick(ctx, 6000L, false, allOn).send);
        assertNull(core.tick(ctx, 20000L, false, allOn).send);
    }

    /** Review I1: an INC interrupting a half-sent report must not cost the gg either. */
    @Test
    public void interruptedPartlySentReportStillSendsTheGg() {
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 0L);
        core.submitSweat(java.util.Arrays.asList("/pc s1", "/pc s2"), ctx, 10L);

        OutgoingChatCore.Decision first = core.tick(ctx, 100L, false, allOn);
        assertEquals("/pc s1", first.send.text);
        core.acknowledgeDelivered(first.send, 100L);

        // INC displaces the queued second line: the report goes RETRYABLE and frees the AUTO slot.
        assertTrue(core.submitInc("/pc INC", ctx, 200L, 0L));
        assertEquals(OutgoingChatCore.SweatFlight.RETRYABLE, core.sweatFlight());
        assertNotNull("the gg returns to the AUTO slot the report vacated", core.queue().peekAuto());
        assertEquals(OutgoingChatKind.AUTOGG, core.queue().peekAuto().kind);

        // Resuming line two displaces the gg again: deferred once more, not dropped.
        assertTrue(core.consumeSweatRetry(300L));
        assertEquals(OutgoingChatKind.SWEAT, core.queue().peekAuto().kind);

        assertNull(core.tick(ctx, 500L, false, allOn).send);
        OutgoingChatCore.Decision inc = core.tick(ctx, 2600L, false, allOn);
        assertEquals("/pc INC", inc.send.text);
        core.acknowledgeDelivered(inc.send, 2600L);
        OutgoingChatCore.Decision second = core.tick(ctx, 3100L, false, allOn);
        assertEquals("/pc s2", second.send.text);
        core.acknowledgeDelivered(second.send, 3100L);
        assertEquals(OutgoingChatCore.SweatFlight.DONE, core.sweatFlight());

        OutgoingChatCore.Decision gg = core.tick(ctx, 5600L, false, allOn);
        assertNotNull("the displaced AutoGG must survive the interruption", gg.send);
        assertEquals("gg", gg.send.text);
        assertEquals(OutgoingChatKind.AUTOGG, gg.send.kind);
        core.acknowledgeDelivered(gg.send, 5600L);
        assertTrue(core.queue().isEmpty());
        assertNull(core.tick(ctx, 20000L, false, allOn).send); // exactly once
    }

    @Test
    public void aNewerAutoGgSupersedesADeferredOne() {
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 0L);
        core.submitSweat(java.util.Arrays.asList("/pc s1", "/pc s2"), ctx, 10L); // gg deferred
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 20L); // replaces the report: sweat RETRYABLE
        assertEquals(OutgoingChatCore.SweatFlight.RETRYABLE, core.sweatFlight());
        int ggs = 0;
        long now = 100L;
        for (int i = 0; i < 12; i++, now += OutgoingChatPolicy.MIN_GAP_MS) {
            if (core.sweatFlight() == OutgoingChatCore.SweatFlight.RETRYABLE) {
                core.consumeSweatRetry(now);
                if (core.sweatFlight() == OutgoingChatCore.SweatFlight.IDLE) {
                    core.submitSweat(java.util.Arrays.asList("/pc s1", "/pc s2"), ctx, now);
                }
            }
            OutgoingChatCore.Decision d = core.tick(ctx, now, false, allOn);
            if (d.send == null) continue;
            if ("gg".equals(d.send.text)) ggs++;
            core.acknowledgeDelivered(d.send, now);
        }
        assertEquals("exactly one gg for the game", 1, ggs);
        assertTrue(core.queue().isEmpty());
    }

    /**
     * Interim code review, I1: typing cancels optional automation, and that has to include a gg
     * parked behind a report. It used to depend on where the 2.5 s gap fell - the gg survived a
     * typed line when the gap was open and vanished with no notice when it was closed.
     */
    @Test
    public void typedChatCancelsADeferredAutoGgWhateverThePacing() {
        for (long typedAt : new long[] {300L, 3000L}) {
            core = new OutgoingChatCore();
            OutgoingChatCore.InterceptResult first = core.interceptPlayerSend("gg wp", ctx, 0L);
            core.acknowledgeDelivered(first.decision.send, 0L);
            core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 100L);
            core.submitSweat(java.util.Arrays.asList("/pc s1", "/pc s2"), ctx, 200L);

            OutgoingChatCore.InterceptResult typed = core.interceptPlayerSend("nice", ctx, typedAt);
            if (typed.decision.send != null) core.acknowledgeDelivered(typed.decision.send, typedAt);

            java.util.List<String> wire = new java.util.ArrayList<String>();
            for (long now = typedAt; now <= typedAt + 40_000L; now += OutgoingChatPolicy.MIN_GAP_MS) {
                OutgoingChatCore.Decision d = core.tick(ctx, now, false, allOn);
                if (d.send == null) continue;
                wire.add(d.send.text);
                core.acknowledgeDelivered(d.send, now);
            }
            assertFalse("typed at " + typedAt + ": a cancelled gg reached the wire " + wire,
                    wire.contains("gg"));
            assertNull("typed at " + typedAt + ": AUTO slot left occupied", core.queue().peekAuto());
        }
    }

    // ---- Phase 4 (A9): party chat without pacing ------------------------------------------

    private static final String PARTY_LINE = "You are now in the PARTY channel";
    private static final String ALL_LINE = "You are now in the ALL channel";

    private OutgoingChatCore unpaced() {
        OutgoingChatCore c = new OutgoingChatCore();
        c.setUnpacedPartyChat(true);
        return c;
    }

    /** The INC key, spammed: one press per flush tick, every one goes out on its own tick. */
    @Test
    public void unpacedIncSpamSendsEveryPressOnItsOwnTick() {
        core = unpaced();
        int sent = 0;
        long t = 1000L;
        for (int press = 0; press < 5; press++, t += 50L) {
            assertTrue("press " + press, core.canSubmitInc(t, OutgoingChat_INC_COOLDOWN_MS));
            assertTrue("press " + press, core.submitInc("/pc INC", ctx, t, OutgoingChat_INC_COOLDOWN_MS));
            OutgoingChatCore.Decision d = core.tick(ctx, t, false, allOn);
            assertNotNull("press " + press + " waited", d.send);
            assertEquals(OutgoingChatKind.INC, d.send.kind);
            assertTrue(d.bypassPacing);
            core.acknowledgeDelivered(d.send, t);
            sent++;
        }
        assertEquals(5, sent);
        // Still one queued INC at a time: a second press before the first is delivered waits.
        assertTrue(core.submitInc("/pc INC", ctx, t, OutgoingChat_INC_COOLDOWN_MS));
        assertFalse(core.canSubmitInc(t + 1L, OutgoingChat_INC_COOLDOWN_MS));
        assertFalse(core.submitInc("/pc INC", ctx, t + 1L, OutgoingChat_INC_COOLDOWN_MS));
        OutgoingChatCore.Decision d = core.tick(ctx, t + 1L, false, allOn);
        core.acknowledgeDelivered(d.send, t + 1L);
        // Party sends leave the gap clock alone (code review C2-I1): automation is paced from the last
        // non-party send. There was none, so the gg goes on its next tick, paced as usual.
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, t + 2L);
        OutgoingChatCore.Decision gg = core.tick(ctx, t + 2L, false, allOn);
        assertNotNull("gg waited on the INCs", gg.send);
        assertEquals("gg", gg.send.text);
        assertFalse(gg.bypassPacing);
    }

    /** Ornithe's value; the core only sees it as an argument. */
    private static final long OutgoingChat_INC_COOLDOWN_MS = 2000L;

    /** Flag off (Forge, Lunar): the 2 s INC cooldown and the 2.5 s gap exactly as before. */
    @Test
    public void flagOffKeepsTheIncCooldownAndTheGap() {
        assertTrue(core.submitInc("/pc INC", ctx, 0L, 2000L));
        OutgoingChatCore.Decision first = core.tick(ctx, 0L, false, allOn);
        assertNotNull(first.send);
        assertFalse(first.bypassPacing);
        core.acknowledgeDelivered(first.send, 0L);
        assertFalse(core.canSubmitInc(1999L, 2000L));
        assertFalse(core.submitInc("/pc INC", ctx, 1999L, 2000L));
        assertTrue(core.submitInc("/pc INC", ctx, 2000L, 2000L));
        assertNull(core.tick(ctx, 2000L, false, allOn).send);
        assertNull(core.tick(ctx, OutgoingChatPolicy.MIN_GAP_MS - 1L, false, allOn).send);
        OutgoingChatCore.Decision second = core.tick(ctx, OutgoingChatPolicy.MIN_GAP_MS, false, allOn);
        assertNotNull(second.send);
        assertFalse(second.bypassPacing);

        // And the PARTY channel line changes nothing for typed chat while the flag is off.
        core = new OutgoingChatCore();
        core.observeChat(PARTY_LINE);
        OutgoingChatCore.InterceptResult a = core.interceptPlayerSend("a", ctx, 1000L);
        assertFalse(a.decision.bypassPacing);
        core.acknowledgeDelivered(a.decision.send, 1000L);
        OutgoingChatCore.InterceptResult b = core.interceptPlayerSend("b", ctx, 1100L);
        assertNull(b.decision.send);
        assertEquals(1, core.queue().heldManualCount());
    }

    @Test
    public void partyChannelTypedLineGoesOutAtOnceEvenRightAfterASend() {
        core = unpaced();
        core.observeChat(PARTY_LINE);
        assertTrue(core.inPartyChannel());
        OutgoingChatCore.InterceptResult a = core.interceptPlayerSend("a", ctx, 1000L);
        assertEquals("a", a.decision.send.text);
        assertTrue(a.decision.bypassPacing);
        core.acknowledgeDelivered(a.decision.send, 1000L);
        OutgoingChatCore.InterceptResult b = core.interceptPlayerSend("b", ctx, 1050L);
        assertTrue(b.handled);
        assertEquals("b", b.decision.send.text);
        assertTrue(b.decision.bypassPacing);
        assertTrue(b.decision.notices.isEmpty());
        core.acknowledgeDelivered(b.decision.send, 1050L);
        assertTrue(core.queue().isEmpty());
        // A party line leaves the gap clock alone (code review C2-I1), but it is still the player
        // typing: automation keeps its quiet window after it.
        core.submit(OutgoingChatKind.AUTOGG, "gg", ctx, 1060L);
        assertNull(core.tick(ctx, 1050L + OutgoingChatPolicy.QUIET_AFTER_MANUAL_MS - 1L, false, allOn).send);
        assertNotNull(core.tick(ctx, 1050L + OutgoingChatPolicy.QUIET_AFTER_MANUAL_MS, false, allOn).send);
    }

    @Test
    public void otherChannelTypedLinesArePacedAsToday() {
        core = unpaced();
        core.observeChat(PARTY_LINE);
        core.observeChat(ALL_LINE);
        assertFalse(core.inPartyChannel());
        assertPaced("ALL channel");
        core = unpaced();
        core.observeChat(PARTY_LINE);
        core.observeChat("You are now in the GUILD channel");
        assertPaced("GUILD channel");
        core = unpaced(); // never told: a new core is in no party channel
        assertPaced("unknown channel");
    }

    /** "a" goes out, "b" right after is held, then drains at the gap: today's typed pacing. */
    private void assertPaced(String why) {
        OutgoingChatCore.InterceptResult a = core.interceptPlayerSend("a", ctx, 1000L);
        assertEquals(why, "a", a.decision.send.text);
        assertFalse(why, a.decision.bypassPacing);
        core.acknowledgeDelivered(a.decision.send, 1000L);
        OutgoingChatCore.InterceptResult b = core.interceptPlayerSend("b", ctx, 1100L);
        assertTrue(why, b.handled);
        assertNull(why, b.decision.send);
        assertEquals(why, 1, core.queue().heldManualCount());
        assertNull(why, core.tick(ctx, 1000L + OutgoingChatPolicy.MIN_GAP_MS - 1L, false, allOn).send);
        OutgoingChatCore.Decision later = core.tick(ctx, 1000L + OutgoingChatPolicy.MIN_GAP_MS, false, allOn);
        assertEquals(why, "b", later.send.text);
        assertFalse(why, later.bypassPacing);
    }

    @Test
    public void newConnectionAndRosterNotInPartyReturnToPaced() {
        core = unpaced();
        core.observeChat(PARTY_LINE);
        core.resetChannel();
        assertFalse(core.inPartyChannel());
        core.resetChannel(); // idempotent
        assertFalse(core.inPartyChannel());
        assertPaced("after resetChannel");

        core = unpaced();
        core.observeChat(PARTY_LINE);
        core.observeRoster(true); // in a party: no change
        assertTrue(core.inPartyChannel());
        core.observeRoster(false);
        assertFalse(core.inPartyChannel());
        core.observeRoster(false); // every ~5 s reply: idempotent
        core.observeRoster(true); // a later in-party reply does not put us back in PARTY
        assertFalse(core.inPartyChannel());
        assertPaced("after roster says not in a party");
    }

    @Test
    public void onlyHypixelsOwnChannelLineSwitchesToParty() {
        core = unpaced();
        String[] fakes = {
                "Name: You are now in the PARTY channel",
                "[MVP+] Name: You are now in the PARTY channel",
                "Party > [MVP+] Name: You are now in the PARTY channel",
                "Guild > Name: You are now in the PARTY channel",
                "You are now in the PARTY channel, says Name",
                "Name whispers: You are now in the PARTY channel",
        };
        for (String fake : fakes) {
            core.observeChat(fake);
            assertFalse(fake, core.inPartyChannel());
        }
        core.observeChat(null);
        core.observeChat("");
        assertFalse(core.inPartyChannel());
        assertPaced("fake lines only");

        core = unpaced();
        core.observeChat("  you are now in the party channel  ");
        assertTrue("case-insensitive, trimmed", core.inPartyChannel());
        core.observeChat("[7.19] You are now in the ALL channel");
        assertFalse("leading bracket stripped", core.inPartyChannel());
        core.observeChat("[7.19] You are now in the PARTY channel");
        assertTrue("leading bracket stripped", core.inPartyChannel());
        core.observeChat("You are now in the SKYBLOCK CO-OP channel");
        assertFalse("any other channel name is OTHER", core.inPartyChannel());
    }

    @Test
    public void typedSlashCommandsStayUnpacedInEveryChannel() {
        for (String channel : new String[] {null, PARTY_LINE, ALL_LINE}) {
            core = unpaced();
            if (channel != null) core.observeChat(channel);
            closeGap(1000L);
            OutgoingChatCore.InterceptResult r = core.interceptPlayerSend("/lobby", ctx, 1100L);
            assertTrue(r.handled);
            assertEquals("/lobby", r.decision.send.text);
            assertTrue(r.decision.bypassPacing);
        }
    }

    /** Lines held while paced still go first once the channel is PARTY: wire order is typing order. */
    @Test
    public void partyChannelLineGoesBehindLinesAlreadyHeld() {
        core = unpaced();
        OutgoingChatCore.InterceptResult a = core.interceptPlayerSend("a", ctx, 1000L);
        core.acknowledgeDelivered(a.decision.send, 1000L);
        assertNull(core.interceptPlayerSend("b", ctx, 1500L).decision.send);
        assertNull(core.interceptPlayerSend("c", ctx, 1600L).decision.send);
        assertEquals(2, core.queue().heldManualCount());

        core.observeChat(PARTY_LINE);
        java.util.List<String> wire = new java.util.ArrayList<String>();
        OutgoingChatCore.InterceptResult d = core.interceptPlayerSend("d", ctx, 1700L);
        assertTrue(d.handled);
        assertTrue(d.decision.notices.isEmpty());
        assertNotNull("the oldest held line goes now", d.decision.send);
        assertTrue(d.decision.bypassPacing);
        wire.add(d.decision.send.text);
        core.acknowledgeDelivered(d.decision.send, 1700L);
        for (long now = 1750L; !core.queue().isEmpty() && now < 2500L; now += 50L) {
            OutgoingChatCore.Decision next = core.tick(ctx, now, false, allOn);
            assertTrue(next.notices.isEmpty());
            if (next.send == null) continue;
            wire.add(next.send.text);
            core.acknowledgeDelivered(next.send, now);
        }
        assertEquals(java.util.Arrays.asList("b", "c", "d"), wire);
        assertTrue("drained without waiting for the 2.5 s gap", core.queue().isEmpty());
    }

    // ---- Code review round 1, I1: INC spam while a typed line is held ---------------------

    /**
     * One client tick as the runtime runs it: the INC key is offered first (a press is submitted only
     * when {@code canSubmitInc} allows it), then the flush drains notices up to one wire send.
     */
    private void runtimeTick(long now, boolean pressInc, java.util.List<String> wire) {
        if (pressInc && core.canSubmitInc(now, OutgoingChat_INC_COOLDOWN_MS)) {
            assertTrue(core.submitInc("/pc INC", ctx, now, OutgoingChat_INC_COOLDOWN_MS));
        }
        for (int i = 0; i < 4; i++) {
            OutgoingChatCore.Decision d = core.tick(ctx, now, false, allOn);
            assertTrue("no held line is lost: " + d.notices, d.notices.isEmpty());
            if (d.send == null) break;
            wire.add(d.send.text + "@" + now + (d.bypassPacing ? "!" : ""));
            core.acknowledgeDelivered(d.send, now);
            break;
        }
    }

    /** A typed line sent as the runtime sends it (intercept, then dispatch), recorded on {@code wire}. */
    private void typed(String text, long now, java.util.List<String> wire) {
        OutgoingChatCore.InterceptResult r = core.interceptPlayerSend(text, ctx, now);
        assertTrue(r.decision.notices.isEmpty());
        if (r.decision.send == null) return;
        wire.add(r.decision.send.text + "@" + now + (r.decision.bypassPacing ? "!" : ""));
        core.acknowledgeDelivered(r.decision.send, now);
    }

    /**
     * The reviewer's scenario (team chat, not the PARTY channel): a typed line and an INC, a typed line
     * 0.1 s later, then the INC key pressed on every tick for 2.3 s. Every press goes out on its own
     * tick, ahead of the held lines; the held lines keep their order and their pacing, counted from the
     * last typed line, since party sends leave the gap clock alone (code review C2-I1).
     */
    @Test
    public void unpacedIncPressesGoOutOnTheirTickWhileTypedLinesAreHeld() {
        core = unpaced();
        java.util.List<String> wire = new java.util.ArrayList<String>();
        typed("go", 0L, wire);
        runtimeTick(0L, true, wire);
        assertEquals(java.util.Arrays.asList("go@0", "/pc INC@0!"), wire);
        assertNull(core.interceptPlayerSend("a", ctx, 100L).decision.send);
        assertNull(core.interceptPlayerSend("b", ctx, 120L).decision.send);
        assertEquals(2, core.queue().heldManualCount());

        int presses = 0;
        long last = 0L;
        for (long t = 150L; t <= 2450L; t += 50L) {
            int before = wire.size();
            runtimeTick(t, true, wire);
            presses++;
            assertEquals("press at " + t + " did not go out on its tick", before + 1, wire.size());
            assertEquals("/pc INC@" + t + "!", wire.get(wire.size() - 1));
            last = t;
        }
        assertEquals(47, presses);
        assertEquals(2, core.queue().heldManualCount());

        // The key is released: the held lines drain in typing order, paced from "go", not the INCs.
        for (long t = last + 50L; t <= 2L * OutgoingChatPolicy.MIN_GAP_MS; t += 50L) {
            runtimeTick(t, false, wire);
        }
        java.util.List<String> tail = wire.subList(wire.size() - 2, wire.size());
        assertEquals(java.util.Arrays.asList(
                "a@" + OutgoingChatPolicy.MIN_GAP_MS,
                "b@" + 2L * OutgoingChatPolicy.MIN_GAP_MS), tail);
        assertTrue(core.queue().isEmpty());
    }

    // ---- Code review round 2, I1: party sends leave all-chat pacing alone ------------------

    private static int count(java.util.List<String> wire, String prefix) {
        int n = 0;
        for (String s : wire) if (s.startsWith(prefix)) n++;
        return n;
    }

    /**
     * The reviewer's round 2 scenario: K once a second for 15 s while a typed team-chat line is held.
     * The line goes out when today's code would send it, 2.5 s after the last non-party send ("gl"),
     * and is never timed out; every press still goes out on its own tick.
     */
    @Test
    public void incPressedEverySecondForFifteenSecondsNeverHoldsBackATypedLine() {
        core = unpaced();
        java.util.List<String> wire = new java.util.ArrayList<String>();
        typed("gl", 0L, wire);
        runtimeTick(0L, true, wire);
        typed("rush mid", 100L, wire);
        assertEquals(1, core.queue().heldManualCount());
        for (long t = 150L; t <= 15_000L; t += 50L) {
            boolean press = t % 1000L == 0L;
            int before = wire.size();
            runtimeTick(t, press, wire); // fails on any notice, a timeout included
            if (press) assertEquals("/pc INC@" + t + "!", wire.get(before));
        }
        assertTrue(wire.contains("rush mid@" + OutgoingChatPolicy.MIN_GAP_MS));
        assertEquals(1, count(wire, "rush mid@"));
        assertEquals(16, count(wire, "/pc INC@"));
        assertTrue(core.queue().isEmpty());

        // Without "gl" there is no non-party send to wait on: the line is not held at all.
        core = unpaced();
        wire.clear();
        runtimeTick(0L, true, wire);
        typed("rush mid", 100L, wire);
        assertEquals(java.util.Arrays.asList("/pc INC@0!", "rush mid@100"), wire);
    }

    /** A short burst of three presses 1 s apart does not delay the held line (it used to go at 5.5 s). */
    @Test
    public void threeIncPressesOneSecondApartDoNotDelayAHeldLine() {
        core = unpaced();
        java.util.List<String> wire = new java.util.ArrayList<String>();
        typed("gl", 0L, wire);
        typed("rush mid", 100L, wire);
        for (long t = 150L; t <= 6_000L; t += 50L) {
            runtimeTick(t, t == 1000L || t == 2000L || t == 3000L, wire);
        }
        assertEquals(java.util.Arrays.asList(
                "gl@0", "/pc INC@1000!", "/pc INC@2000!", "rush mid@2500", "/pc INC@3000!"), wire);
    }

    /** Flag off (Forge, Lunar): the same 15 s of presses is paced exactly as before. */
    @Test
    public void flagOffIncPressedEverySecondIsPacedAsToday() {
        java.util.List<String> wire = new java.util.ArrayList<String>();
        typed("gl", 0L, wire);
        runtimeTick(0L, true, wire);
        typed("rush mid", 100L, wire);
        for (long t = 150L; t <= 15_000L; t += 50L) runtimeTick(t, t % 1000L == 0L, wire);
        assertEquals(java.util.Arrays.asList(
                "gl@0", "rush mid@2500", "/pc INC@5000", "/pc INC@7500", "/pc INC@10000",
                "/pc INC@12500", "/pc INC@15000"), wire);
        assertEquals(15_000L, core.lastSendMs());
    }

    /** The same scenario with the flag off (Forge, Lunar): the cooldown, the gap and MANUAL-first order. */
    @Test
    public void flagOffIncBehindAHeldTypedLineWaitsAsToday() {
        java.util.List<String> wire = new java.util.ArrayList<String>();
        runtimeTick(0L, true, wire);
        assertNull(core.interceptPlayerSend("a", ctx, 100L).decision.send);
        for (long t = 150L; t <= 5000L; t += 50L) runtimeTick(t, true, wire);
        // The 2 s cooldown lets the next press in at 2000; it queues behind the typed line, which goes
        // first at the gap, and goes one gap later. Every press in between was refused.
        assertEquals(java.util.Arrays.asList("/pc INC@0", "a@2500", "/pc INC@5000"), wire);
    }
}

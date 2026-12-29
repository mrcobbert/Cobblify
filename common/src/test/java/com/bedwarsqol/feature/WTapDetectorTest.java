package com.bedwarsqol.feature;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** {@link WTapDetector}: a sprint reset between two landed hits, told from the hits that only look like one. */
public class WTapDetectorTest {

    private static final int STEVE = 7, ALEX = 8;

    private final WTapDetector d = new WTapDetector();
    /** The last {@link #flash} was the player's own hit. */
    private boolean landed;

    /** A click on {@code id}, who is not red. */
    private void click(int id) {
        d.attack(id, 0);
    }

    /** They flash red (10, seen as 9 at the end of the tick), then the red is gone again. */
    private boolean flash() {
        landed = d.hurtTime(9);
        boolean worked = landed && d.wTap();
        assertFalse("one flash counts once", d.hurtTime(8));
        d.hurtTime(0);
        return worked;
    }

    /** {@code n} ticks of running forward with sprint on. */
    private void run(int n) {
        for (int i = 0; i < n; i++) d.tick(true, true);
    }

    /** W let go for {@code n} ticks, then pressed again with sprint starting in the same tick. */
    private void wTap(int n) {
        for (int i = 0; i < n; i++) d.tick(false, false);
        d.tick(true, true);
    }

    /** A click whose flash comes {@code wait} ticks later, still running. */
    private boolean hit(int id, int wait) {
        click(id);
        run(wait);
        return flash();
    }

    @Test
    public void aSprintResetBetweenTwoLandedHitsWorks() {
        run(5);
        assertFalse("the opening hit is no W tap", hit(STEVE, 2));
        wTap(2);
        run(8);
        assertTrue(hit(STEVE, 2));
    }

    @Test
    public void holdingWThroughTheComboDoesNot() {
        run(5);
        hit(STEVE, 2);
        run(12);
        assertFalse("sprint shows as on, but the server dropped it", hit(STEVE, 2));
    }

    @Test
    public void eachHitNeedsItsOwnTap() {
        run(5);
        hit(STEVE, 2);
        wTap(2);
        run(8);
        assertTrue(hit(STEVE, 2));
        run(12);
        assertFalse(hit(STEVE, 2));
        wTap(1);
        run(10);
        assertTrue(hit(STEVE, 2));
    }

    @Test
    public void aHitWhileWIsStillUpDoesNot() {
        run(5);
        hit(STEVE, 2);
        for (int i = 0; i < 12; i++) d.tick(false, false);
        click(STEVE);
        d.tick(false, false);
        d.tick(false, false);
        assertFalse(flash());
    }

    @Test
    public void walkingBackIntoTheHitWithoutSprintDoesNot() {
        run(5);
        hit(STEVE, 2);
        d.tick(false, false);
        for (int i = 0; i < 12; i++) d.tick(true, false);
        click(STEVE);
        d.tick(true, false);
        d.tick(true, false);
        assertFalse(flash());
    }

    @Test
    public void aResetWithWHeldIsAnotherTechnique() {
        run(5);
        hit(STEVE, 2);
        d.tick(true, false); // S pressed over W, or a block hit
        d.tick(true, false);
        run(10);
        assertFalse(hit(STEVE, 2));
    }

    @Test
    public void aHitThatNeverLandsIsSilentAndKeepsTheTap() {
        run(5);
        hit(STEVE, 2);
        wTap(2);
        run(8);
        click(STEVE); // out of reach on the server: no flash
        run(6);
        assertTrue("the next one lands", hit(STEVE, 2));
    }

    @Test
    public void ofABurstOfClicksTheOneThatLandedCounts() {
        run(5);
        hit(STEVE, 2); // teaches the round trip: 2 ticks
        run(10);
        click(STEVE); // rejected
        wTap(1);
        click(STEVE); // lands, 2 ticks after the first click
        run(2);
        assertTrue("the click after the tap landed", flash());

        run(10);
        click(STEVE); // lands
        wTap(1);
        assertFalse("the click before the tap landed", flash());
    }

    @Test
    public void spamClickingWhileTheyCannotBeHitChangesNothing() {
        run(5);
        hit(STEVE, 2);
        click(STEVE);
        wTap(2);
        for (int i = 0; i < 4; i++) {
            click(STEVE);
            run(2);
        }
        assertTrue(hit(STEVE, 2));
    }

    @Test
    public void someoneElsesHitOnThemIsNotYours() {
        run(5);
        hit(STEVE, 2);
        wTap(2);
        run(8);
        click(STEVE);
        run(2 + WTapDetector.LATE_TICKS + 1);
        assertFalse("flashed too long after the click", flash());
    }

    @Test
    public void theRedOfTheLastHitIsNotANewFlash() {
        run(5);
        hit(STEVE, 2);
        wTap(2);
        run(6);
        d.attack(STEVE, 3); // still red from the last hit
        for (int left = 2; left >= 0; left--) assertFalse(d.hurtTime(left));
        run(2);
        assertTrue(flash());
    }

    @Test
    public void aTapCarriesOverToAnotherPlayer() {
        run(5);
        hit(STEVE, 2);
        wTap(2);
        assertTrue(hit(ALEX, 2));
    }

    @Test
    public void aLongBreakStartsANewFight() {
        run(5);
        hit(STEVE, 2);
        wTap(2);
        run(WTapDetector.COMBO_TICKS);
        assertFalse(hit(STEVE, 2));
    }

    @Test
    public void everyHitInARowCountsWTapOrNot() {
        run(5);
        for (int n = 1; n <= 3; n++) {
            run(10);
            assertFalse("W held", hit(STEVE, 2));
            assertEquals(n, d.combo());
        }
        wTap(2);
        run(8);
        assertTrue(hit(STEVE, 2));
        assertEquals(4, d.combo());
        run(10);
        assertFalse("the next one without a tap", hit(STEVE, 2));
        assertEquals("goes on", 5, d.combo());
        run(10);
        hit(ALEX, 2);
        assertEquals("another player too", 6, d.combo());
    }

    @Test
    public void beingHurtStartsTheComboAgain() {
        run(5);
        hit(STEVE, 2);
        run(10);
        hit(STEVE, 2);
        assertEquals(2, d.combo());
        d.hurtSelf();
        assertEquals(0, d.combo());
        wTap(2);
        run(8);
        assertTrue("the W tap still works", hit(STEVE, 2));
        assertEquals(1, d.combo());
    }

    @Test
    public void aPauseStartsTheComboAgain() {
        run(5);
        hit(STEVE, 2);
        run(WTapDetector.COMBO_TICKS - 2);
        hit(STEVE, 2);
        assertEquals("just in time", 2, d.combo());
        run(WTapDetector.COMBO_TICKS);
        hit(STEVE, 2);
        assertEquals(1, d.combo());
    }

    @Test
    public void someoneElsesHitIsNotPartOfTheCombo() {
        run(5);
        hit(STEVE, 2);
        run(10);
        click(STEVE);
        run(2 + WTapDetector.LATE_TICKS + 1);
        flash();
        assertFalse(landed);
        assertEquals(1, d.combo());
    }

    @Test
    public void aNewWorldStartsClean() {
        run(5);
        hit(STEVE, 2);
        wTap(2);
        run(8);
        click(STEVE);
        assertEquals(STEVE, d.waitingFor());
        d.reset();
        assertEquals(-1, d.waitingFor());
        assertFalse(flash());
        run(5);
        assertFalse(hit(STEVE, 2));
    }

    /** The practice dummy flashes at once; the server joined next answers four ticks later. */
    @Test
    public void aNewWorldHasItsOwnRoundTrip() {
        for (int i = 0; i < 8; i++) {
            run(12);
            hit(ALEX, 0);
        }
        d.reset();
        run(5);
        hit(STEVE, 4);
        wTap(2);
        run(8);
        assertTrue(hit(STEVE, 4));
    }

    @Test
    public void itStopsWaitingForAFlashThatNeverCame() {
        click(STEVE);
        run(WTapDetector.CONFIRM_TICKS);
        assertEquals(STEVE, d.waitingFor());
        run(1);
        assertEquals(-1, d.waitingFor());
    }
}

package com.bedwarsqol.feature;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class JoinBurstTest {

    private static final String SELF = "Me";

    private static PartyRoster.Partymates mates(int expected, String... keys) {
        return new PartyRoster.Partymates(new HashSet<>(Arrays.asList(keys)), expected);
    }

    private static final PartyRoster.Partymates SOLO = mates(0);

    /** Adds the names as one same-instant run, then ticks until it closes; true iff it closed as a party. */
    private static boolean burst(JoinBurst b, PartyRoster.Partymates partymates, String... names) {
        for (String n : names) b.add(n);
        boolean party = false;
        int closes = 0;
        for (int tick = 0; tick < 10; tick++) {
            if (b.closedAsParty(SELF, partymates)) {
                party = true;
                closes++;
            }
        }
        assertTrue("fired more than once", closes <= 1);
        return party;
    }

    // ---- Today's rule, pinned with no roster (null partymates) ----

    @Test
    public void constantsMatchTodaysPartyJoinAlert() {
        assertEquals(3, JoinBurst.BURST_TICKS);
        assertEquals(3, JoinBurst.PARTY_MIN);
    }

    @Test
    public void threeTogetherAlert() {
        assertTrue(burst(new JoinBurst(), null, "Aa1", "Bb2", "Cc3"));
    }

    @Test
    public void twoTogetherStaySilent() {
        assertFalse(burst(new JoinBurst(), null, "Aa1", "Bb2"));
    }

    @Test
    public void aBurstIncludingSelfIsSuppressed() {
        assertFalse(burst(new JoinBurst(), null, "Aa1", "me", "Bb2", "Cc3", "Dd4"));
    }

    @Test
    public void theBurstClosesOnTheFourthQuietTick() {
        JoinBurst b = new JoinBurst();
        b.add("Aa1");
        b.add("Bb2");
        b.add("Cc3");
        assertFalse(b.closedAsParty(SELF, null));
        assertFalse(b.closedAsParty(SELF, null));
        assertFalse(b.closedAsParty(SELF, null));
        assertTrue(b.closedAsParty(SELF, null));
        assertFalse(b.closedAsParty(SELF, null));
    }

    /** Code review C2-O4: the alert refreshes tab names only on the tick a burst is about to be judged. */
    @Test
    public void closesOnNextTickIsTrueOnlyRightBeforeTheJudgingTick() {
        JoinBurst b = new JoinBurst();
        assertFalse("nothing open", b.closesOnNextTick());
        b.add("Aa1");
        b.add("Bb2");
        b.add("Cc3");
        for (int i = 0; i < 3; i++) {
            assertFalse("quiet tick " + i, b.closesOnNextTick());
            assertFalse(b.closedAsParty(SELF, null));
        }
        assertTrue(b.closesOnNextTick());
        assertTrue(b.closedAsParty(SELF, null));
        assertFalse("already judged", b.closesOnNextTick());
        assertFalse(b.closedAsParty(SELF, null));

        b.add("Dd4");
        for (int i = 0; i < 3; i++) b.closedAsParty(SELF, null);
        b.add("Ee5");                                          // extended: closing moves on
        assertFalse(b.closesOnNextTick());
        b.reset();
        assertFalse("reset", b.closesOnNextTick());
    }

    @Test
    public void namesWithinThreeTicksMergeAndAGapSplits() {
        JoinBurst b = new JoinBurst();
        b.add("Aa1");
        b.closedAsParty(SELF, null);
        b.closedAsParty(SELF, null);
        b.closedAsParty(SELF, null);
        b.add("Bb2");                    // three ticks later: same burst
        b.add("Cc3");
        assertTrue(burst(b, null));

        JoinBurst split = new JoinBurst();
        split.add("Aa1");
        split.add("Bb2");
        for (int i = 0; i < 4; i++) split.closedAsParty(SELF, null);
        assertFalse(burst(split, null, "Cc3"));
    }

    @Test
    public void nullSelfCountsEveryName() {
        JoinBurst b = new JoinBurst();
        b.add("Aa1");
        b.add("Bb2");
        b.add("Cc3");
        for (int i = 0; i < 3; i++) b.closedAsParty(null, null);
        assertTrue(b.closedAsParty(null, null));
    }

    @Test
    public void resetDropsAnOpenBurst() {
        JoinBurst b = new JoinBurst();
        b.add("Aa1");
        b.add("Bb2");
        b.add("Cc3");
        b.reset();
        for (int i = 0; i < 10; i++) assertFalse(b.closedAsParty(SELF, null));
        assertTrue(burst(b, null, "Dd4", "Ee5", "Ff6"));
    }

    // ---- With a fresh roster ----

    @Test
    public void aNamedPartyWithThreeStrangersAlerts() {
        assertTrue(burst(new JoinBurst(), mates(2, "bob", "carl"), "Bob", "Me", "Carl", "X1x", "Y2y", "Z3z"));
    }

    @Test
    public void aNamedPartyAloneIsSilent() {
        assertFalse(burst(new JoinBurst(), mates(3, "bob", "carl", "dan"), "Bob", "Me", "Carl", "Dan"));
    }

    @Test
    public void aNamedPartyWithTwoStrangersIsSilent() {
        assertFalse(burst(new JoinBurst(), mates(2, "bob", "carl"), "Bob", "Me", "Carl", "X1x", "Y2y"));
    }

    @Test
    public void freshSoloWithThreeStrangersAlerts() {
        assertTrue(burst(new JoinBurst(), SOLO, "Me", "X1x", "Y2y", "Z3z"));
        assertFalse(burst(new JoinBurst(), SOLO, "Me", "X1x", "Y2y"));
    }

    @Test
    public void anUnresolvedPartymateWithSelfInTheBurstSuppressesAsToday() {
        // Party of three, only Bob named: the other partymate could be any of the strangers.
        assertFalse(burst(new JoinBurst(), mates(2, "bob"), "Bob", "Me", "X1x", "Y2y", "Z3z", "W4w"));
    }

    @Test
    public void aNickedPartymateWithSelfInTheBurstSuppressesAsToday() {
        // Both partymates named, but one joins under a nick, so only one is matched.
        assertFalse(burst(new JoinBurst(), mates(2, "bob", "carl"), "Bob", "Me", "Nick99", "X1x", "Y2y", "Z3z"));
    }

    @Test
    public void aLateNamedPartymateMergingWithADuoIsSilent() {
        PartyRoster.Partymates p = mates(1, "bob");
        JoinBurst b = new JoinBurst();
        assertFalse(burst(b, p, "Me"));                       // we arrive first; Bob lags behind
        assertFalse(burst(b, p, "Bob", "X1x", "Y2y"));        // Bob lands with an enemy duo
        // Today's rule would have alerted on that second burst.
        assertTrue(burst(new JoinBurst(), null, "Bob", "X1x", "Y2y"));
    }

    @Test
    public void strangersAreJudgedWithoutSelfEvenWhenThePartymateIsLate() {
        // Self in the burst but our partymate is in a later one: suppressed like today.
        assertFalse(burst(new JoinBurst(), mates(1, "bob"), "Me", "X1x", "Y2y", "Z3z"));
    }

    @Test
    public void theDecisionUsesThePartymatesPassedAtClose() {
        JoinBurst b = new JoinBurst();
        b.add("Bob");
        b.add("Carl");
        b.add("Dan");
        for (int i = 0; i < 3; i++) assertFalse(b.closedAsParty(SELF, null));
        // The roster caught up after the joins: at close Bob, Carl and Dan are known partymates.
        assertFalse(b.closedAsParty(SELF, mates(3, "bob", "carl", "dan")));

        JoinBurst same = new JoinBurst();
        same.add("Bob");
        same.add("Carl");
        same.add("Dan");
        for (int i = 0; i < 3; i++) assertFalse(same.closedAsParty(SELF, mates(3, "bob", "carl", "dan")));
        assertTrue(same.closedAsParty(SELF, null));           // no roster at close: today's rule
    }

    @Test
    public void matchingIgnoresCase() {
        assertFalse(burst(new JoinBurst(), mates(1, "bob"), "BOB", "me", "X1x", "Y2y"));
        assertTrue(burst(new JoinBurst(), mates(1, "bob"), "BOB", "ME", "X1x", "Y2y", "Z3z"));
        assertTrue(burst(new JoinBurst(), SOLO, "mE", "X1x", "Y2y", "Z3z"));
    }
}

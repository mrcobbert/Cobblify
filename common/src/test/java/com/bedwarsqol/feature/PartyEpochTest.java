package com.bedwarsqol.feature;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Pins conservative party-epoch bumps for pending /pc automation. */
public class PartyEpochTest {

    @Test
    public void bumpsOnLeaveKickAndDisband() {
        PartyEpoch epoch = new PartyEpoch();
        assertEquals(0, epoch.current());
        assertTrue(epoch.observeChat("You left the party."));
        assertEquals(1, epoch.current());
        assertTrue(epoch.observeChat("The party was disbanded"));
        assertEquals(2, epoch.current());
        assertTrue(epoch.observeChat("You have been kicked from the party"));
        assertEquals(3, epoch.current());
        assertTrue(epoch.observeChat("Steve has disbanded the party!"));
        assertEquals(4, epoch.current());
    }

    @Test
    public void ignoresInviteExpiryTransferAndPartyChat() {
        PartyEpoch epoch = new PartyEpoch();
        assertFalse(epoch.observeChat("The party invite from Steve has expired."));
        assertFalse(epoch.observeChat("The party was transferred to Steve"));
        assertFalse(epoch.observeChat("Party > Steve: hello"));
        assertFalse(epoch.observeChat("Steve has joined (3/16)!"));
        assertFalse(epoch.observeChat(null));
        assertEquals(0, epoch.current());
    }

    @Test
    public void membershipStartsUnknownAndFallsToRejectionOrLeave() {
        PartyEpoch epoch = new PartyEpoch();
        assertTrue(epoch.inParty()); // unknown allows sending

        // All three rejection wordings seen in real logs; each tells us the state, changes nothing.
        for (String rejection : new String[] {
                "You are not in a party.",
                "You are not in a party right now.",
                "You are not currently in a party." }) {
            assertFalse(epoch.observeChat("Party > Steve: rejoin"));
            assertTrue(epoch.inParty());
            assertFalse(epoch.observeChat(rejection));
            assertFalse("not matched: " + rejection, epoch.inParty());
            assertEquals(0, epoch.current());
        }

        assertTrue(epoch.observeChat("You left the party."));
        assertFalse(epoch.inParty());
        assertEquals(1, epoch.current());
    }

    @Test
    public void selfJoinRestoresMembership() {
        PartyEpoch epoch = new PartyEpoch();
        assertTrue(epoch.observeChat("You left the party."));
        assertFalse(epoch.inParty());
        assertFalse(epoch.observeChat("You have joined StunrunWasTaken's party!"));
        assertTrue(epoch.inParty());
        assertTrue(epoch.observeChat("You left the party."));
        assertFalse(epoch.observeChat("You have joined [VIP+] SpacePandaRemix's party!"));
        assertTrue(epoch.inParty());
    }

    @Test
    public void disbandVariantWithTrailingReasonStillEndsTheParty() {
        PartyEpoch epoch = new PartyEpoch();
        assertTrue(epoch.observeChat(
                "The party was disbanded because all invites expired and the party was empty."));
        assertFalse(epoch.inParty());
        assertEquals(1, epoch.current());
    }

    @Test
    public void ourOwnFkdrPrefixDoesNotHidePartyChat() {
        PartyEpoch epoch = new PartyEpoch();
        assertFalse(epoch.observeChat("You are not in a party."));
        assertFalse(epoch.inParty());
        // ChatNameTags prepends its bracket ahead of the line — seen in real logs.
        assertFalse(epoch.observeChat("[7.19] Party > [VIP] wnmv: i died"));
        assertTrue(epoch.inParty());
    }

    @Test
    public void partyChatIsNeverReadAsASystemLine() {
        PartyEpoch epoch = new PartyEpoch();
        // A member typing a system-looking message must not end the party.
        assertFalse(epoch.observeChat("Party > Steve: The party was disbanded"));
        assertFalse(epoch.observeChat("Party > Steve: You are not in a party right now."));
        assertFalse(epoch.observeChat("[7.19] Party > Steve: You left the party."));
        assertEquals(0, epoch.current());
        assertTrue(epoch.inParty());
    }

    @Test
    public void lobbyChatCannotSpoofMembershipSignals() {
        PartyEpoch epoch = new PartyEpoch();
        // Real log shapes: rank/level/shout prefixes strip away, but the name+colon head remains.
        assertFalse(epoch.observeChat("[83✫] [VIP] ixdine: you are not in a party"));
        assertFalse(epoch.observeChat("[SHOUT] [GREEN] [MVP+] UrBeds: Party > fake"));
        assertFalse(epoch.observeChat("[MVP++] Linkze: you left the party"));
        assertEquals(0, epoch.current());
        assertTrue(epoch.inParty());
    }

    // ---- M2: leader-side joins and invites restore membership ------------------------------

    private static PartyEpoch partyless() {
        PartyEpoch epoch = new PartyEpoch();
        assertFalse(epoch.observeChat("You are not in a party."));
        assertFalse(epoch.inParty());
        return epoch;
    }

    @Test
    public void leaderSideJoinRestoresMembership() {
        for (String join : new String[] {
                "[MVP+] Alex joined the party.",
                "[VIP] Bob has joined the party!",
                "Alex joined the party." }) {
            PartyEpoch epoch = partyless();
            assertFalse("bumped on: " + join, epoch.observeChat(join));
            assertTrue("not restored by: " + join, epoch.inParty());
            assertEquals(0, epoch.current());
        }
    }

    @Test
    public void inviteLinesRestoreMembership() {
        for (String invite : new String[] {
                "You invited [VIP] Bob to the party! They have 60 seconds to accept.",
                "[MVP+] Lead invited [VIP] Bob to the party!" }) {
            PartyEpoch epoch = partyless();
            assertFalse("bumped on: " + invite, epoch.observeChat(invite));
            assertTrue("not restored by: " + invite, epoch.inParty());
            assertEquals(0, epoch.current());
        }
    }

    @Test
    public void lobbyChatCannotSpoofJoinOrInvite() {
        for (String spoof : new String[] {
                "[VIP] ixdine: bob joined the party",
                "[MVP++] Linkze: you invited me to the party",
                "[83✫] [VIP] ixdine: Alex joined the party.",
                "Steve invited everyone to the party at his house" }) {
            PartyEpoch epoch = partyless();
            assertFalse(epoch.observeChat(spoof));
            assertFalse("restored by spoof: " + spoof, epoch.inParty());
        }
    }

    /** A6: a fresh roster saying we are in a party restores {@code /pc} after "not in a party". */
    @Test
    public void rosterInPartyRestoresAfterNotInAParty() {
        PartyEpoch epoch = new PartyEpoch();
        assertFalse(epoch.observeChat("You are not currently in a party."));
        assertFalse(epoch.inParty());
        epoch.observeRoster(true);
        assertTrue(epoch.inParty());
        assertEquals(0, epoch.current()); // restoring never bumps
    }

    /** A6: a roster saying not in a party neither blocks {@code /pc} nor bumps the epoch. */
    @Test
    public void rosterNotInPartyChangesNothing() {
        PartyEpoch epoch = new PartyEpoch();
        epoch.observeRoster(false);
        assertTrue(epoch.inParty());
        assertEquals(0, epoch.current());

        assertTrue(epoch.observeChat("You left the party."));
        assertFalse(epoch.inParty());
        assertEquals(1, epoch.current());
        epoch.observeRoster(false);
        assertFalse(epoch.inParty());
        assertEquals(1, epoch.current());
    }

    /**
     * Code review round 1, O1: the Ornithe runtime also leaves Hypixel's PARTY channel on this line,
     * so the helper must match exactly the lines {@link PartyEpoch#observeChat} reads as "not in a party".
     */
    @Test
    public void notInPartyReplyMatchesExactlyTheLinesThatClearInParty() {
        String[] replies = {
                "You are not in a party.",
                "You are not in a party right now.",
                "You are not currently in a party.",
                "[7.19] You are not in a party.",
                "  you are not in a party  ",
        };
        for (String line : replies) {
            assertTrue(line, PartyEpoch.isNotInPartyReply(line));
            PartyEpoch epoch = new PartyEpoch();
            assertFalse(line, epoch.observeChat(line));
            assertFalse(line, epoch.inParty());
        }
        String[] others = {
                "Party > Steve: You are not in a party right now.",
                "[83\u272b] [VIP] ixdine: you are not in a party",
                "Steve: You are not in a party.",
                "You left the party.",
                "The party was disbanded because all invites expired and the party was empty.",
                "",
                null,
        };
        for (String line : others) {
            assertFalse(String.valueOf(line), PartyEpoch.isNotInPartyReply(line));
        }
    }
}

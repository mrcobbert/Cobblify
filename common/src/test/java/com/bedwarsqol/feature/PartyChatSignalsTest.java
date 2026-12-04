package com.bedwarsqol.feature;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PartyChatSignalsTest {

    private static void yes(String... lines) {
        for (String line : lines) assertTrue("not matched: " + line, PartyChatSignals.isMembershipChange(line));
    }

    private static void no(String... lines) {
        for (String line : lines) assertFalse("matched: " + line, PartyChatSignals.isMembershipChange(line));
    }

    @Test
    public void joins() {
        yes("You have joined StunrunWasTaken's party!",
                "You have joined [VIP+] SpacePandaRemix's party!",
                "You have joined [MVP++] Bobs' party!",
                "[MVP+] Alex joined the party.",
                "Alex joined the party.",
                "[VIP] Bob has joined the party!",
                "You'll be partying with: [VIP] FungalBeatle550",
                "You'll be partying with: [MVP+] Alex, Bob");
    }

    @Test
    public void leavesKicksAndRemovals() {
        yes("246sweets has left the party.",
                "[MVP+] Alex has left the party.",
                "Alex left the party.",
                "riblets has been removed from the party.",
                "[VIP] riblets has been removed from the party.",
                "Kicked [MVP+] Throwpo because they were offline.",
                "Kicked Throwpo because they were offline.",
                "[MVP+] Throwpo was removed from your party because they disconnected.",
                "You have been kicked from the party by [MVP+] Throwpo",
                "You have been kicked from the party by Throwpo",
                "You were kicked from the party",
                "You left the party.");
    }

    @Test
    public void disbands() {
        yes("The party was disbanded because all invites expired and the party was empty.",
                "The party was disbanded because the party leader disconnected.",
                "The party was disbanded",
                "[MVP+] Throwpo has disbanded the party!",
                "Steve has disbanded the party!");
    }

    @Test
    public void transfersPromotionsAndDemotions() {
        yes("The party was transferred to [MVP+] CalMWolfs because [MVP+] Throwpo left",
                "The party was transferred to [MVP+] Throwpo by [MVP+] CalMWolfs",
                "The party was transferred to Steve by Alex",
                "[MVP+] Lead has promoted [VIP] Bob to Party Leader",
                "[MVP+] Lead has promoted [VIP] Bob to Party Moderator",
                "Lead has promoted Bob to Party Moderator",
                "[MVP+] Lead has demoted [VIP] Bob to Party Member",
                "Lead has demoted Bob to Party Member");
    }

    @Test
    public void notInAParty() {
        yes("You are not in a party.",
                "You are not in a party right now.",
                "You are not currently in a party.");
    }

    @Test
    public void ourOwnLeadingBracketAndWhitespaceAreTolerated() {
        yes("[7.19] You left the party.",
                "  [MVP+] Alex joined the party.  ",
                "[7.19] [VIP] Bob has left the party.");
    }

    @Test
    public void partyChatNeverMatches() {
        no("Party > Steve: The party was disbanded",
                "Party > Steve: You are not in a party right now.",
                "[7.19] Party > Steve: You left the party.",
                "Party > [MVP+] Alex: Bob joined the party.",
                "Party > Alex joined the party.");
    }

    @Test
    public void nameHeadsNeverMatch() {
        no("[VIP] ixdine: bob joined the party",
                "[83✫] [VIP] ixdine: Alex joined the party.",
                "[MVP++] Linkze: you left the party",
                "[83✫] [VIP] ixdine: you are not in a party",
                "Steve: The party was transferred to Alex by Bob",
                "Steve: You'll be partying with: me",
                "[SHOUT] [GREEN] [MVP+] UrBeds: Kicked Bob because they were offline.");
    }

    @Test
    public void unrelatedLinesDoNotMatch() {
        no(null, "", "   ",
                "Steve has joined (3/16)!",
                "Steve has quit!",
                "The party invite from Steve has expired.",
                "You invited [VIP] Bob to the party! They have 60 seconds to accept.",
                "Steve invited everyone to the party at his house",
                "Alex joined the party at the beach yesterday",
                "The party was disbanded lol jk",
                "Party Members (3)",
                "Party Leader: [MVP+] CalMWolfs ●",
                "Guild > Steve left.",
                "Party Finder > Ghost joined the dungeon group! (Archer Level 9)");
    }
}

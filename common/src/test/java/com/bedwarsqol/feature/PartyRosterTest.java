package com.bedwarsqol.feature;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PartyRosterTest {

    private static final UUID SELF = new UUID(1, 1);
    private static final UUID LEAD = new UUID(2, 2);
    private static final UUID MOD = new UUID(3, 3);
    private static final UUID BOB = new UUID(4, 4);
    private static final UUID GHOST = new UUID(5, 5);   // never resolved
    private static final long FRESH = 3L * 60 * 1000;

    private static HypixelPartyCodec.Member m(UUID id, HypixelPartyCodec.Role role) {
        return new HypixelPartyCodec.Member(id, role);
    }

    private static HypixelPartyCodec.Reply party(HypixelPartyCodec.Member... members) {
        return HypixelPartyCodec.Reply.ok(true, Arrays.asList(members));
    }

    private static final HypixelPartyCodec.Reply SOLO =
            HypixelPartyCodec.Reply.ok(false, Collections.<HypixelPartyCodec.Member>emptyList());

    private static PartyNames names() {
        PartyNames n = new PartyNames();
        n.setSelf(SELF, "Me");
        Map<UUID, String> tab = new HashMap<>();
        tab.put(LEAD, "Lead");
        tab.put(MOD, "Moddy");
        tab.put(BOB, "Bob");
        n.rememberTab(tab);
        return n;
    }

    private static HypixelPartyCodec.Reply fullParty() {
        // Reply order is not role order (ModAPI serializes a HashMap).
        return party(m(BOB, HypixelPartyCodec.Role.MEMBER), m(SELF, HypixelPartyCodec.Role.MEMBER),
                m(MOD, HypixelPartyCodec.Role.MOD), m(LEAD, HypixelPartyCodec.Role.LEADER));
    }

    @Test
    public void nothingBeforeTheFirstReply() {
        PartyRoster r = new PartyRoster(names());
        assertFalse(r.fresh(0));
        assertNull(r.overlayNames("Me", true, "LOBBY", 0));
        assertNull(r.partymates("Me", 0));
        assertTrue(r.members().isEmpty());
    }

    @Test
    public void aReplyStaysFreshForUnderThreeMinutes() {
        PartyRoster r = new PartyRoster(names());
        r.onReply(SOLO, 1_000);
        assertTrue(r.fresh(1_000));
        assertTrue(r.fresh(1_000 + FRESH - 1));
        assertFalse(r.fresh(1_000 + FRESH));
        assertNull(r.overlayNames("Me", true, "LOBBY", 1_000 + FRESH));
        assertNull(r.partymates("Me", 1_000 + FRESH));
    }

    @Test
    public void errorAndNullRepliesDoNotRefresh() {
        PartyRoster r = new PartyRoster(names());
        r.onReply(SOLO, 0);
        r.onReply(HypixelPartyCodec.Reply.error(HypixelPartyCodec.ERROR_RATE_LIMITED), FRESH - 10);
        r.onReply(null, FRESH - 5);
        assertFalse(r.fresh(FRESH));
    }

    @Test
    public void overlayIsNullOffHypixelInMenuOrWithoutSelf() {
        PartyRoster r = new PartyRoster(names());
        r.onReply(fullParty(), 0);
        assertNull(r.overlayNames("Me", false, "LOBBY", 1));
        assertNull(r.overlayNames("Me", true, "MENU", 1));
        assertNull(r.overlayNames(null, true, "LOBBY", 1));
        assertNull(r.overlayNames("", true, "LOBBY", 1));
        assertNotNull(r.overlayNames("Me", true, "LOBBY", 1));
    }

    @Test
    public void notInPartyShowsSelfOnly() {
        PartyRoster r = new PartyRoster(names());
        r.onReply(SOLO, 0);
        for (String ctx : new String[]{"LOBBY", "QUEUE", "GAME"}) {
            assertEquals(Collections.singletonList("Me"), r.overlayNames("Me", true, ctx, 1));
        }
    }

    @Test
    public void partyNamesAreInRoleOrderWithSelfIncluded() {
        PartyRoster r = new PartyRoster(names());
        r.onReply(fullParty(), 0);
        assertEquals(Arrays.asList("Lead", "Moddy", "Bob", "Me"), r.overlayNames("Me", true, "QUEUE", 1));
    }

    @Test
    public void unresolvedMembersAreLeftOutAndShowOnceNamed() {
        PartyNames n = names();
        PartyRoster r = new PartyRoster(n);
        r.onReply(party(m(LEAD, HypixelPartyCodec.Role.LEADER), m(GHOST, HypixelPartyCodec.Role.MOD),
                m(SELF, HypixelPartyCodec.Role.MEMBER)), 0);
        List<String> names = r.overlayNames("Me", true, "GAME", 1);
        assertEquals(Arrays.asList("Lead", "Me"), names);
        assertFalse(names.contains(null));

        Map<UUID, String> later = new HashMap<>();
        later.put(GHOST, "Ghost");
        n.rememberTab(later);
        assertEquals(Arrays.asList("Lead", "Ghost", "Me"), r.overlayNames("Me", true, "GAME", 2));
    }

    @Test
    public void selfIsNamedFromTheCallerEvenWhenNamesHasNoSelf() {
        PartyNames n = new PartyNames();      // no self, no tab: nobody resolves
        PartyRoster r = new PartyRoster(n);
        r.onReply(party(m(LEAD, HypixelPartyCodec.Role.LEADER)), 0);
        assertEquals(new ArrayList<String>(), r.overlayNames("Me", true, "LOBBY", 1));
        n.setSelf(SELF, "Someone");
        r.onReply(party(m(LEAD, HypixelPartyCodec.Role.LEADER), m(SELF, HypixelPartyCodec.Role.MEMBER)), 2);
        assertEquals(Collections.singletonList("Me"), r.overlayNames("Me", true, "LOBBY", 3));
    }

    @Test
    public void freshSoloPartymatesAreEmptyWithNoneExpected() {
        PartyRoster r = new PartyRoster(names());
        r.onReply(SOLO, 0);
        PartyRoster.Partymates p = r.partymates("Me", 1);
        assertNotNull(p);
        assertTrue(p.keys.isEmpty());
        assertEquals(0, p.expected);
    }

    @Test
    public void partymatesAreLowerCaseResolvedNamesWithoutSelf() {
        PartyRoster r = new PartyRoster(names());
        r.onReply(party(m(LEAD, HypixelPartyCodec.Role.LEADER), m(SELF, HypixelPartyCodec.Role.MEMBER),
                m(BOB, HypixelPartyCodec.Role.MEMBER), m(GHOST, HypixelPartyCodec.Role.MEMBER)), 0);
        PartyRoster.Partymates p = r.partymates("ME", 1);
        assertEquals(new HashSet<>(Arrays.asList("lead", "bob")), p.keys);
        assertEquals(3, p.expected);           // Lead, Bob and the unresolved Ghost
    }

    @Test
    public void selfIsRecognisedByNameWhenItsUuidIsUnknown() {
        PartyNames n = new PartyNames();
        Map<UUID, String> tab = new HashMap<>();
        tab.put(SELF, "Me");
        tab.put(BOB, "Bob");
        n.rememberTab(tab);
        PartyRoster r = new PartyRoster(n);
        r.onReply(party(m(SELF, HypixelPartyCodec.Role.LEADER), m(BOB, HypixelPartyCodec.Role.MEMBER)), 0);
        PartyRoster.Partymates p = r.partymates("me", 1);
        assertEquals(Collections.singleton("bob"), p.keys);
        assertEquals(1, p.expected);
    }

    @Test
    public void aPartyChangeLineHidesPartymatesUntilTheNextReply() {
        PartyRoster r = new PartyRoster(names());
        r.onReply(fullParty(), 0);
        r.markChanging();
        assertNull(r.partymates("Me", 1));
        assertNotNull(r.overlayNames("Me", true, "LOBBY", 1));   // the overlay keeps the last roster
        r.onRequestSent(2);
        r.onReply(HypixelPartyCodec.Reply.error(HypixelPartyCodec.ERROR_RATE_LIMITED), 2);
        assertNull(r.partymates("Me", 3));
        r.onReply(SOLO, 4);
        assertNotNull(r.partymates("Me", 5));
    }

    /**
     * Code review round 1, O2: a reply that left Hypixel before the "joined" line (our earlier poll's,
     * or another mod's) must not end the change. Only a good reply after a request sent after the
     * line does, so until then the Party Join Alert keeps today's rule (null partymates).
     */
    @Test
    public void aReplyWithNoRequestSentSinceTheChangeLineKeepsPartymatesHidden() {
        PartyRoster r = new PartyRoster(names());
        r.onRequestSent(0);
        r.onReply(SOLO, 100);                         // fresh and solo
        assertNotNull(r.partymates("Me", 200));

        r.onRequestSent(900);                         // our 60 s poll, sent before the line
        r.markChanging();                             // "You have joined Lead's party!"
        r.onReply(SOLO, 1_000);                       // stale: computed before we joined
        assertNull(r.partymates("Me", 1_100));
        assertTrue(r.fresh(1_100));                   // still a reply: the overlay may show it

        // With the stale solo roster our own 4-stack would be a false "Party Joined"; null is today's rule.
        JoinBurst burst = new JoinBurst();
        for (String n : new String[]{"Me", "Lead", "Moddy", "Bob"}) burst.add(n);
        boolean alerted = false;
        for (int tick = 0; tick < 10; tick++) {
            if (burst.closedAsParty("Me", r.partymates("Me", 1_100 + tick))) alerted = true;
        }
        assertFalse("our own party alerted", alerted);

        r.onRequestSent(5_900);                       // the post-signal request, after the cooldown
        r.onReply(fullParty(), 6_000);
        PartyRoster.Partymates p = r.partymates("Me", 6_100);
        assertNotNull(p);
        assertEquals(new HashSet<>(Arrays.asList("lead", "moddy", "bob")), p.keys);
    }

    /** A second change line after the send needs a newer send again; a send before any change is moot. */
    @Test
    public void onlyARequestSentAfterTheLatestChangeLineCounts() {
        PartyRoster r = new PartyRoster(names());
        r.onRequestSent(0);                           // nothing is changing yet: no effect
        r.onReply(fullParty(), 100);
        assertNotNull(r.partymates("Me", 150));

        r.markChanging();
        r.onRequestSent(200);
        r.markChanging();                             // another line before the reply
        r.onReply(fullParty(), 300);
        assertNull(r.partymates("Me", 350));
        r.onRequestSent(400);
        r.onReply(fullParty(), 500);
        assertNotNull(r.partymates("Me", 550));

        r.markChanging();
        r.reset();                                    // a new connection forgets the change
        r.onReply(SOLO, 600);
        assertNotNull(r.partymates("Me", 650));
    }

    @Test
    public void resetClearsTheRoster() {
        PartyRoster r = new PartyRoster(names());
        r.onReply(fullParty(), 0);
        assertEquals(4, r.members().size());
        r.reset();
        assertFalse(r.fresh(1));
        assertNull(r.overlayNames("Me", true, "LOBBY", 1));
        assertNull(r.partymates("Me", 1));
        assertTrue(r.members().isEmpty());
        r.markChanging();
        r.reset();
        r.onReply(SOLO, 2);
        assertNotNull(r.partymates("Me", 3));
    }
}

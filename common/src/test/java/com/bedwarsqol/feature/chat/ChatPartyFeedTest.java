package com.bedwarsqol.feature.chat;

import com.bedwarsqol.feature.HypixelPartyCodec;
import com.bedwarsqol.feature.PartyNames;
import com.bedwarsqol.feature.PartyRoster;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The party list the client tells the relay (TASK C9; PLAN "ChatPartyFeed", Amendments 7 and 14): the fresh,
 * settled roster's UUIDs without self, leader first, at most 20, as canonical UUIDs; otherwise an empty list. Sent
 * on every connect and then only when the set changes.
 */
public class ChatPartyFeedTest {

    private static final UUID SELF = UUID.fromString("6b8a5e1c-2d3f-4a5b-9c8d-7e6f5a4b3c2d");
    private static final UUID LEAD = UUID.fromString("9f0e1d2c-3b4a-5968-7766-554433221100");
    private static final UUID BOB = UUID.fromString("c0ffee00-c0ff-ee00-c0ff-ee00c0ffee00");
    private static final UUID MOD = new UUID(3, 3);

    private static HypixelPartyCodec.Member m(UUID id, HypixelPartyCodec.Role role) {
        return new HypixelPartyCodec.Member(id, role);
    }

    private static PartyRoster roster() {
        PartyNames names = new PartyNames();
        names.setSelf(SELF, "Me");
        return new PartyRoster(names);
    }

    private static PartyRoster withParty(long at, HypixelPartyCodec.Member... members) {
        PartyRoster r = roster();
        r.onReply(HypixelPartyCodec.Reply.ok(true, Arrays.asList(members)), at);
        return r;
    }

    private static String u(UUID id) {
        return ChatProtocol.undashed(id);
    }

    @Test
    public void aFreshRosterGivesItsMembersWithoutSelfLeaderFirst() {
        PartyRoster r = withParty(1_000, m(BOB, HypixelPartyCodec.Role.MEMBER), m(SELF, HypixelPartyCodec.Role.MEMBER),
                m(MOD, HypixelPartyCodec.Role.MOD), m(LEAD, HypixelPartyCodec.Role.LEADER));
        assertEquals(Arrays.asList(u(LEAD), u(MOD), u(BOB)), ChatPartyFeed.members(r, SELF, 2_000));
    }

    @Test
    public void noFreshRosterGivesAnEmptyList() {
        assertEquals(Collections.<String>emptyList(), ChatPartyFeed.members(roster(), SELF, 0));
        PartyRoster r = withParty(0, m(LEAD, HypixelPartyCodec.Role.LEADER), m(SELF, HypixelPartyCodec.Role.MEMBER));
        assertEquals(1, ChatPartyFeed.members(r, SELF, PartyRoster.FRESH_MS - 1).size());
        assertEquals("stale", Collections.<String>emptyList(), ChatPartyFeed.members(r, SELF, PartyRoster.FRESH_MS));
        assertEquals(Collections.<String>emptyList(), ChatPartyFeed.members(null, SELF, 0));
    }

    @Test
    public void aChangingRosterGivesAnEmptyList() {
        PartyRoster r = withParty(0, m(LEAD, HypixelPartyCodec.Role.LEADER), m(SELF, HypixelPartyCodec.Role.MEMBER));
        r.markChanging();
        assertEquals(Collections.<String>emptyList(), ChatPartyFeed.members(r, SELF, 1));
    }

    @Test
    public void soloGivesAnEmptyList() {
        PartyRoster r = roster();
        r.onReply(HypixelPartyCodec.Reply.ok(false, Collections.<HypixelPartyCodec.Member>emptyList()), 0);
        assertEquals(Collections.<String>emptyList(), ChatPartyFeed.members(r, SELF, 1));
    }

    @Test
    public void atMostTwentyMembersAreSent() {
        List<HypixelPartyCodec.Member> many = new ArrayList<HypixelPartyCodec.Member>();
        for (int i = 0; i < 30; i++) {
            many.add(m(new UUID(100, i), HypixelPartyCodec.Role.MEMBER));
        }
        many.add(m(LEAD, HypixelPartyCodec.Role.LEADER));
        PartyRoster r = roster();
        r.onReply(HypixelPartyCodec.Reply.ok(true, many), 0);
        List<String> out = ChatPartyFeed.members(r, SELF, 1);
        assertEquals(ChatProtocol.MAX_PARTY, out.size());
        assertEquals("the leader is never the one cut", u(LEAD), out.get(0));
    }

    @Test
    public void connectAlwaysSendsThenOnlyChangesAreSent() {
        ChatPartyFeed feed = new ChatPartyFeed();
        PartyRoster r = withParty(0, m(LEAD, HypixelPartyCodec.Role.LEADER), m(BOB, HypixelPartyCodec.Role.MEMBER),
                m(SELF, HypixelPartyCodec.Role.MEMBER));
        assertEquals(Arrays.asList(u(LEAD), u(BOB)), feed.onConnect(r, SELF, 1));
        assertNull("unchanged", feed.poll(r, SELF, 2));

        PartyRoster reordered = withParty(3, m(BOB, HypixelPartyCodec.Role.LEADER),
                m(LEAD, HypixelPartyCodec.Role.MEMBER), m(SELF, HypixelPartyCodec.Role.MEMBER));
        assertNull("order does not matter", feed.poll(reordered, SELF, 4));

        r.markChanging();
        assertEquals(Collections.<String>emptyList(), feed.poll(r, SELF, 5));
        assertNull(feed.poll(r, SELF, 6));

        assertEquals("a reconnect sends again", Collections.<String>emptyList(), feed.onConnect(r, SELF, 7));
        PartyRoster back = withParty(8, m(LEAD, HypixelPartyCodec.Role.LEADER), m(SELF, HypixelPartyCodec.Role.MEMBER));
        assertEquals(Collections.singletonList(u(LEAD)), feed.poll(back, SELF, 9));
    }

    @Test
    public void theFeedEncodesAsHelloAndPartyFrames() {
        PartyRoster r = withParty(0, m(LEAD, HypixelPartyCodec.Role.LEADER), m(SELF, HypixelPartyCodec.Role.MEMBER));
        List<String> list = new ChatPartyFeed().onConnect(r, SELF, 1);
        String hello = ChatProtocol.hello(list, false);
        assertTrue(hello, hello.contains("\"party\":[\"" + u(LEAD) + "\"]"));
    }
}

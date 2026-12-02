package com.bedwarsqol.feature.chat;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.bedwarsqol.feature.chat.ChatFixture.json;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * Send outcomes (TASK C7; PLAN "ChatSendTracker"): ids, the own echo on ack, the grey hint when a party message
 * reached nobody (at most once a minute), "Not sent" after 3 s without an ack, and one notice per error code.
 */
public class ChatSendTrackerTest {

    private static final List<String> NOTHING = Collections.<String>emptyList();

    @Test
    public void sendsGetIncreasingIdsAndEncodeAsSayFrames() {
        ChatSendTracker t = new ChatSendTracker();
        ChatSendTracker.Sent a = t.send(ChatProtocol.Channel.PARTY, "hi team", 0);
        ChatSendTracker.Sent b = t.send(ChatProtocol.Channel.GLOBAL, "hello everyone", 0);
        assertEquals(1, a.id);
        assertEquals(2, b.id);
        assertEquals(ChatFixture.object("clientToServer").get("sayParty"), json(a.frame));
        assertEquals(ChatFixture.object("clientToServer").get("sayGlobal"), json(b.frame));
        assertEquals(2, t.pending());
    }

    @Test
    public void idsWrapBackToOne() {
        ChatSendTracker t = new ChatSendTracker(Integer.MAX_VALUE);
        assertEquals(Integer.MAX_VALUE, t.send(ChatProtocol.Channel.PARTY, "a", 0).id);
        assertEquals(1, t.send(ChatProtocol.Channel.PARTY, "b", 0).id);
    }

    @Test
    public void aMessageTooBigToSendIsRefusedUpFront() {
        StringBuilder big = new StringBuilder();
        while (big.length() < 400) {
            big.append('中');
        }
        ChatSendTracker t = new ChatSendTracker();
        assertNull(t.send(ChatProtocol.Channel.PARTY, big.toString(), 0));
        assertEquals(0, t.pending());
    }

    @Test
    public void anAckEchoesTheOwnMessage() {
        ChatSendTracker t = new ChatSendTracker();
        int id = t.send(ChatProtocol.Channel.GLOBAL, "hello §cyou", 0).id;
        assertEquals(Collections.singletonList(ChatLines.global("Alice", "hello cyou")), t.onAck(id, 3, "Alice", 10));
        assertEquals(0, t.pending());
        assertEquals("a second ack for the id", NOTHING, t.onAck(id, 3, "Alice", 11));
    }

    @Test
    public void aGlobalEchoShowsWhatTheRelayDelivered() {
        ChatSendTracker t = new ChatSendTracker();
        String emoji = new String(Character.toChars(0x1F600));
        int id = t.send(ChatProtocol.Channel.GLOBAL, "\uff47\uff47 \u4e2d " + emoji + " wp", 0).id;
        assertEquals("fullwidth folds by NFKC, CJK and emoji are not delivered",
                Collections.singletonList("§3Cobblify §bGlobal §8> §7Alice§f: gg wp"), t.onAck(id, 1, "Alice", 10));
    }

    @Test
    public void aPartyMessageThatReachedNobodyGetsOneHintAMinute() {
        ChatSendTracker t = new ChatSendTracker();
        String echo = ChatLines.party("Alice", "hi");
        int a = t.send(ChatProtocol.Channel.PARTY, "hi", 0).id;
        assertEquals(Arrays.asList(echo, ChatLines.NO_PARTYMATES), t.onAck(a, 0, "Alice", 100));
        int b = t.send(ChatProtocol.Channel.PARTY, "hi", 200).id;
        assertEquals("within the minute", Collections.singletonList(echo), t.onAck(b, 0, "Alice", 300));
        int c = t.send(ChatProtocol.Channel.PARTY, "hi", 60_000).id;
        assertEquals(Arrays.asList(echo, ChatLines.NO_PARTYMATES), t.onAck(c, 0, "Alice", 60_100));
        int d = t.send(ChatProtocol.Channel.GLOBAL, "hi", 200_000).id;
        assertEquals("global never hints", Collections.singletonList(ChatLines.global("Alice", "hi")),
                t.onAck(d, 0, "Alice", 200_100));
    }

    @Test
    public void noAckWithinThreeSecondsIsNotSent() {
        ChatSendTracker t = new ChatSendTracker();
        int id = t.send(ChatProtocol.Channel.PARTY, "hi", 1_000).id;
        assertEquals(NOTHING, t.expire(3_999));
        assertEquals(Collections.singletonList(ChatLines.TIMEOUT), t.expire(4_000));
        assertEquals(NOTHING, t.expire(5_000));
        assertEquals("a late ack is dropped", NOTHING, t.onAck(id, 1, "Alice", 5_000));
    }

    @Test
    public void anErrorForASendGivesItsNotice() {
        ChatSendTracker t = new ChatSendTracker();
        int id = t.send(ChatProtocol.Channel.GLOBAL, "www.example.com", 0).id;
        assertEquals(Collections.singletonList(ChatLines.errorNotice("link")), t.onErr(id, "link"));
        assertEquals(0, t.pending());
        assertEquals("the id is done", NOTHING, t.onErr(id, "link"));
        assertEquals(NOTHING, t.onAck(id, 1, "Alice", 1));
    }

    @Test
    public void anErrorWithoutAnIdGivesItsNotice() {
        ChatSendTracker t = new ChatSendTracker();
        assertEquals(Collections.singletonList(ChatLines.NOT_ALLOWED), t.onErr(null, "notowner"));
        assertEquals(Collections.singletonList(ChatLines.errorNotice("rate")), t.onErr(null, "rate"));
    }

    @Test
    public void anAckWithoutAValidSelfNameStillEchoes() {
        ChatSendTracker t = new ChatSendTracker();
        int id = t.send(ChatProtocol.Channel.PARTY, "hi", 0).id;
        List<String> lines = t.onAck(id, 1, null, 1);
        assertEquals(1, lines.size());
        assertNotNull(lines.get(0));
        assertEquals(ChatLines.party("You", "hi"), lines.get(0));
    }
}

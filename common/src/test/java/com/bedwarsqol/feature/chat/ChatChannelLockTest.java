package com.bedwarsqol.feature.chat;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class ChatChannelLockTest {

    private static final ChatProtocol.Channel P = ChatProtocol.Channel.PARTY;
    private static final ChatProtocol.Channel G = ChatProtocol.Channel.GLOBAL;

    @Test
    public void bareCommandLocksSwitchesAndLeaves() {
        ChatChannelLock lock = new ChatChannelLock();
        assertNull(lock.locked());
        assertEquals(ChatLines.channelJoined(P), lock.toggle(P, true));
        assertEquals(P, lock.locked());
        assertEquals("the other command switches", ChatLines.channelJoined(G), lock.toggle(G, true));
        assertEquals(G, lock.locked());
        assertEquals(ChatLines.channelLeft(G), lock.toggle(G, true));
        assertNull(lock.locked());
    }

    @Test
    public void aChannelThatIsOffDoesNotLockButCanStillBeLeft() {
        ChatChannelLock lock = new ChatChannelLock();
        assertEquals(ChatLines.GLOBAL_OFF, lock.toggle(G, false));
        assertEquals(ChatLines.PARTY_OFF, lock.toggle(P, false));
        assertNull(lock.locked());
        lock.toggle(G, true);
        assertEquals("leaving works with the setting off", ChatLines.channelLeft(G), lock.toggle(G, false));
        assertNull(lock.locked());
    }

    @Test
    public void onlyPlainLinesAreRouted() {
        ChatChannelLock lock = new ChatChannelLock();
        assertNull("no lock: normal chat", lock.route("hello"));
        lock.toggle(P, true);
        assertEquals(P, lock.route("hello"));
        assertEquals(P, lock.route("  hello there  "));
        assertNull(lock.route(""));
        assertNull(lock.route("   "));
        assertNull(lock.route(null));
        assertNull("commands pass through", lock.route("/pc hello"));
        assertNull(lock.route("/chatreport x"));
        assertEquals("and keep the lock", P, lock.locked());
    }

    @Test
    public void hypixelsChatCommandLeavesTheLock() {
        ChatChannelLock lock = new ChatChannelLock();
        lock.toggle(G, true);
        assertNull(lock.route("/chat a"));
        assertNull(lock.locked());
        lock.toggle(G, true);
        assertNull(lock.route(" /CHAT"));
        assertNull(lock.locked());
    }

    @Test
    public void resetGoesBackToNormalChat() {
        ChatChannelLock lock = new ChatChannelLock();
        lock.toggle(P, true);
        lock.reset();
        assertNull(lock.locked());
        assertNull(lock.route("hello"));
    }
}

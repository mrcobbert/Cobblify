package com.bedwarsqol.feature;

import com.bedwarsqol.feature.chat.ChatFixture;
import com.bedwarsqol.feature.chat.ChatLifecycle;
import com.bedwarsqol.feature.chat.ChatLines;
import com.bedwarsqol.feature.chat.ChatProtocol;
import com.bedwarsqol.feature.chat.ChatSendTracker;
import com.bedwarsqol.feature.chat.PlayerKeys;
import com.bedwarsqol.rewind.watch.PlaybackConnection;
import com.bedwarsqol.stats.ChatAuthClient;
import com.mojang.authlib.GameProfile;
import net.minecraft.client.network.NetHandlerPlayClient;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static com.bedwarsqol.feature.chat.ChatLifecycle.Action.AUTH;
import static com.bedwarsqol.feature.chat.ChatLifecycle.Action.CONNECT;
import static com.bedwarsqol.feature.chat.ChatLifecycle.Action.DISCONNECT;
import static com.bedwarsqol.feature.chat.ChatLifecycle.Action.IDLE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * How {@link ChatRelay} routes server frames to chat lines (TASK C7, C8; PLAN 2026-12-01 Phase 2 contracts,
 * Amendment 29): a message becomes a line only on a channel that is on, with the server's name and the text made
 * plain; an ack echoes our own message under the name from {@code welcome}; every {@code err} becomes its notice; an
 * owner reply becomes its line; frames of a stale socket, malformed frames and frames with an invalid name print
 * nothing. Offline, the commands answer at once and never queue anything.
 */
public class ChatRelayTest {

    private static final List<String> NOTHING = Collections.<String>emptyList();

    private final AtomicLong clock = new AtomicLong(1_764_633_600_000L);
    private final ChatRelay relay = new ChatRelay(clock::get);

    private List<String> frame(String json) {
        return relay.onFrame(relay.generation(), json, true, true);
    }

    @Test
    public void messagesPrintWithTheServerNameAndPlainText() {
        assertEquals(Collections.singletonList(ChatLines.party("Alice", "hi team")),
                frame("{\"t\":\"msg\",\"ch\":\"p\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\","
                        + "\"text\":\"hi team\",\"ts\":1}"));
        assertEquals(Collections.singletonList(ChatLines.global("Bob_2", "a b")),
                frame("{\"t\":\"msg\",\"ch\":\"g\",\"uuid\":\"9f0e1d2c3b4a59687766554433221100\",\"name\":\"Bob_2\","
                        + "\"text\":\"a\\nb\",\"ts\":1}"));
        assertEquals("§3Cobblify §bGlobal §8> §7Bob_2§f: a b", ChatLines.global("Bob_2", "a\nb"));
    }

    @Test
    public void aChannelThatIsOffPrintsNothing() {
        String party = "{\"t\":\"msg\",\"ch\":\"p\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\","
                + "\"text\":\"x\",\"ts\":1}";
        String global = party.replace("\"ch\":\"p\"", "\"ch\":\"g\"");
        assertEquals(NOTHING, relay.onFrame(relay.generation(), party, false, true));
        assertEquals(NOTHING, relay.onFrame(relay.generation(), global, true, false));
    }

    @Test
    public void badFramesStaleFramesAndBadNamesPrintNothing() {
        String ok = "{\"t\":\"msg\",\"ch\":\"p\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\","
                + "\"text\":\"x\",\"ts\":1}";
        assertEquals(NOTHING, relay.onFrame(relay.generation() + 1, ok, true, true));
        assertEquals(NOTHING, frame(ok.replace("Alice", "Al ice")));
        assertEquals(NOTHING, frame(ok.replace("Alice", "§cAlice")));
        assertEquals(NOTHING, frame("not json"));
        assertEquals(NOTHING, frame("{\"t\":\"nope\"}"));
    }

    @Test
    public void anAckEchoesUnderTheWelcomeName() {
        assertEquals(NOTHING, frame("{\"t\":\"welcome\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\","
                + "\"name\":\"Alice\"}"));
        assertEquals("Alice", relay.selfName());
        assertEquals("6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", relay.selfUuid());
        ChatSendTracker.Sent s = relay.tracker().send(ChatProtocol.Channel.PARTY, "hi", clock.get());
        assertEquals(Arrays.asList(ChatLines.party("Alice", "hi"), ChatLines.NO_PARTYMATES),
                frame("{\"t\":\"ack\",\"id\":" + s.id + ",\"n\":0}"));
    }

    @Test
    public void errorsAndOwnerRepliesBecomeTheirLines() {
        // An id-less ban comes from the lifecycle's one notice (code review 2 O2), not as a line of its own.
        assertEquals(NOTHING, frame("{\"t\":\"err\",\"code\":\"banned\"}"));
        assertEquals(ChatLines.BANNED, relay.lifecycleForTest().pollNotice());
        assertEquals(Collections.singletonList(ChatLines.NOT_ALLOWED), frame("{\"t\":\"err\",\"code\":\"notowner\"}"));
        assertEquals(Collections.singletonList(ChatLines.admin(true, "Banned Griefer_1 for 24 h.")),
                frame("{\"t\":\"admin\",\"ok\":true,\"text\":\"Banned Griefer_1 for 24 h.\"}"));
        ChatSendTracker.Sent s = relay.tracker().send(ChatProtocol.Channel.GLOBAL, "see scam.gg", clock.get());
        assertEquals(Collections.singletonList(ChatLines.errorNotice("link")),
                frame("{\"t\":\"err\",\"id\":" + s.id + ",\"code\":\"link\"}"));
    }

    @Test
    public void offlineTheCommandsAnswerAtOnce() {
        assertEquals(Collections.singletonList(ChatLines.OFFLINE), relay.say(ChatProtocol.Channel.PARTY, "hi", true));
        assertEquals(Collections.singletonList(ChatLines.OFFLINE), relay.say(ChatProtocol.Channel.GLOBAL, "hi", true));
        assertEquals(Collections.singletonList(ChatLines.PARTY_OFF),
                relay.say(ChatProtocol.Channel.PARTY, "hi", false));
        assertEquals(Collections.singletonList(ChatLines.GLOBAL_OFF),
                relay.say(ChatProtocol.Channel.GLOBAL, "hi", false));
        assertEquals("nothing is waiting for an ack", 0, relay.tracker().pending());
        assertEquals(Collections.singletonList(ChatLines.OFFLINE),
                relay.admin(new String[]{"kill", "on"}));
        assertEquals(1, relay.admin(new String[]{"nonsense"}).size());
        assertNull("no socket", relay.socketForTest());
    }

    // ------------------------------------------------------------------ code review 1

    private static final UUID SELF = UUID.fromString("6b8a5e1c-2d3f-4a5b-9c8d-7e6f5a4b3c2d");
    private static final UUID BOB = UUID.fromString("c0ffee00-c0ff-ee00-c0ff-ee00c0ffee00");
    private static final UUID MOD = new UUID(3, 3);

    /** A play handler on an open connection (vanilla's NetworkManager on an embedded channel), fake profile. */
    private static PlaybackConnection connection() {
        return PlaybackConnection.open(null, new GameProfile(SELF, "Alice"));
    }

    private static PartyRoster party(long at, UUID... members) {
        PartyNames names = new PartyNames();
        names.setSelf(SELF, "Alice");
        PartyRoster r = new PartyRoster(names);
        java.util.List<HypixelPartyCodec.Member> list = new java.util.ArrayList<HypixelPartyCodec.Member>();
        list.add(new HypixelPartyCodec.Member(SELF, HypixelPartyCodec.Role.LEADER));
        for (UUID m : members) {
            list.add(new HypixelPartyCodec.Member(m, HypixelPartyCodec.Role.MEMBER));
        }
        r.onReply(HypixelPartyCodec.Reply.ok(true, list), at);
        return r;
    }

    /** Ticks with Party on, Global off, not muted, 10 s after the connect. */
    private ChatLifecycle.Action decide(NetHandlerPlayClient net, boolean hypixelServer, boolean world) {
        return relay.decide(net, hypixelServer, world, 10_000, false, true, false);
    }

    /** I1: Hypixel means the server data says so AND the play connection is open, as Party Roster checks it. */
    @Test
    public void onHypixelNeedsAnOpenPlayConnection() {
        assertFalse("title screen: no play handler, stale Hypixel server data", ChatRelay.onHypixel(null, true));
        PlaybackConnection c = connection();
        NetHandlerPlayClient net = c.handler();
        assertTrue(ChatRelay.onHypixel(net, true));
        assertFalse("another server", ChatRelay.onHypixel(net, false));
        c.close();
        assertFalse("disconnected: the channel is closed", ChatRelay.onHypixel(net, true));
        assertFalse(ChatRelay.onHypixel(new NetHandlerPlayClient(null, null, null, new GameProfile(SELF, "A")), true));
    }

    /**
     * I1, at the call site's decision: after leaving Hypixel for the title screen the server data still says Hypixel,
     * yet chat disconnects 30 s later and does not reconnect from the menu.
     */
    @Test
    public void theTitleScreenAfterHypixelDisconnectsAfterThirtySecondsAndStaysOff() {
        PlaybackConnection c = connection();
        ChatLifecycle life = relay.lifecycleForTest();
        assertEquals(AUTH, decide(c.handler(), true, true));
        life.onAuthResult(ChatAuthClient.Result.ok("ticket-abc", "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", "Alice",
                clock.get() + 12 * 3600_000L, 12 * 3600_000L));
        assertEquals(CONNECT, decide(c.handler(), true, true));
        life.onOpen(life.generation());
        assertEquals(ChatLifecycle.Socket.OPEN, life.socket());

        c.close(); // "Disconnect": the play connection closes, ServerData is never cleared
        assertEquals(IDLE, decide(null, true, false));
        clock.addAndGet(ChatLifecycle.LEAVE_GRACE_MS);
        assertEquals(DISCONNECT, decide(null, true, false));
        clock.addAndGet(3600_000L);
        assertEquals("no reconnect from the menu", IDLE, decide(null, true, false));
        assertEquals(ChatLifecycle.Socket.CLOSED, life.socket());
    }

    /** O2: an Error from the sign-in (say a patched authlib) is reported as UNAVAILABLE, so the lifecycle backs off. */
    @Test
    public void anErrorInTheSignInIsReportedAsUnavailable() {
        PlaybackConnection c = connection();
        ChatLifecycle life = relay.lifecycleForTest();
        assertEquals(AUTH, decide(c.handler(), true, true));
        relay.signInTask(() -> {
            throw new NoSuchMethodError("certificate");
        }).run();
        ChatAuthClient.Result r = relay.pendingAuthResultForTest();
        assertNotNull("a result reaches the tick", r);
        assertEquals(ChatAuthClient.Outcome.UNAVAILABLE, r.outcome);
        life.onAuthResult(r);
        assertFalse(life.authInFlight());
        assertEquals(1, life.failures());
        clock.addAndGet(ChatLifecycle.BACKOFF_MAX_MS);
        assertEquals("tries again after the backoff", AUTH, decide(c.handler(), true, true));
        c.close();
    }

    // ------------------------------------------------------------------ the certificate cache (2026-12-02 Amendment 6)

    private static PlayerKeys.Certificate fixtureCertificate() {
        PlayerKeys.Certificate c = PlayerKeys.parse(ChatFixture.object("auth").get("certificateResponse").toString(),
                l -> { });
        assertNotNull(c);
        return c;
    }

    /** The relay refusing the key ({@code key}, {@code key-expired}) drops the cached certificate; nothing else does. */
    @Test
    public void aKeyRefusalFromTheRelayDropsTheCachedCertificate() {
        String self = "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d";
        long before = ChatFixture.object("auth").get("refreshedAfterMillis").getAsLong() - 1;
        for (String code : new String[]{"key", "key-expired"}) {
            relay.certificatesForTest().put(self, fixtureCertificate());
            relay.onAuthResult(ChatAuthClient.Result.failed(ChatAuthClient.Outcome.REJECTED, 401, code));
            assertNull(code, relay.certificatesForTest().get(self, before));
        }
        for (ChatAuthClient.Result r : new ChatAuthClient.Result[]{
                ChatAuthClient.Result.failed(ChatAuthClient.Outcome.REJECTED, 401, "sig"),
                ChatAuthClient.Result.failed(ChatAuthClient.Outcome.REJECTED, 401, "nonce"),
                ChatAuthClient.Result.failed(ChatAuthClient.Outcome.REJECTED, 401, "profile"),
                ChatAuthClient.Result.failed(ChatAuthClient.Outcome.UNAVAILABLE, 503),
                ChatAuthClient.Result.failed(ChatAuthClient.Outcome.JOIN_UNAVAILABLE, 0),
                ChatAuthClient.Result.ok("t", self, "Alice", 1L, 3600_000L)}) {
            relay.certificatesForTest().put(self, fixtureCertificate());
            relay.onAuthResult(r);
            assertNotNull(r.toString(), relay.certificatesForTest().get(self, before));
        }
    }

    /** The sign-in result reaches the lifecycle through the same step (its ttl sets the ticket's life). */
    @Test
    public void aSignInResultIsReportedToTheLifecycle() {
        PlaybackConnection c = connection();
        ChatLifecycle life = relay.lifecycleForTest();
        assertEquals(AUTH, decide(c.handler(), true, true));
        relay.onAuthResult(ChatAuthClient.Result.ok("ticket-abc", "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", "Alice", 1L,
                2 * 3600_000L));
        assertEquals("ticket-abc", life.ticket());
        assertEquals("Alice", relay.selfName());
        assertEquals(CONNECT, decide(c.handler(), true, true));
        life.onOpen(life.generation());
        clock.addAndGet(2 * 3600_000L - 60_000L - 1);
        assertEquals(IDLE, decide(c.handler(), true, true));
        clock.addAndGet(1);
        assertEquals("the relay's 2 h ttl less the margin", DISCONNECT, decide(c.handler(), true, true));
        assertNull(life.ticket());
        c.close();
    }

    // ------------------------------------------------------------------ code review 2

    private static final String BANNED_ERR = "{\"t\":\"err\",\"code\":\"banned\"}";

    /** Drives the lifecycle to CONNECTING (on Hypixel, ticket in hand) and returns the socket generation. */
    private int connecting(PlaybackConnection c) {
        ChatLifecycle life = relay.lifecycleForTest();
        assertEquals(AUTH, decide(c.handler(), true, true));
        life.onAuthResult(ChatAuthClient.Result.ok("ticket-abc", "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", "Alice",
                clock.get() + 12 * 3600_000L, 12 * 3600_000L));
        assertEquals(CONNECT, decide(c.handler(), true, true));
        return life.generation();
    }

    /** As {@link #connecting}, then the lifecycle has seen the upgrade complete. */
    private int open(PlaybackConnection c) {
        int gen = connecting(c);
        relay.lifecycleForTest().onOpen(gen);
        return gen;
    }

    /** O1: close 4009 (another game took over) ends the session with its one notice, not a failure. */
    @Test
    public void pollTurnsClose4009IntoAStopWithTheOtherGameNotice() {
        PlaybackConnection c = connection();
        ChatLifecycle life = relay.lifecycleForTest();
        int gen = open(c);
        relay.useSocketForTest(ChatSocket.endedForTest(gen, ChatProtocol.CLOSE_REPLACED, 0));
        assertFalse(relay.poll(true, false, SELF));
        assertNull("the socket is let go", relay.socketForTest());
        assertTrue(life.stopped());
        assertEquals(0, life.failures());
        assertEquals(ChatLines.OTHER_GAME, life.pollNotice());
        assertNull(life.pollNotice());
        clock.addAndGet(3600_000L);
        assertEquals("never reconnects", IDLE, decide(c.handler(), true, true));
        c.close();
    }

    /** O1: a /ws 403 (ban or kill switch) is a refusal and stops; it must not read as close 1006 and back off. */
    @Test
    public void pollTurnsAWs403RefusalIntoAStop() {
        PlaybackConnection c = connection();
        ChatLifecycle life = relay.lifecycleForTest();
        int gen = connecting(c);
        relay.useSocketForTest(ChatSocket.endedForTest(gen, ChatSocket.ABNORMAL, 403));
        assertFalse(relay.poll(true, false, SELF));
        assertTrue(life.stopped());
        assertEquals("not a backoff", 0, life.failures());
        assertEquals(ChatLines.UNAVAILABLE, life.pollNotice());
        clock.addAndGet(ChatLifecycle.BACKOFF_MAX_MS);
        assertEquals(IDLE, decide(c.handler(), true, true));
        c.close();
    }

    /** O1: a socket closed because a recording plays is a muted tick: dropped, no failure, no notice. */
    @Test
    public void pollTurnsAPlaybackCloseIntoAMutedTickWithoutAFailure() {
        PlaybackConnection c = connection();
        ChatLifecycle life = relay.lifecycleForTest();
        int gen = open(c);
        ChatSocket ended = ChatSocket.open("ws://127.0.0.1:1/ws", "ticket-abc", gen, () -> true,
                relay.listenerForTest());
        assertTrue(ended.ended());
        assertTrue(ended.closedForPlayback());
        relay.useSocketForTest(ended);
        assertTrue("the tick runs as muted", relay.poll(true, false, SELF));
        assertEquals(DISCONNECT, relay.decide(c.handler(), true, true, 10_000, true, true, false));
        assertFalse(life.stopped());
        assertEquals(0, life.failures());
        assertNull(life.pollNotice());
        assertEquals("after playback it reconnects at once", CONNECT, decide(c.handler(), true, true));
        c.close();
    }

    /** O1 control: any other close backs off once and keeps the session. */
    @Test
    public void pollTurnsAnOrdinaryCloseIntoABackoff() {
        PlaybackConnection c = connection();
        ChatLifecycle life = relay.lifecycleForTest();
        int gen = open(c);
        relay.useSocketForTest(ChatSocket.endedForTest(gen, ChatSocket.ABNORMAL, 0));
        assertFalse(relay.poll(true, false, SELF));
        assertFalse(life.stopped());
        assertEquals(1, life.failures());
        assertNull(life.pollNotice());
        c.close();
    }

    /**
     * O2: the relay bans a connected player with an id-less {@code err banned}, then close 4003. Only the ban notice
     * shows, whether the close is polled before or after the frame's client-thread task runs.
     */
    @Test
    public void aBanMidSessionShowsOnlyTheBanNotice() {
        for (boolean frameTaskFirst : new boolean[]{false, true}) {
            ChatRelay r = new ChatRelay(clock::get);
            PlaybackConnection c = PlaybackConnection.open(null, new GameProfile(SELF, "Alice"));
            ChatLifecycle life = r.lifecycleForTest();
            assertEquals(AUTH, r.decide(c.handler(), true, true, 10_000, false, true, false));
            life.onAuthResult(ChatAuthClient.Result.ok("ticket-abc", "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", "Alice",
                    clock.get() + 12 * 3600_000L, 12 * 3600_000L));
            assertEquals(CONNECT, r.decide(c.handler(), true, true, 10_000, false, true, false));
            int gen = life.generation();
            life.onOpen(gen);
            ChatSocket s = ChatSocket.endedForTest(gen, ChatProtocol.CLOSE_REFUSED, 0);
            r.listenerForTest().onText(s, BANNED_ERR); // the event loop: the err arrives before the close
            List<String> printed = new java.util.ArrayList<String>();
            if (frameTaskFirst) {
                printed.addAll(r.onFrame(gen, BANNED_ERR, true, true));
            }
            r.useSocketForTest(s);
            r.poll(true, false, SELF);
            if (!frameTaskFirst) {
                printed.addAll(r.onFrame(gen, BANNED_ERR, true, true));
            }
            String n = life.pollNotice();
            if (n != null) {
                printed.add(n);
            }
            assertEquals("frame task first: " + frameTaskFirst, Collections.singletonList(ChatLines.BANNED), printed);
            assertNull(life.pollNotice());
            assertTrue(life.stopped());
            c.close();
        }
    }

    /** O4: over 100 characters (code points, as the relay counts) is refused here, with the limit, and never sent. */
    @Test
    public void aMessageOverOneHundredCharactersIsNotSent() {
        String tooLong = "§cNot sent: at most 100 characters.";
        StringBuilder a = new StringBuilder();
        StringBuilder emoji = new StringBuilder();
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            a.append('a');
            emoji.appendCodePoint(0x1F600);
            cjk.append('\u4e2d');
        }
        assertEquals(Collections.singletonList(tooLong), relay.say(ChatProtocol.Channel.PARTY, a + "b", true));
        assertEquals(Collections.singletonList(tooLong), relay.say(ChatProtocol.Channel.GLOBAL, a + "b", true));
        assertEquals(Collections.singletonList(tooLong),
                relay.say(ChatProtocol.Channel.PARTY, cjk.toString() + "!", true));
        assertEquals("100 is fine (offline here)", Collections.singletonList(ChatLines.OFFLINE),
                relay.say(ChatProtocol.Channel.PARTY, a.toString(), true));
        assertEquals("emoji are removed, as on the relay", Collections.singletonList(ChatLines.OFFLINE),
                relay.say(ChatProtocol.Channel.PARTY, a.toString() + emoji, true));
        assertEquals("Global counts only the Latin text the relay keeps", Collections.singletonList(ChatLines.OFFLINE),
                relay.say(ChatProtocol.Channel.GLOBAL, a.toString() + cjk, true));
        assertEquals("spaces collapse as on the relay", Collections.singletonList(ChatLines.OFFLINE),
                relay.say(ChatProtocol.Channel.PARTY, "a" + a.toString().replace('a', ' ') + "b", true));
        assertEquals("a channel that is off says so first", Collections.singletonList(ChatLines.PARTY_OFF),
                relay.say(ChatProtocol.Channel.PARTY, a + "b", false));
        assertEquals("nothing is waiting for an ack", 0, relay.tracker().pending());
    }
}

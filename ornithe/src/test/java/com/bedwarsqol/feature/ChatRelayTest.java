package com.bedwarsqol.feature;

import com.bedwarsqol.feature.chat.ChatLifecycle;
import com.bedwarsqol.feature.chat.ChatLines;
import com.bedwarsqol.feature.chat.ChatProtocol;
import com.bedwarsqol.feature.chat.ChatSendTracker;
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
        assertEquals(Collections.singletonList(ChatLines.BANNED), frame("{\"t\":\"err\",\"code\":\"banned\"}"));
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
                clock.get() + 12 * 3600_000L));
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
            throw new NoSuchMethodError("joinServer");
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
}

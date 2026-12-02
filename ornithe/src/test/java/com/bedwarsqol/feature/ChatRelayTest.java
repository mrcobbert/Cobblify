package com.bedwarsqol.feature;

import com.bedwarsqol.feature.chat.ChatLines;
import com.bedwarsqol.feature.chat.ChatProtocol;
import com.bedwarsqol.feature.chat.ChatSendTracker;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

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
}

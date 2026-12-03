package com.bedwarsqol.command;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import com.bedwarsqol.feature.chat.ChatProtocol;
import com.bedwarsqol.feature.ChatRelay;
import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.feature.chat.ChatAdminArgs;
import com.bedwarsqol.feature.chat.ChatLines;
import com.bedwarsqol.ornithe.ClientCommands;
import com.bedwarsqol.ornithe.ClientCommandsTest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * {@code /cp}, {@code /cg} and {@code /cobblify chat} through the client-command hook (TASK C7, C10 client half):
 * each is consumed by {@link ClientCommands} (so the line never reaches the server), in any case, and answers on its
 * own when chat is offline or the channel is off. Here no relay socket exists, so chat is offline.
 */
public class ChatCommandsTest {

    private ClientSettings saved;

    @Before
    public void setUp() {
        saved = BedwarsQol.config;
        BedwarsQol.config = new ClientSettings();
        ClientCommands.register(new ChatPartyCommand());
        ClientCommands.register(new ChatGlobalCommand());
        ClientCommands.register(new BedwarsQolCommand());
    }

    @After
    public void tearDown() {
        BedwarsQol.config = saved;
        if (ChatRelay.get().lockedChannel() != null) {
            ChatRelay.get().toggleChannel(ChatRelay.get().lockedChannel(), true); // leave the lock for other tests
        }
    }

    private static ClientCommandsTest.Sender run(String line) {
        ClientCommandsTest.Sender s = new ClientCommandsTest.Sender();
        assertTrue(line + " is consumed, never sent to the server", ClientCommands.execute(s, line));
        return s;
    }

    @Test
    public void partyChatOfflineIsNotSent() {
        assertEquals(Collections.singletonList(ChatLines.OFFLINE), run("/cp hello there").lines);
        assertEquals(Collections.singletonList(ChatLines.OFFLINE), run("/CP hello").lines);
        assertEquals(Collections.singletonList(ChatLines.OFFLINE), run("/Cp hello").lines);
    }

    @Test
    public void partyChatOffSaysWhereToTurnItOn() {
        BedwarsQol.config.chatParty = false;
        assertEquals(Collections.singletonList(ChatLines.PARTY_OFF), run("/cp hello").lines);
    }

    @Test
    public void globalChatIsOffByDefaultAndSaysHowToTurnItOn() {
        assertEquals(Collections.singletonList(ChatLines.GLOBAL_OFF), run("/cg hello").lines);
        BedwarsQol.config.chatGlobal = true;
        assertEquals(Collections.singletonList(ChatLines.OFFLINE), run("/CG hello").lines);
    }

    @Test
    public void noMessageLocksTheChannelAndTheSameCommandLeavesIt() {
        ChatRelay relay = ChatRelay.get();
        assertEquals(Collections.singletonList(ChatLines.channelJoined(ChatProtocol.Channel.PARTY)), run("/cp").lines);
        assertEquals(ChatProtocol.Channel.PARTY, relay.lockedChannel());
        assertEquals("Global Chat is off: no switch", Collections.singletonList(ChatLines.GLOBAL_OFF), run("/cg").lines);
        assertEquals(ChatProtocol.Channel.PARTY, relay.lockedChannel());
        BedwarsQol.config.chatGlobal = true;
        assertEquals(Collections.singletonList(ChatLines.channelJoined(ChatProtocol.Channel.GLOBAL)), run("/CG  ").lines);
        assertEquals(ChatProtocol.Channel.GLOBAL, relay.lockedChannel());
        assertEquals(Collections.singletonList(ChatLines.channelLeft(ChatProtocol.Channel.GLOBAL)), run("/cg").lines);
        assertNull(relay.lockedChannel());
    }

    @Test
    public void aLockedChannelTakesTypedLinesButNeverCommands() {
        ChatRelay relay = ChatRelay.get();
        assertFalse("no lock: typed chat goes to the server", relay.typed("hello"));
        run("/cp");
        assertTrue("taken (offline here, so not sent), never passed to Hypixel", relay.typed("hello"));
        assertFalse("commands pass through", relay.typed("/pc hello"));
        assertEquals(ChatProtocol.Channel.PARTY, relay.lockedChannel());
        BedwarsQol.config.chatParty = false;
        assertTrue("the setting went off: the line is taken and the lock ends", relay.typed("hello"));
        assertNull(relay.lockedChannel());
        BedwarsQol.config.chatParty = true;
        run("/cp");
        assertFalse("Hypixel's /chat leaves the lock and goes to the server", relay.typed("/chat a"));
        assertNull(relay.lockedChannel());
    }

    @Test
    public void ownerToolsAreParsedAndOfflineNotSent() {
        assertEquals(Collections.singletonList(ChatAdminArgs.USAGE), run("/cobblify chat").lines);
        assertEquals(Collections.singletonList(ChatAdminArgs.USAGE), run("/cobblify chat kill maybe").lines);
        assertEquals(Collections.singletonList(ChatLines.OFFLINE), run("/cobblify chat kill on").lines);
        assertEquals(Collections.singletonList(ChatLines.OFFLINE), run("/bw chat ban Griefer_1 24").lines);
        assertEquals(Collections.singletonList(ChatLines.OFFLINE), run("/cobblify chat unban Griefer_1").lines);
        assertEquals(Collections.singletonList(ChatAdminArgs.HOURS), run("/cobblify chat ban Griefer_1 0").lines);
        assertEquals(ChatAdminArgs.whoami(null), run("/cobblify chat whoami").lines);
        assertEquals(Arrays.asList("§cYour UUID is not known yet."), ChatAdminArgs.whoami(null));
    }
}

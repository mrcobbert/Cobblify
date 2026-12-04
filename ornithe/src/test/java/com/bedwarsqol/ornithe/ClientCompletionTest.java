package com.bedwarsqol.ornithe;

import com.bedwarsqol.command.BedwarsQolCommand;
import com.bedwarsqol.command.ChatGlobalCommand;
import com.bedwarsqol.command.ChatPartyCommand;
import com.mojang.authlib.GameProfile;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C14PacketTabComplete;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Code review 2 I1: Tab in a client command's line never sends that line to the server. Vanilla sends the text left
 * of the cursor as {@code C14PacketTabComplete}, so a {@code /cp} or {@code /cg} message (or a
 * {@code /cobblify statstoken} token) reached Hypixel on Tab although Enter never sends it. A line whose first word
 * is one of our commands, followed by a space, now stays local and is answered from our own completions and the tab
 * list; everything else, a bare command name being completed included, still goes to the server as before.
 */
public class ClientCompletionTest {

    private static final Collection<String> TAB = Arrays.asList("Steve", "stella_9", "Bob", "§cFake", "Alex");
    private static final Set<String> OURS = new HashSet<String>(Arrays.asList(
            "cp", "cg", "cobblify", "bw", "bedwarsqol", "hypixelclient"));

    @BeforeClass
    public static void registerTheRealCommands() {
        ClientCommands.register(new BedwarsQolCommand());
        ClientCommands.register(new ChatPartyCommand());
        ClientCommands.register(new ChatGlobalCommand());
    }

    /** A send queue that keeps what it is given. */
    private final List<Packet<?>> queue = new ArrayList<Packet<?>>();

    private String[] tab(String leftOfCursor, String... ours) {
        return ClientCompletion.request(new C14PacketTabComplete(leftOfCursor, null), queue::add,
                ours.length == 0 ? null : ours, () -> TAB);
    }

    // ------------------------------------------------------------------ the rule

    @Test
    public void aClientCommandLineWithTextAfterTheNameStaysLocal() {
        for (String s : new String[]{"/cp rush blue now, I have 4 diamonds, Ste", "/cp hi", "/cp ", "/CP hi",
                "/Cg anyone", "  /cg x", "/cobblify statstoken s3cret", "/bw mode", "/cobblify chat ban Gri"}) {
            assertTrue(s, ClientCommands.staysLocal(s, OURS));
        }
    }

    @Test
    public void aSpaceThatIsNotU0020AfterTheNameStaysLocalToo() {
        for (String s : new String[]{"/cp\u00a0rush mid, Ste", "/CG\u00a0x", "/cp\u3000hi", "/cp\u2002hi",
                "\u00a0/cp hi", "/cobblify\u00a0statstoken s3cret"}) {
            assertTrue(s, ClientCommands.staysLocal(s, OURS));
        }
        assertFalse(ClientCommands.staysLocal("/\u00a0cp hi", OURS));
        assertFalse(ClientCommands.staysLocal("/pl\u00a0Ste", OURS));
    }

    @Test
    public void everythingElseStillGoesToTheServer() {
        for (String s : new String[]{"/cp", "/c", "/CG", "/cpx hi", "/pl Ste", "/p invite Ste", "/ cp hi",
                "cp hi", "hello /cp hi", "Ste", "", "/"}) {
            assertFalse(s, ClientCommands.staysLocal(s, OURS));
        }
        assertFalse(ClientCommands.staysLocal(null, OURS));
    }

    @Test
    public void theRegisteredCommandsAreTheOnesKeptLocal() {
        assertTrue(ClientCommands.staysLocal("/cp hi Ste"));
        assertTrue(ClientCommands.staysLocal("/cg hi"));
        assertTrue(ClientCommands.staysLocal("/cobblify statstoken s3cret"));
        assertTrue(ClientCommands.staysLocal("/hypixelclient urchinkey k"));
        assertFalse(ClientCommands.staysLocal("/pl Ste"));
        assertFalse(ClientCommands.staysLocal("/cp"));
    }

    // ------------------------------------------------------------------ the call site (GuiChatCompletionMixin)

    @Test
    public void tabInACpLineQueuesNoPacketAndCompletesFromTheTabList() {
        assertArrayEquals(new String[]{"stella_9", "Steve"}, tab("/cp rush blue now, I have 4 diamonds, Ste"));
        assertArrayEquals(new String[]{"Bob"}, tab("/CG gg b"));
        assertArrayEquals("a space before the cursor: every name", new String[]{"Alex", "Bob", "stella_9", "Steve"},
                tab("/cp hi "));
        assertArrayEquals("nothing matches: an empty answer, still nothing sent", new String[0], tab("/cp hi zz"));
        assertEquals("nothing reached the send queue", Collections.<Packet<?>>emptyList(), queue);
    }

    @Test
    public void tabInAPlLineStillGoesToTheServer() {
        C14PacketTabComplete p = new C14PacketTabComplete("/pl Ste", null);
        assertNull(ClientCompletion.request(p, queue::add, null, () -> TAB));
        assertEquals(1, queue.size());
        assertSame("vanilla's own packet, unchanged", p, queue.get(0));
        assertNull(tab("hello Ste"));
        assertNull("a bare command name still completes from the server too", tab("/c", "/cobblify", "/cp", "/cg"));
        assertNull(tab("/cp", "/cp"));
        assertEquals("every one was sent", 4, queue.size());
    }

    @Test
    public void otherClientCommandsStayLocalWithTheirOwnCompletionsFirst() {
        assertArrayEquals(new String[0], tab("/cobblify statstoken s3cret"));
        assertArrayEquals(new String[]{"mode"}, tab("/cobblify mo", "mode"));
        assertArrayEquals(new String[]{"stats", "statsurl", "statstoken", "stella_9", "Steve"},
                tab("/bw st", "stats", "statsurl", "statstoken"));
        assertTrue(queue.isEmpty());
    }

    @Test
    public void theTabListIsReadOnlyForALineThatStaysLocal() {
        Supplier<Collection<String>> never = () -> {
            throw new AssertionError("tab list read for a server request");
        };
        assertNull(ClientCompletion.request(new C14PacketTabComplete("/pl x", null), queue::add, null, never));
    }

    @Test
    public void tabNamesAreTheValidProfileNamesOfTheTabList() {
        List<NetworkPlayerInfo> infos = new ArrayList<NetworkPlayerInfo>();
        infos.add(new NetworkPlayerInfo(new GameProfile(UUID.randomUUID(), "Steve")));
        infos.add(new NetworkPlayerInfo(new GameProfile(UUID.randomUUID(), "§c[NPC]")));
        infos.add(new NetworkPlayerInfo(new GameProfile(UUID.randomUUID(), "Alex_2")));
        assertEquals(Arrays.asList("Steve", "Alex_2"), ClientCompletion.tabNames(infos));
        assertEquals(Collections.<String>emptyList(), ClientCompletion.tabNames(null));
    }
}

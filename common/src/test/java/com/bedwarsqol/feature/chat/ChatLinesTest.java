package com.bedwarsqol.feature.chat;

import com.google.gson.JsonElement;
import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Chat line text (TASK C7, PLAN "ChatLines", Amendments 8 and 29): a fixed prefix, the server's name, and the
 * message as plain text with no formatting codes or line breaks; the fixed notices; a notice for every error code.
 */
public class ChatLinesTest {

    @Test
    public void partyAndGlobalLinesUseTheFixedPrefix() {
        assertEquals("§3Cobblify §9Party §8> §7Alice§f: hi team",
                ChatLines.party("Alice", "hi team"));
        assertEquals("§3Cobblify §bGlobal §8> §7Bob_2§f: hello everyone",
                ChatLines.global("Bob_2", "hello everyone"));
        assertEquals(ChatLines.party("Alice", "x"), ChatLines.line(ChatProtocol.Channel.PARTY, "Alice", "x"));
        assertEquals(ChatLines.global("Alice", "x"), ChatLines.line(ChatProtocol.Channel.GLOBAL, "Alice", "x"));
    }

    @Test
    public void messageTextIsPlainFormattingCodesAndLineBreaksRemoved() {
        assertEquals("the section sign goes, as on the server",
                "§3Cobblify §9Party §8> §7Alice§f: cred lbold",
                ChatLines.party("Alice", "§cred §lbold"));
        assertEquals("a b c", ChatLines.plain("a\nb\r\nc"));
        assertEquals("ab", ChatLines.plain("a\u0000\u0007\u007fb"));
        assertEquals("zero-width and bidi controls", "ab", ChatLines.plain("a\u200b\u202e\u2066\ufeffb"));
        assertEquals("a b", ChatLines.plain("  a \t\t b  "));
        assertEquals("", ChatLines.plain(null));
        assertEquals("a name cannot recolour itself", "§3Cobblify §9Party §8> §7cfake§f: x",
                ChatLines.party("§cfake", "x"));
        assertFalse(ChatLines.global("Alice", "line\nbreak").contains("\n"));
    }

    @Test
    public void theFixedNoticesReadAsPlanned() {
        assertEquals("§cNot sent: Cobblify chat is offline.", ChatLines.OFFLINE);
        assertEquals("§7Party Chat is off (Settings, Cobblify Chat).", ChatLines.PARTY_OFF);
        assertEquals("§7Global Chat is off (Settings, Cobblify Chat).", ChatLines.GLOBAL_OFF);
        assertEquals("§cCobblify chat is unavailable right now.", ChatLines.UNAVAILABLE);
        assertEquals("§7Cobblify chat is open in another game.", ChatLines.OTHER_GAME);
        assertEquals("§cNot allowed.", ChatLines.NOT_ALLOWED);
        assertTrue(ChatLines.TIMEOUT.startsWith("§cNot sent: "));
        assertTrue(ChatLines.NO_PARTYMATES.startsWith("§7"));
        assertEquals("§cNot sent: x", ChatLines.notSent("x"));
    }

    @Test
    public void everyErrorCodeHasItsOwnNotice() {
        Set<String> seen = new HashSet<String>();
        for (JsonElement e : ChatFixture.root().getAsJsonArray("errCodes")) {
            String line = ChatLines.errorNotice(e.getAsString());
            assertNotNull(e.getAsString(), line);
            assertTrue(e.getAsString(), line.startsWith("§c") || line.startsWith("§7"));
            assertTrue("distinct: " + e.getAsString(), seen.add(line));
        }
        assertEquals(ChatLines.NOT_ALLOWED, ChatLines.errorNotice("notowner"));
        assertEquals(ChatLines.BANNED, ChatLines.errorNotice("banned"));
        assertEquals("§cNot sent.", ChatLines.errorNotice("some-future-code"));
        assertEquals("§cNot sent.", ChatLines.errorNotice(null));
    }

    @Test
    public void adminRepliesShowTheServerTextPlain() {
        assertEquals("§aCobblify chat: Banned Griefer_1 for 24 h.",
                ChatLines.admin(true, "Banned Griefer_1 for 24 h."));
        assertEquals("§cCobblify chat: No player named Griefer_1.",
                ChatLines.admin(false, "No player named Griefer_1."));
        assertEquals("§cCobblify chat: kx y", ChatLines.admin(false, "§kx\ny"));
    }
}

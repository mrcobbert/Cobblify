package com.bedwarsqol.feature.chat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.Test;

import java.text.Normalizer;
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

    private static final JsonObject CLEANING = ChatFixture.object("cleaning");
    private static final String TAG = new String(Character.toChars(0xE0041));
    private static final String EMOJI = new String(Character.toChars(0x1F600));

    private static boolean inRanges(String key, int c) {
        for (JsonElement e : CLEANING.getAsJsonArray(key)) {
            JsonArray r = e.getAsJsonArray();
            if (c >= Integer.parseInt(r.get(0).getAsString(), 16) && c <= Integer.parseInt(r.get(1).getAsString(), 16)) {
                return true;
            }
        }
        return false;
    }

    private static String orEmpty(JsonElement e) {
        return e.isJsonNull() ? "" : e.getAsString();
    }

    /** The relay's cleaning vectors (shared fixture): the client's plain and Global text equal what the relay sends. */
    @Test
    public void plainAndGlobalTextMatchTheRelaysCleaningVectors() {
        for (JsonElement e : CLEANING.getAsJsonArray("vectors")) {
            JsonObject v = e.getAsJsonObject();
            String in = v.get("input").getAsString();
            String about = v.get("about").getAsString();
            assertEquals("party: " + about, orEmpty(v.get("party")),
                    ChatLines.plain(Normalizer.normalize(in, Normalizer.Form.NFKC)));
            assertEquals("global: " + about, orEmpty(v.get("global")), ChatLines.globalText(in));
        }
    }

    /** Over the whole BMP, plain removes exactly the relay's set (and turns the whitespace controls into spaces). */
    @Test
    public void plainRemovesExactlyTheRelaysSetAndEverythingAboveTheBmp() {
        Set<Integer> spaces = new HashSet<Integer>();
        for (JsonElement e : CLEANING.getAsJsonArray("spaces")) {
            spaces.add(Integer.parseInt(e.getAsString(), 16));
        }
        for (int c = 0; c <= 0xFFFF; c++) {
            String ch = String.valueOf((char) c);
            String want = spaces.contains(c) || c == ' ' ? "a b" : inRanges("removedBmp", c) ? "ab" : "a" + ch + "b";
            assertEquals("U+" + Integer.toHexString(c), want, ChatLines.plain("a" + ch + "b"));
        }
        for (int c : new int[] {0x10000, 0x1F600, 0x1F3FD, 0xE0001, 0xE0041, 0xE007F, 0xE0100, 0xF0000, 0x10FFFF}) {
            assertEquals("U+" + Integer.toHexString(c), "ab", ChatLines.plain("a" + new String(Character.toChars(c)) + "b"));
        }
    }

    /** Global's allow-list is the relay's: printable ASCII, Latin-1 Supplement and Latin Extended-A. */
    @Test
    public void globalAllowsExactlyTheRelaysAllowList() {
        for (int c = 0; c <= 0x10FFFF; c++) {
            assertEquals("U+" + Integer.toHexString(c), c <= 0xFFFF && inRanges("globalAllow", c),
                    ChatLines.globalAllows(c));
        }
    }

    /** Incoming lines drop tag characters, emoji and other invisible characters again (defence in depth). */
    @Test
    public void incomingLinesDropCharactersOneEightNineCannotDraw() {
        assertEquals("§3Cobblify §9Party §8> §7Alice§f: discord.gg/abc",
                ChatLines.party("Alice", "discord" + TAG + ".gg/abc"));
        assertEquals("§3Cobblify §bGlobal §8> §7Bob_2§f: you fuck",
                ChatLines.global("Bob_2", "you f" + EMOJI + "uck"));
        assertEquals("Global lines carry Latin text only", "§3Cobblify §bGlobal §8> §7Bob_2§f: gg wp",
                ChatLines.global("Bob_2", "\u4f60\u597d gg \u0441 wp"));
        assertEquals("Party lines keep any script", "§3Cobblify §9Party §8> §7Alice§f: \u4f60\u597d gg",
                ChatLines.party("Alice", "\u4f60\u597d gg"));
    }
}

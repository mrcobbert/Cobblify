package com.bedwarsqol.feature.chat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static com.bedwarsqol.feature.chat.ChatFixture.json;
import static com.bedwarsqol.feature.chat.ChatFixture.object;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The Java side of the wire contract, against the Worker's shared fixture (PLAN 2026-12-01 Amendments 4, 7, 21, 29):
 * every client frame the Java encoders build equals the fixture's canonical JSON, every server frame parses and
 * re-encodes to equal JSON, UUIDs normalize as in node, malformed or invalid frames are null (never thrown), names
 * must match {@code [A-Za-z0-9_]{1,16}}, and no encoder emits a frame over 1024 bytes.
 */
public class ChatProtocolTest {

    /** Builds the frame {@code f} describes through the public encoders (absent hello fields take the defaults). */
    private static String encodeLike(JsonObject f) {
        String t = f.get("t").getAsString();
        switch (t) {
            case "hello": {
                List<String> party = f.has("party") ? strings(f.getAsJsonArray("party"))
                        : Collections.<String>emptyList();
                boolean global = f.has("global") && f.get("global").getAsBoolean();
                return ChatProtocol.hello(party, global);
            }
            case "party":
                return ChatProtocol.party(strings(f.getAsJsonArray("m")));
            case "global":
                return ChatProtocol.global(f.get("on").getAsBoolean());
            case "say":
                return ChatProtocol.say(ChatProtocol.Channel.fromWire(f.get("ch").getAsString()),
                        f.get("id").getAsInt(), f.get("text").getAsString());
            case "admin": {
                String op = f.get("op").getAsString();
                if (op.equals("ban")) {
                    return ChatProtocol.adminBan(f.get("name").getAsString(),
                            f.has("hours") ? Integer.valueOf(f.get("hours").getAsInt()) : null);
                }
                if (op.equals("unban")) {
                    return ChatProtocol.adminUnban(f.get("name").getAsString());
                }
                return ChatProtocol.adminKill(f.get("on").getAsBoolean());
            }
            default:
                throw new AssertionError("no encoder for " + t);
        }
    }

    private static List<String> strings(JsonArray a) {
        List<String> out = new ArrayList<String>();
        for (JsonElement e : a) {
            out.add(e.getAsString());
        }
        return out;
    }

    @Test
    public void everyCanonicalClientFrameIsWhatTheJavaEncodersBuild() {
        Set<String> types = new TreeSet<String>();
        for (Map.Entry<String, JsonElement> e : object("clientToServer").entrySet()) {
            JsonObject f = e.getValue().getAsJsonObject();
            String out = encodeLike(f);
            assertNotNull(e.getKey(), out);
            assertEquals(e.getKey(), f, json(out));
            types.add(f.get("t").getAsString());
        }
        assertEquals(new TreeSet<String>(Arrays.asList("admin", "global", "hello", "party", "say")), types);
    }

    @Test
    public void theNormalizationCasesEncodeToTheirCanonicalForm() {
        for (JsonElement e : ChatFixture.root().getAsJsonArray("normalize")) {
            JsonObject c = e.getAsJsonObject();
            assertEquals(c.get("about").getAsString(), c.get("canonical"),
                    json(encodeLike(c.getAsJsonObject("input"))));
        }
    }

    @Test
    public void everyCanonicalServerFrameParsesAndReEncodesToEqualJson() {
        Set<String> types = new TreeSet<String>();
        for (Map.Entry<String, JsonElement> e : object("serverToClient").entrySet()) {
            ChatProtocol.Frame f = ChatProtocol.parse(e.getValue().toString());
            assertNotNull(e.getKey(), f);
            assertEquals(e.getKey(), e.getValue(), f.toJson());
            types.add(f.type());
        }
        assertEquals(new TreeSet<String>(Arrays.asList("ack", "admin", "err", "msg", "welcome")), types);
    }

    @Test
    public void parsedServerFramesCarryTheirFields() {
        JsonObject s = object("serverToClient");
        ChatProtocol.Msg m = (ChatProtocol.Msg) ChatProtocol.parse(s.get("msgParty").toString());
        assertEquals(ChatProtocol.Channel.PARTY, m.channel);
        assertEquals("6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", m.uuid);
        assertEquals("Alice", m.name);
        assertEquals("hi team", m.text);
        assertEquals(1764633600000L, m.ts);
        ChatProtocol.Ack a = (ChatProtocol.Ack) ChatProtocol.parse(s.get("ackNobody").toString());
        assertEquals(3, a.id);
        assertEquals(0, a.n);
        ChatProtocol.Err withId = (ChatProtocol.Err) ChatProtocol.parse(s.get("errWithId").toString());
        assertEquals(Integer.valueOf(2), withId.id);
        assertEquals("link", withId.code);
        ChatProtocol.Err noId = (ChatProtocol.Err) ChatProtocol.parse(s.get("errNoId").toString());
        assertNull(noId.id);
        assertEquals("notowner", noId.code);
        ChatProtocol.Admin r = (ChatProtocol.Admin) ChatProtocol.parse(s.get("adminRefused").toString());
        assertEquals(false, r.ok);
        assertEquals("No player named Griefer_1.", r.text);
        ChatProtocol.Welcome w = (ChatProtocol.Welcome) ChatProtocol.parse(s.get("welcome").toString());
        assertEquals("Alice", w.name);
    }

    @Test
    public void everyErrorCodeParses() {
        for (JsonElement code : ChatFixture.root().getAsJsonArray("errCodes")) {
            String c = code.getAsString();
            ChatProtocol.Err e = (ChatProtocol.Err) ChatProtocol.parse("{\"t\":\"err\",\"code\":\"" + c + "\"}");
            assertNotNull(c, e);
            assertEquals(c, e.code);
            e = (ChatProtocol.Err) ChatProtocol.parse("{\"t\":\"err\",\"id\":9,\"code\":\"" + c + "\"}");
            assertEquals(Integer.valueOf(9), e.id);
        }
    }

    @Test
    public void uuidsNormalizeAsInNode() {
        for (JsonElement e : ChatFixture.root().getAsJsonArray("uuid")) {
            JsonObject v = e.getAsJsonObject();
            String input = v.get("input").getAsString();
            String expected = v.get("canonical").isJsonNull() ? null : v.get("canonical").getAsString();
            assertEquals(input, expected, ChatProtocol.normalizeUuid(input));
        }
        assertNull(ChatProtocol.normalizeUuid(null));
        assertNull(ChatProtocol.normalizeUuid("6b8a5e1c-2d3f-4a5b-9c8d-7e6f5a4b3c2d-"));
        assertEquals("6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d",
                ChatProtocol.undashed(UUID.fromString("6B8A5E1C-2D3F-4A5B-9C8D-7E6F5A4B3C2D")));
        assertNull(ChatProtocol.undashed(null));
        assertEquals("6b8a5e1c-2d3f-4a5b-9c8d-7e6f5a4b3c2d", ChatProtocol.dashed("6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d"));
        assertEquals("6b8a5e1c-2d3f-4a5b-9c8d-7e6f5a4b3c2d", ChatProtocol.dashed("6B8A5E1C-2D3F-4A5B-9C8D-7E6F5A4B3C2D"));
        assertNull(ChatProtocol.dashed("nope"));
    }

    @Test
    public void theFixturesRejectedClientFramesAreNotServerFramesEither() {
        for (JsonElement e : ChatFixture.root().getAsJsonArray("rejectedClientToServer")) {
            ChatProtocol.Frame f = ChatProtocol.parse(e.toString());
            boolean welcome = e.isJsonObject() && e.getAsJsonObject().has("t")
                    && "welcome".equals(e.getAsJsonObject().get("t").getAsString());
            if (welcome) {
                assertNotNull("welcome is a server frame", f);
            } else {
                assertNull(e.toString(), f);
            }
        }
    }

    @Test
    public void theEncodersRefuseWhatTheServerRejects() {
        assertNull("unknown channel", ChatProtocol.Channel.fromWire("x"));
        assertNull(ChatProtocol.say(null, 1, "a"));
        assertNull("negative id", ChatProtocol.say(ChatProtocol.Channel.PARTY, -1, "a"));
        assertNull("no text", ChatProtocol.say(ChatProtocol.Channel.PARTY, 1, null));
        assertNull("no name", ChatProtocol.adminBan(null, null));
        assertNull("bad name", ChatProtocol.adminBan("bad name!", null));
        assertNull("name too long", ChatProtocol.adminBan("abcdefghijklmnopq", null));
        assertNull("0 hours", ChatProtocol.adminBan("Griefer_1", 0));
        assertNull("over a year", ChatProtocol.adminBan("Griefer_1", 8761));
        assertNotNull(ChatProtocol.adminBan("Griefer_1", 8760));
        assertNull(ChatProtocol.adminUnban(null));
        assertNull(ChatProtocol.adminUnban("bad name!"));
    }

    @Test
    public void malformedAndInvalidServerFramesAreNullNeverThrown() {
        String[] bad = {
                null, "", "not json", "{", "[1,2]", "\"hello\"", "42", "null", "{}",
                "{\"t\":\"nope\"}",
                "{\"t\":\"welcome\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"bad name!\"}",
                "{\"t\":\"welcome\",\"uuid\":\"short\",\"name\":\"Alice\"}",
                "{\"t\":\"welcome\",\"name\":\"Alice\"}",
                "{\"t\":\"msg\",\"ch\":\"p\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\","
                        + "\"text\":\"hi\"}",
                "{\"t\":\"msg\",\"ch\":\"x\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\","
                        + "\"text\":\"hi\",\"ts\":1}",
                "{\"t\":\"msg\",\"ch\":\"p\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\","
                        + "\"name\":\"abcdefghijklmnopq\",\"text\":\"hi\",\"ts\":1}",
                "{\"t\":\"msg\",\"ch\":\"p\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Al§cice\","
                        + "\"text\":\"hi\",\"ts\":1}",
                "{\"t\":\"msg\",\"ch\":\"p\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\","
                        + "\"text\":5,\"ts\":1}",
                "{\"t\":\"msg\",\"ch\":\"p\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\","
                        + "\"text\":\"hi\",\"ts\":1.5}",
                "{\"t\":\"ack\",\"id\":-1,\"n\":0}",
                "{\"t\":\"ack\",\"id\":1.5,\"n\":0}",
                "{\"t\":\"ack\",\"id\":2147483648,\"n\":0}",
                "{\"t\":\"ack\",\"id\":1,\"n\":-1}",
                "{\"t\":\"ack\",\"id\":1}",
                "{\"t\":\"ack\",\"id\":\"1\",\"n\":1}",
                "{\"t\":\"err\"}",
                "{\"t\":\"err\",\"code\":5}",
                "{\"t\":\"err\",\"code\":\"\"}",
                "{\"t\":\"err\",\"id\":-3,\"code\":\"rate\"}",
                "{\"t\":\"admin\",\"ok\":\"yes\",\"text\":\"x\"}",
                "{\"t\":\"admin\",\"ok\":true}",
                "{\"t\":5}",
        };
        for (String b : bad) {
            assertNull(String.valueOf(b), ChatProtocol.parse(b));
        }
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 8_000; i++) {
            deep.append('[');
        }
        assertNull("deep nesting", ChatProtocol.parse(deep.toString()));
        StringBuilder huge = new StringBuilder("{\"t\":\"admin\",\"ok\":true,\"text\":\"");
        while (huge.length() < 100_000) {
            huge.append('x');
        }
        assertNull("far over any server frame", ChatProtocol.parse(huge.append("\"}").toString()));
    }

    @Test
    public void unknownServerFieldsAreDroppedAndUuidsNormalized() {
        ChatProtocol.Msg m = (ChatProtocol.Msg) ChatProtocol.parse("{\"t\":\"msg\",\"ch\":\"g\","
                + "\"uuid\":\"6B8A5E1C-2D3F-4A5B-9C8D-7E6F5A4B3C2D\",\"name\":\"Alice\",\"text\":\"hi\",\"ts\":5,"
                + "\"click\":\"run_command\"}");
        assertNotNull(m);
        assertEquals("6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d", m.uuid);
        assertEquals(json("{\"t\":\"msg\",\"ch\":\"g\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\","
                + "\"name\":\"Alice\",\"text\":\"hi\",\"ts\":5}"), m.toJson());
    }

    @Test
    public void partyListsAreNormalizedDedupedAndCappedAtTwenty() {
        List<String> many = new ArrayList<String>();
        many.add("bad");
        for (int i = 0; i < 30; i++) {
            many.add(String.format("%032x", i));
        }
        many.add(1, String.format("%032x", 0)); // a duplicate early on
        JsonObject hello = json(ChatProtocol.hello(many, true)).getAsJsonObject();
        JsonArray party = hello.getAsJsonArray("party");
        assertEquals(ChatProtocol.MAX_PARTY, party.size());
        for (int i = 0; i < 20; i++) {
            assertEquals(String.format("%032x", i), party.get(i).getAsString());
        }
        assertEquals(20, json(ChatProtocol.party(many)).getAsJsonObject().getAsJsonArray("m").size());
        assertEquals(0, json(ChatProtocol.hello(null, false)).getAsJsonObject().getAsJsonArray("party").size());
    }

    @Test
    public void noEncoderEmitsAFrameOverTheByteCap() {
        StringBuilder big = new StringBuilder();
        while (big.length() < 400) {
            big.append('中'); // 3 UTF-8 bytes each: over 1024 bytes in all
        }
        assertNull("a say over 1024 bytes is dropped", ChatProtocol.say(ChatProtocol.Channel.GLOBAL, 1,
                big.toString()));
        String fits = ChatProtocol.say(ChatProtocol.Channel.GLOBAL, Integer.MAX_VALUE, big.substring(0, 300));
        assertNotNull(fits);
        assertTrue(fits.getBytes(StandardCharsets.UTF_8).length <= ChatProtocol.MAX_FRAME_BYTES);
        List<String> twenty = new ArrayList<String>();
        for (int i = 0; i < 20; i++) {
            twenty.add(String.format("%032x", i));
        }
        assertTrue(ChatProtocol.hello(twenty, true).getBytes(StandardCharsets.UTF_8).length
                <= ChatProtocol.MAX_FRAME_BYTES);
    }

    @Test
    public void constantsMatchTheFixture() {
        JsonObject limits = object("limits");
        assertEquals(limits.get("maxFrameBytes").getAsInt(), ChatProtocol.MAX_FRAME_BYTES);
        assertEquals(limits.get("maxPartyUuids").getAsInt(), ChatProtocol.MAX_PARTY);
        assertEquals(limits.get("maxTextChars").getAsInt(), ChatProtocol.MAX_TEXT_CHARS);
        assertEquals(limits.get("maxBanHours").getAsInt(), ChatProtocol.MAX_BAN_HOURS);
        Set<String> closes = new TreeSet<String>();
        for (Map.Entry<String, JsonElement> e : object("closeCodes").entrySet()) {
            closes.add(e.getKey());
        }
        Set<String> ours = new TreeSet<String>();
        for (int c : new int[]{ChatProtocol.CLOSE_EXPIRED, ChatProtocol.CLOSE_REFUSED, ChatProtocol.CLOSE_REPLACED,
                ChatProtocol.CLOSE_FLOOD, ChatProtocol.CLOSE_TOO_BIG}) {
            ours.add(String.valueOf(c));
        }
        assertEquals(closes, ours);
    }

    // ------------------------------------------------------------------ code review 2 O4

    /** Over {@link ChatProtocol#MAX_TEXT_CHARS} code points after the relay's cleaning (NFKC, strip, collapse). */
    @Test
    public void textTooLongCountsCodePointsAfterCleaningAsTheRelayDoes() {
        ChatProtocol.Channel p = ChatProtocol.Channel.PARTY;
        ChatProtocol.Channel g = ChatProtocol.Channel.GLOBAL;
        StringBuilder a = new StringBuilder();
        StringBuilder emoji = new StringBuilder();
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < ChatProtocol.MAX_TEXT_CHARS; i++) {
            a.append('a');
            emoji.appendCodePoint(0x1F600);
            cjk.append('\u4e2d');
        }
        assertFalse(ChatProtocol.textTooLong(p, a.toString()));
        assertTrue(ChatProtocol.textTooLong(p, a + "b"));
        assertTrue(ChatProtocol.textTooLong(g, a + "b"));
        assertFalse("emoji are removed, as on the relay", ChatProtocol.textTooLong(p, a + emoji.toString()));
        assertFalse("a tag character is removed", ChatProtocol.textTooLong(p, a + new String(Character.toChars(0xE0041))));
        assertTrue("Party keeps any script", ChatProtocol.textTooLong(p, a + "\u4e2d"));
        assertFalse("Global keeps Latin only, as the relay counts it", ChatProtocol.textTooLong(g, a + cjk.toString()));
        assertTrue(ChatProtocol.textTooLong(p, cjk + "!"));
        assertFalse("Global drops combining marks, so they never count", ChatProtocol.textTooLong(g,
                a.substring(1) + "e\u0301\u0302\u0303\u0304"));
        assertFalse("whitespace runs collapse", ChatProtocol.textTooLong(p, "x" + a.toString().replace('a', ' ') + "y"));
        assertFalse("formatting codes are stripped", ChatProtocol.textTooLong(p, a.toString().replace("aa", "§a")
                + a.substring(50)));
        assertTrue("NFKC can lengthen a message", ChatProtocol.textTooLong(p, a.substring(1) + "\ufb03"));
        assertTrue("NFKC can lengthen a Global message", ChatProtocol.textTooLong(g, a.substring(1) + "\ufb03"));
        assertFalse(ChatProtocol.textTooLong(p, null));
        assertEquals("§cNot sent: at most 100 characters.", ChatLines.TOO_LONG);
    }
}


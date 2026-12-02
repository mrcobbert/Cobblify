package com.bedwarsqol.feature.chat;

import com.google.gson.JsonObject;
import org.junit.Test;

import java.util.List;

import static com.bedwarsqol.feature.chat.ChatFixture.json;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * {@code /cobblify chat} arguments (TASK C10 client half; PLAN Amendment 21): {@code whoami},
 * {@code ban <name> [hours]}, {@code unban <name>}, {@code kill on|off}, encoded as the fixture's admin frames, and
 * how the server's replies render, a {@code notowner} refusal included.
 */
public class ChatAdminArgsTest {

    private static final JsonObject C2S = ChatFixture.object("clientToServer");
    private static final JsonObject S2C = ChatFixture.object("serverToClient");

    private static ChatAdminArgs.Parsed parse(String line) {
        return ChatAdminArgs.parse(line.isEmpty() ? new String[0] : line.split(" "));
    }

    private static void sends(String line, String fixtureKey) {
        ChatAdminArgs.Parsed p = parse(line);
        assertEquals(line, ChatAdminArgs.Kind.SEND, p.kind);
        assertEquals(line, C2S.get(fixtureKey), json(p.frame));
        assertNull(p.error);
    }

    private static void refuses(String line, String error) {
        ChatAdminArgs.Parsed p = parse(line);
        assertEquals(line, ChatAdminArgs.Kind.ERROR, p.kind);
        assertNull(p.frame);
        assertEquals(line, error, p.error);
    }

    @Test
    public void theOwnerCommandsEncodeAsTheFixturesAdminFrames() {
        sends("ban Griefer_1 24", "adminBan");
        sends("ban Griefer_1", "adminBanForever");
        sends("unban Griefer_1", "adminUnban");
        sends("kill on", "adminKillOn");
        sends("kill off", "adminKillOff");
        sends("BAN Griefer_1 24", "adminBan");
        sends("Kill ON", "adminKillOn");
    }

    @Test
    public void whoamiNeedsNoServer() {
        ChatAdminArgs.Parsed p = parse("whoami");
        assertEquals(ChatAdminArgs.Kind.WHOAMI, p.kind);
        assertNull(p.frame);
        assertEquals(ChatAdminArgs.Kind.WHOAMI, parse("WhoAmI").kind);
    }

    @Test
    public void whoamiPrintsBothUuidForms() {
        List<String> lines = ChatAdminArgs.whoami("6B8A5E1C-2D3F-4A5B-9C8D-7E6F5A4B3C2D");
        String all = String.join("\n", lines);
        assertTrue(all, all.contains("6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d"));
        assertTrue(all, all.contains("6b8a5e1c-2d3f-4a5b-9c8d-7e6f5a4b3c2d"));
        assertEquals(1, ChatAdminArgs.whoami(null).size());
        assertTrue(ChatAdminArgs.whoami("nope").get(0).startsWith("§c"));
    }

    @Test
    public void badArgumentsGiveUsageOrAReason() {
        refuses("", ChatAdminArgs.USAGE);
        refuses("nuke", ChatAdminArgs.USAGE);
        refuses("ban", ChatAdminArgs.USAGE);
        refuses("unban", ChatAdminArgs.USAGE);
        refuses("unban a b", ChatAdminArgs.USAGE);
        refuses("ban a 1 2", ChatAdminArgs.USAGE);
        refuses("kill", ChatAdminArgs.USAGE);
        refuses("kill maybe", ChatAdminArgs.USAGE);
        refuses("whoami extra", ChatAdminArgs.USAGE);
        refuses("ban bad!name", "§cNot a Minecraft name: bad!name");
        refuses("unban abcdefghijklmnopq", "§cNot a Minecraft name: abcdefghijklmnopq");
        refuses("ban Griefer_1 0", ChatAdminArgs.HOURS);
        refuses("ban Griefer_1 8761", ChatAdminArgs.HOURS);
        refuses("ban Griefer_1 1.5", ChatAdminArgs.HOURS);
        refuses("ban Griefer_1 abc", ChatAdminArgs.HOURS);
        refuses("ban Griefer_1 99999999999", ChatAdminArgs.HOURS);
        assertEquals(ChatAdminArgs.Kind.ERROR, ChatAdminArgs.parse(null).kind);
    }

    @Test
    public void serverRepliesRender() {
        assertEquals(ChatLines.admin(true, "Banned Griefer_1 for 24 h."),
                ChatAdminArgs.reply(ChatProtocol.parse(S2C.get("adminReply").toString())));
        assertEquals(ChatLines.admin(false, "No player named Griefer_1."),
                ChatAdminArgs.reply(ChatProtocol.parse(S2C.get("adminRefused").toString())));
        assertNull("not an admin reply", ChatAdminArgs.reply(ChatProtocol.parse(S2C.get("ack").toString())));
        assertNull(ChatAdminArgs.reply(null));
    }

    /** A non-owner's admin frame is answered {@code {t:"err",code:"notowner"}}: every err goes to the tracker. */
    @Test
    public void aNonOwnerGetsNotAllowed() {
        ChatProtocol.Err err = (ChatProtocol.Err) ChatProtocol.parse(S2C.get("errNoId").toString());
        assertNull("errors are not admin replies", ChatAdminArgs.reply(err));
        List<String> lines = new ChatSendTracker().onErr(err.id, err.code);
        assertEquals(1, lines.size());
        assertEquals("§cNot allowed.", lines.get(0));
    }
}

package com.bedwarsqol.gui;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.gui.sheet.SheetSchema;
import com.google.gson.Gson;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Cobblify Chat's settings on Ornithe (TASK C8; PLAN 2026-12-01 "Settings"): a Chat-category module with Party Chat
 * (on by default, also for a config saved before it existed) and Global Chat (off by default). The module's own
 * switch is on while either row is on: switching it off turns both off (no connection), switching it on again turns
 * Party Chat on. {@code chatUrl} defaults to empty and is kept trimmed; only a loopback value is ever used.
 */
public class SettingsBindingsChatTest {

    private String savedDir;
    private ClientSettings savedConfig;

    @Before
    public void isolate() throws Exception {
        savedDir = System.getProperty("cobblify.test.configDir");
        savedConfig = BedwarsQol.config;
        File dir = Files.createTempDirectory("cobblify-chat-settings-test").toFile();
        System.setProperty("cobblify.test.configDir", dir.getAbsolutePath());
        BedwarsQol.config = new ClientSettings();
    }

    @After
    public void restore() {
        if (savedDir == null) System.clearProperty("cobblify.test.configDir");
        else System.setProperty("cobblify.test.configDir", savedDir);
        BedwarsQol.config = savedConfig;
    }

    @Test
    public void ornitheListsTheModuleAndBothRows() {
        SettingsBindings v = new SettingsBindings();
        for (String id : new String[]{"cobblifyChat", "chatParty", "chatGlobal"}) {
            assertTrue(id, v.has(id));
            assertTrue(id, v.hasPlatformOnly(id));
            assertTrue(id, SheetSchema.shows(v, id));
        }
        assertEquals("chat", SheetSchema.module("cobblifyChat").category().id);
    }

    @Test
    public void partyOnAndGlobalOffByDefault() {
        ClientSettings c = new ClientSettings();
        assertTrue(c.chatParty);
        assertFalse(c.chatGlobal);
        assertEquals("", c.chatUrl);
        SettingsBindings v = new SettingsBindings();
        assertTrue(v.on("chatParty"));
        assertFalse(v.on("chatGlobal"));
        assertTrue(v.on("cobblifyChat"));
        ClientSettings old = new Gson().fromJson("{\"suppressEscMenu\":true}", ClientSettings.class);
        assertTrue(old.chatParty);
        assertFalse(old.chatGlobal);
        assertEquals("", old.chatUrl);
    }

    @Test
    public void theRowsWriteTheirSettings() {
        SettingsBindings v = new SettingsBindings();
        v.setOn("chatGlobal", true);
        assertTrue(BedwarsQol.config.chatGlobal);
        assertTrue(v.on("chatGlobal"));
        assertTrue("Party Chat is separate", BedwarsQol.config.chatParty);
        v.setOn("chatParty", false);
        assertFalse(BedwarsQol.config.chatParty);
        assertFalse(v.on("chatParty"));
        assertTrue("Global alone keeps the module on", v.on("cobblifyChat"));
        v.setOn("chatGlobal", false);
        assertFalse("both off: the module is off", v.on("cobblifyChat"));
    }

    @Test
    public void theModuleSwitchTurnsBothOffAndPartyBackOn() {
        SettingsBindings v = new SettingsBindings();
        v.setOn("chatGlobal", true);
        v.setOn("cobblifyChat", false);
        assertFalse(BedwarsQol.config.chatParty);
        assertFalse(BedwarsQol.config.chatGlobal);
        assertFalse(v.on("cobblifyChat"));
        v.setOn("cobblifyChat", true);
        assertTrue(BedwarsQol.config.chatParty);
        assertFalse("Global stays opt-in", BedwarsQol.config.chatGlobal);
        assertTrue(v.on("cobblifyChat"));
    }

    @Test
    public void sanitizeKeepsTheChatUrlTrimmedAndNeverNull() {
        ClientSettings c = new ClientSettings();
        c.chatUrl = null;
        c.sanitize();
        assertEquals("", c.chatUrl);
        c.chatUrl = "  http://127.0.0.1:8787  ";
        c.sanitize();
        assertEquals("http://127.0.0.1:8787", c.chatUrl);
    }
}

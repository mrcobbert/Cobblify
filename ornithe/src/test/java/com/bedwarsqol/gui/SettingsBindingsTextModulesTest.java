package com.bedwarsqol.gui;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.gui.sheet.SheetSchema;
import com.bedwarsqol.hud.BedwarsHudRenderer;
import com.bedwarsqol.hud.HudModuleState;
import com.bedwarsqol.hud.HudModules;
import com.bedwarsqol.hud.HudPlacement;
import com.bedwarsqol.hud.TextModules;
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
 * FPS, CPS and Ping: HUD modules of the Ornithe sheet, each with its Background, Brackets and Label rows; off by default
 * with the Background on, Brackets off and the word after the number (also for a config saved before they existed);
 * their rows write the settings, Brackets independent of the Background; Edit HUD knows them; their layout fields
 * round-trip, sanitize and follow HUD Size like every module's.
 */
public class SettingsBindingsTextModulesTest {

    private static final String[] IDS = {BedwarsHudRenderer.FPS_HUD, BedwarsHudRenderer.CPS_HUD, BedwarsHudRenderer.PING_HUD};

    private String savedDir;
    private ClientSettings savedConfig;

    @Before
    public void isolate() throws Exception {
        savedDir = System.getProperty("cobblify.test.configDir");
        savedConfig = BedwarsQol.config;
        File dir = Files.createTempDirectory("cobblify-text-modules-test").toFile();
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
    public void listedOnOrnithe() {
        SettingsBindings values = new SettingsBindings();
        for (String id : new String[]{"fps", "cps", "ping", "fpsBg", "cpsBg", "pingBg", "fpsBrackets", "cpsBrackets",
                "pingBrackets", "fpsLabel", "cpsLabel", "pingLabel"}) {
            assertTrue(id, values.has(id));
        }
    }

    @Test
    public void offByDefaultBackgroundOn() {
        SettingsBindings values = new SettingsBindings();
        ClientSettings old = new Gson().fromJson("{\"suppressEscMenu\":true,\"keystrokesEnabled\":true}", ClientSettings.class);
        old.sanitize();
        for (ClientSettings c : new ClientSettings[]{new ClientSettings(), old}) {
            assertFalse(c.fpsEnabled);
            assertFalse(c.cpsEnabled);
            assertFalse(c.pingEnabled);
            for (String id : IDS) {
                HudModuleState s = HudModules.get(c, id);
                assertEquals(id, HudPlacement.AUTO, s.anchor);
                assertEquals(id, 1.0f, s.scale, 0f);
                assertTrue(id, s.background);
                assertFalse(id, HudModules.brackets(c, id));
                assertEquals(id, TextModules.Label.AFTER, HudModules.label(c, id));
            }
        }
        for (String id : new String[]{"fps", "cps", "ping"}) {
            assertFalse(id, values.on(id));
            assertTrue(id, values.on(id + "Bg"));
            assertFalse(id, values.on(id + "Brackets"));
            assertEquals(id, "After", values.choice(id + "Label"));
        }
    }

    @Test
    public void rowsWriteTheSettings() {
        SettingsBindings values = new SettingsBindings();
        values.setOn("fps", true);
        values.setOn("cps", true);
        values.setOn("ping", true);
        assertTrue(BedwarsQol.config.fpsEnabled);
        assertTrue(BedwarsQol.config.cpsEnabled);
        assertTrue(BedwarsQol.config.pingEnabled);
        values.setOn("cpsBg", false);
        assertFalse(BedwarsQol.config.hudBackground(BedwarsHudRenderer.CPS_HUD));
        assertTrue(BedwarsQol.config.hudBackground(BedwarsHudRenderer.FPS_HUD));
        values.setOn("ping", false);
        assertFalse(values.on("ping"));
    }

    @Test
    public void bracketsAreTheirOwnSwitch() {
        SettingsBindings values = new SettingsBindings();
        // Background off no longer brings brackets with it
        values.setOn("fpsBg", false);
        assertFalse(HudModules.brackets(BedwarsQol.config, BedwarsHudRenderer.FPS_HUD));
        // and brackets go on with the Background on or off
        values.setOn("cpsBrackets", true);
        assertTrue(BedwarsQol.config.cpsBrackets);
        assertTrue(HudModules.brackets(BedwarsQol.config, BedwarsHudRenderer.CPS_HUD));
        assertTrue(HudModules.background(BedwarsQol.config, BedwarsHudRenderer.CPS_HUD));
        values.setOn("pingBrackets", true);
        values.setOn("pingBg", false);
        assertTrue(values.on("pingBrackets"));
        assertFalse(values.on("pingBg"));
        assertFalse(values.on("fpsBrackets"));
        values.setOn("cpsBrackets", false);
        assertFalse(BedwarsQol.config.cpsBrackets);
        assertFalse(HudModules.brackets(BedwarsQol.config, "potion"));
        // saved and read back
        ClientSettings back = new Gson().fromJson(new Gson().toJson(BedwarsQol.config), ClientSettings.class);
        assertTrue(back.pingBrackets);
        assertFalse(back.cpsBrackets);
    }

    @Test
    public void labelRowsPickWhereTheWordGoes() {
        SettingsBindings values = new SettingsBindings();
        values.setChoice("fpsLabel", "Before");
        values.setChoice("cpsLabel", "Off");
        assertEquals("Before", values.choice("fpsLabel"));
        assertEquals("Off", values.choice("cpsLabel"));
        assertEquals("After", values.choice("pingLabel"));
        assertEquals(TextModules.Label.BEFORE, HudModules.label(BedwarsQol.config, BedwarsHudRenderer.FPS_HUD));
        assertEquals(TextModules.Label.OFF, HudModules.label(BedwarsQol.config, BedwarsHudRenderer.CPS_HUD));
        assertEquals(TextModules.Label.AFTER, HudModules.label(BedwarsQol.config, BedwarsHudRenderer.PING_HUD));
        assertEquals(TextModules.Label.AFTER, HudModules.label(BedwarsQol.config, "potion"));
        // an unknown option changes nothing
        values.setChoice("fpsLabel", "Hidden");
        assertEquals("Before", values.choice("fpsLabel"));
        values.setChoice("pingLabel", "After");
        assertEquals(TextModules.Label.AFTER.ordinal(), BedwarsQol.config.pingLabel);
        // saved and read back; out-of-range values sanitize to After
        ClientSettings back = new Gson().fromJson(new Gson().toJson(BedwarsQol.config), ClientSettings.class);
        assertEquals(TextModules.Label.BEFORE.ordinal(), back.fpsLabel);
        assertEquals(TextModules.Label.OFF.ordinal(), back.cpsLabel);
        ClientSettings bad = new Gson().fromJson("{\"fpsLabel\":7,\"cpsLabel\":-2,\"pingLabel\":2}", ClientSettings.class);
        bad.sanitize();
        assertEquals(TextModules.Label.AFTER.ordinal(), bad.fpsLabel);
        assertEquals(TextModules.Label.AFTER.ordinal(), bad.cpsLabel);
        assertEquals(TextModules.Label.OFF.ordinal(), bad.pingLabel);
    }

    @Test
    public void pingUpdateIsNormalByDefaultAndSwitchesToFast() {
        assertEquals(ClientSettings.PING_UPDATE_NORMAL, new ClientSettings().pingUpdate);
        ClientSettings old = new Gson().fromJson("{\"pingEnabled\":true}", ClientSettings.class);
        old.sanitize();
        assertEquals("a config saved before the row existed is Normal", ClientSettings.PING_UPDATE_NORMAL, old.pingUpdate);
        SettingsBindings values = new SettingsBindings();
        assertEquals("Normal", values.choice("pingUpdate"));
        assertFalse(com.bedwarsqol.feature.PingProbe.fast(BedwarsQol.config));
        values.setChoice("pingUpdate", "Fast");
        assertEquals(ClientSettings.PING_UPDATE_FAST, BedwarsQol.config.pingUpdate);
        assertEquals("Fast", values.choice("pingUpdate"));
        assertTrue(com.bedwarsqol.feature.PingProbe.fast(BedwarsQol.config));
        values.setChoice("pingUpdate", "Faster"); // unknown option changes nothing
        assertEquals("Fast", values.choice("pingUpdate"));
        ClientSettings back = new Gson().fromJson(new Gson().toJson(BedwarsQol.config), ClientSettings.class);
        assertEquals(ClientSettings.PING_UPDATE_FAST, back.pingUpdate);
        values.setChoice("pingUpdate", "Normal");
        assertEquals(ClientSettings.PING_UPDATE_NORMAL, BedwarsQol.config.pingUpdate);
        for (int bad : new int[]{-1, 2, 99}) {
            ClientSettings c = new Gson().fromJson("{\"pingUpdate\":" + bad + "}", ClientSettings.class);
            c.sanitize();
            assertEquals(ClientSettings.PING_UPDATE_NORMAL, c.pingUpdate);
        }
    }

    @Test
    public void hudModulesKnowThem() {
        assertEquals("FPS", HudModules.title(BedwarsHudRenderer.FPS_HUD));
        assertEquals("CPS", HudModules.title(BedwarsHudRenderer.CPS_HUD));
        assertEquals("Ping", HudModules.title(BedwarsHudRenderer.PING_HUD));
        int n = HudModules.ids().size();
        assertEquals("appended at the end, in this order", java.util.Arrays.asList(IDS),
                HudModules.ids().subList(n - 3, n));
        ClientSettings c = new ClientSettings();
        for (String id : IDS) {
            HudModuleState s = new HudModuleState(12, -7, 4, 1.25f, true, false);
            HudModules.set(c, id, s);
            assertEquals(id, s, HudModules.get(c, id));
        }
        assertEquals(12, c.fpsHudX);
        assertEquals(-7, c.cpsHudY);
        assertEquals(4, c.pingHudAnchor);
        assertTrue(c.pingEnabled);
        assertFalse(c.hudBackground(BedwarsHudRenderer.PING_HUD));
    }

    @Test
    public void hudSizeRescalesThem() {
        ClientSettings c = new ClientSettings();
        c.cpsHudScale = 2.0f;
        c.setHudSize(2);
        assertEquals(1.5f, c.fpsHudScale, 1e-4f);
        assertEquals(3.0f, c.cpsHudScale, 1e-4f);
        assertEquals(1.5f, c.pingHudScale, 1e-4f);
        c.setHudSize(0);
        assertEquals(0.75f, c.fpsHudScale, 1e-4f);
    }

    @Test
    public void sanitizeClamps() {
        ClientSettings c = new Gson().fromJson("{\"fpsHudAnchor\":99,\"cpsHudAnchor\":-9,\"pingHudScale\":50.0,"
                + "\"fpsHudScale\":0.1}", ClientSettings.class);
        c.sanitize();
        assertEquals(8, c.fpsHudAnchor);
        assertEquals(HudPlacement.AUTO, c.cpsHudAnchor);
        assertEquals(c.defaultTextSizeScale(), c.pingHudScale, 0f);
        assertEquals(c.defaultTextSizeScale(), c.fpsHudScale, 0f);
    }

    @Test
    public void moduleForHudMapsThem() {
        assertEquals("fps", SettingsBindings.moduleForHud(BedwarsHudRenderer.FPS_HUD));
        assertEquals("cps", SettingsBindings.moduleForHud(BedwarsHudRenderer.CPS_HUD));
        assertEquals("ping", SettingsBindings.moduleForHud(BedwarsHudRenderer.PING_HUD));
    }
}

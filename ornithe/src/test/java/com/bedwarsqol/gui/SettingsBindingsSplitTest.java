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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The Ornithe sheet lists Split, on by default (also for a config saved before it existed), and its Teammate Returning
 * row, off by default; each row writes its setting. The Crosshair Cue row is gone, but a config that still carries its
 * field loads.
 */
public class SettingsBindingsSplitTest {

    private String savedDir;
    private ClientSettings savedConfig;

    @Before
    public void isolate() throws Exception {
        savedDir = System.getProperty("cobblify.test.configDir");
        savedConfig = BedwarsQol.config;
        File dir = Files.createTempDirectory("cobblify-split-test").toFile();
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
    public void ornitheListsSplit() {
        assertTrue(new SettingsBindings().has("split"));
        assertTrue(new SettingsBindings().has("split"));
        assertFalse("the Crosshair Cue row is gone", new SettingsBindings().has("splitHud"));
        assertTrue(new SettingsBindings().has("splitInbound"));
        assertTrue(new SettingsBindings().has("splitInbound"));
    }

    @Test
    public void onByDefault() {
        assertTrue(new ClientSettings().splitEnabled);
        assertTrue(new SettingsBindings().on("split"));
        ClientSettings old = new Gson().fromJson("{\"suppressEscMenu\":true}", ClientSettings.class);
        assertTrue(old.splitEnabled);
    }

    @Test
    public void aConfigWithTheOldCrosshairCueFieldStillLoads() {
        ClientSettings old = new Gson().fromJson(
                "{\"splitEnabled\":true,\"splitHudCue\":false,\"splitInbound\":true}", ClientSettings.class);
        assertFalse(old.splitHudCue);
        assertTrue(old.splitEnabled);
        assertTrue(old.splitInbound);
        BedwarsQol.config = old;
        assertFalse("no row reads it", new SettingsBindings().on("splitHud"));
        assertTrue(new SettingsBindings().on("split"));
        assertTrue(new SettingsBindings().on("splitInbound"));
    }

    @Test
    public void teammateReturningOffByDefault() {
        assertFalse(new ClientSettings().splitInbound);
        assertFalse(new SettingsBindings().on("splitInbound"));
        ClientSettings old = new Gson().fromJson("{\"suppressEscMenu\":true,\"splitEnabled\":true}", ClientSettings.class);
        assertFalse(old.splitInbound);
    }

    @Test
    public void theTeammateReturningRowWritesTheSetting() {
        SettingsBindings values = new SettingsBindings();
        values.setOn("splitInbound", true);
        assertTrue(BedwarsQol.config.splitInbound);
        assertTrue(values.on("splitInbound"));
        assertTrue("the module switch is separate", BedwarsQol.config.splitEnabled);
        values.setOn("splitInbound", false);
        assertFalse(BedwarsQol.config.splitInbound);
        assertFalse(values.on("splitInbound"));
    }

    @Test
    public void theOldCrosshairCueIdWritesNothing() {
        SettingsBindings values = new SettingsBindings();
        values.setOn("splitHud", false);
        assertTrue("the old field is no longer written", BedwarsQol.config.splitHudCue);
        assertTrue("the module switch is untouched", BedwarsQol.config.splitEnabled);
        assertFalse(BedwarsQol.config.splitInbound);
    }

    @Test
    public void theRowWritesTheSetting() {
        SettingsBindings values = new SettingsBindings();
        values.setOn("split", false);
        assertFalse(BedwarsQol.config.splitEnabled);
        assertFalse(values.on("split"));
        values.setOn("split", true);
        assertTrue(BedwarsQol.config.splitEnabled);
        assertTrue(values.on("split"));
    }
}

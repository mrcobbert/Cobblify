package com.bedwarsqol.gui;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.config.SettingsManager;
import com.bedwarsqol.gui.sheet.SheetSchema;
import com.bedwarsqol.gui.sheet.SheetSearch;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Clutch Practice is now "Practice": same row id {@code clutch} and the same stored keys, so a config saved with
 * Clutch Practice on loads, through the real load path, with Practice on (and off stays off).
 */
public class SettingsBindingsPracticeTest {

    private String savedDir;
    private ClientSettings savedConfig;
    private File dir;

    @Before
    public void isolate() throws Exception {
        savedDir = System.getProperty("cobblify.test.configDir");
        savedConfig = BedwarsQol.config;
        dir = Files.createTempDirectory("cobblify-practice-test").toFile();
        System.setProperty("cobblify.test.configDir", dir.getAbsolutePath());
        BedwarsQol.config = new ClientSettings();
    }

    @After
    public void restore() {
        if (savedDir == null) System.clearProperty("cobblify.test.configDir");
        else System.setProperty("cobblify.test.configDir", savedDir);
        BedwarsQol.config = savedConfig;
    }

    private ClientSettings load(String json) throws Exception {
        Files.write(new File(dir, "cobblify.json").toPath(), json.getBytes(StandardCharsets.UTF_8));
        return SettingsManager.load();
    }

    @Test
    public void theRowIsLabelledPracticeWithBlockDamageUnderIt() {
        SheetSchema.Module m = SheetSchema.module("clutch");
        assertNotNull(m);
        assertEquals("Practice", m.name);
        assertEquals(1, m.rows.size());
        assertEquals("clutchBlocks", m.rows.get(0).id);
        assertEquals("Block Damage", m.rows.get(0).name);
        for (SheetSchema.Category c : SheetSchema.CATS) {
            for (SheetSchema.Module other : c.modules) assertFalse(other.id, "Clutch Practice".equals(other.name));
        }
    }

    @Test
    public void aConfigSavedWithClutchPracticeOnLoadsWithPracticeOn() throws Exception {
        BedwarsQol.config = load("{\"clutchPractice\":true,\"clutchBlockDamage\":true}");
        SettingsBindings values = new SettingsBindings();
        assertTrue(BedwarsQol.config.clutchPractice);
        assertTrue("Practice reads the old on", values.on("clutch"));
        assertTrue("Block Damage carries over", values.on("clutchBlocks"));

        BedwarsQol.config = load("{\"clutchPractice\":false}");
        assertFalse("off stays off", new SettingsBindings().on("clutch"));

        BedwarsQol.config = load("{\"autoGg\":true}");
        assertFalse("a config saved before it is off", new SettingsBindings().on("clutch"));
    }

    @Test
    public void searchingForTheDummyFindsPractice() {
        List<SheetSearch.Hit> hits = SheetSearch.search("dummy", new SettingsBindings());
        assertFalse(hits.isEmpty());
        assertEquals("clutch", hits.get(0).module.id);
    }
}

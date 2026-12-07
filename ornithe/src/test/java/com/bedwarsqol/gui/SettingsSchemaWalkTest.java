package com.bedwarsqol.gui;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.gui.sheet.SheetSchema;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertTrue;

/**
 * Walks every row and module in {@link SheetSchema#CATS}: each one that holds a value declares where it keeps it, and
 * a write through {@link SettingsBindings} changes what the matching read returns. A row added without storage fails
 * here instead of drawing a control that does nothing.
 *
 * <p>Switches, choices, sliders and colours are walked. Background rows and modules are skipped: their storage is
 * their HUD item, which {@link SettingsBindings} routes before any row storage is looked up. Key and action rows hold
 * no value of these kinds.
 */
public class SettingsSchemaWalkTest {

    private String savedDir;
    private ClientSettings savedConfig;
    private File dir;
    private SettingsBindings values;

    @Before
    public void isolate() throws IOException {
        savedDir = System.getProperty("cobblify.test.configDir");
        savedConfig = BedwarsQol.config;
        dir = Files.createTempDirectory("cobblify-settings-walk").toFile();
        System.setProperty("cobblify.test.configDir", dir.getAbsolutePath());
        values = new SettingsBindings();
    }

    @After
    public void restore() {
        if (savedDir == null) System.clearProperty("cobblify.test.configDir");
        else System.setProperty("cobblify.test.configDir", savedDir);
        BedwarsQol.config = savedConfig;
        deleteTree(dir);
    }

    @Test
    public void everyValueInTheSheetHasStorage() {
        List<String> missing = new ArrayList<String>();
        int walked = 0;
        for (SheetSchema.Category cat : SheetSchema.CATS) {
            for (SheetSchema.Module m : cat.modules) {
                if (m.hudItem() == null) {
                    walked++;
                    if (m.flag() == null || SheetSchema.flag(m.id) != m.flag()) missing.add("module " + m.id);
                }
                for (SheetSchema.Row r : m.rows) walked += storageOf(r, missing);
            }
            for (SheetSchema.Section s : cat.sections) {
                for (SheetSchema.Row r : s.rows) walked += storageOf(r, missing);
            }
        }
        assertTrue("the walk found no sheet values", walked > 0);
        assertTrue("sheet values with no storage: " + missing, missing.isEmpty());
    }

    @Test
    public void writingEveryValueChangesWhatItReads() {
        List<String> stuck = new ArrayList<String>();
        int walked = 0;
        for (SheetSchema.Category cat : SheetSchema.CATS) {
            for (SheetSchema.Module m : cat.modules) {
                if (m.hudItem() == null) {
                    walked++;
                    flipSwitch("module " + m.id, m.id, stuck);
                }
                for (SheetSchema.Row r : m.rows) walked += writeAndRead(r, stuck);
            }
            for (SheetSchema.Section s : cat.sections) {
                for (SheetSchema.Row r : s.rows) walked += writeAndRead(r, stuck);
            }
        }
        assertTrue("the walk found no sheet values", walked > 0);
        assertTrue("sheet values a write does not change: " + stuck, stuck.isEmpty());
    }

    // ------------------------------------------------------------------ per row kind

    /** Adds row {@code r} to {@code missing} if it holds a value but declares no storage; returns 1 if it was checked. */
    private static int storageOf(SheetSchema.Row r, List<String> missing) {
        switch (r.kind) {
            case TOGGLE:
                if (r.hudItem() != null) return 0; // a Background row: its storage is the HUD item
                if (r.flag() == null || SheetSchema.flag(r.id) != r.flag()) missing.add("toggle " + r.id);
                return 1;
            case SEG:
                if (r.choice() == null) missing.add("choice " + r.id);
                return 1;
            case SLIDER:
                if (r.number() == null) missing.add("slider " + r.id);
                return 1;
            case COLOR:
                if (r.tint() == null) missing.add("colour " + r.id);
                return 1;
            // KEY and ACTION rows hold no value of these kinds.
            default:
                return 0;
        }
    }

    /** Writes row {@code r} from fresh defaults and adds it to {@code stuck} if the read did not change. */
    private int writeAndRead(SheetSchema.Row r, List<String> stuck) {
        switch (r.kind) {
            case TOGGLE:
                if (r.hudItem() != null) return 0;
                flipSwitch("toggle " + r.id, r.id, stuck);
                return 1;
            case SEG:
                pickOther(r, stuck);
                return 1;
            case SLIDER:
                slideOther(r, stuck);
                return 1;
            case COLOR:
                tintOther(r, stuck);
                return 1;
            // KEY and ACTION rows: see storageOf.
            default:
                return 0;
        }
    }

    /**
     * From fresh sanitized defaults, writes the opposite of what switch {@code id} reads and expects the read to follow.
     * The opposite works for Cobblify Chat's master switch too: from the defaults (Party on) it reads on, and writing
     * off turns both channels off; from both off, writing on turns Party on.
     */
    private void flipSwitch(String label, String id, List<String> stuck) {
        BedwarsQol.config = freshDefaults();
        boolean before = values.on(id);
        values.setOn(id, !before);
        boolean after = values.on(id);
        if (after == before) stuck.add(label + " (read " + before + ", wrote " + !before + ", read " + after + ")");
    }

    /** From fresh sanitized defaults, picks the first option of choice row {@code r} that it does not read. */
    private void pickOther(SheetSchema.Row r, List<String> stuck) {
        BedwarsQol.config = freshDefaults();
        String before = values.choice(r.id);
        String other = null;
        for (String o : r.options()) {
            if (!o.equals(before)) {
                other = o;
                break;
            }
        }
        if (other == null) {
            stuck.add("choice " + r.id + " (read " + before + ", no other option)");
            return;
        }
        values.setChoice(r.id, other);
        String after = values.choice(r.id);
        if (after.equals(before)) {
            stuck.add("choice " + r.id + " (read " + before + ", wrote " + other + ", read " + after + ")");
        }
    }

    /** From fresh sanitized defaults, writes slider row {@code r}'s min (its max if it reads the min); no save. */
    private void slideOther(SheetSchema.Row r, List<String> stuck) {
        BedwarsQol.config = freshDefaults();
        double before = values.number(r.id);
        double other = before == r.min() ? r.max() : r.min();
        values.setNumber(r.id, other);
        double after = values.number(r.id);
        if (after == before) {
            stuck.add("slider " + r.id + " (read " + before + ", wrote " + other + ", read " + after + ")");
        }
    }

    /** From fresh sanitized defaults, writes a colour that colour row {@code r} does not read; no save. */
    private void tintOther(SheetSchema.Row r, List<String> stuck) {
        BedwarsQol.config = freshDefaults();
        int before = values.color(r.id);
        int other = before == 0x123456 ? 0x654321 : 0x123456;
        values.setColor(r.id, other);
        int after = values.color(r.id);
        if (after == before) {
            stuck.add("colour " + r.id + " (read " + hex(before) + ", wrote " + hex(other)
                    + ", read " + hex(after) + ")");
        }
    }

    private static String hex(int rgb) {
        return String.format("%06X", rgb);
    }

    private static ClientSettings freshDefaults() {
        ClientSettings c = new ClientSettings();
        c.sanitize();
        return c;
    }

    private static void deleteTree(File f) {
        if (f == null) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}

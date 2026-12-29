package com.bedwarsqol.gui;

import com.bedwarsqol.gui.sheet.SheetLayout;
import com.bedwarsqol.gui.sheet.SheetSchema;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * What the settings sheet lists, against the real {@link SettingsBindings}: every module in order per category, every
 * row of each, the Settings page's four rows (the scoreboard and tab list are sized as HUD items, not here) and the
 * footer's Reset Positions.
 */
public class SettingsSheetRowsTest {

    private final SettingsBindings values = new SettingsBindings();

    /** The modules each category lists, in order. */
    private static final String[][] MODULES = {
            {"hud", "potion", "armor", "inventory", "genTimers", "keystrokes", "fps", "cps", "ping", "mapInfo",
                    "teamUpgrades", "session", "spotify"},
            {"combat", "handPos", "tnt", "noEsc", "zoom", "noHurtCam", "dynamicFov", "toggleSprint", "clutch",
                    "comboCounter", "wTapSound"},
            {"visuals", "blockOverlay", "fullbright", "itemPhysics", "oldAnimations", "particles", "motionBlur",
                    "ownNametag", "tabHF", "scoreboardBg", "tabListBg"},
            {"chat", "chatStack", "chatNotify", "chatUnlimited", "chatKeep", "chatCopy", "chatLong", "chatBg", "incKey",
                    "cobblifyChat"},
            {"hypixel", "stats", "nickUtils", "tagUtils", "autoGg", "partyJoin", "split", "rewind"},
    };

    private List<String> listedModules(String category) {
        List<String> out = new ArrayList<String>();
        for (SheetSchema.Module m : SheetSchema.category(category).modules) if (values.has(m.id)) out.add(m.id);
        return out;
    }

    @Test
    public void everyCategoryListsItsModulesInOrder() {
        for (String[] c : MODULES) {
            assertEquals(c[0], Arrays.asList(c).subList(1, c.length), listedModules(c[0]));
        }
    }

    @Test
    public void everyModuleListsEveryRow() {
        for (SheetSchema.Category c : SheetSchema.CATS) {
            for (SheetSchema.Module m : c.modules) {
                for (SheetSchema.Row r : m.rows) assertTrue(m.id + " lists " + r.id, values.has(r.id));
            }
        }
    }

    @Test
    public void theSettingsPageListsHudSizeGuiSizeFontAndAccent() {
        List<String> rows = new ArrayList<String>();
        for (SheetSchema.Section s : SheetSchema.category("settings").sections) {
            for (SheetSchema.Row r : s.rows) if (values.has(r.id)) rows.add(r.id);
        }
        assertEquals(Arrays.asList("hudSize", "guiSize", "font", "accent"), rows);
    }

    @Test
    public void theFooterHasResetPositions() {
        assertTrue(values.has(SheetLayout.RESET_POSITIONS_ID));
    }

    @Test
    public void idsOutsideTheSchemaAreNotListed() {
        for (String id : new String[]{"incAlert", "bedAlert", "bgAlert", "sbSize", "tabSize", "nonsense", ""}) {
            assertFalse(id, values.has(id));
        }
    }
}

package com.bedwarsqol.gui.sheet;

import com.bedwarsqol.gui.sheet.SheetLayout.Frame;
import com.bedwarsqol.gui.sheet.SheetLayout.Node;
import com.bedwarsqol.gui.sheet.SheetLayout.T;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The sheet's camera, HUD, Visuals, Rewind, Split and Cobblify Chat modules: where each sits in {@link SheetSchema},
 * its rows, and that the sheet draws it and search finds it.
 */
public class SheetModulesTest {

    private static final List<String> CAMERA_AND_SPRINT = Arrays.asList("zoom", "noHurtCam", "toggleSprint", "dynamicFov");

    /** Every module and row of the schema, as the sheet lists them. */
    private static SheetFixtures.Values full() {
        SheetFixtures.Values v = new SheetFixtures.Values();
        v.missing.clear();
        return v;
    }

    @Test
    public void zoomNoHurtCamToggleSprintAndDynamicFovAreCombatModules() {
        for (String id : CAMERA_AND_SPRINT) {
            SheetSchema.Module m = SheetSchema.module(id);
            assertEquals(id, "combat", m.category().id);
        }
        assertEquals("Zoom", SheetSchema.module("zoom").name);
        assertEquals("No Hurt Cam", SheetSchema.module("noHurtCam").name);
        List<String> combat = modules(full(), "combat");
        for (String id : CAMERA_AND_SPRINT) assertTrue(id, combat.contains(id));
        assertEquals(1, SheetSearch.search("zoom", full()).size());
        assertEquals("noHurtCam", SheetSearch.search("hurt cam", full()).get(0).module.id);
    }

    /** Background row id, its module and the HUD item it switches (the per-item Background). */
    private static final String[][] BACKGROUND_ROWS = {
            {"potionBg", "potion", "potion"},
            {"armorBg", "armor", "armor"},
            {"inventoryBg", "inventory", "inventory"},
            {"genTimersBg", "genTimers", "diamondtimer"},
            {"keystrokesBg", "keystrokes", "keystrokes"},
            {"mapInfoBg", "mapInfo", "heightlimit"},
            {"sessionBg", "session", "sessionstats"},
    };

    @Test
    public void backgroundRowsAreTheFirstRowOfTheirModule() {
        for (String[] b : BACKGROUND_ROWS) {
            SheetSchema.Row r = SheetSchema.row(b[0]);
            assertEquals(b[0], SheetSchema.Kind.TOGGLE, r.kind);
            assertEquals(b[0], "Background", r.name);
            assertEquals(b[0], b[1], r.module().id);
            assertEquals(b[0] + " is the first row of its module", r, SheetSchema.module(b[1]).rows.get(0));
            assertEquals(b[0], b[2], r.hudItem());
            assertEquals(b[0], b[2], SheetSchema.hudItem(b[0]));
            // the module itself switches nothing
            assertEquals(null, SheetSchema.hudItem(b[1]));
        }
        assertEquals(null, SheetSchema.hudItem("potionInGame"));
        assertEquals(null, SheetSchema.hudItem("nonsense"));
        assertEquals(null, SheetSchema.row("potionInGame").hudItem());
    }

    @Test
    public void searchFindsExactlyTheBackgroundRows() {
        Set<String> found = new HashSet<String>();
        for (SheetSearch.Hit h : SheetSearch.search("background", full())) {
            for (SheetSchema.Row r : h.rows) found.add(r.id);
        }
        Set<String> expected = new HashSet<String>();
        for (SheetSchema.Category c : SheetSchema.CATS) {
            for (SheetSchema.Module m : c.modules) for (SheetSchema.Row r : m.rows) if (r.hudItem() != null) expected.add(r.id);
        }
        for (String[] b : BACKGROUND_ROWS) assertTrue(b[0], expected.contains(b[0]));
        assertEquals(expected, found);
    }

    @Test
    public void keystrokesNoLongerPromisesCps() {
        SheetSchema.Module k = SheetSchema.module("keystrokes");
        assertEquals("WASD, mouse buttons, spacebar", k.desc);
        assertFalse(k.desc.toLowerCase().contains("cps"));
        assertFalse(k.kw.toLowerCase().contains("cps"));
        for (SheetSchema.Row r : k.rows) assertFalse(r.id, r.name.toLowerCase().contains("cps"));
    }

    @Test
    public void textModulesAreHudModulesWithBackgroundBracketsAndLabel() {
        List<String> hud = new ArrayList<String>();
        for (SheetSchema.Module m : SheetSchema.category("hud").modules) hud.add(m.id);
        int k = hud.indexOf("keystrokes");
        assertEquals(Arrays.asList("keystrokes", "fps", "cps", "ping", "mapInfo"), hud.subList(k, k + 5));
        assertEquals("FPS", SheetSchema.module("fps").name);
        assertEquals("CPS", SheetSchema.module("cps").name);
        assertEquals("Ping", SheetSchema.module("ping").name);
        List<String> drawn = modules(full(), "hud");
        for (String id : new String[]{"fps", "cps", "ping"}) {
            assertTrue(id, drawn.contains(id));
            SheetSchema.Row bg = SheetSchema.module(id).rows.get(0);
            assertEquals(id + "Bg", bg.id);
            assertEquals(id, bg.hudItem());
            assertEquals("Background", bg.name);
            assertEquals("See-through box behind it", bg.desc);
            SheetSchema.Row brackets = SheetSchema.module(id).rows.get(1);
            assertEquals(id + "Brackets", brackets.id);
            assertEquals("Brackets", brackets.name);
            assertEquals(null, brackets.hudItem());
            SheetSchema.Row label = SheetSchema.module(id).rows.get(2);
            assertEquals(id + "Label", label.id);
            assertEquals("Label", label.name);
            assertEquals(SheetSchema.Kind.SEG, label.kind);
            assertArrayEquals(new String[]{"Before", "After", "Off"}, label.options());
        }
        assertEquals("fps", SheetSearch.search("fps", full()).get(0).module.id);
    }

    @Test
    public void pingHasAnUpdateRowNormalOrFast() {
        assertEquals(4, SheetSchema.module("ping").rows.size());
        assertEquals(3, SheetSchema.module("fps").rows.size());
        assertEquals(3, SheetSchema.module("cps").rows.size());
        SheetSchema.Row update = SheetSchema.module("ping").rows.get(3);
        assertEquals("pingUpdate", update.id);
        assertEquals("Update", update.name);
        assertEquals(SheetSchema.Kind.SEG, update.kind);
        assertArrayEquals(new String[]{"Normal", "Fast"}, update.options());
    }

    /**
     * Background module id, its name, its category, the module it follows and the HUD item it switches: the
     * scoreboard, tab list and chat have no on/off of their own, so their Background is a module whose toggle is it.
     */
    private static final String[][] OVERLAY_BACKGROUNDS = {
            {"scoreboardBg", "Scoreboard Background", "visuals", "tabHF", "scoreboard"},
            {"tabListBg", "Tab List Background", "visuals", "scoreboardBg", "tablist"},
            {"chatBg", "Chat Background", "chat", "chatLong", "chat"},
    };

    @Test
    public void overlayBackgroundsAreModulesCarryingTheirItem() {
        for (String[] b : OVERLAY_BACKGROUNDS) {
            SheetSchema.Module m = SheetSchema.module(b[0]);
            assertTrue(b[0], m != null);
            assertEquals(b[0], b[1], m.name);
            assertEquals(b[0], b[2], m.category().id);
            List<SheetSchema.Module> mods = m.category().modules;
            assertEquals(b[0] + " follows " + b[3], mods.indexOf(SheetSchema.module(b[3])) + 1, mods.indexOf(m));
            assertTrue(b[0] + " is a leaf: its toggle is the Background", m.rows.isEmpty());
            assertEquals(b[0], b[4], m.hudItem());
            assertEquals(b[0], b[4], SheetSchema.hudItem(b[0]));
        }
        // the modules they follow are untouched
        assertEquals(null, SheetSchema.hudItem("tabHF"));
        assertEquals(null, SheetSchema.module("chatLong").hudItem());
    }

    @Test
    public void searchFindsTheOverlayBackgrounds() {
        Set<String> hits = new HashSet<String>();
        for (SheetSearch.Hit h : SheetSearch.search("background", full())) if (h.module != null) hits.add(h.module.id);
        for (String[] b : OVERLAY_BACKGROUNDS) assertTrue("search finds " + b[0], hits.contains(b[0]));
    }

    @Test
    public void teamUpgradesIsAHudModuleWithALayoutRow() {
        SheetSchema.Module m = SheetSchema.module("teamUpgrades");
        assertEquals("hud", m.category().id);
        assertEquals("Team Upgrades", m.name);
        assertEquals(m, SheetSchema.row("teamUpgradesLayout").module());
        assertEquals(Arrays.asList("Compact", "Full"), Arrays.asList(SheetSchema.row("teamUpgradesLayout").options()));
        List<String> hud = modules(full(), "hud");
        assertEquals(hud.indexOf("mapInfo") + 1, hud.indexOf("teamUpgrades"));
        assertEquals("teamUpgrades", SheetSearch.search("traps", full()).get(0).module.id);
    }

    /** Visuals modules, in sheet order, each with its rows in order (id, name, kind). */
    private static final String[][][] VISUAL_MODULES = {
            {{"fullbright", "Fullbright"}},
            {{"itemPhysics", "Item Physics"}},
            {{"oldAnimations", "1.7 Animations"},
                    {"oaBlockHit", "Block Hit", "TOGGLE"},
                    {"oaItemPosition", "Item Position", "TOGGLE"},
                    {"oaSmoothSneak", "Smooth Sneak", "TOGGLE"},
                    {"oaHearts", "Hearts", "TOGGLE"},
                    {"oaRedArmor", "Red Armor", "TOGGLE"}},
            {{"particles", "Particles"},
                    {"ptAlwaysCrit", "Always Crit", "TOGGLE"},
                    {"ptHideOwnPotion", "Hide Own Potion", "TOGGLE"},
                    {"ptHideBlockBreak", "Hide Block Break", "TOGGLE"},
                    {"ptMultiplier", "Multiplier", "SEG"}},
            {{"motionBlur", "Motion Blur"},
                    {"mbStrength", "Strength", "SLIDER"}},
            {{"ownNametag", "Own Nametag"}},
    };

    @Test
    public void visualModulesFollowBlockOverlayWithTheirRowsInOrder() {
        List<String> visuals = modules(full(), "visuals");
        int b = visuals.indexOf("blockOverlay");
        assertEquals(Arrays.asList("blockOverlay", "fullbright", "itemPhysics", "oldAnimations", "particles", "motionBlur",
                        "ownNametag"),
                visuals.subList(b, b + 7));
        for (String[][] spec : VISUAL_MODULES) {
            SheetSchema.Module m = SheetSchema.module(spec[0][0]);
            assertEquals(spec[0][0], spec[0][1], m.name);
            assertEquals(spec[0][0], "visuals", m.category().id);
            assertTrue(spec[0][0] + " has a description", m.desc != null && !m.desc.isEmpty());
            assertTrue(spec[0][0] + " has search keywords", m.kw != null && !m.kw.isEmpty());
            assertEquals(spec[0][0] + " rows", spec.length - 1, m.rows.size());
            for (int i = 1; i < spec.length; i++) {
                SheetSchema.Row r = m.rows.get(i - 1);
                assertEquals(spec[0][0] + " row " + i, spec[i][0], r.id);
                assertEquals(r.id, spec[i][1], r.name);
                assertEquals(r.id, SheetSchema.Kind.valueOf(spec[i][2]), r.kind);
                assertTrue(r.id + " has a description", r.desc != null && !r.desc.isEmpty());
                assertEquals(r.id, null, r.hudItem());
            }
        }
        SheetSchema.Module particles = SheetSchema.module("particles");
        SheetSchema.Row last = particles.rows.get(particles.rows.size() - 1);
        assertEquals("Multiplier is the last Particles row", "ptMultiplier", last.id);
        assertArrayEquals(new String[]{"1x", "2x", "3x"}, last.options());
    }

    @Test
    public void motionBlurIsOneStrengthSliderOneToNine() {
        SheetSchema.Module m = SheetSchema.module("motionBlur");
        assertEquals("exactly one inner row", 1, m.rows.size());
        SheetSchema.Row strength = m.rows.get(0);
        assertEquals("mbStrength", strength.id);
        assertEquals(SheetSchema.Kind.SLIDER, strength.kind);
        assertEquals(1.0, strength.min(), 0);
        assertEquals(9.0, strength.max(), 0);
        assertEquals(1.0, strength.step(), 0);
        assertEquals(0, strength.decimals());
        assertEquals("", strength.unit());
        assertEquals(null, strength.dep());
        int longest = 0;
        for (String id : new String[]{"fullbright", "itemPhysics", "oldAnimations", "particles"}) {
            longest = Math.max(longest, SheetSchema.module(id).desc.length());
        }
        assertTrue("one line, no longer than the other Visuals modules'",
                m.desc.length() <= longest && !m.desc.contains("\n"));
    }

    @Test
    public void searchFindsTheVisualModules() {
        for (String q : new String[]{"fullbright", "item physics", "1.7 animations", "multiplier", "motion blur"}) {
            assertFalse(q, SheetSearch.search(q, full()).isEmpty());
        }
        assertEquals("fullbright", SheetSearch.search("fullbright", full()).get(0).module.id);
        assertEquals("particles", SheetSearch.search("multiplier", full()).get(0).module.id);
        assertEquals("motionBlur", SheetSearch.search("motion blur", full()).get(0).module.id);
    }

    /** Rewind's rows, in order (id, name, kind). */
    private static final String[][] REWIND_ROWS = {
            {"rewindRecord", "Record Games", "TOGGLE"},
            {"rewindMarkerKey", "Marker Key", "KEY"},
            {"rewindCleanKey", "Clean View Key", "KEY"},
            {"rewindOpenFolder", "Open Folder", "ACTION"},
    };

    @Test
    public void rewindIsTheLastHypixelModuleWithExactlyItsFourRows() {
        List<String> hypixel = modules(full(), "hypixel");
        assertEquals("rewind", hypixel.get(hypixel.size() - 1));
        SheetSchema.Module m = SheetSchema.module("rewind");
        assertEquals("Rewind", m.name);
        assertEquals("hypixel", m.category().id);
        assertTrue("rewind has a description", m.desc != null && !m.desc.isEmpty());
        assertTrue("rewind has search keywords", m.kw != null && !m.kw.isEmpty());
        assertEquals(REWIND_ROWS.length, m.rows.size());
        for (int i = 0; i < REWIND_ROWS.length; i++) {
            SheetSchema.Row r = m.rows.get(i);
            assertEquals("row " + i, REWIND_ROWS[i][0], r.id);
            assertEquals(r.id, REWIND_ROWS[i][1], r.name);
            assertEquals(r.id, SheetSchema.Kind.valueOf(REWIND_ROWS[i][2]), r.kind);
            assertTrue(r.id + " has a description", r.desc != null && !r.desc.isEmpty());
            assertEquals(r.id, null, r.hudItem());
            assertEquals(r.id, null, r.dep());
        }
        SheetSchema.Row open = SheetSchema.row("rewindOpenFolder");
        assertEquals("Open", open.label());
        assertFalse("Open Folder needs no second press", open.confirm());
    }

    @Test
    public void searchFindsRewind() {
        for (String q : new String[]{"rewind", "marker key", "clean view"}) {
            assertFalse(q, SheetSearch.search(q, full()).isEmpty());
        }
        assertEquals("rewind", SheetSearch.search("rewind", full()).get(0).module.id);
    }

    @Test
    public void splitIsAHypixelModuleBetweenPartyJoinAndRewind() {
        SheetSchema.Module m = SheetSchema.module("split");
        assertTrue("split is in the schema", m != null);
        assertEquals("hypixel", m.category().id);
        assertEquals("Split", m.name);
        assertEquals("SPLIT over your forge when a teammate dies", m.desc);
        assertTrue("split has search keywords", m.kw != null && m.kw.contains("forge"));
        assertEquals("two sub-rows", 2, m.rows.size());
        SheetSchema.Row hud = m.rows.get(0);
        assertEquals("splitHud", hud.id);
        assertEquals(SheetSchema.Kind.TOGGLE, hud.kind);
        assertEquals("Crosshair Cue", hud.name);
        assertEquals("Also above your crosshair right after you respawn", hud.desc);
        assertEquals("hud respawn", hud.kw);
        assertTrue(SheetSchema.row("splitHud") == hud);
        SheetSchema.Row inbound = m.rows.get(1);
        assertEquals("splitInbound", inbound.id);
        assertEquals(SheetSchema.Kind.TOGGLE, inbound.kind);
        assertEquals("Teammate Returning", inbound.name);
        assertEquals("CHECK when a teammate comes back to base toward the forge", inbound.desc);
        assertEquals("inbound behind arrive", inbound.kw);
        assertTrue(SheetSchema.row("splitInbound") == inbound);
        List<SheetSchema.Module> mods = m.category().modules;
        assertEquals("follows partyJoin", mods.indexOf(SheetSchema.module("partyJoin")) + 1, mods.indexOf(m));
        assertEquals("precedes rewind", mods.indexOf(m) + 1, mods.indexOf(SheetSchema.module("rewind")));
        assertTrue(modules(full(), "hypixel").contains("split"));
        assertEquals("split", SheetSearch.search("split", full()).get(0).module.id);
    }

    /** Cobblify Chat (PLAN 2026-12-01 "Settings"): the last Chat module, Party Chat then Global Chat. */
    @Test
    public void cobblifyChatIsTheLastChatModuleWithPartyAndGlobalRows() {
        SheetSchema.Module m = SheetSchema.module("cobblifyChat");
        assertEquals("Cobblify Chat", m.name);
        assertEquals("chat", m.category().id);
        List<SheetSchema.Module> mods = m.category().modules;
        assertEquals("the last Chat module", mods.size() - 1, mods.indexOf(m));
        assertEquals(2, m.rows.size());
        assertEquals("chatParty", m.rows.get(0).id);
        assertEquals("Party Chat", m.rows.get(0).name);
        assertEquals("chatGlobal", m.rows.get(1).id);
        assertEquals("Global Chat", m.rows.get(1).name);
        for (SheetSchema.Row r : m.rows) assertEquals(r.id, SheetSchema.Kind.TOGGLE, r.kind);
        assertEquals("cobblifyChat", SheetSearch.search("global chat", full()).get(0).module.id);
        assertTrue(modules(full(), "chat").contains("cobblifyChat"));
    }

    /** The module toggles a page draws, in order. */
    private static List<String> modules(SheetValues values, String category) {
        SheetState state = new SheetState();
        state.category = category;
        Frame f = new SheetLayout(new SheetFixtures.Metrics(), values, state).layout(447f, "v0");
        List<String> ids = new ArrayList<String>();
        for (Node n : f.body) if (n.type == T.MODULE_TOGGLE) ids.add(n.id);
        return ids;
    }
}

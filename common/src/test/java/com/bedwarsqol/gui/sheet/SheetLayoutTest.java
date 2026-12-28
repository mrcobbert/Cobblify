package com.bedwarsqol.gui.sheet;

import static com.bedwarsqol.gui.sheet.SheetFixtures.find;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.bedwarsqol.gui.sheet.SheetLayout.Frame;
import com.bedwarsqol.gui.sheet.SheetLayout.Node;
import com.bedwarsqol.gui.sheet.SheetLayout.T;
import org.junit.Test;

/**
 * Geometry from the prototype's CSS, in sheet units at a 447 su tall sheet (894 px at GUI scale 2). The numbers are
 * the reference renders' pixel positions halved.
 */
public class SheetLayoutTest {

    private final SheetFixtures.Values values = new SheetFixtures.Values();
    private final SheetState state = new SheetState();

    private Frame layout() {
        return new SheetLayout(new SheetFixtures.Metrics(), values, state).layout(447f, "v0.17.0");
    }

    @Test
    public void nameIsTheWordmarkWithTheVersionBesideItsCapitals() {
        Frame f = layout();
        Node b = find(f, T.BRAND, null), v = find(f, T.VERSION, null);
        assertEquals(11f, b.x, 0f);
        assertEquals(63f, b.w, 0f);
        assertEquals(12f, b.y, 0f);
        assertEquals(10f, b.h, 0f);
        assertEquals(77f, v.x, 0f);
        // Inter's capitals start 1.5 su into the version's line box: 1 su above the name's
        assertEquals(b.y - 1f, v.lineTop + 1.5f, 0f);

        // with Minecraft's font the name and the version stay exactly as they are
        Frame mc = new SheetLayout(new SheetFixtures.MinecraftMetrics(2f), values, state).layout(447f, "v0.17.0");
        Node mb = find(mc, T.BRAND, null), mv = find(mc, T.VERSION, null);
        assertEquals(b.y, mb.y, 0f);
        assertEquals(b.w, mb.w, 0f);
        assertEquals(v.x, mv.x, 0f);
        assertEquals(v.w, mv.w, 0f);
        assertEquals(v.lineTop, mv.lineTop, 0f);
    }

    @Test
    public void bandsAndFooter() {
        Frame f = layout();
        // 4 su of top padding over the prototype's 26 su header
        assertEquals(57f, f.bodyTop, 0f);
        // Edit HUD sits in a line box with the inherited 14 px strut: the footer is 38.9 su, not 36
        assertEquals(447f - 38.9f, f.footerTop, 1e-4f);
        Node hero = find(f, T.HERO, null);
        assertEquals(f.footerTop + 10.9f, hero.y, 1e-4f);
        assertEquals(20f, hero.h, 0f);
        assertEquals(f.footerTop - 57f, f.bodyHeight, 1e-4f);
        Node close = find(f, T.CLOSE, null);
        assertEquals(224f, close.x, 0f);
        assertEquals(9.5f, close.y, 0f);
    }

    @Test
    public void footerWithoutResetPositionsIsEditHudAlone() {
        values.missing.add("resetPositions");
        Frame f = layout();
        Node hero = find(f, T.HERO, null);
        assertEquals(11f, hero.x, 0f);
        assertEquals(SheetLayout.WIDTH - 21f, hero.w, 0f);
        assertEquals("Edit HUD", hero.text);
        assertNull(find(f, T.RESET_POSITIONS, null));
    }

    @Test
    public void resetPositionsSitsRightOfEditHud() {
        values.missing.add("resetPositions");
        Frame plain = layout();
        Node before = find(plain, T.HERO, null);
        values.missing.remove("resetPositions");
        Frame f = layout();
        Node hero = find(f, T.HERO, null), reset = find(f, T.RESET_POSITIONS, null);
        assertNotNull(reset);
        assertEquals("Reset Positions", reset.text);
        assertEquals("resetPositions", reset.id);
        assertEquals(hero.y, reset.y, 0f);
        assertEquals(hero.h, reset.h, 0f);
        assertEquals(before.y, hero.y, 0f);
        assertEquals("Edit HUD keeps its left edge", 11f, hero.x, 0f);
        assertEquals("a 4 su gap", hero.x + hero.w + 4f, reset.x, 1e-4f);
        assertEquals("it ends where Edit HUD ended", before.x + before.w, reset.x + reset.w, 1e-4f);
        assertEquals("it hugs its label", new SheetFixtures.Metrics().width("Reset Positions", SheetFont.HERO) + 24f,
                reset.w, 1e-4f);
        assertTrue(reset.interactive());
        assertEquals(f.footerTop, plain.footerTop, 0f);
    }

    @Test
    public void categoriesShareTheBandWidth() {
        Frame f = layout();
        float left = Float.MAX_VALUE, right = 0f, sum = 0f;
        int n = 0;
        for (Node c : f.chrome) {
            if (c.type != T.CATEGORY) continue;
            left = Math.min(left, c.x);
            right = Math.max(right, c.x + c.w);
            sum += c.w;
            n++;
            assertEquals("hud".equals(c.id), c.on);
        }
        assertEquals(6, n);
        assertEquals(11f, left, 1e-4f);
        assertEquals(234f, right, 1e-3f);
        assertEquals(223f - 10f, sum, 1e-3f);
    }

    @Test
    public void closedModulesStackEvery39Units() {
        Frame f = layout();
        assertEquals(12f, find(f, T.MODULE_TOGGLE, "potion").y, 0f);
        assertEquals(12f + 39f, find(f, T.MODULE_TOGGLE, "armor").y, 0f);
        assertEquals(12f + 8 * 39f, find(f, T.MODULE_TOGGLE, "mapInfo").y, 0f);
        assertEquals(12f + 10 * 39f, find(f, T.MODULE_TOGGLE, "session").y, 0f);
        Node tg = find(f, T.MODULE_TOGGLE, "potion");
        assertEquals(207f, tg.x, 0f); // a <button>: no margin
        assertEquals(28f, tg.w, 0f);
    }

    @Test
    public void openModuleGetsAWell() {
        values.setOn("potion", true);
        state.open.add("potion");
        Frame f = layout();
        Node well = find(f, T.WELL, null);
        assertNotNull(well);
        // the text column sits right of the chevron
        assertEquals(19f, well.x, 0f);
        assertEquals(37f, well.y, 0f);
        assertEquals(216f, well.w, 0f);
        assertEquals("Background and In Game Only", 48f, well.h, 0f);
        assertTrue(find(f, T.TOGGLE, "potionBg").y < find(f, T.TOGGLE, "potionInGame").y);
        Node tg = find(f, T.TOGGLE, "potionInGame");
        assertTrue(tg.small);
        assertEquals(203f, tg.x, 0f);
        assertEquals(94f, find(f, T.DIVIDER, null).y, 0f);
    }

    @Test
    public void dependentRowsAreDisabledWithTheirReason() {
        values.setOn("session", true);
        state.category = "hud";
        state.open.add("session");
        Frame f = layout();
        Node key = find(f, T.KEY, "sessionKey");
        assertTrue(key.disabled);
        assertEquals("None", key.text);
        Node reason = find(f, T.ROW_DESC, "sessionKey");
        assertEquals("Turn on Hold Key to Show", reason.text);
        assertFalse(find(f, T.BUTTON, "sessionReset").disabled);
        assertNull("sub-setting descriptions are hidden", find(f, T.ROW_DESC, "sessionHold"));
    }

    @Test
    public void rowsOfAModuleThatIsOffAreDisabledWithoutNotice() {
        state.category = "combat";
        state.open.add("tnt");
        Frame f = layout();
        for (Node n : f.body) if (n.type == T.OPTION) assertTrue(n.disabled);
        assertNull(find(f, T.ROW_DESC, "tntRadius"));
        Node chosen = null;
        for (Node n : f.body) if (n.type == T.OPTION && n.chosen) chosen = n;
        assertEquals("10", chosen.text);
    }

    @Test
    public void optionRowsShareBordersAndSlidersFillTheWell() {
        values.setOn("blockOverlay", true);
        state.category = "visuals";
        state.open.add("blockOverlay");
        Frame f = layout();
        Node first = null, last = null;
        for (Node n : f.body) {
            if (n.type != T.OPTION || !"boStyle".equals(n.id)) continue;
            if (first == null) first = n;
            last = n;
        }
        assertEquals(28f, first.x, 0f);
        assertEquals(226f, last.x + last.w, 1e-4f);
        assertEquals((198f + 2f) / 3f, first.w, 1e-4f);
        // the overlay has its own colour: a square chip as tall as the well's toggles, on their right edge
        Node chip = find(f, T.CHIP, "boColor"), see = find(f, T.TOGGLE, "boSee");
        assertEquals(12f, chip.w, 0f);
        assertEquals(12f, chip.h, 0f);
        assertEquals(see.x + see.w, chip.x + chip.w, 0f);
        assertEquals(0xFFC0DCFF, chip.color);
        // Opacity is a slider, and In Game Only opens the well
        assertNotNull(find(f, T.SLIDER, "boOpacity"));
        assertTrue(find(f, T.TOGGLE, "boInGame").y < see.y);
        assertNull("closed until its chip is pressed", find(f, T.SV, "boColor"));
    }

    @Test
    public void ignoreBlankLinesComesBeforeTimeBasedStacking() {
        state.category = "chat";
        state.open.add("chatStack");
        Frame f = layout();
        assertTrue(find(f, T.LABEL, "stackBlanks").y < find(f, T.LABEL, "stackTime").y);
        assertTrue(find(f, T.LABEL, "stackTime").y < find(f, T.LABEL, "stackWindow").y);
    }

    /** At one device px per su, where Minecraft's secondary text is as big as its body text. */
    private Frame minecraftLayout() {
        return new SheetLayout(new SheetFixtures.MinecraftMetrics(1f), values, state).layout(447f, "v0.17.0");
    }

    /**
     * Descriptions longer than the fixture's column: its glyphs are half an em wide, wider than Inter's, and these
     * never were under this check. Their real width is not measured here.
     */
    private static final java.util.Set<String> LONGER_THAN_THE_FIXTURE_COLUMN =
            new java.util.HashSet<String>(java.util.Arrays.asList("dynamicFov", "toggleSprint", "fullbright"));

    @Test
    public void inTheModernFontEveryDescriptionStaysOneLine() {
        for (SheetSchema.Category c : SheetSchema.CATS) {
            state.category = c.id;
            for (SheetSchema.Module m : c.modules) state.open.add(m.id);
            Frame f = layout();
            for (SheetSchema.Module m : c.modules) {
                if (!values.has(m.id) || LONGER_THAN_THE_FIXTURE_COLUMN.contains(m.id)) continue;
                int lines = 0;
                for (Node n : f.body) if (n.type == T.DESC && n.text.equals(m.desc)) lines++;
                assertEquals(m.name, 1, lines);
            }
        }
    }

    @Test
    public void inMinecraftsFontALongDescriptionWrapsInTwoBalancedLinesAndTheRowGrows() {
        // the fixture's 6 su characters are wider than the real font's, so this one wraps there
        state.category = "chat";
        Frame one = layout();
        Frame f = minecraftLayout();
        Node first = null, second = null;
        for (int i = 0; i < f.body.size(); i++) {
            Node n = f.body.get(i);
            if (n.type == T.DESC && n.text.startsWith("Collapse")) {
                first = n;
                second = f.body.get(i + 1);
            }
        }
        assertEquals("Collapse repeats", first.text);
        assertEquals("into one (xN) line", second.text);
        assertEquals(T.DESC, second.type);
        assertEquals(first.lineTop + 10f, second.lineTop, 0f);
        Node target = find(f, T.OPEN, "chatStack");
        assertTrue(second.x + second.w <= target.x + target.w);
        // the row grows a line, and is still one open target
        assertEquals(find(one, T.OPEN, "chatStack").h + 10f, target.h, 0f);
    }

    @Test
    public void minecraftsNameAndDescriptionKeepTheModernSpacing() {
        Frame modern = layout();
        Frame mc = new SheetLayout(new SheetFixtures.MinecraftMetrics(2f), values, state).layout(447f, "v0.17.0");
        for (Frame f : new Frame[]{modern, mc}) {
            Node name = null, desc = null;
            for (Node n : f.body) if (n.type == T.NAME && "Armor".equals(n.text)) name = n;
            for (Node n : f.body) if (n.type == T.DESC && "Equipped armor type".equals(n.text)) desc = n;
            assertEquals(name.lineTop + 14f, desc.lineTop, 0f);
            assertEquals(12f, name.lineHeight, 0f);
            assertEquals(10f, desc.lineHeight, 0f);
            assertEquals("the chevron lines up with the name", name.lineTop, find(f, T.OPEN, "armor").lineTop, 0f);
        }
    }

    @Test
    public void inMinecraftsFontAHintWrapsShortOfItsControl() {
        values.setOn("session", true);
        values.setOn("sessionHold", true);
        state.open.add("session");
        state.capture = "sessionKey";
        Frame f = minecraftLayout();
        Node key = find(f, T.KEY, "sessionKey");
        int lines = 0;
        for (Node n : f.body) {
            if (n.type != T.ROW_DESC || !"sessionKey".equals(n.id)) continue;
            lines++;
            assertTrue(n.text, n.x + n.w <= key.x - 4f);
        }
        assertEquals(2, lines);
    }

    /** Feedback's five visuals are the most words in one row: each fits its key in both fonts at every GUI Size. */
    @Test
    public void everyFeedbackChoiceFitsItsKey() {
        values.setOn("feedback", true);
        state.category = "combat";
        state.open.add("feedback");
        for (boolean mc : new boolean[]{false, true}) {
            TextMetrics tm = mc ? new SheetFixtures.MinecraftMetrics(2f) : new SheetFixtures.Metrics();
            int seen = 0;
            for (Node n : (mc ? minecraftLayout() : layout()).body) {
                if (n.type != T.OPTION || !n.id.startsWith("fbWTap")) continue;
                seen++;
                assertTrue(n.text + " needs " + tm.width(n.text, n.font) + " of " + n.w,
                        tm.width(n.text, n.font) + 4f <= n.w);
            }
            assertEquals(4 + 5, seen);
        }
    }

    /** Games Kept's box holds "Unlimited" at every stop, so it does not change size under a drag; others stay 36. */
    @Test
    public void aSliderWithAWordForItsLastStopKeepsOneWidth() {
        values.setOn("rewind", true);
        state.category = "hypixel";
        state.open.add("rewind");
        values.setNumber("rewindGamesKept", 50);
        for (boolean mc : new boolean[]{false, true}) {
            Node number = find(mc ? minecraftLayout() : layout(), T.VALUE, "rewindGamesKept");
            assertEquals("50", number.text);
            values.setNumber("rewindGamesKept", 110);
            Node word = find(mc ? minecraftLayout() : layout(), T.VALUE, "rewindGamesKept");
            assertEquals("Unlimited", word.text);
            assertEquals(number.w, word.w, 0f);
            assertEquals(number.x, word.x, 0f);
            TextMetrics tm = mc ? new SheetFixtures.MinecraftMetrics(2f) : new SheetFixtures.Metrics();
            assertTrue("the word fits with its padding", tm.width("Unlimited", SheetFont.FIELD) + 10f <= word.w);
            values.setNumber("rewindGamesKept", 50);
        }
        values.setOn("motionBlur", true);
        state.open.add("motionBlur");
        state.category = SheetSchema.module("motionBlur").category().id;
        assertEquals(36f, find(layout(), T.VALUE, "mbStrength").w, 0f);
    }

    @Test
    public void minecraftsFontNeverDrawsASheetUnitUnderADevicePixel() {
        assertEquals(1.4f, SheetLayout.unit(2, 0, false), 1e-6f);
        assertEquals(1.4f, SheetLayout.unit(2, 0, true), 1e-6f);
        assertEquals(0.7f, SheetLayout.unit(1, 0, false), 1e-6f);
        assertEquals(1f, SheetLayout.unit(1, 0, true), 0f);
    }

    @Test
    public void anOpenPickerUnfoldsUnderItsRow() {
        state.category = "settings";
        Frame closed = layout();
        Node chip = find(closed, T.CHIP, "accent");
        assertEquals("a square as tall as a toggle", 14f, chip.w, 0f);
        assertEquals(14f, chip.h, 0f);
        assertEquals(SheetLayout.WIDTH - 9f, chip.x + chip.w, 0f);
        assertFalse(chip.chosen);
        assertNull(find(closed, T.SV, "accent"));
        state.picker = "accent";
        Frame f = layout();
        Node sv = find(f, T.SV, "accent"), hue = find(f, T.HUE, "accent"), hex = find(f, T.HEX, "accent");
        assertTrue(find(f, T.CHIP, "accent").chosen);
        // the square spans the row inside its 1 su rim; the hue bar and the hex field share the line under it
        assertEquals(19f + 1f, sv.x, 0f);
        assertEquals(SheetLayout.WIDTH - 9f - 1f, sv.x + sv.w, 0f);
        assertTrue(sv.y > find(f, T.LABEL, "accent").y);
        assertTrue(hue.y > sv.y + sv.h);
        assertEquals(hue.y + 1f, hex.y, 0f);
        assertEquals(SheetLayout.WIDTH - 9f - 1f, hex.x + hex.w, 0f);
        assertTrue("the knob's overhang stays clear of the field's rim", hue.x + hue.w + 4f <= hex.x - 1f);
        assertEquals("#F0770F", hex.text);
        assertTrue("the rows grow by the picker", f.contentHeight > closed.contentHeight + sv.h);
    }

    @Test
    public void aSwitchedOffModuleShowsNoPicker() {
        state.category = "visuals";
        state.open.add("blockOverlay");
        state.picker = "boColor";
        Frame f = layout();
        assertTrue(find(f, T.CHIP, "boColor").disabled);
        assertNull(find(f, T.SV, "boColor"));
        values.setOn("blockOverlay", true);
        assertNotNull(find(layout(), T.SV, "boColor"));
    }

    @Test
    public void settingsPageIsOneSectionWithoutHeaders() {
        state.category = "settings";
        Frame f = layout();
        int rows = 0;
        for (Node n : f.body) if (n.type == T.LABEL) rows++;
        assertEquals(4, rows); // HUD Size, GUI Size, Font, Accent
        assertNull(find(f, T.LABEL, "display"));
        assertTrue("Font sits under GUI Size", find(f, T.LABEL, "font").y > find(f, T.LABEL, "guiSize").y);
        assertTrue(find(f, T.LABEL, "font").y < find(f, T.LABEL, "accent").y);
        assertNull("no section header", find(f, T.NAME, null));
        assertNull("no divider", find(f, T.DIVIDER, null));
        assertEquals("level with a module name", 7f, find(f, T.LABEL, "hudSize").lineTop, 0f);
    }

    @Test
    public void settingsPageLeavesOutRowsTheValuesDoNotHave() {
        values.missing.add("font");
        state.category = "settings";
        Frame f = layout();
        assertNull(find(f, T.LABEL, "font"));
        assertNull(find(f, T.OPTION, "font"));
        java.util.List<String> labels = new java.util.ArrayList<String>();
        for (Node n : f.body) if (n.type == T.LABEL) labels.add(n.id);
        assertEquals(java.util.Arrays.asList("hudSize", "guiSize", "accent"), labels);
        assertEquals("level with a module name", 7f, find(f, T.LABEL, "hudSize").lineTop, 0f);
    }

    @Test
    public void searchFieldEndsAtTheCloseButtonAndStartsAboveHypixel() {
        Frame f = layout();
        Node search = find(f, T.SEARCH, null);
        Node hypixel = null;
        for (Node c : f.chrome) if (c.type == T.CATEGORY && "hypixel".equals(c.id)) hypixel = c;
        assertEquals(hypixel.x, search.x, 1e-4f);
        assertEquals(216f, search.x + search.w, 1e-4f);
    }

    @Test
    public void searchShowsPathsMatchedRowsAndShowAll() {
        state.query = "sound";
        Frame f = layout();
        assertEquals("6 matches for \"sound\"", f.body.get(0).text);
        assertNotNull(find(f, T.OPTION, "fbWTapSound"));
        assertNotNull(find(f, T.TOGGLE, "notifyMention"));
        assertNotNull(find(f, T.TOGGLE, "notifyInc"));
        assertNotNull(find(f, T.TOGGLE, "notifyBed"));
        assertNotNull(find(f, T.TOGGLE, "notifyBg"));
        assertNotNull(find(f, T.TOGGLE, "tagSound"));
        assertNull(find(f, T.TOGGLE, "tagUrchin"));
        Node more = find(f, T.MORE, "tagUtils");
        assertEquals("Show all 5 settings in Tag Utils", more.text);
        for (Node c : f.chrome) if (c.type == T.CATEGORY) assertFalse(c.on);
        state.showAll.add("tagUtils");
        assertNotNull(find(layout(), T.TOGGLE, "tagUrchin"));
    }

    @Test
    public void hitTestUsesTheDrawnScroll() {
        Frame f = layout();
        Node n = SheetLayout.hit(f, 220f, 53f + 12f + 7f, 0f);
        assertEquals(T.MODULE_TOGGLE, n.type);
        assertEquals("potion", n.id);
        n = SheetLayout.hit(f, 220f, 53f + 12f + 7f, 39f);
        assertEquals("armor", n.id);
        assertEquals(T.OPEN, SheetLayout.hit(f, 100f, 53f + 20f, 0f).type);
        state.category = "combat";
        Frame combat = layout();
        assertNull("a leaf module's header is not an open target", SheetLayout.hit(combat, 100f, 53f + 2 * 39f + 20f, 0f));
    }
}

package com.bedwarsqol.stats;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;

/**
 * TASK A5: the Duels mode being played. Every mode the hypixel.net page lists has a JSON key, a label and a
 * mapping from the location packet's {@code mode} string; {@code DUELS_UHC_DUEL} and {@code DUELS_CLASSIC_DUEL}
 * (seen in the probe log) read UHC and Classic; an unknown or missing string falls back to overall.
 */
public class DuelsModeTest {

    @Test
    public void theEighteenPageModesInPageOrderWithKeysLabelsAndHalvedFlags() {
        List<String> rows = new ArrayList<String>();
        for (DuelsMode m : DuelsMode.pageModes()) {
            rows.add(m.name() + " " + m.jsonKey() + " " + m.label() + " " + m.halvedTitles());
        }
        assertEquals(Arrays.asList(
                "UHC uhc UHC false",
                "SKYWARS skywars SkyWars false",
                "SUMO sumo Sumo false",
                "MEGA_WALLS megaWalls Mega Walls true",
                "BLITZ blitz Blitz false",
                "BOW bow Bow false",
                "BRIDGE bridge Bridge true",
                "OP op OP false",
                "CLASSIC classic Classic false",
                "NODEBUFF noDebuff NoDebuff true",
                "COMBO combo Combo false",
                "TNT_GAMES tntGames TNT Games false",
                "PARKOUR parkour Parkour true",
                "ARENA arena Arena false",
                "BOXING boxing Boxing true",
                "BED_WARS bedwars Bed Wars false",
                "SPLEEF spleef Spleef false",
                "QUAKECRAFT quakecraft Quakecraft false"), rows);
        assertEquals(19, DuelsMode.values().length);
        assertFalse(DuelsMode.pageModes().contains(DuelsMode.OVERALL));
        assertEquals("Overall", DuelsMode.OVERALL.label());
        assertFalse(DuelsMode.OVERALL.halvedTitles());
    }

    private static final Object[][] LOCATION = {
            // observed live (probe log)
            {"DUELS_UHC_DUEL", DuelsMode.UHC},
            {"DUELS_CLASSIC_DUEL", DuelsMode.CLASSIC},
            // team queues and variants take their family
            {"DUELS_UHC_DOUBLES", DuelsMode.UHC},
            {"DUELS_UHC_FOUR", DuelsMode.UHC},
            {"DUELS_UHC_MEETUP", DuelsMode.UHC},
            {"DUELS_BRIDGE_DUEL", DuelsMode.BRIDGE},
            {"DUELS_BRIDGE_3V3V3V3", DuelsMode.BRIDGE},
            {"DUELS_CAPTURE_THREES", DuelsMode.BRIDGE},
            {"DUELS_SW_DUEL", DuelsMode.SKYWARS},
            {"DUELS_SW_DOUBLES", DuelsMode.SKYWARS},
            {"DUELS_SKYWARS_DUEL", DuelsMode.SKYWARS},
            {"DUELS_SUMO_DUEL", DuelsMode.SUMO},
            {"DUELS_MW_DUEL", DuelsMode.MEGA_WALLS},
            {"DUELS_MW_DOUBLES", DuelsMode.MEGA_WALLS},
            {"DUELS_MEGA_WALLS_DUEL", DuelsMode.MEGA_WALLS},
            {"DUELS_BLITZ_DUEL", DuelsMode.BLITZ},
            {"DUELS_BOW_DUEL", DuelsMode.BOW},
            {"DUELS_OP_DUEL", DuelsMode.OP},
            {"DUELS_OP_DOUBLES", DuelsMode.OP},
            {"DUELS_POTION_DUEL", DuelsMode.NODEBUFF},
            {"DUELS_NODEBUFF_DUEL", DuelsMode.NODEBUFF},
            {"DUELS_NO_DEBUFF_DUEL", DuelsMode.NODEBUFF},
            {"DUELS_COMBO_DUEL", DuelsMode.COMBO},
            {"DUELS_TNT_DUEL", DuelsMode.TNT_GAMES},
            {"DUELS_PARKOUR_EIGHT", DuelsMode.PARKOUR},
            {"DUELS_DUEL_ARENA", DuelsMode.ARENA},
            {"DUELS_BOXING_DUEL", DuelsMode.BOXING},
            {"DUELS_BEDWARS_TWO_ONE_DUELS", DuelsMode.BED_WARS},
            {"DUELS_SPLEEF_DUEL", DuelsMode.SPLEEF},
            {"DUELS_BOWSPLEEF_DUEL", DuelsMode.SPLEEF},
            {"DUELS_QUAKE_DUEL", DuelsMode.QUAKECRAFT},
            // a bare family name, no DUELS_ prefix, any case
            {"UHC", DuelsMode.UHC},
            {"BRIDGE_DUEL", DuelsMode.BRIDGE},
            {"duels_uhc_duel", DuelsMode.UHC},
            {"Duels_Classic_Duel", DuelsMode.CLASSIC},
            // unknown, missing, or a prefix not on a token boundary
            {"DUELS_SOMETHING_NEW", DuelsMode.OVERALL},
            {"DUELS_", DuelsMode.OVERALL},
            {"DUELS_UHCX_DUEL", DuelsMode.OVERALL},
            {"DUELS_OPS_DUEL", DuelsMode.OVERALL},
            {"DUELS_BOWLING_DUEL", DuelsMode.OVERALL},
            {"", DuelsMode.OVERALL},
            {null, DuelsMode.OVERALL},
    };

    @Test
    public void locationModeMapsToItsFamily() {
        for (Object[] row : LOCATION) {
            assertSame(String.valueOf(row[0]), row[1], DuelsMode.fromLocationMode((String) row[0]));
        }
    }

    @Test
    public void everyPageModeHasALocationMapping() {
        for (DuelsMode m : DuelsMode.pageModes()) {
            boolean found = false;
            for (Object[] row : LOCATION) {
                if (row[1] == m) found = true;
            }
            assertEquals(m.name() + " has a location string in the table", true, found);
        }
    }

    private static final Object[][] SIDEBAR = {
            {"UHC Duel", DuelsMode.UHC},
            {"Classic Duel", DuelsMode.CLASSIC},
            {"Bridge Doubles", DuelsMode.BRIDGE},
            {"Bridge 3v3v3v3", DuelsMode.BRIDGE},
            {"UHC Doubles", DuelsMode.UHC},
            {"uhc duel", DuelsMode.UHC},
            {"SkyWars Duel", DuelsMode.SKYWARS},
            {"Sky Wars Doubles", DuelsMode.SKYWARS},
            {"Sumo Duel", DuelsMode.SUMO},
            {"Mega Walls Duel", DuelsMode.MEGA_WALLS},
            {"Blitz Duel", DuelsMode.BLITZ},
            {"Bow Duel", DuelsMode.BOW},
            {"OP Duel", DuelsMode.OP},
            {"NoDebuff Duel", DuelsMode.NODEBUFF},
            {"No Debuff Duel", DuelsMode.NODEBUFF},
            {"Combo Duel", DuelsMode.COMBO},
            {"TNT Games Duel", DuelsMode.TNT_GAMES},
            {"Parkour", DuelsMode.PARKOUR},
            {"Duel Arena", DuelsMode.ARENA},
            {"Arena", DuelsMode.ARENA},
            {"Boxing Duel", DuelsMode.BOXING},
            {"Bed Wars Duel", DuelsMode.BED_WARS},
            {"Bedwars Duel", DuelsMode.BED_WARS},
            {"Spleef Duel", DuelsMode.SPLEEF},
            {"Bow Spleef Duel", DuelsMode.SPLEEF},
            {"Quakecraft Duel", DuelsMode.QUAKECRAFT},
            {"  UHC   Duel ", DuelsMode.UHC},
            {"Mystery Duel", DuelsMode.OVERALL},
            {"Bowling Duel", DuelsMode.OVERALL},
            {"OPS Duel", DuelsMode.OVERALL},
            {"Overall", DuelsMode.OVERALL},
            {"", DuelsMode.OVERALL},
            {null, DuelsMode.OVERALL},
    };

    @Test
    public void sidebarLabelMapsByItsFirstWords() {
        for (Object[] row : SIDEBAR) {
            assertSame(String.valueOf(row[0]), row[1], DuelsMode.fromSidebarLabel((String) row[0]));
        }
    }

    @Test
    public void everyPageModeLabelReadsBackFromTheSidebar() {
        for (DuelsMode m : DuelsMode.pageModes()) {
            assertSame(m.label(), m, DuelsMode.fromSidebarLabel(m.label()));
            assertSame(m.label() + " Duel", m, DuelsMode.fromSidebarLabel(m.label() + " Duel"));
        }
    }
}

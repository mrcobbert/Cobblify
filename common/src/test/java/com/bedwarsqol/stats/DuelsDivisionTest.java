package com.bedwarsqol.stats;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * TASK A4: the Duels division (title) from a mode's wins. Per-mode thresholds Rookie 50, Iron 100, Gold 250,
 * Diamond 500, Master 1000, Legend 2000, Grandmaster 5000, Godlike 10000, Celestial 25000, Divine 50000,
 * Ascended 100000; steps between tiers 10, 30, 50, 100, 200, 600, 1000, 3000, 5000, 10000, 10000; five tiers
 * each, Ascended fifty. Overall doubles thresholds and steps; Bridge, Mega Walls, Parkour, Boxing and NoDebuff
 * halve them. Below the first threshold there is no division.
 */
public class DuelsDivisionTest {

    /** {wins, mode, expected coloured title or null}. */
    private static final Object[][] TABLE = {
            // the first threshold and the step inside a title
            {49, DuelsMode.UHC, null},
            {50, DuelsMode.UHC, "§7Rookie"},
            {59, DuelsMode.UHC, "§7Rookie"},
            {60, DuelsMode.UHC, "§7Rookie II"},
            {90, DuelsMode.UHC, "§7Rookie V"},
            {99, DuelsMode.UHC, "§7Rookie V"},
            {0, DuelsMode.UHC, null},
            {-5, DuelsMode.UHC, null},
            // every title's first tier, its colour, and its fifth tier just before the next title
            {100, DuelsMode.UHC, "§fIron"},
            {220, DuelsMode.UHC, "§fIron V"},
            {249, DuelsMode.UHC, "§fIron V"},
            {250, DuelsMode.UHC, "§6Gold"},
            {499, DuelsMode.UHC, "§6Gold V"},
            {500, DuelsMode.UHC, "§3Diamond"},
            {999, DuelsMode.UHC, "§3Diamond V"},
            {1000, DuelsMode.UHC, "§2Master"},
            {1999, DuelsMode.UHC, "§2Master V"},
            {2000, DuelsMode.UHC, "§4§lLegend"},
            {2616, DuelsMode.UHC, "§4§lLegend II"},
            {3200, DuelsMode.UHC, "§4§lLegend III"},
            {4999, DuelsMode.UHC, "§4§lLegend V"},
            {5000, DuelsMode.UHC, "§e§lGrandmaster"},
            {9999, DuelsMode.UHC, "§e§lGrandmaster V"},
            {10000, DuelsMode.UHC, "§5§lGodlike"},
            {22000, DuelsMode.UHC, "§5§lGodlike V"},
            {24999, DuelsMode.UHC, "§5§lGodlike V"},
            {25000, DuelsMode.UHC, "§b§lCelestial"},
            {49999, DuelsMode.UHC, "§b§lCelestial V"},
            {50000, DuelsMode.UHC, "§d§lDivine"},
            {99999, DuelsMode.UHC, "§d§lDivine V"},
            // Ascended runs to fifty tiers, then stays at L
            {100000, DuelsMode.UHC, "§c§lAscended"},
            {130000, DuelsMode.UHC, "§c§lAscended IV"},
            {100000 + 48 * 10000, DuelsMode.UHC, "§c§lAscended XLIX"},
            {100000 + 49 * 10000, DuelsMode.UHC, "§c§lAscended L"},
            {100000 + 49 * 10000 + 9999, DuelsMode.UHC, "§c§lAscended L"},
            {2000000, DuelsMode.UHC, "§c§lAscended L"},
            // overall: thresholds and steps doubled (Legend 4000, step 1200)
            {99, DuelsMode.OVERALL, null},
            {100, DuelsMode.OVERALL, "§7Rookie"},
            {119, DuelsMode.OVERALL, "§7Rookie"},
            {120, DuelsMode.OVERALL, "§7Rookie II"},
            {4000, DuelsMode.OVERALL, "§4§lLegend"},
            {4844, DuelsMode.OVERALL, "§4§lLegend"},
            {5199, DuelsMode.OVERALL, "§4§lLegend"},
            {5200, DuelsMode.OVERALL, "§4§lLegend II"},
            {200000, DuelsMode.OVERALL, "§c§lAscended"},
            {200000 + 49 * 20000, DuelsMode.OVERALL, "§c§lAscended L"},
            // halved modes (Rookie 25 step 5, Master 500 step 100, Legend 1000)
            {24, DuelsMode.BRIDGE, null},
            {25, DuelsMode.BRIDGE, "§7Rookie"},
            {30, DuelsMode.BRIDGE, "§7Rookie II"},
            {999, DuelsMode.BRIDGE, "§2Master V"},
            {1000, DuelsMode.BRIDGE, "§4§lLegend"},
            {25, DuelsMode.MEGA_WALLS, "§7Rookie"},
            {25, DuelsMode.PARKOUR, "§7Rookie"},
            {25, DuelsMode.BOXING, "§7Rookie"},
            {25, DuelsMode.NODEBUFF, "§7Rookie"},
            {50000, DuelsMode.BRIDGE, "§c§lAscended"},
            // every other mode keeps the per-mode table
            {25, DuelsMode.SKYWARS, null},
            {25, DuelsMode.CLASSIC, null},
            {50, DuelsMode.SUMO, "§7Rookie"},
            {1000, DuelsMode.BOW, "§2Master"},
    };

    @Test
    public void divisionFollowsTheTitleTable() {
        for (Object[] row : TABLE) {
            int wins = (Integer) row[0];
            DuelsMode mode = (DuelsMode) row[1];
            String expected = (String) row[2];
            DuelsDivision d = DuelsDivision.of(wins, mode);
            assertEquals(wins + " " + mode, expected, d == null ? null : d.coloured());
        }
    }

    @Test
    public void titleIsTheNameAndNumeralWithoutColour() {
        assertEquals("Legend II", DuelsDivision.of(2616, DuelsMode.UHC).title());
        assertEquals("Legend", DuelsDivision.of(2000, DuelsMode.UHC).title());
        assertEquals("§4§l", DuelsDivision.of(2000, DuelsMode.UHC).color());
        assertEquals("Ascended L", DuelsDivision.of(1000000, DuelsMode.UHC).title());
    }

    @Test
    public void nullModeReadsAsOverall() {
        assertNull(DuelsDivision.of(99, null));
        assertEquals("§7Rookie", DuelsDivision.of(100, null).coloured());
    }

    @Test
    public void halvedModesAreExactlyTheFive() {
        int halved = 0;
        for (DuelsMode m : DuelsMode.values()) {
            DuelsDivision d = DuelsDivision.of(25, m);
            if (m.halvedTitles()) {
                halved++;
                assertEquals(m.name(), "§7Rookie", d == null ? null : d.coloured());
            } else {
                assertNull(m.name(), d);
            }
        }
        assertEquals(5, halved);
    }
}

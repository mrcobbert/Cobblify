package com.bedwarsqol.stats;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * TASK A7 and A13: the Duels text each surface draws, pinned line by line. An OK player shows division, the
 * played mode's wins and overall WLR on tab and nametag (overall wins and division when the mode is overall or
 * the player has no number for it); the hover and command cards add best winstreak and KDR. Nicked draws
 * {@code [Nicked]}, never played {@code [New]}, a failed lookup nothing. The chat hover loading line names the
 * game; Bed Wars keeps today's line.
 */
public class DuelsTextGoldenTest {

    static final String RANK = "§b[MVP§c+§b]";
    static final String HEADER = "§7§m----------§r §6§lDuels §r§7§m----------";
    static final String FOOTER = "§7§m------------------------------";

    /** RealName: UHC Legend II (2,616), Bridge Legend (halved, 1,000), Classic Iron, Sumo a winstreak only. */
    static DuelsStats okUhc() {
        Map<DuelsMode, DuelsStats.ModeStats> modes = new EnumMap<DuelsMode, DuelsStats.ModeStats>(DuelsMode.class);
        for (DuelsMode m : DuelsMode.pageModes()) modes.put(m, new DuelsStats.ModeStats(0, 0));
        modes.put(DuelsMode.UHC, new DuelsStats.ModeStats(2616, 31));
        modes.put(DuelsMode.CLASSIC, new DuelsStats.ModeStats(120, 0));
        modes.put(DuelsMode.SUMO, new DuelsStats.ModeStats(0, 5));
        modes.put(DuelsMode.BRIDGE, new DuelsStats.ModeStats(1000, 12));
        return DuelsStats.ok("RealName", RANK, "mvp_plus", 4844, 1200, 9000, 3000, modes);
    }

    /** NoModes: no per-mode numbers (the backend sent none), below every overall title, no rank. */
    static DuelsStats noModes() {
        return DuelsStats.ok("NoModes", "", "", 30, 0, 50, 0, null);
    }

    /** ZeroModes: per-mode numbers present but all zero, overall Rookie. */
    static DuelsStats zeroModes() {
        Map<DuelsMode, DuelsStats.ModeStats> modes = new EnumMap<DuelsMode, DuelsStats.ModeStats>(DuelsMode.class);
        for (DuelsMode m : DuelsMode.pageModes()) modes.put(m, new DuelsStats.ModeStats(0, 0));
        return DuelsStats.ok("ZeroModes", "§a[VIP]", "vip", 100, 300, 10, 40, modes);
    }

    private static StatText text(DuelsMode mode, boolean showRank) {
        return DuelsStatText.fixed(mode, showRank);
    }

    // ---- tab ----

    @Test
    public void tab() {
        assertEquals("§b[MVP§c+§b]§r §4§lLegend II§r §7UHC W: §f2,616 §7WLR: §f4.04",
                text(DuelsMode.UHC, true).tab(okUhc()));
        assertEquals("§4§lLegend II§r §7UHC W: §f2,616 §7WLR: §f4.04",
                text(DuelsMode.UHC, false).tab(okUhc()));
        assertEquals("§b[MVP§c+§b]§r §4§lLegend§r §7W: §f4,844 §7WLR: §f4.04",
                text(DuelsMode.OVERALL, true).tab(okUhc()));
        assertEquals("§fIron§r §7Classic W: §f120 §7WLR: §f4.04",
                text(DuelsMode.CLASSIC, false).tab(okUhc()));
        assertEquals("§4§lLegend§r §7Bridge W: §f1,000 §7WLR: §f4.04",
                text(DuelsMode.BRIDGE, false).tab(okUhc()));
        // a mode the player has a number for but no wins: no division
        assertEquals("§7SkyWars W: §f0 §7WLR: §f4.04", text(DuelsMode.SKYWARS, false).tab(okUhc()));
        // no per-mode numbers: overall, unlabelled; empty rank never drawn
        assertEquals("§7W: §f30 §7WLR: §f30.00", text(DuelsMode.UHC, true).tab(noModes()));
        assertEquals("§a[VIP]§r §7Rookie§r §7W: §f100 §7WLR: §f0.33", text(DuelsMode.OVERALL, true).tab(zeroModes()));
    }

    // ---- nametag ----

    @Test
    public void nametag() {
        assertEquals("§b[MVP§c+§b]§r §4§lLegend II§r §7UHC W §f2,616 §8| §7WLR §f4.04§r",
                text(DuelsMode.UHC, true).nametag(okUhc()));
        assertEquals("§4§lLegend II§r §7UHC W §f2,616 §8| §7WLR §f4.04§r",
                text(DuelsMode.UHC, false).nametag(okUhc()));
        assertEquals("§4§lLegend§r §7W §f4,844 §8| §7WLR §f4.04§r",
                text(DuelsMode.OVERALL, false).nametag(okUhc()));
        assertEquals("§7SkyWars W §f0 §8| §7WLR §f4.04§r", text(DuelsMode.SKYWARS, false).nametag(okUhc()));
        assertEquals("§7W §f30 §8| §7WLR §f30.00§r", text(DuelsMode.CLASSIC, true).nametag(noModes()));
    }

    // ---- hover ----

    @Test
    public void hoverCard() {
        assertEquals(Arrays.asList(
                "§6§lDuels §r§7(UHC§7) §r§4§lLegend II §r§b[MVP§c+§b]",
                "§7UHC Wins: §f2,616 §8| §7Best WS: §f31",
                "§7WLR: §f4.04 §8| §7W/L: §f4,844§7/§f1,200",
                "§7KDR: §f3.00 §8| §7Kills: §f9,000"),
                text(DuelsMode.UHC, true).hoverCard(okUhc()));
        assertEquals(Arrays.asList(
                "§6§lDuels §r§7(UHC§7) §r§4§lLegend II",
                "§7UHC Wins: §f2,616 §8| §7Best WS: §f31",
                "§7WLR: §f4.04 §8| §7W/L: §f4,844§7/§f1,200",
                "§7KDR: §f3.00 §8| §7Kills: §f9,000"),
                text(DuelsMode.UHC, false).hoverCard(okUhc()));
        // best winstreak 0: that part omitted
        assertEquals(Arrays.asList(
                "§6§lDuels §r§7(Classic§7) §r§fIron",
                "§7Classic Wins: §f120",
                "§7WLR: §f4.04 §8| §7W/L: §f4,844§7/§f1,200",
                "§7KDR: §f3.00 §8| §7Kills: §f9,000"),
                text(DuelsMode.CLASSIC, false).hoverCard(okUhc()));
        // no division in the mode: header has none
        assertEquals(Arrays.asList(
                "§6§lDuels §r§7(Sumo§7)",
                "§7Sumo Wins: §f0 §8| §7Best WS: §f5",
                "§7WLR: §f4.04 §8| §7W/L: §f4,844§7/§f1,200",
                "§7KDR: §f3.00 §8| §7Kills: §f9,000"),
                text(DuelsMode.SUMO, false).hoverCard(okUhc()));
        // lobby / unknown mode: the most-won mode instead
        assertEquals(Arrays.asList(
                "§6§lDuels §r§4§lLegend §r§b[MVP§c+§b]",
                "§7Top: UHC §f2,616 W §8| §7Best WS: §f31",
                "§7WLR: §f4.04 §8| §7W/L: §f4,844§7/§f1,200",
                "§7KDR: §f3.00 §8| §7Kills: §f9,000"),
                text(DuelsMode.OVERALL, true).hoverCard(okUhc()));
        // no mode has wins: no top line
        assertEquals(Arrays.asList(
                "§6§lDuels §r§7Rookie §r§a[VIP]",
                "§7WLR: §f0.33 §8| §7W/L: §f100§7/§f300",
                "§7KDR: §f0.25 §8| §7Kills: §f10"),
                text(DuelsMode.OVERALL, true).hoverCard(zeroModes()));
        // no per-mode numbers: overall card, no mode tag, no top line, empty rank not drawn
        assertEquals(Arrays.asList(
                "§6§lDuels",
                "§7WLR: §f30.00 §8| §7W/L: §f30§7/§f0",
                "§7KDR: §f50.00 §8| §7Kills: §f50"),
                text(DuelsMode.UHC, true).hoverCard(noModes()));
    }

    // ---- command card ----

    @Test
    public void commandCard() {
        assertEquals(Arrays.asList(
                HEADER,
                "§eRealName §b[MVP§c+§b]",
                "§6Overall §4§lLegend",
                "§7Wins: §f4,844 §8| §7Losses: §f1,200 §8| §7WLR: §f4.04",
                "§7Kills: §f9,000 §8| §7Deaths: §f3,000 §8| §7KDR: §f3.00",
                "§6Modes",
                "§7UHC §8| §4§lLegend II §8| §7Wins §f2,616 §8| §7Best WS §f31",
                "§7Sumo §8| §8- §8| §7Wins §f0 §8| §7Best WS §f5",
                "§7Bridge §8| §4§lLegend §8| §7Wins §f1,000 §8| §7Best WS §f12",
                "§7Classic §8| §fIron §8| §7Wins §f120 §8| §7Best WS §f0",
                FOOTER),
                text(DuelsMode.UHC, false).commandCard("asked", okUhc()));
        // the card does not depend on the view
        assertEquals(text(DuelsMode.UHC, false).commandCard("asked", okUhc()),
                text(DuelsMode.OVERALL, true).commandCard("asked", okUhc()));
        // no mode lines: no Modes heading; no division: plain Overall; no rank: bare name
        assertEquals(Arrays.asList(
                HEADER,
                "§eNoModes",
                "§6Overall",
                "§7Wins: §f30 §8| §7Losses: §f0 §8| §7WLR: §f30.00",
                "§7Kills: §f50 §8| §7Deaths: §f0 §8| §7KDR: §f50.00",
                FOOTER),
                text(DuelsMode.UHC, true).commandCard("asked", noModes()));
        assertEquals(Arrays.asList(
                HEADER,
                "§eZeroModes §a[VIP]",
                "§6Overall §7Rookie",
                "§7Wins: §f100 §8| §7Losses: §f300 §8| §7WLR: §f0.33",
                "§7Kills: §f10 §8| §7Deaths: §f40 §8| §7KDR: §f0.25",
                FOOTER),
                text(DuelsMode.UHC, true).commandCard("asked", zeroModes()));
    }

    @Test
    public void commandFetching() {
        assertEquals("§7Fetching Duels stats for §fSteve§7...", text(DuelsMode.OVERALL, false).commandFetching("Steve"));
    }

    // ---- states other than OK ----

    @Test
    public void nickedNeverPlayedAndError() {
        for (DuelsMode mode : DuelsMode.values()) {
            for (boolean showRank : new boolean[]{false, true}) {
                StatText t = text(mode, showRank);
                assertEquals("§8[Nicked]", t.tab(DuelsStats.nicked()));
                assertEquals("§8[Nicked]", t.nametag(DuelsStats.nicked()));
                assertEquals(Collections.singletonList("§6§lDuels §r§8(nicked / not found)"),
                        t.hoverCard(DuelsStats.nicked()));
                assertEquals("§8[New]", t.tab(DuelsStats.neverPlayed("Fresh")));
                assertEquals("§8[New]", t.nametag(DuelsStats.neverPlayed("Fresh")));
                assertEquals(Collections.singletonList("§6§lDuels §r§8(never played)"),
                        t.hoverCard(DuelsStats.neverPlayed("Fresh")));
                assertNull(t.tab(DuelsStats.error()));
                assertNull(t.nametag(DuelsStats.error()));
                assertEquals(Collections.<String>emptyList(), t.hoverCard(DuelsStats.error()));
            }
        }
        StatText t = text(DuelsMode.UHC, true);
        assertEquals(Arrays.asList(HEADER, "§easked §7is nicked or not found.", FOOTER),
                t.commandCard("asked", DuelsStats.nicked()));
        assertEquals(Arrays.asList(HEADER, "§cCould not fetch stats for §easked§c.", FOOTER),
                t.commandCard("asked", DuelsStats.error()));
        assertEquals(Arrays.asList(HEADER, "§eFresh §7has never played Duels.", FOOTER),
                t.commandCard("asked", DuelsStats.neverPlayed("Fresh")));
        assertEquals(Arrays.asList(HEADER, "§easked §7has never played Duels.", FOOTER),
                t.commandCard("asked", DuelsStats.neverPlayed(null)));
    }

    // ---- loading line (A13) ----

    @Test
    public void hoverLoadingNamesTheGame() {
        assertEquals("§6§lDuels §r§7stats §oloading…", text(DuelsMode.UHC, true).hoverLoading());
        assertEquals("§6§lBedWars §r§7stats §oloading…",
                BedwarsStatText.fixed(BedwarsMode.UNKNOWN, false, false).hoverLoading());
    }

    // ---- the view is read when a line is built ----

    @Test
    public void theViewIsReadEachTime() {
        final DuelsMode[] mode = {DuelsMode.OVERALL};
        final boolean[] rank = {false};
        StatText t = new DuelsStatText(new DuelsStatText.View() {
            public DuelsMode mode() {
                return mode[0];
            }

            public boolean showRank() {
                return rank[0];
            }
        });
        assertEquals("§4§lLegend§r §7W: §f4,844 §7WLR: §f4.04", t.tab(okUhc()));
        mode[0] = DuelsMode.UHC;
        rank[0] = true;
        assertEquals("§b[MVP§c+§b]§r §4§lLegend II§r §7UHC W: §f2,616 §7WLR: §f4.04", t.tab(okUhc()));
    }

    @Test
    public void tagsDoNotChangeTheText() {
        PlayerStats tagged = okUhc().withUrchinTags(
                Collections.singletonList(new UrchinTag("sniper", "r", 1L, null)));
        StatText t = text(DuelsMode.UHC, true);
        List<String> expected = t.hoverCard(okUhc());
        assertEquals(expected, t.hoverCard(tagged));
        assertEquals(t.tab(okUhc()), t.tab(tagged));
    }
}

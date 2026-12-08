package com.bedwarsqol.stats;

/**
 * A Duels division (Hypixel's title) earned by a number of wins in one mode, or overall. Each title has five
 * tiers (Ascended fifty) a fixed number of wins apart; tier I prints no numeral ({@code Legend},
 * {@code Legend II}). Overall needs twice the wins of a mode, and the five modes with
 * {@link DuelsMode#halvedTitles()} need half.
 */
public final class DuelsDivision {

    private static final String[] NAMES = {
            "Rookie", "Iron", "Gold", "Diamond", "Master", "Legend",
            "Grandmaster", "Godlike", "Celestial", "Divine", "Ascended"};
    private static final String[] COLORS = {
            "§7", "§f", "§6", "§3", "§2", "§4§l",
            "§e§l", "§5§l", "§b§l", "§d§l", "§c§l"};
    /** Per-mode wins for each title's tier I. */
    private static final int[] THRESHOLDS = {
            50, 100, 250, 500, 1000, 2000, 5000, 10000, 25000, 50000, 100000};
    /** Per-mode wins between two tiers of a title. */
    private static final int[] STEPS = {
            10, 30, 50, 100, 200, 600, 1000, 3000, 5000, 10000, 10000};
    private static final int TIERS = 5;
    private static final int ASCENDED_TIERS = 50;

    private final String name;
    private final int tier;
    private final String color;

    private DuelsDivision(String name, int tier, String color) {
        this.name = name;
        this.tier = tier;
        this.color = color;
    }

    /** The division for {@code wins} in {@code mode} (null reads as overall), or null below the first title. */
    public static DuelsDivision of(int wins, DuelsMode mode) {
        DuelsMode m = mode == null ? DuelsMode.OVERALL : mode;
        // Scale by a numerator/denominator pair so halved values stay exact integers.
        int num = m == DuelsMode.OVERALL ? 2 : 1;
        int den = m.halvedTitles() ? 2 : 1;
        for (int i = THRESHOLDS.length - 1; i >= 0; i--) {
            long threshold = (long) THRESHOLDS[i] * num / den;
            if (wins < threshold) continue;
            long step = (long) STEPS[i] * num / den;
            int maxTier = i == THRESHOLDS.length - 1 ? ASCENDED_TIERS : TIERS;
            long tier = 1 + (wins - threshold) / step;
            return new DuelsDivision(NAMES[i], (int) Math.min(tier, maxTier), COLORS[i]);
        }
        return null;
    }

    /** {@code Legend II}; tier I is the bare name. */
    public String title() {
        return tier == 1 ? name : name + " " + roman(tier);
    }

    /** The colour (and bold, for Legend and above) codes the title is drawn in. */
    public String color() {
        return color;
    }

    /** The title in its colour, e.g. {@code §4§lLegend II}. */
    public String coloured() {
        return color + title();
    }

    private static String roman(int n) {
        StringBuilder sb = new StringBuilder();
        int[] values = {50, 40, 10, 9, 5, 4, 1};
        String[] symbols = {"L", "XL", "X", "IX", "V", "IV", "I"};
        int rest = n;
        for (int i = 0; i < values.length; i++) {
            while (rest >= values[i]) {
                sb.append(symbols[i]);
                rest -= values[i];
            }
        }
        return sb.toString();
    }
}

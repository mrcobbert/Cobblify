package com.bedwarsqol.stats;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A Duels mode family as the hypixel.net player page lists it (each with its wins and best winstreak), in page
 * order, plus {@link #OVERALL} for the lobby and any mode we cannot map. The JSON key is the one the stats
 * backend sends under {@code modes}; five modes earn their titles at half the usual wins.
 */
public enum DuelsMode {
    UHC("uhc", "UHC", false, "UHC"),
    SKYWARS("skywars", "SkyWars", false, "SW", "SKYWARS"),
    SUMO("sumo", "Sumo", false, "SUMO"),
    MEGA_WALLS("megaWalls", "Mega Walls", true, "MW", "MEGA_WALLS"),
    BLITZ("blitz", "Blitz", false, "BLITZ"),
    BOW("bow", "Bow", false, "BOW"),
    BRIDGE("bridge", "Bridge", true, "BRIDGE", "CAPTURE"),
    OP("op", "OP", false, "OP"),
    CLASSIC("classic", "Classic", false, "CLASSIC"),
    NODEBUFF("noDebuff", "NoDebuff", true, "POTION", "NODEBUFF", "NO_DEBUFF"),
    COMBO("combo", "Combo", false, "COMBO"),
    TNT_GAMES("tntGames", "TNT Games", false, "TNT"),
    PARKOUR("parkour", "Parkour", true, "PARKOUR"),
    ARENA("arena", "Arena", false, "DUEL_ARENA"),
    BOXING("boxing", "Boxing", true, "BOXING"),
    BED_WARS("bedwars", "Bed Wars", false, "BEDWARS"),
    SPLEEF("spleef", "Spleef", false, "SPLEEF", "BOWSPLEEF"),
    QUAKECRAFT("quakecraft", "Quakecraft", false, "QUAKE"),
    OVERALL("overall", "Overall", false);

    private static final List<DuelsMode> PAGE_MODES;

    static {
        List<DuelsMode> page = new ArrayList<DuelsMode>();
        for (DuelsMode m : values()) {
            if (m != OVERALL) page.add(m);
        }
        PAGE_MODES = Collections.unmodifiableList(page);
    }

    private final String jsonKey;
    private final String label;
    private final boolean halvedTitles;
    /** Family prefixes of the location packet's mode string, after {@code DUELS_}. */
    private final String[] locationPrefixes;

    DuelsMode(String jsonKey, String label, boolean halvedTitles, String... locationPrefixes) {
        this.jsonKey = jsonKey;
        this.label = label;
        this.halvedTitles = halvedTitles;
        this.locationPrefixes = locationPrefixes;
    }

    /** The key under the backend's {@code modes} object. */
    public String jsonKey() {
        return jsonKey;
    }

    /** The name the page and our text use, e.g. {@code Mega Walls}. */
    public String label() {
        return label;
    }

    /** Titles in this mode need half the usual wins (Bridge, Mega Walls, Parkour, Boxing, NoDebuff). */
    public boolean halvedTitles() {
        return halvedTitles;
    }

    /** The eighteen page modes in page order, without {@link #OVERALL}. */
    public static List<DuelsMode> pageModes() {
        return PAGE_MODES;
    }

    /**
     * The family of a location packet's mode string ({@code DUELS_UHC_DUEL} is UHC, {@code DUELS_BRIDGE_3V3V3V3}
     * Bridge): case-insensitive, a leading {@code DUELS_} stripped, and the longest family prefix that ends on a
     * token boundary (the whole rest, or followed by {@code _}) wins, so {@code BOWSPLEEF} is Spleef, not Bow.
     * Missing or unknown strings are {@link #OVERALL}.
     */
    public static DuelsMode fromLocationMode(String mode) {
        if (mode == null) return OVERALL;
        String s = mode.trim().toUpperCase(Locale.ROOT);
        if (s.startsWith("DUELS_")) s = s.substring("DUELS_".length());
        if (s.isEmpty()) return OVERALL;
        DuelsMode best = OVERALL;
        int bestLength = 0;
        for (DuelsMode m : PAGE_MODES) {
            for (String prefix : m.locationPrefixes) {
                boolean onBoundary = s.equals(prefix) || s.startsWith(prefix + "_");
                if (onBoundary && prefix.length() > bestLength) {
                    best = m;
                    bestLength = prefix.length();
                }
            }
        }
        return best;
    }

    /**
     * The family named by the sidebar's {@code Mode:} value ({@code UHC Duel}, {@code Bridge Doubles}), for when
     * no location packet came: the mode whose label (or a known alternate spelling) matches the value's first
     * words, case-insensitive and ignoring spaces inside the name ({@code No Debuff} is NoDebuff) and any symbol
     * that is not a letter or digit. The longest match wins ({@code Bow Spleef Duel} is Spleef); none is
     * {@link #OVERALL}.
     */
    public static DuelsMode fromSidebarLabel(String value) {
        if (value == null) return OVERALL;
        String[] words = words(value);
        if (words.length == 0) return OVERALL;
        DuelsMode best = OVERALL;
        int bestLength = 0;
        for (DuelsMode m : PAGE_MODES) {
            for (String name : m.sidebarNames()) {
                String target = squash(name);
                int length = leadingWordsLength(words, target);
                if (length > bestLength) {
                    best = m;
                    bestLength = length;
                }
            }
        }
        return best;
    }

    /** The label plus the alternate spellings the sidebar may use. */
    private String[] sidebarNames() {
        switch (this) {
            case SPLEEF: return new String[]{label, "Bow Spleef"};
            case ARENA:  return new String[]{label, "Duel Arena"};
            default:     return new String[]{label};
        }
    }

    /**
     * The length of {@code target} when the first one or more of {@code words}, joined without spaces, spell it
     * exactly; 0 when no run of leading words does.
     */
    private static int leadingWordsLength(String[] words, String target) {
        StringBuilder joined = new StringBuilder();
        for (String w : words) {
            joined.append(w);
            if (joined.length() >= target.length()) {
                return joined.toString().equals(target) ? target.length() : 0;
            }
        }
        return 0;
    }

    private static String[] words(String value) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '§') {
                i++; // drop the colour code with it
            } else if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            } else if (Character.isWhitespace(c)) {
                sb.append(' ');
            }
        }
        String s = sb.toString().trim();
        return s.isEmpty() ? new String[0] : s.split(" +");
    }

    private static String squash(String name) {
        StringBuilder sb = new StringBuilder();
        for (String w : words(name)) sb.append(w);
        return sb.toString();
    }
}

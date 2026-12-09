package com.bedwarsqol.game;

import com.bedwarsqol.stats.DuelsMode;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Duels' pure rules: where the player is (from the server's location and the sidebar), the mode being played, and
 * which tab entries are real players. Stateless; {@link DuelsPhaseTracker} keeps the per-world state.
 *
 * <p>Hypixel puts one stray symbol (an emoji) into every Duels sidebar line, sometimes mid-word
 * ({@code Overall Winstrea👹k: 6}, {@code Time Left: 07:🐍50}), so every sidebar line is {@link #clean cleaned}
 * before it is matched: formatting codes and every character that is not ordinary text are dropped.
 *
 * <p>A known place decides: a {@code DUELS} place is Duels whatever the sidebar says, and a place of any other type
 * is not Duels even under a {@code DUELS} sidebar title. Only with no place (no location event for this world) does
 * the sidebar title decide.
 */
public final class DuelsRules {

    /** Hypixel's server type for Duels. */
    public static final String TYPE = "DUELS";

    private static final Pattern PLAYER_NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern PLAYER_COUNT = Pattern.compile("Players: *\\d+/\\d+");

    private DuelsRules() {}

    /**
     * {@code line} without formatting codes ({@code §} and the character after it) and without any character that
     * is not ordinary text (printable ASCII, a letter or a digit), trimmed; "" for null.
     */
    public static String clean(String line) {
        if (line == null) return "";
        StringBuilder sb = new StringBuilder(line.length());
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '§') {
                i++; // the code character goes with it
            } else if ((c >= 0x20 && c < 0x7F) || Character.isLetterOrDigit(c)) {
                sb.append(c); // surrogate halves (emoji) and BMP symbols are neither, so they drop
            }
        }
        return sb.toString().trim();
    }

    /**
     * The label of a sidebar line: its cleaned text before the first {@code :}, trimmed; {@code -} for a line with
     * no colon (blank rows, a name with its health), so a diagnostic built from labels never carries a name or a
     * value.
     */
    public static String label(String line) {
        String s = clean(line);
        int colon = s.indexOf(':');
        return colon < 0 ? "-" : s.substring(0, colon).trim();
    }

    /** Whether the player is in Duels: a {@code DUELS} place, or with no known place a sidebar title naming Duels. */
    public static boolean inDuels(GamePlace place, String sidebarTitle) {
        if (place != null && place.serverType() != null) return place.isType(TYPE);
        return clean(sidebarTitle).toUpperCase(java.util.Locale.ROOT).contains(TYPE);
    }

    /**
     * Whether a Duels world is a game world rather than the lobby: a place with a mode, or with no place a sidebar
     * that has a {@code Mode:} line or either marker. A Duels place without a mode is the lobby. Assumes
     * {@link #inDuels}.
     */
    public static boolean isGameWorld(GamePlace place, List<String> lines) {
        if (place != null && place.serverType() != null) return place.mode() != null;
        return sidebarMode(lines) != null || matchMarker(lines) || preGameMarker(lines);
    }

    /**
     * The mode being played: the location's mode string when there is one ({@link DuelsMode#OVERALL} when it is
     * unknown: an unknown string is not guessed from the sidebar), else the sidebar's {@code Mode:} value, else
     * {@link DuelsMode#OVERALL}.
     */
    public static DuelsMode mode(GamePlace place, List<String> lines) {
        if (place != null && place.mode() != null) return DuelsMode.fromLocationMode(place.mode());
        String label = sidebarMode(lines);
        return label == null ? DuelsMode.OVERALL : DuelsMode.fromSidebarLabel(label);
    }

    /** The cleaned value of the sidebar's {@code Mode:} line, or null when there is none (or it is empty). */
    public static String sidebarMode(List<String> lines) {
        if (lines == null) return null;
        for (String line : lines) {
            String s = clean(line);
            if (s.startsWith("Mode:")) {
                String v = s.substring("Mode:".length()).trim();
                if (!v.isEmpty()) return v;
            }
        }
        return null;
    }

    /** Whether the sidebar shows a running match: a line starting {@code Time Left} or {@code Opponent}. */
    public static boolean matchMarker(List<String> lines) {
        if (lines == null) return false;
        for (String line : lines) {
            String s = clean(line);
            if (s.startsWith("Time Left") || s.startsWith("Opponent")) return true;
        }
        return false;
    }

    /** Whether the sidebar shows a pre-game: a line starting {@code Starting in} or {@code Waiting}, or {@code Players: n/m}. */
    public static boolean preGameMarker(List<String> lines) {
        if (lines == null) return false;
        for (String line : lines) {
            String s = clean(line);
            if (s.startsWith("Starting in") || s.startsWith("Waiting") || PLAYER_COUNT.matcher(s).matches()) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code name} is a Minecraft player name: 1 to 16 letters, digits or underscores. */
    public static boolean isPlayerName(String name) {
        return name != null && PLAYER_NAME.matcher(name).matches();
    }

    /**
     * Whether a tab entry is a real player: a player name and a UUID that is not version 2 (Hypixel's NPCs and the
     * countdown's obfuscated placeholders carry version-2 UUIDs).
     */
    public static boolean isPlayerEntry(String name, UUID uuid) {
        return isPlayerName(name) && uuid != null && uuid.version() != 2;
    }

    /**
     * Duels' lookup rule: a player name, and when the name has a tab entry ({@code tabUuid} non-null) that entry is
     * not version 2. A valid name with no tab entry (a party or guild member elsewhere) is looked up.
     */
    public static boolean looksUp(String name, UUID tabUuid) {
        return isPlayerName(name) && (tabUuid == null || tabUuid.version() != 2);
    }
}

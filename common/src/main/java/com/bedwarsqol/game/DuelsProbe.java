package com.bedwarsqol.game;

import com.bedwarsqol.feature.HypixelLocationCodec;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The rules of the Duels diagnostic trail (game seam PLAN section 6; removed in cycle 2 once the facts are
 * recorded): what Hypixel sends while the player is in Duels, written as plain lines so one play session settles the
 * unverified facts (location strings, tab entries, sidebar, chat). The Ornithe watch hands it plain strings and
 * values; this class decides whether, and what, to write.
 *
 * <ul>
 *   <li>Active only while the place's server type is {@code DUELS} (any case) or the sidebar title, formatting
 *       stripped, contains {@code DUELS} (any case). Inactive, nothing is formatted or written.</li>
 *   <li>Per world (a new world object): at most {@value #LINES_PER_WORLD} lines, the last of which says the budget
 *       ran out when it does.</li>
 *   <li>Written: every location event; at 1 s, 5 s and 15 s after the world was first seen, the sidebar (title and
 *       lines), then the tab list (name, UUID and its version, display name, team prefix and suffix; at most
 *       {@value #TAB_ENTRIES_PER_DUMP} entries, the rest counted on one line); every chat line
 *       in the first 20 s of the world, later only lines naming a winner, a victory, an opponent, a duel or a join.
 *       </li>
 * </ul>
 * Every line reads {@code duels: <kind> w<world number> +<seconds into the world>s ...}. Formatting codes are shown
 * as {@code &} plus the code ({@code &a} for {@code §a}) next to a stripped {@code plain} copy; quotes, backslashes
 * and control characters inside values are escaped, so each record stays on one line. Client thread only.
 */
public final class DuelsProbe {

    /** Lines one world may produce, the "budget used" line included. */
    public static final int LINES_PER_WORLD = 120;
    /** Tab entries one dump lists; the rest are counted on one {@code more=} line (a full lobby has 80+). */
    public static final int TAB_ENTRIES_PER_DUMP = 12;
    /** How long after a world is first seen every chat line is kept. */
    public static final long EARLY_CHAT_MS = 20000L;

    private static final long[] DUMP_AT_MS = {1000L, 5000L, 15000L};
    private static final String[] DUMP_LABELS = {"1s", "5s", "15s"};
    /** Upper-case words that keep a chat line after the early window. */
    private static final String[] KEYWORDS = {"WINNER", "VICTORY", "OPPONENT", "DUEL", "HAS JOINED"};
    /** Vanilla's formatting codes, as {@code EnumChatFormatting.getTextWithoutFormattingCodes} strips them. */
    private static final Pattern CODES = Pattern.compile("(?i)§[0-9A-FK-OR]");

    /** Where finished lines go (the watch's bounded file). */
    public interface Sink {
        void line(String line);
    }

    /** One tab list entry, as the client holds it. Any field may be null (no team: prefix and suffix null). */
    public static final class TabEntry {
        public final String name;
        public final UUID id;
        public final String displayName;
        public final String teamPrefix;
        public final String teamSuffix;

        public TabEntry(String name, UUID id, String displayName, String teamPrefix, String teamSuffix) {
            this.name = name;
            this.id = id;
            this.displayName = displayName;
            this.teamPrefix = teamPrefix;
            this.teamSuffix = teamSuffix;
        }
    }

    private final Sink sink;
    private Object world;
    private int worldNo;
    private long worldStartMs;
    private int nextDump;
    private int used;

    public DuelsProbe(Sink sink) {
        this.sink = sink;
    }

    /** Whether the trail records now: the place's server type or the sidebar title says Duels. */
    public static boolean active(GamePlace place, String sidebarTitle) {
        if (place != null) {
            if (place.isType("DUELS")) return true;
            String type = place.serverType();
            if (type != null && type.equalsIgnoreCase("DUELS")) return true;
        }
        String title = plain(sidebarTitle);
        return title != null && title.toUpperCase(Locale.ROOT).contains("DUELS");
    }

    /** One decoded location event in {@code world}; gated on that event's own place or the sidebar. */
    public void onLocation(Object world, long nowMs, HypixelLocationCodec.Location loc, String sidebarTitle) {
        if (loc == null || !see(world, nowMs)) return;
        if (!active(GamePlace.of(loc), sidebarTitle)) return;
        emit("loc", nowMs, "server=" + quote(loc.serverName) + " type=" + quote(loc.serverType)
                + " lobby=" + quote(loc.lobbyName) + " mode=" + quote(loc.mode) + " map=" + quote(loc.map));
    }

    /** One received chat line, formatted text; kept per the early window and the keywords. */
    public void onChat(Object world, long nowMs, GamePlace place, String sidebarTitle, String formatted) {
        if (formatted == null || !see(world, nowMs)) return;
        if (!active(place, sidebarTitle)) return;
        String plain = plain(formatted);
        if (nowMs - worldStartMs >= EARLY_CHAT_MS && !hasKeyword(plain)) return;
        emit("chat", nowMs, "raw=" + quote(formatted) + " plain=" + quote(plain));
    }

    /**
     * Per client tick: notes the world and returns the label ({@code 1s}, {@code 5s}, {@code 15s}) of the earliest
     * dump that has come due and not run yet, marking it run, or null. Each dump comes due once per world, whether
     * or not the trail is active then; the caller passes the label to {@link #dump}.
     */
    public String dueDump(Object world, long nowMs) {
        if (!see(world, nowMs)) return null;
        if (nextDump >= DUMP_AT_MS.length || nowMs - worldStartMs < DUMP_AT_MS[nextDump]) return null;
        return DUMP_LABELS[nextDump++];
    }

    /**
     * The sidebar and tab dump for {@code label}, sidebar first so the tab list cannot starve it. {@code sidebarTitle}
     * null means no sidebar; {@code sidebarLines} are formatted, top line first. The {@code entries=} line carries
     * the true tab size; past {@value #TAB_ENTRIES_PER_DUMP} entries one {@code more=} line counts the rest.
     */
    public void dump(Object world, long nowMs, String label, GamePlace place, String sidebarTitle,
                     List<String> sidebarLines, List<TabEntry> tab) {
        if (!see(world, nowMs)) return;
        if (!active(place, sidebarTitle)) return;
        String sb = "sidebar@" + label;
        if (sidebarTitle == null) {
            emit(sb, nowMs, "none");
        } else {
            emit(sb, nowMs, "title raw=" + quote(sidebarTitle) + " plain=" + quote(plain(sidebarTitle)));
            if (sidebarLines != null) {
                int n = 0;
                for (String line : sidebarLines) {
                    n++;
                    emit(sb, nowMs, "line " + n + " raw=" + quote(line) + " plain=" + quote(plain(line)));
                }
            }
        }
        String tb = "tab@" + label;
        int count = tab == null ? 0 : tab.size();
        emit(tb, nowMs, "entries=" + count);
        if (tab == null) return;
        int n = 0;
        for (TabEntry e : tab) {
            n++;
            if (used >= LINES_PER_WORLD) return;
            if (n > TAB_ENTRIES_PER_DUMP) {
                emit(tb, nowMs, "more=" + (count - TAB_ENTRIES_PER_DUMP) + " (not listed)");
                return;
            }
            emit(tb, nowMs, "entry " + n + " name=" + quote(e.name)
                    + " uuid=" + (e.id == null ? "null v?" : e.id + " v" + e.id.version())
                    + " display=" + quote(e.displayName)
                    + " prefix=" + quote(e.teamPrefix) + " suffix=" + quote(e.teamSuffix));
        }
    }

    /** Tracks the world: false for none; a different world object starts a new budget, clock and dump schedule. */
    private boolean see(Object world, long nowMs) {
        if (world == null) return false;
        if (world != this.world) {
            this.world = world;
            worldNo++;
            worldStartMs = nowMs;
            nextDump = 0;
            used = 0;
        }
        return true;
    }

    private void emit(String kind, long nowMs, String body) {
        if (used >= LINES_PER_WORLD) return;
        used++;
        if (used == LINES_PER_WORLD) {
            kind = "budget";
            body = LINES_PER_WORLD + " lines used, quiet until the next world";
        }
        sink.line("duels: " + kind + " w" + worldNo + " "
                + String.format(Locale.ROOT, "+%.1fs", (nowMs - worldStartMs) / 1000.0) + " " + body);
    }

    private static boolean hasKeyword(String plain) {
        if (plain == null) return false;
        String upper = plain.toUpperCase(Locale.ROOT);
        for (String k : KEYWORDS) {
            if (upper.contains(k)) return true;
        }
        return false;
    }

    /** {@code s} without formatting codes; null for null. */
    static String plain(String s) {
        return s == null ? null : CODES.matcher(s).replaceAll("");
    }

    /** {@code s} quoted on one line: {@code §} as {@code &}, quotes, backslashes and control characters escaped. */
    static String quote(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '§': b.append('&'); break;
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20 || c == 0x7f) {
                        b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
            }
        }
        return b.append('"').toString();
    }
}

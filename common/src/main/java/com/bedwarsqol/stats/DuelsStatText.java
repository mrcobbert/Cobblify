package com.bedwarsqol.stats;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Duels' text for every stats surface. Tab and nametag show the division, the wins in the mode being played and
 * the overall win/loss ratio; when the mode is overall (lobby, unknown mode string) or the player has no number
 * for it, the overall wins and overall division stand in, unlabelled. The hover card adds the mode's best
 * winstreak (in the lobby: the player's most-won mode), overall W/L and KDR; the {@code /bw stats} card lists
 * overall numbers and every mode played. The mode and rank setting are read from a {@link View} each time a line
 * is built.
 */
public final class DuelsStatText implements StatText {

    /** The display settings a line is built for. */
    public interface View {
        /** The mode being played, or {@link DuelsMode#OVERALL}. */
        DuelsMode mode();

        /** Show the player's rank before the numbers. */
        boolean showRank();
    }

    private static final String HEADER = "§7§m----------§r §6§lDuels §r§7§m----------";
    private static final String FOOTER = "§7§m------------------------------";

    private final View view;

    public DuelsStatText(View view) {
        this.view = view;
    }

    /** Text for fixed settings (tests, previews). */
    public static DuelsStatText fixed(final DuelsMode mode, final boolean showRank) {
        return new DuelsStatText(new View() {
            public DuelsMode mode() {
                return mode;
            }

            public boolean showRank() {
                return showRank;
            }
        });
    }

    @Override
    public String tab(PlayerStats stats) {
        DuelsStats s = (DuelsStats) stats;
        if (s.state != StatsState.OK) return specialLabel(s);
        DuelsMode shown = shownMode(s, view.mode());
        int wins = winsIn(s, shown);
        StringBuilder sb = new StringBuilder();
        appendRank(sb, s, view.showRank());
        appendDivision(sb, wins, shown);
        sb.append("§7");
        if (shown != DuelsMode.OVERALL) sb.append(shown.label()).append(' ');
        sb.append("W: §f").append(num(wins)).append(" §7WLR: §f").append(fmt2(s.wlr));
        return sb.toString();
    }

    @Override
    public String nametag(PlayerStats stats) {
        DuelsStats s = (DuelsStats) stats;
        if (s.state != StatsState.OK) return specialLabel(s);
        DuelsMode shown = shownMode(s, view.mode());
        int wins = winsIn(s, shown);
        StringBuilder sb = new StringBuilder();
        appendRank(sb, s, view.showRank());
        appendDivision(sb, wins, shown);
        sb.append("§7");
        if (shown != DuelsMode.OVERALL) sb.append(shown.label()).append(' ');
        sb.append("W §f").append(num(wins)).append(" §8| §7WLR §f").append(fmt2(s.wlr)).append("§r");
        return sb.toString();
    }

    @Override
    public List<String> hoverCard(PlayerStats stats) {
        DuelsStats s = (DuelsStats) stats;
        List<String> out = new ArrayList<String>();
        switch (s.state) {
            case NICKED:       out.add("§6§lDuels §r§8(nicked / not found)"); return out;
            case NEVER_PLAYED: out.add("§6§lDuels §r§8(never played)");       return out;
            case ERROR:        return out; // empty: the caller keeps the vanilla card and retries later
            default: break;
        }
        DuelsMode shown = shownMode(s, view.mode());
        StringBuilder header = new StringBuilder("§6§lDuels");
        if (shown != DuelsMode.OVERALL) header.append(" §r§7(").append(shown.label()).append("§7)");
        DuelsDivision division = DuelsDivision.of(winsIn(s, shown), shown);
        if (division != null) header.append(" §r").append(division.coloured());
        if (view.showRank() && !s.rankPrefix.isEmpty()) header.append(" §r").append(s.rankPrefix);
        out.add(header.toString());

        if (shown != DuelsMode.OVERALL) {
            DuelsStats.ModeStats m = s.mode(shown);
            String line = "§7" + shown.label() + " Wins: §f" + num(m.wins);
            if (m.bestWinstreak > 0) line += " §8| §7Best WS: §f" + num(m.bestWinstreak);
            out.add(line);
        } else {
            DuelsMode top = topMode(s);
            if (top != null) {
                DuelsStats.ModeStats m = s.mode(top);
                out.add("§7Top: " + top.label() + " §f" + num(m.wins) + " W §8| §7Best WS: §f" + num(m.bestWinstreak));
            }
        }
        out.add("§7WLR: §f" + fmt2(s.wlr) + " §8| §7W/L: §f" + num(s.wins) + "§7/§f" + num(s.losses));
        out.add("§7KDR: §f" + fmt2(s.kdr) + " §8| §7Kills: §f" + num(s.kills));
        return out;
    }

    @Override
    public List<String> commandCard(String requestedName, PlayerStats stats) {
        DuelsStats s = (DuelsStats) stats;
        List<String> out = new ArrayList<String>();
        out.add(HEADER);
        switch (s.state) {
            case NICKED:
                out.add("§e" + requestedName + " §7is nicked or not found.");
                out.add(FOOTER);
                return out;
            case ERROR:
                out.add("§cCould not fetch stats for §e" + requestedName + "§c.");
                out.add(FOOTER);
                return out;
            case NEVER_PLAYED:
                out.add("§e" + (s.displayName != null ? s.displayName : requestedName) + " §7has never played Duels.");
                out.add(FOOTER);
                return out;
            default: break;
        }

        StringBuilder nameLine = new StringBuilder("§e").append(s.displayName != null ? s.displayName : requestedName);
        if (!s.rankPrefix.isEmpty()) nameLine.append(" ").append(s.rankPrefix);
        out.add(nameLine.toString());

        DuelsDivision overall = DuelsDivision.of(s.wins, DuelsMode.OVERALL);
        out.add("§6Overall" + (overall != null ? " " + overall.coloured() : ""));
        out.add("§7Wins: §f" + num(s.wins) + " §8| §7Losses: §f" + num(s.losses) + " §8| §7WLR: §f" + fmt2(s.wlr));
        out.add("§7Kills: §f" + num(s.kills) + " §8| §7Deaths: §f" + num(s.deaths) + " §8| §7KDR: §f" + fmt2(s.kdr));

        List<String> modeLines = new ArrayList<String>();
        for (DuelsMode mode : DuelsMode.pageModes()) {
            DuelsStats.ModeStats m = s.mode(mode);
            if (m == null || (m.wins <= 0 && m.bestWinstreak <= 0)) continue;
            DuelsDivision d = DuelsDivision.of(m.wins, mode);
            modeLines.add("§7" + mode.label()
                    + " §8| " + (d != null ? d.coloured() : "§8-")
                    + " §8| §7Wins §f" + num(m.wins)
                    + " §8| §7Best WS §f" + num(m.bestWinstreak));
        }
        if (!modeLines.isEmpty()) {
            out.add("§6Modes");
            out.addAll(modeLines);
        }
        out.add(FOOTER);
        return out;
    }

    @Override
    public String commandFetching(String requestedName) {
        return "§7Fetching Duels stats for §f" + requestedName + "§7...";
    }

    @Override
    public String hoverLoading() {
        return "§6§lDuels §r§7stats §oloading…";
    }

    // ---- helpers ------------------------------------------------------------

    /** The mode whose numbers are shown: the view's mode when the player has a number for it, else overall. */
    private static DuelsMode shownMode(DuelsStats s, DuelsMode wanted) {
        if (wanted == null || wanted == DuelsMode.OVERALL) return DuelsMode.OVERALL;
        return s.mode(wanted) != null ? wanted : DuelsMode.OVERALL;
    }

    private static int winsIn(DuelsStats s, DuelsMode shown) {
        return shown == DuelsMode.OVERALL ? s.wins : s.mode(shown).wins;
    }

    /** The mode with the most wins (the first in page order on a tie), or null when no mode has any. */
    private static DuelsMode topMode(DuelsStats s) {
        DuelsMode top = null;
        int best = 0;
        for (DuelsMode mode : DuelsMode.pageModes()) {
            DuelsStats.ModeStats m = s.mode(mode);
            if (m != null && m.wins > best) {
                top = mode;
                best = m.wins;
            }
        }
        return top;
    }

    /** Non-OK states: {@code [Nicked]}, {@code [New]}, nothing for a failed lookup (as Bed Wars). */
    private static String specialLabel(DuelsStats s) {
        switch (s.state) {
            case NICKED:       return "§8[Nicked]";
            case NEVER_PLAYED: return "§8[New]";
            default:           return null;
        }
    }

    private static void appendRank(StringBuilder sb, DuelsStats s, boolean showRank) {
        if (showRank && !s.rankPrefix.isEmpty()) sb.append(s.rankPrefix).append("§r ");
    }

    private static void appendDivision(StringBuilder sb, int wins, DuelsMode mode) {
        DuelsDivision d = DuelsDivision.of(wins, mode);
        if (d != null) sb.append(d.coloured()).append("§r ");
    }

    private static String num(int n) {
        return String.format(Locale.US, "%,d", n);
    }

    private static String fmt2(double d) {
        return String.format(Locale.US, "%.2f", d);
    }
}

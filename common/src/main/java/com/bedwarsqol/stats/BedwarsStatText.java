package com.bedwarsqol.stats;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Bed Wars' text for every stats surface: the tab cell, nametag line and hover card through
 * {@link BedwarsStats}' own formatters for the mode shown now, and the {@code /bw stats} card. The mode, rank
 * setting and forced flag are read from a {@link View} each time a line is built, exactly when and in the order
 * the surfaces read them before the game seam ({@code displayMode(cfg)}, {@code cfg.playerStatsShowRank},
 * {@code isForced(cfg)}). The Ornithe {@code BedwarsGame} supplies a view over the live settings.
 */
public final class BedwarsStatText implements StatText {

    /** The display settings a line is built for. */
    public interface View {
        /** The mode the numbers are shown for: a forced {@code /bw mode}, else the detected game mode. */
        BedwarsMode displayMode();

        /** Show the player's rank before the numbers. */
        boolean showRank();

        /** The user forced a mode, so the line names the mode its numbers came from. */
        boolean forced();
    }

    private final View view;

    public BedwarsStatText(View view) {
        this.view = view;
    }

    /** Text for fixed settings (tests, previews). */
    public static BedwarsStatText fixed(final BedwarsMode mode, final boolean showRank, final boolean forced) {
        return new BedwarsStatText(new View() {
            public BedwarsMode displayMode() {
                return mode;
            }

            public boolean showRank() {
                return showRank;
            }

            public boolean forced() {
                return forced;
            }
        });
    }

    @Override
    public String tab(PlayerStats stats) {
        return ((BedwarsStats) stats).formatForTab(view.displayMode(), view.showRank(), view.forced());
    }

    @Override
    public String nametag(PlayerStats stats) {
        return ((BedwarsStats) stats).formatForNametag(view.displayMode(), view.showRank(), view.forced());
    }

    @Override
    public List<String> hoverCard(PlayerStats stats) {
        return ((BedwarsStats) stats).formatForHoverCard(view.displayMode(), view.showRank(), view.forced());
    }

    @Override
    public List<String> commandCard(String requestedName, PlayerStats stats) {
        return cardLines(requestedName, (BedwarsStats) stats);
    }

    @Override
    public String commandFetching(String requestedName) {
        return "§7Fetching Bedwars stats for §f" + requestedName + "§7...";
    }

    @Override
    public String hoverLoading() {
        return "§6§lBedWars §r§7stats §oloading…";
    }

    /** The {@code /bw stats} card's lines in print order (moved unchanged from {@code BedwarsStatsCommand}). */
    public static List<String> cardLines(String name, BedwarsStats stats) {
        List<String> out = new ArrayList<String>();
        String header = "§7§m----------§r §6§lBedwars §r§7§m----------";
        String footer = "§7§m------------------------------";
        out.add(header);
        switch (stats.state) {
            case NICKED:
                out.add("§e" + name + " §7is nicked or not found.");
                out.add(footer);
                return out;
            case ERROR:
                out.add("§cCould not fetch stats for §e" + name + "§c.");
                out.add(footer);
                return out;
            case NEVER_PLAYED:
                out.add("§e" + (stats.displayName != null ? stats.displayName : name) + " §7has never played Bedwars.");
                out.add(footer);
                return out;
            default: break;
        }

        String displayName = stats.displayName != null ? stats.displayName : name;
        StringBuilder nameLine = new StringBuilder("§e").append(displayName);
        if (!stats.rankPrefix.isEmpty()) nameLine.append(" ").append(stats.rankPrefix);
        out.add(nameLine.toString());

        BedwarsStats.ModeStats o = stats.overall;
        out.add("§6Overall");
        out.add(line("Final Kills", num(o.finalKills))
                + sep() + label("Final Deaths") + ": §f" + num(o.finalDeaths)
                + sep() + label("FKDR") + ": " + BedwarsStats.fkdrColor(o.fkdr) + fmt2(o.fkdr));
        out.add(line("Wins", num(o.wins))
                + sep() + label("Losses") + ": §f" + num(o.losses)
                + sep() + label("WLR") + ": §f" + fmt2(o.wlr));
        out.add(line("Kills", num(o.kills))
                + sep() + label("Deaths") + ": §f" + num(o.deaths)
                + sep() + label("K/D") + ": §f" + fmt2(o.kd));

        if (stats.solo.hasGames() || stats.doubles.hasGames()
                || stats.threes.hasGames() || stats.fours.hasGames()) {
            out.add("§6Modes");
            if (stats.solo.hasGames())    out.add(modeLine("Solo", stats.solo));
            if (stats.doubles.hasGames()) out.add(modeLine("Doubles", stats.doubles));
            if (stats.threes.hasGames())  out.add(modeLine("3v3v3v3", stats.threes));
            if (stats.fours.hasGames())   out.add(modeLine("4v4v4v4", stats.fours));
        }
        out.add(footer);
        return out;
    }

    /** One compact line summarizing a single mode. */
    private static String modeLine(String label, BedwarsStats.ModeStats m) {
        return "§7" + label
                + " §8| §7FKDR " + BedwarsStats.fkdrColor(m.fkdr) + fmt2(m.fkdr)
                + " §8| §7WLR §f" + fmt2(m.wlr)
                + " §8| §7Finals §f" + num(m.finalKills)
                + " §8| §7Wins §f" + num(m.wins);
    }

    private static String line(String name, String value) {
        return label(name) + ": " + (value.startsWith("§") ? value : "§f" + value);
    }

    private static String label(String s) {
        return "§7" + s;
    }

    private static String sep() {
        return " §8| ";
    }

    private static String num(int n) {
        return String.format(Locale.US, "%,d", n);
    }

    private static String fmt2(double d) {
        return String.format(Locale.US, "%.2f", d);
    }
}

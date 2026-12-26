package com.bedwarsqol.stats;

import com.google.gson.JsonObject;

import java.util.EnumMap;
import java.util.Map;

import static com.bedwarsqol.stats.ScraperBackendClient.bool;
import static com.bedwarsqol.stats.ScraperBackendClient.number;
import static com.bedwarsqol.stats.ScraperBackendClient.obj;
import static com.bedwarsqol.stats.ScraperBackendClient.string;

/**
 * Duels as a {@link StatsGame}: lookups go to {@code /duels/}, a player object parses into {@link DuelsStats}
 * (the same envelope, state and rank rules as {@link BedwarsStatsGame}; {@code overall} plus per-mode
 * {@code modes}), and cache entries are saved to {@code cobblify-duels-cache-v1.json}.
 */
public final class DuelsStatsGame implements StatsGame<DuelsStats> {

    public static final DuelsStatsGame INSTANCE = new DuelsStatsGame();

    private DuelsStatsGame() {}

    @Override
    public String id() {
        return "duels";
    }

    @Override
    public String route() {
        return "duels";
    }

    @Override
    public DuelsStats nicked() {
        return DuelsStats.nicked();
    }

    @Override
    public DuelsStats error() {
        return DuelsStats.error();
    }

    @Override
    public String cacheFileName() {
        return "cobblify-duels-cache-v1.json";
    }

    // ---- backend player object ----------------------------------------------

    @Override
    public DuelsStats parse(JsonObject root, String requestedName) {
        if (!bool(root, "success", true)) {
            return "NICKED".equals(string(root, "state")) ? DuelsStats.nicked() : DuelsStats.error();
        }

        String state = string(root, "state");
        String displayName = string(root, "displayName");
        if (displayName == null || displayName.isEmpty()) displayName = requestedName;

        if ("NEVER_PLAYED".equals(state)) return DuelsStats.neverPlayed(displayName);
        if ("NICKED".equals(state)) return DuelsStats.nicked();
        if (state != null && !"OK".equals(state)) return DuelsStats.error();

        String rankCode = string(root, "rank");
        JsonObject overall = obj(root, "overall");
        JsonObject o = overall != null ? overall : root;
        // A modesError means the backend could not read the per-mode rows: show overall only.
        boolean modesError = root.has("modesError") && !root.get("modesError").isJsonNull();
        Map<DuelsMode, DuelsStats.ModeStats> modes = modesError ? null : readModes(obj(root, "modes"));
        // Coerce a null rank to "": a fetched rankless account is known non-elevated (as Bed Wars).
        return DuelsStats.ok(displayName, HypixelRanks.prefix(rankCode), rankCode == null ? "" : rankCode,
                number(o, "wins"), number(o, "losses"), number(o, "kills"), number(o, "deaths"), modes);
    }

    /** The page modes present in a {@code modes} object (backend or disk); null when there is none. */
    private static Map<DuelsMode, DuelsStats.ModeStats> readModes(JsonObject modes) {
        if (modes == null) return null;
        Map<DuelsMode, DuelsStats.ModeStats> out = new EnumMap<DuelsMode, DuelsStats.ModeStats>(DuelsMode.class);
        for (DuelsMode m : DuelsMode.pageModes()) {
            JsonObject mo = obj(modes, m.jsonKey());
            if (mo != null) out.put(m, new DuelsStats.ModeStats(number(mo, "wins"), number(mo, "bestWinstreak")));
        }
        return out;
    }

    // ---- disk form ----------------------------------------------------------

    @Override
    public JsonObject toDisk(DuelsStats s) {
        JsonObject o = new JsonObject();
        o.addProperty("state", s.state.name());
        if (s.displayName != null) o.addProperty("displayName", s.displayName);
        o.addProperty("rankPrefix", s.rankPrefix);
        if (s.rankCode != null) o.addProperty("rankCode", s.rankCode);
        if (s.state == StatsState.OK) {
            o.addProperty("wins", s.wins);
            o.addProperty("losses", s.losses);
            o.addProperty("kills", s.kills);
            o.addProperty("deaths", s.deaths);
            if (s.hasModeNumbers()) {
                JsonObject modes = new JsonObject();
                for (Map.Entry<DuelsMode, DuelsStats.ModeStats> e : s.modes().entrySet()) {
                    JsonObject mo = new JsonObject();
                    mo.addProperty("wins", e.getValue().wins);
                    mo.addProperty("bestWinstreak", e.getValue().bestWinstreak);
                    modes.add(e.getKey().jsonKey(), mo);
                }
                o.add("modes", modes);
            }
        }
        return o;
    }

    @Override
    public DuelsStats fromDisk(JsonObject entry) {
        String state = string(entry, "state");
        if (state == null) return null;
        switch (state) {
            case "OK":
                return DuelsStats.ok(string(entry, "displayName"), string(entry, "rankPrefix"),
                        string(entry, "rankCode"), number(entry, "wins"), number(entry, "losses"),
                        number(entry, "kills"), number(entry, "deaths"), readModes(obj(entry, "modes")));
            case "NEVER_PLAYED":
                return DuelsStats.neverPlayed(string(entry, "displayName"));
            case "NICKED":
                return DuelsStats.nicked();
            default:
                return null; // ERROR (never meant to be loaded) or a state this version does not know
        }
    }
}

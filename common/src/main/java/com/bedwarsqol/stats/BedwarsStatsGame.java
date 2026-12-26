package com.bedwarsqol.stats;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import static com.bedwarsqol.stats.ScraperBackendClient.bool;
import static com.bedwarsqol.stats.ScraperBackendClient.number;
import static com.bedwarsqol.stats.ScraperBackendClient.obj;
import static com.bedwarsqol.stats.ScraperBackendClient.string;

/**
 * Bed Wars as a {@link StatsGame}: lookups go to {@code /bedwars/}, a player object parses into
 * {@link BedwarsStats} (overall, the four modes, rank and the optional star), and cache entries are saved to
 * {@code cobblify-stats-cache-v2.json} in the shape that file has always had.
 */
public final class BedwarsStatsGame implements StatsGame<BedwarsStats> {

    public static final BedwarsStatsGame INSTANCE = new BedwarsStatsGame();

    private static final Gson GSON = new GsonBuilder().create();

    private BedwarsStatsGame() {}

    @Override
    public String id() {
        return "bedwars";
    }

    @Override
    public String route() {
        return "bedwars";
    }

    @Override
    public BedwarsStats nicked() {
        return BedwarsStats.nicked();
    }

    @Override
    public BedwarsStats error() {
        return BedwarsStats.error();
    }

    @Override
    public String cacheFileName() {
        // v2: richer entries (rank, per-mode). Old v1 files are abandoned.
        return "cobblify-stats-cache-v2.json";
    }

    @Override
    public JsonObject toDisk(BedwarsStats stats) {
        return GSON.toJsonTree(PersistentEntry.from(stats)).getAsJsonObject();
    }

    @Override
    public BedwarsStats fromDisk(JsonObject entry) {
        PersistentEntry pe = GSON.fromJson(entry, PersistentEntry.class);
        return pe == null ? null : pe.toStats();
    }

    // ---- backend player object ----------------------------------------------

    /** Build a {@link BedwarsStats} from one player object (the single body, or one entry of a batch). */
    @Override
    public BedwarsStats parse(JsonObject root, String requestedName) {
        if (!bool(root, "success", true)) {
            String state = string(root, "state");
            if ("NICKED".equals(state)) return BedwarsStats.nicked();
            return BedwarsStats.error();
        }

        String state = string(root, "state");
        String displayName = string(root, "displayName");
        if (displayName == null || displayName.isEmpty()) displayName = requestedName;

        if ("NEVER_PLAYED".equals(state)) {
            return BedwarsStats.neverPlayed(displayName);
        }
        if ("NICKED".equals(state)) {
            return BedwarsStats.nicked();
        }
        if (state != null && !"OK".equals(state)) {
            return BedwarsStats.error();
        }

        String rankCode = string(root, "rank");
        String rankPrefix = HypixelRanks.prefix(rankCode);
        // Coerce null → "" so a successfully-fetched rankless (Default) account is KNOWN non-elevated,
        // distinct from a null code (old cache / unknown) which forces a denick refetch.
        JsonObject modes = obj(root, "modes");
        BedwarsStats stats = BedwarsStats.ok(
                displayName,
                rankPrefix,
                rankCode == null ? "" : rankCode,
                readOverall(root),
                readMode(modes, "solo"),
                readMode(modes, "doubles"),
                readMode(modes, "threes"),
                readMode(modes, "fours"));
        // Optional star, sent only on fallback-served bodies; absent (0) renders exactly as today.
        int level = number(root, "bedwarsLevel");
        if (level > 0) stats = stats.withLevel(level);
        return stats;
    }

    private static BedwarsStats.ModeStats readMode(JsonObject modes, String key) {
        JsonObject o = obj(modes, key);
        return o == null ? BedwarsStats.ModeStats.EMPTY : modeFrom(o);
    }

    /** Overall stats from the {@code overall} object, falling back to flat top-level fields. */
    private static BedwarsStats.ModeStats readOverall(JsonObject root) {
        JsonObject o = obj(root, "overall");
        return modeFrom(o != null ? o : root);
    }

    private static BedwarsStats.ModeStats modeFrom(JsonObject o) {
        return new BedwarsStats.ModeStats(
                number(o, "finalKills"),
                number(o, "finalDeaths"),
                number(o, "wins"),
                number(o, "losses"),
                number(o, "kills"),
                number(o, "deaths"));
    }

    // ---- disk form ----------------------------------------------------------

    /**
     * Plain DTO for Gson serialization (avoids reflecting over BedwarsStats' final fields). The cache writes the
     * entry's key ({@code uuid}) before these fields and its {@code timestamp} after them.
     */
    private static final class PersistentEntry {
        String state;
        String displayName;
        String rankPrefix;
        String rankCode; // null on entries persisted before this field → provenance UNKNOWN → refetch
        ModeDTO overall;
        ModeDTO solo;
        ModeDTO doubles;
        ModeDTO threes;
        ModeDTO fours;

        static PersistentEntry from(BedwarsStats s) {
            PersistentEntry pe = new PersistentEntry();
            pe.state = s.state.name();
            pe.displayName = s.displayName;
            pe.rankPrefix = s.rankPrefix;
            pe.rankCode = s.rankCode;
            pe.overall = ModeDTO.from(s.overall);
            pe.solo = ModeDTO.from(s.solo);
            pe.doubles = ModeDTO.from(s.doubles);
            pe.threes = ModeDTO.from(s.threes);
            pe.fours = ModeDTO.from(s.fours);
            return pe;
        }

        BedwarsStats toStats() {
            if (state == null) return null;
            switch (state) {
                case "OK":
                    return BedwarsStats.ok(displayName, rankPrefix, rankCode,
                            ModeDTO.toOrEmpty(overall), ModeDTO.toOrEmpty(solo), ModeDTO.toOrEmpty(doubles),
                            ModeDTO.toOrEmpty(threes), ModeDTO.toOrEmpty(fours));
                case "NEVER_PLAYED":
                    return BedwarsStats.neverPlayed(displayName);
                case "NICKED":
                    return BedwarsStats.nicked();
                default:
                    return null;
            }
        }
    }

    /** Per-mode counters for serialization. */
    private static final class ModeDTO {
        int finalKills;
        int finalDeaths;
        int wins;
        int losses;
        int kills;
        int deaths;

        static ModeDTO from(BedwarsStats.ModeStats m) {
            ModeDTO d = new ModeDTO();
            d.finalKills = m.finalKills;
            d.finalDeaths = m.finalDeaths;
            d.wins = m.wins;
            d.losses = m.losses;
            d.kills = m.kills;
            d.deaths = m.deaths;
            return d;
        }

        static BedwarsStats.ModeStats toOrEmpty(ModeDTO d) {
            return d == null ? BedwarsStats.ModeStats.EMPTY
                    : new BedwarsStats.ModeStats(d.finalKills, d.finalDeaths, d.wins, d.losses, d.kills, d.deaths);
        }
    }
}

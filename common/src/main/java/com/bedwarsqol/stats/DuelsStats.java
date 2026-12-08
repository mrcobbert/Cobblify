package com.bedwarsqol.stats;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * One player's Duels stats as the hypixel.net page gives them: overall wins, losses, kills and deaths, and per
 * mode the wins and best winstreak. Per-mode numbers can be missing entirely (the backend could not read them)
 * or for one mode; a surface then shows overall numbers instead of a guessed zero. Immutable.
 */
public final class DuelsStats implements PlayerStats {

    /** One mode's numbers from the page. */
    public static final class ModeStats {
        public final int wins;
        public final int bestWinstreak;

        public ModeStats(int wins, int bestWinstreak) {
            this.wins = wins;
            this.bestWinstreak = bestWinstreak;
        }
    }

    public final StatsState state;
    public final String displayName;
    /** Pre-coloured §-prefixed rank label; empty for no rank. */
    public final String rankPrefix;
    /** Raw forum rank code: {@code ""} = fetched and rankless, null = unknown (as {@link BedwarsStats#rankCode}). */
    public final String rankCode;

    public final int wins;
    public final int losses;
    public final int kills;
    public final int deaths;
    public final double wlr;
    public final double kdr;

    /** Per-mode numbers the backend sent, in page order; empty when it sent none. */
    private final Map<DuelsMode, ModeStats> modes;

    /** Community-reported Urchin tags (in memory only, never persisted); unmodifiable, never null. */
    public final List<UrchinTag> urchinTags;

    private DuelsStats(StatsState state, String displayName, String rankPrefix, String rankCode,
                       int wins, int losses, int kills, int deaths, Map<DuelsMode, ModeStats> modes,
                       List<UrchinTag> urchinTags) {
        this.state = state;
        this.displayName = displayName;
        this.rankPrefix = rankPrefix == null ? "" : rankPrefix;
        this.rankCode = rankCode;
        this.wins = wins;
        this.losses = losses;
        this.kills = kills;
        this.deaths = deaths;
        this.wlr = ratio(wins, losses);
        this.kdr = ratio(kills, deaths);
        EnumMap<DuelsMode, ModeStats> copy = new EnumMap<DuelsMode, ModeStats>(DuelsMode.class);
        if (modes != null) {
            for (Map.Entry<DuelsMode, ModeStats> e : modes.entrySet()) {
                if (e.getKey() != null && e.getKey() != DuelsMode.OVERALL && e.getValue() != null) {
                    copy.put(e.getKey(), e.getValue());
                }
            }
        }
        this.modes = Collections.unmodifiableMap(copy);
        this.urchinTags = urchinTags == null
                ? Collections.<UrchinTag>emptyList()
                : Collections.unmodifiableList(new ArrayList<UrchinTag>(urchinTags));
    }

    public static DuelsStats nicked() {
        return new DuelsStats(StatsState.NICKED, null, "", null, 0, 0, 0, 0, null, null);
    }

    public static DuelsStats error() {
        return new DuelsStats(StatsState.ERROR, null, "", null, 0, 0, 0, 0, null, null);
    }

    public static DuelsStats neverPlayed(String displayName) {
        return new DuelsStats(StatsState.NEVER_PLAYED, displayName, "", null, 0, 0, 0, 0, null, null);
    }

    /** {@code modes} may be null or partial: a mode without an entry has no number. */
    public static DuelsStats ok(String displayName, String rankPrefix, String rankCode,
                                int wins, int losses, int kills, int deaths, Map<DuelsMode, ModeStats> modes) {
        return new DuelsStats(StatsState.OK, displayName, rankPrefix, rankCode, wins, losses, kills, deaths,
                modes, null);
    }

    /** The numbers for {@code mode}, or null when the backend sent none for it (always null for overall). */
    public ModeStats mode(DuelsMode mode) {
        return mode == null ? null : modes.get(mode);
    }

    /** Whether the backend sent numbers for at least one mode. */
    public boolean hasModeNumbers() {
        return !modes.isEmpty();
    }

    /** The per-mode numbers the backend sent, in page order; unmodifiable. */
    public Map<DuelsMode, ModeStats> modes() {
        return modes;
    }

    @Override public StatsState state() { return state; }
    @Override public String displayName() { return displayName; }
    @Override public String rankPrefix() { return rankPrefix; }
    @Override public String rankCode() { return rankCode; }
    @Override public List<UrchinTag> urchinTags() { return urchinTags; }

    /** Same rule as Bed Wars: only an OK account with a known rank code is ELEVATED or NON_ELEVATED. */
    @Override
    public RankProvenance rankProvenance() {
        if (state != StatsState.OK) return RankProvenance.UNKNOWN;
        if (rankCode == null) return RankProvenance.UNKNOWN;
        if (rankCode.isEmpty()) return RankProvenance.NON_ELEVATED;
        return HypixelRanks.isElevated(rankCode) ? RankProvenance.ELEVATED : RankProvenance.NON_ELEVATED;
    }

    @Override
    public DuelsStats withUrchinTags(List<UrchinTag> tags) {
        return new DuelsStats(state, displayName, rankPrefix, rankCode, wins, losses, kills, deaths, modes, tags);
    }

    @Override
    public UrchinTag priorityUrchinTag(long nowMs) {
        return UrchinTag.priority(urchinTags, nowMs);
    }

    private static double ratio(int a, int b) {
        if (b == 0) return a;
        return (double) a / (double) b;
    }
}

package com.bedwarsqol.stats;

import java.util.List;

/**
 * The game-neutral part of one player's stats that every stats surface needs: the lookup outcome, the name
 * and rank to draw, the rank's elevation for the denick backstop, and the community Urchin tags. Each game's
 * stats class implements it beside its own counters ({@link BedwarsStats} is the first).
 */
public interface PlayerStats {

    StatsState state();

    /** The name to draw; null for nicked and error results. */
    String displayName();

    /** Pre-coloured §-prefixed rank label; empty for no rank, never null. */
    String rankPrefix();

    /** Raw forum rank code; {@code ""} = known rankless, null = unknown. */
    String rankCode();

    RankProvenance rankProvenance();

    /** Community-reported Urchin tags (in memory only); unmodifiable, never null. */
    List<UrchinTag> urchinTags();

    /** A copy carrying {@code tags}, of the same concrete type as this one, every other field kept. */
    PlayerStats withUrchinTags(List<UrchinTag> tags);

    /** The highest-severity active Urchin tag at {@code nowMs}, or null when there is none. */
    UrchinTag priorityUrchinTag(long nowMs);
}

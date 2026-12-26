package com.bedwarsqol.stats;

/**
 * Whether this account's rank is known to be elevated (can use /nick), known not to be, or
 * unknown. Used as the denick rank backstop. UNKNOWN forces a fresh lookup rather than a reject,
 * so a warm/old cache entry that predates rank-code persistence is never falsely rejected.
 */
public enum RankProvenance { ELEVATED, NON_ELEVATED, UNKNOWN }

package com.bedwarsqol.game;

import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.stats.BedwarsMode;
import com.bedwarsqol.stats.BedwarsModeDetector;
import com.bedwarsqol.stats.BedwarsStatText;
import com.bedwarsqol.stats.BedwarsStats;
import com.bedwarsqol.stats.BedwarsStatsGame;
import com.bedwarsqol.stats.HypixelContext;
import com.bedwarsqol.stats.StatText;
import com.bedwarsqol.stats.StatsGame;

/**
 * Bed Wars as a {@link GameModule}: a thin adapter over the checks, stats and formatters the stats surfaces called
 * directly before the game seam. Every answer is read live, when a surface asks, from the same
 * {@link HypixelContext} checks (their sidebar grace included).
 */
public final class BedwarsGame implements GameModule {

    public static final BedwarsGame INSTANCE = new BedwarsGame();

    private BedwarsGame() {}

    @Override
    public String id() {
        return "bedwars";
    }

    /** A running match, else a queue, else the Bed Wars sidebar, else none. */
    @Override
    public GamePhase phase() {
        return GameSnapshot.bedwarsPhase(HypixelContext::isInActiveBedwarsGame, HypixelContext::isInBedwarsQueue,
                HypixelContext::isInBedwars);
    }

    /** The first check {@link #phase()} makes, alone: the gate every match-only surface used. */
    @Override
    public boolean inMatch() {
        return HypixelContext.isInActiveBedwarsGame();
    }

    @Override
    public StatsGame<BedwarsStats> stats() {
        return BedwarsStatsGame.INSTANCE;
    }

    /** The hub or a supported Solo / Doubles / 3s / 4s / 4v4 queue or game, as the overlay defines it. */
    @Override
    public boolean alertsAllowed() {
        return HypixelContext.isSupportedBedwarsSurface();
    }

    /** Hypixel masks pings in Bed Wars matches: the tab list hides the column there, as it always did. */
    @Override
    public boolean hidesTabPing() {
        return true;
    }

    @Override
    public StatText text(final ClientSettings cfg) {
        return new BedwarsStatText(new BedwarsStatText.View() {
            public BedwarsMode displayMode() {
                return BedwarsModeDetector.displayMode(cfg);
            }

            public boolean showRank() {
                return cfg.playerStatsShowRank;
            }

            public boolean forced() {
                return BedwarsModeDetector.isForced(cfg);
            }
        });
    }
}

package com.bedwarsqol.game;

import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.feature.DiagLog;
import com.bedwarsqol.stats.DuelsMode;
import com.bedwarsqol.stats.DuelsStatText;
import com.bedwarsqol.stats.DuelsStats;
import com.bedwarsqol.stats.DuelsStatsGame;
import com.bedwarsqol.stats.HypixelContext;
import com.bedwarsqol.stats.HypixelLocationWatch;
import com.bedwarsqol.stats.StatText;
import com.bedwarsqol.stats.StatsGame;
import net.minecraft.client.Minecraft;
import net.minecraft.scoreboard.Score;
import net.minecraft.scoreboard.ScoreObjective;
import net.minecraft.scoreboard.ScorePlayerTeam;
import net.minecraft.scoreboard.Scoreboard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Hypixel Duels as a {@link GameModule}. Once per client tick it hands {@link DuelsPhaseTracker} the server's place
 * for the current world ({@link HypixelLocationWatch#place(Object)}) and the sidebar, only on the exact Hypixel host;
 * every other answer reads the tracker's stored result, and only while {@code mc.theWorld} is still the world that
 * result was computed for (else {@link GamePhase#NONE} and {@link DuelsMode#OVERALL}), so a per-frame caller pays a
 * field read and a world switch is never answered with the old world's phase. Client thread.
 *
 * <p>The tracker's two reports (an unknown mode string; a game world whose sidebar shows no marker) are written to
 * {@link DiagLog} as one line each. The tick swallows its own failures and logs the first one, so a bad read never
 * stops the tick dispatch.
 */
public final class DuelsGame implements GameModule {

    public static final DuelsGame INSTANCE = new DuelsGame();

    private final DuelsPhaseTracker tracker = new DuelsPhaseTracker(new DuelsPhaseTracker.Reports() {
        @Override
        public void noMarker(String modeString, List<String> labels) {
            DiagLog.log("duels: no match marker after " + DuelsPhaseTracker.NO_MARKER_TICKS + " ticks mode="
                    + modeString + " labels=" + labels);
        }

        @Override
        public void unknownMode(String modeString) {
            DiagLog.log("duels: unknown mode " + modeString + ", overall numbers shown");
        }
    });
    private boolean failureLogged;

    private DuelsGame() {}

    /** Per client tick: feeds the tracker on Hypixel; off Hypixel or with no world the phase is none. */
    public void onClientTick(Minecraft mc) {
        try {
            Object world = mc == null ? null : mc.theWorld;
            if (world == null || !HypixelContext.isOnHypixel()) {
                tracker.onTick(null, GamePlace.NONE, null, null);
                return;
            }
            GamePlace place = HypixelLocationWatch.place(world);
            ScoreObjective sidebar = sidebar(mc);
            String title = sidebar == null ? null : sidebar.getDisplayName();
            // Outside Duels the lines are never looked at, so they are not read.
            List<String> lines = DuelsRules.inDuels(place, title)
                    ? sidebarLines(mc, sidebar)
                    : Collections.<String>emptyList();
            tracker.onTick(world, place, title, lines);
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    @Override
    public String id() {
        return "duels";
    }

    @Override
    public GamePhase phase() {
        return current() ? tracker.phase() : GamePhase.NONE;
    }

    @Override
    public boolean inMatch() {
        return phase() == GamePhase.MATCH;
    }

    /** The mode being played in the current world; {@link DuelsMode#OVERALL} in the lobby, outside Duels or unknown. */
    public DuelsMode mode() {
        return current() ? tracker.mode() : DuelsMode.OVERALL;
    }

    @Override
    public StatsGame<DuelsStats> stats() {
        return DuelsStatsGame.INSTANCE;
    }

    /** Duels' text for the mode being played when a line is built, with the rank setting. */
    @Override
    public StatText text(final ClientSettings cfg) {
        return new DuelsStatText(new DuelsStatText.View() {
            public DuelsMode mode() {
                return DuelsGame.this.mode();
            }

            public boolean showRank() {
                return cfg.playerStatsShowRank;
            }
        });
    }

    /** Only real players: a 1-16 character name whose tab entry, if it has one, is not an NPC (version 2). */
    @Override
    public boolean looksUp(String name, UUID tabUuid) {
        return DuelsRules.looksUp(name, tabUuid);
    }

    /** Whether the tracker's answer belongs to the client's world now. */
    private boolean current() {
        Minecraft mc = Minecraft.getMinecraft();
        Object world = mc == null ? null : mc.theWorld;
        return world != null && world == tracker.world();
    }

    private static ScoreObjective sidebar(Minecraft mc) {
        Scoreboard board = mc.theWorld.getScoreboard();
        return board == null ? null : board.getObjectiveInDisplaySlot(1);
    }

    /** The sidebar lines, formatted, top line first (the order the sidebar draws them). */
    private static List<String> sidebarLines(Minecraft mc, ScoreObjective sidebar) {
        if (sidebar == null) return Collections.emptyList();
        Scoreboard board = mc.theWorld.getScoreboard();
        if (board == null) return Collections.emptyList();
        List<Score> scores = new ArrayList<Score>(board.getSortedScores(sidebar));
        Collections.reverse(scores);
        List<String> lines = new ArrayList<String>(scores.size());
        for (Score score : scores) {
            String name = score.getPlayerName();
            lines.add(ScorePlayerTeam.formatPlayerName(board.getPlayersTeam(name), name));
        }
        return lines;
    }

    private void failed(RuntimeException e) {
        if (failureLogged) return;
        failureLogged = true;
        DiagLog.log("duels: tick failed " + e);
    }
}

package com.bedwarsqol.game;

import com.bedwarsqol.feature.DiagLog;
import com.bedwarsqol.feature.HypixelLocationCodec;
import com.bedwarsqol.ornithe.ChatReceivedEvent;
import com.bedwarsqol.stats.HypixelContext;
import com.bedwarsqol.stats.HypixelLocationWatch;
import com.mojang.authlib.GameProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.scoreboard.Score;
import net.minecraft.scoreboard.ScoreObjective;
import net.minecraft.scoreboard.ScorePlayerTeam;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.util.IChatComponent;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The Duels diagnostic trail's Minecraft side (game seam PLAN section 6; removed in cycle 2): hands
 * {@link DuelsProbe} the location events, received chat lines and, when a dump is due, the sidebar and tab list,
 * and writes its lines through one {@link BoundedLog} at {@code ~/.cobblify/duels-probe.log}. Only on the exact
 * Hypixel host. It only reads: it sends nothing, never cancels or edits a chat line, and swallows its own failures
 * so a listener exception cannot stop the chat dispatch. Its events come through {@code ModEvents}, so it hears
 * nothing while a Rewind recording plays. Client thread.
 */
public final class DuelsProbeWatch {

    static final String FILE_NAME = "duels-probe.log";

    private final DuelsProbe probe;
    private boolean failureLogged;

    public DuelsProbeWatch(String version) {
        File dir = new File(System.getProperty("user.home"), ".cobblify");
        final BoundedLog log = new BoundedLog(new File(dir, FILE_NAME), "duels: session Cobblify v" + version);
        probe = new DuelsProbe(new DuelsProbe.Sink() {
            @Override
            public void line(String line) {
                log.log(line);
            }
        });
    }

    public void onLocation(HypixelLocationCodec.Location loc) {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            Object world = mc == null ? null : mc.theWorld;
            if (loc == null || world == null || !HypixelContext.isOnHypixel()) return;
            probe.onLocation(world, now(), loc, sidebarTitle(sidebar(mc)));
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /** Reads the line as the server sent it; the action bar (type 2) is not chat and is skipped. */
    public void onChat(ChatReceivedEvent event) {
        try {
            if (event == null || event.message == null || event.type == 2) return;
            Minecraft mc = Minecraft.getMinecraft();
            Object world = mc == null ? null : mc.theWorld;
            if (world == null || !HypixelContext.isOnHypixel()) return;
            // The place for this same world: a line that arrives after a world switch, before the next tick, must
            // not be judged by the previous world's place.
            probe.onChat(world, now(), HypixelLocationWatch.place(world), sidebarTitle(sidebar(mc)),
                    event.message.getFormattedText());
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    public void onClientTick(Minecraft mc) {
        try {
            Object world = mc == null ? null : mc.theWorld;
            if (world == null || !HypixelContext.isOnHypixel()) return;
            long now = now();
            String due = probe.dueDump(world, now);
            if (due == null) return;
            ScoreObjective sidebar = sidebar(mc);
            String title = sidebarTitle(sidebar);
            GamePlace place = HypixelLocationWatch.place(world);
            if (!DuelsProbe.active(place, title)) return; // skip reading the tab list outside Duels
            probe.dump(world, now, due, place, title, sidebarLines(mc, sidebar), tab(mc));
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    private static long now() {
        return System.nanoTime() / 1000000L;
    }

    private static ScoreObjective sidebar(Minecraft mc) {
        Scoreboard board = mc.theWorld.getScoreboard();
        return board == null ? null : board.getObjectiveInDisplaySlot(1);
    }

    private static String sidebarTitle(ScoreObjective sidebar) {
        return sidebar == null ? null : sidebar.getDisplayName();
    }

    /** The sidebar lines, formatted, top line first (the order the sidebar draws them). */
    private static List<String> sidebarLines(Minecraft mc, ScoreObjective sidebar) {
        List<String> lines = new ArrayList<String>();
        if (sidebar == null) return lines;
        Scoreboard board = mc.theWorld.getScoreboard();
        if (board == null) return lines;
        List<Score> scores = new ArrayList<Score>(board.getSortedScores(sidebar));
        Collections.reverse(scores);
        for (Score score : scores) {
            String name = score.getPlayerName();
            lines.add(ScorePlayerTeam.formatPlayerName(board.getPlayersTeam(name), name));
        }
        return lines;
    }

    private static List<DuelsProbe.TabEntry> tab(Minecraft mc) {
        List<DuelsProbe.TabEntry> entries = new ArrayList<DuelsProbe.TabEntry>();
        NetHandlerPlayClient net = mc.getNetHandler();
        if (net == null) return entries;
        for (NetworkPlayerInfo info : net.getPlayerInfoMap()) {
            if (info == null) continue;
            GameProfile profile = info.getGameProfile();
            IChatComponent display = info.getDisplayName();
            ScorePlayerTeam team = info.getPlayerTeam();
            entries.add(new DuelsProbe.TabEntry(
                    profile == null ? null : profile.getName(),
                    profile == null ? null : profile.getId(),
                    display == null ? null : display.getFormattedText(),
                    team == null ? null : team.getColorPrefix(),
                    team == null ? null : team.getColorSuffix()));
        }
        return entries;
    }

    private void failed(RuntimeException e) {
        if (failureLogged) return;
        failureLogged = true;
        DiagLog.log("duels-probe: read failed " + e);
    }
}

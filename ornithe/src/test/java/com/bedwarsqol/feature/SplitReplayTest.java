package com.bedwarsqol.feature;

import com.bedwarsqol.rewind.RecordingMeta;
import net.minecraft.init.Bootstrap;
import net.minecraft.scoreboard.Score;
import net.minecraft.scoreboard.ScoreObjective;
import net.minecraft.scoreboard.ScorePlayerTeam;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.IChatComponent;
import org.junit.Assume;
import org.junit.Test;

import java.io.File;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import static org.junit.Assert.assertTrue;

/**
 * Split over the user's real team recordings (PLAN Phase 3, TASK A1/A5/A6). Each recording is replayed packet by
 * packet into a {@link RecordingGameView} (real headless scoreboard, entity table, recorded self track), and
 * {@link SplitEngine} is fed exactly as {@link SplitWatch} feeds it: every 4 ticks the in-game gate, every scoreboard
 * team member's board colour, the nearest iron/gold item while the player can learn; on chat the death lines
 * (victim's board colour, the line's first colour code), final kills, reconnects and disconnects. The clock is record
 * time. Which tick of 4 the scan lands on is unknown in a real client, so all four phases run, each its own engine.
 *
 * <p>Asserted, in every game and every phase:
 * <ol>
 *   <li>every teammate non-final death is counted;</li>
 *   <li>from the death line until the teammate is back (prefix restored or player entity back, whichever is later)
 *       the cue is drawn on every tick the player is within {@link SplitEngine#WORLD_RANGE} blocks of the forge;</li>
 *   <li>the two known misses (own death, then a teammate's death while the player's own prefix is grey) show the
 *       crosshair cue at the forge after the player respawns;</li>
 *   <li>the forge locks within 10 s of the game start, on the home forge, once;</li>
 *   <li>every death line parses ({@link SessionChatLine#deathVictim} for non-final,
 *       {@link SessionChatLine#finalKillVictim} for final);</li>
 *   <li>no enemy death is counted; the game start is trusted (the pregame queue board seen for at least
 *       {@link SplitEngine#PREGAME_MIN_MS}, last seen at most {@link SplitEngine#PREGAME_GAP_MAX_MS} before the active
 *       board).</li>
 * </ol>
 *
 * <p>Recordings are player data: they are read from {@code COBBLIFY_SPLIT_RECORDINGS} (default
 * {@value #DEFAULT_DIR}), never copied, and the test is skipped when the folder is absent or empty. Output names
 * players only by role ({@code self}, {@code teammate A}, {@code enemy 3}).
 *
 * <p>Run: {@code cd ornithe && ./gradlew test --tests '*SplitReplay*'}.
 */
public class SplitReplayTest {

    static final String ENV = "COBBLIFY_SPLIT_RECORDINGS";
    static final String DEFAULT_DIR = "/Users/Shared/rewind-test/rewind";
    /** Added to record time (ms) so the engine and the sidebar grace see wall-clock-like values. */
    static final long EPOCH_MS = 1_700_000_000_000L;
    static final int PHASES = 4;
    static final long FORGE_LOCK_MAX_MS = 10_000L;
    /** Own death this long before a teammate's death makes it a "double death" case. */
    static final long DOUBLE_DEATH_MS = 8_000L;
    /** A respawned player entity this close to the home forge counts as the teammate being back. */
    static final double BACK_RANGE = 15.0;
    static final double HOME_LOCK_RANGE = 6.0;
    /**
     * Recording ids (file-name suffixes, no player data) of the two misses {@code research/replay-probe.md} found:
     * own death, then a teammate's death 4.4 s (81aa) and 3.4 s (671d) later. Each must show the structure once.
     */
    static final String[] KNOWN_DOUBLE_DEATH_GAMES = {"81aa", "671d"};

    @Test
    public void splitOverTheRecordedTeamGames() {
        String dir = System.getenv(ENV);
        if (dir == null || dir.isEmpty()) dir = DEFAULT_DIR;
        File[] files = new File(dir).listFiles((d, name) -> name.endsWith(".cbr"));
        Assume.assumeTrue("no .cbr recordings in " + ENV + " (default " + DEFAULT_DIR + ")",
                files != null && files.length > 0);
        Arrays.sort(files);

        PrintStream out = System.out; // Bootstrap may redirect System.out to its log
        Bootstrap.register();
        System.setOut(out);

        List<String> failures = new ArrayList<String>();
        StringBuilder summary = new StringBuilder();
        StringBuilder timeline = new StringBuilder();
        Totals totals = new Totals();
        for (File f : files) {
            Game g = new Game(f);
            if (!g.run()) {
                failures.add(g.id + ": recording cannot be played");
                continue;
            }
            g.check(failures, totals);
            for (String known : KNOWN_DOUBLE_DEATH_GAMES) {
                if (g.id.equals(known) && g.doubleCases != 1) {
                    failures.add(g.id + ": " + g.doubleCases + " own-grey double deaths found, expected the known 1");
                }
            }
            summary.append(g.summary());
            timeline.append(g.timeline());
        }
        out.println("=== split replay: per-game summary (phase 0 shown; assertions over all " + PHASES + " phases)");
        out.print(summary);
        out.println("=== split replay: totals");
        out.println(totals);
        out.println("=== split replay: timelines");
        out.print(timeline);
        assertTrue("the corpus holds teammate deaths", totals.mateDeaths > 0);
        out.println("=== split replay: failures " + failures.size());
        for (String s : failures) out.println("FAIL " + s);
        assertTrue(failures.size() + " failure(s), first: " + (failures.isEmpty() ? "" : failures.get(0)),
                failures.isEmpty());
    }

    // ================================================================== bookkeeping

    static final class Totals {
        int games, mateDeaths, mateCounted, ownDeaths, enemyCounted, coverageTicks, coverageMisses, doubleCases,
                deathLines, unparsed, parserExtras;
        final Map<String, Integer> windowEnds = new TreeMap<String, Integer>();
        final Map<String, Integer> rejected = new TreeMap<String, Integer>();

        @Override
        public String toString() {
            return "games=" + games + " teammate-deaths=" + mateDeaths + " counted=" + mateCounted
                    + " own-deaths=" + ownDeaths + " enemy-counted=" + enemyCounted + " death-lines=" + deathLines
                    + " unparsed=" + unparsed + " non-death-lines-parsed=" + parserExtras + " covered-ticks(<=32 blocks, phase 0)=" + coverageTicks
                    + " uncovered=" + coverageMisses + " own-grey-double-deaths=" + doubleCases
                    + "\nrejected (phase 0, all victims): " + rejected + "\nwindow ends (phase 0): " + windowEnds;
        }
    }

    static void inc(Map<String, Integer> m, String k) {
        Integer v = m.get(k);
        m.put(k, v == null ? 1 : v + 1);
    }

    static String sec(long ms) {
        return String.format(Locale.ROOT, "%+.2fs", ms / 1000.0);
    }

    static double dist(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx, dy = ay - by, dz = az - bz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** One chat line, as the client saw it. Never printed. */
    static final class Line {
        int tick;
        String plain;
        char leading;
        /** First token, a trailing {@code 's} dropped. */
        String token;
        boolean tokenOnRoster;
        boolean finalKill;
        /** Death-shaped by the independent heuristic (see {@link Game#deathShaped}). */
        boolean deathShaped;
        char selfColour;
    }

    static final class PlayerEv {
        int tick;
        String name;
        RecordingGameView.PlayerEvent kind;
        double x, y, z;
    }

    static final class Ev {
        final int tick;
        final SplitEngine.Event e;

        Ev(int tick, SplitEngine.Event e) {
            this.tick = tick;
            this.e = e;
        }
    }

    /** One engine fed on one tick phase, as one SplitWatch would. */
    final class Lane implements SplitEngine.Sink {
        final int phase;
        final Game g;
        final SplitEngine engine = new SplitEngine(this);
        final List<Ev> events = new ArrayList<Ev>();
        byte[] where;
        int lockTick = -1;
        double lockX, lockY, lockZ;
        int relocks;

        Lane(Game g, int phase) {
            this.g = g;
            this.phase = phase;
        }

        @Override
        public void event(SplitEngine.Event e) {
            events.add(new Ev(g.tick, e));
        }

        /** {@code SplitWatch.onChat}, after its action-bar and Hypixel checks (recordings are Hypixel). */
        void chat(String plain, String formatted, long now) {
            RecordingGameView v = g.view;
            String victim = SessionChatLine.deathVictim(plain);
            if (victim != null) {
                engine.onDeathLine(victim, v.isSelf(victim), v.boardColour(victim), SplitRules.leadingColour(formatted),
                        false, now);
                return;
            }
            String finalVictim = SessionChatLine.finalKillVictim(plain);
            if (finalVictim != null) {
                engine.onDeathLine(finalVictim, v.isSelf(finalVictim), v.boardColour(finalVictim),
                        SplitRules.leadingColour(formatted), true, now);
                return;
            }
            GameChatLine line = GameChatLine.parse(plain);
            if (line == null) return;
            switch (line.kind) {
                case RECONNECT:
                    engine.onReconnect(line.name, now);
                    break;
                case DISCONNECT:
                    engine.onDisconnect(line.name, now);
                    break;
                default:
                    break;
            }
        }

        /** {@code SplitWatch.onClientTick} on this lane's ticks (the SplitInbound scan is not Split's cue). */
        void scan(long now, boolean active, boolean pregame) {
            RecordingGameView v = g.view;
            boolean ready = v.board != null && v.selfKnown;
            boolean on = ready && active;
            engine.gate(now, on, ready && !on && pregame);
            if (!ready || !engine.inGame()) return;
            for (ScorePlayerTeam team : v.board.getTeams()) {
                if (team == null) continue;
                for (String name : team.getMembershipCollection()) {
                    if (name == null || name.isEmpty()) continue;
                    char colour = SplitRules.leadingColour(ScorePlayerTeam.formatPlayerName(team, name));
                    engine.observe(name, colour, v.isSelf(name), now);
                }
            }
            if (!engine.hasForge()) learnForge();
        }

        /** {@code SplitWatch.learnForge}. */
        private void learnForge() {
            RecordingGameView v = g.view;
            boolean canLearn = !v.allowFlying && !v.selfInvisible();
            if (!canLearn) return;
            RecordingGameView.ItemEntity nearest = null;
            double best = Double.MAX_VALUE;
            for (RecordingGameView.ItemEntity it : v.items.values()) {
                if (!RecordingGameView.isForgeResource(it.stack)) continue;
                double dx = it.x - v.self.x, dy = it.y - v.self.y, dz = it.z - v.self.z;
                double d = dx * dx + dy * dy + dz * dz;
                if (d < best) {
                    best = d;
                    nearest = it;
                }
            }
            if (nearest == null) return;
            engine.offerResource(canLearn, v.self.x, v.self.y, v.self.z, nearest.x, nearest.y, nearest.z);
        }

        /** Forge-lock bookkeeping after a scan. */
        void trackLock() {
            if (!engine.hasForge()) return;
            if (lockTick < 0) {
                lockTick = g.tick;
                lockX = engine.forgeX();
                lockY = engine.forgeY();
                lockZ = engine.forgeZ();
            } else if (engine.forgeX() != lockX || engine.forgeY() != lockY || engine.forgeZ() != lockZ) {
                relocks++;
            }
        }
    }

    // ================================================================== one game

    final class Game implements RecordingGameView.Listener {
        final File file;
        final String id;
        RecordingGameView view;
        final Lane[] lanes = new Lane[PHASES];
        int tick;
        long nowMs;
        long lastInBedwarsMs = Long.MIN_VALUE / 4;
        int lastWorldId = -1;
        String mode = "?";

        long[] tUs;
        double[] px, py, pz;
        boolean[] canLearn, active, pregame;
        final Map<String, char[]> colours = new HashMap<String, char[]>();
        final List<Line> lines = new ArrayList<Line>();
        final List<PlayerEv> playerEvs = new ArrayList<PlayerEv>();
        final List<double[]> forgeSpawns = new ArrayList<double[]>();

        int startTick = -1, endTick = -1;
        String teamWord;
        final Set<String> mates = new LinkedHashSet<String>();
        final Set<String> roster = new LinkedHashSet<String>();
        final Map<String, String> roles = new LinkedHashMap<String, String>();
        double homeX, homeY, homeZ, homeToSpawn = Double.NaN;
        boolean homeKnown;
        final StringBuilder tl = new StringBuilder();
        final List<String> gameFailures = new ArrayList<String>();
        String startNote = "-";
        String lockNote = "-";

        // checks, for the summary
        int mateDeaths, ownDeaths, enemyDeaths, coverageTicks, coverageMisses, doubleCases, deathLines, unparsed,
                parserExtras;
        final Map<String, Integer> mateRejected = new TreeMap<String, Integer>();
        final Map<String, Integer> enemyOutcome = new TreeMap<String, Integer>();
        final Map<String, Integer> windowEnds = new TreeMap<String, Integer>();
        int mateCounted;

        Game(File file) {
            this.file = file;
            String n = file.getName();
            this.id = n.substring(Math.max(0, n.length() - 8), n.length() - 4);
        }

        boolean run() {
            view = RecordingGameView.open(file, this);
            if (view == null) return false;
            RecordingMeta meta = view.recording().meta();
            if (meta != null && meta.mode != null) mode = meta.mode;
            for (int p = 0; p < PHASES; p++) lanes[p] = new Lane(this, p);
            int n = (int) view.tickCount();
            tUs = new long[n];
            px = new double[n];
            py = new double[n];
            pz = new double[n];
            canLearn = new boolean[n];
            active = new boolean[n];
            pregame = new boolean[n];
            for (Lane l : lanes) l.where = new byte[n];
            long startUs = view.recording().timeline().gameStartUs();
            long endUs = view.recording().timeline().endUs();
            for (int k = 0; k < n; k++) {
                tick = k;
                tUs[k] = view.timeUs(k);
                nowMs = EPOCH_MS + tUs[k] / 1000L;
                view.runTick(k);
                if (startTick < 0 && tUs[k] >= startUs) startTick = k;
                if (endTick < 0 && tUs[k] >= endUs) endTick = k;
                // GameSessionTracker: a new world clears the Bed Wars grace before anyone reads the gate.
                if (view.worldId != lastWorldId) {
                    lastWorldId = view.worldId;
                    lastInBedwarsMs = Long.MIN_VALUE / 4;
                }
                active[k] = isInActiveBedwarsGame();
                pregame[k] = isInBedwarsPregame();
                px[k] = view.self.x;
                py[k] = view.self.y;
                pz[k] = view.self.z;
                canLearn[k] = view.selfKnown && !view.allowFlying && !view.selfInvisible();
                for (Lane l : lanes) {
                    if (k % PHASES == l.phase) {
                        l.scan(nowMs, active[k], pregame[k]);
                        l.trackLock();
                    }
                }
                sampleRoster(k, n);
                for (Lane l : lanes) {
                    // The render passes draw only while the raw gate holds (SplitWatch.onRenderHud/WorldLast).
                    SplitEngine.Cue c = l.engine.cue(nowMs, view.self.x, view.self.y, view.self.z);
                    l.where[k] = (byte) (active[k] ? c.where.ordinal() : 0);
                }
            }
            if (endTick < 0) endTick = n - 1;
            if (startTick < 0) startTick = 0;
            return true;
        }

        /** {@code HypixelContext.isInBedwarsPregame}: the queue board ({@link SplitEngine#isQueueBoard}), no grace. */
        boolean isInBedwarsPregame() {
            if (view.board == null) return false;
            ScoreObjective side = view.board.getObjectiveInDisplaySlot(1);
            if (side == null) return false;
            List<String> rows = new ArrayList<String>();
            for (Score sc : view.board.getSortedScores(side)) {
                ScorePlayerTeam team = view.board.getPlayersTeam(sc.getPlayerName());
                rows.add(EnumChatFormatting.getTextWithoutFormattingCodes(
                        ScorePlayerTeam.formatPlayerName(team, sc.getPlayerName())));
            }
            return SplitEngine.isQueueBoard(EnumChatFormatting.getTextWithoutFormattingCodes(side.getDisplayName()),
                    view.board.getObjectiveInDisplaySlot(2) != null, rows);
        }

        /** {@code HypixelContext.isInActiveBedwarsGame} with record time as the clock. */
        boolean isInActiveBedwarsGame() {
            if (view.board == null) return false;
            ScoreObjective side = view.board.getObjectiveInDisplaySlot(1);
            boolean raw = false;
            if (side != null) {
                String title = EnumChatFormatting.getTextWithoutFormattingCodes(side.getDisplayName());
                String upper = title == null ? "" : title.toUpperCase();
                raw = upper.contains("BED WARS") || upper.contains("BEDWARS");
            }
            boolean inBw;
            if (raw) {
                lastInBedwarsMs = nowMs;
                inBw = true;
            } else {
                inBw = nowMs - lastInBedwarsMs < LobbyExport.SIDEBAR_GRACE_MS;
            }
            return inBw && view.board.getObjectiveInDisplaySlot(2) != null;
        }

        private void sampleRoster(int k, int n) {
            if (view.board == null) return;
            boolean inGame = startTick >= 0 && k >= startTick && (endTick < 0 || k <= endTick);
            ScorePlayerTeam selfTeam = view.selfName == null ? null : view.board.getPlayersTeam(view.selfName);
            if (inGame && teamWord == null && selfTeam != null && tUs[k] >= tUs[startTick] + 5_000_000L) {
                teamWord = word(selfTeam.getRegisteredName());
            }
            for (ScorePlayerTeam team : view.board.getTeams()) {
                for (String name : team.getMembershipCollection()) {
                    String key = name.toLowerCase(Locale.ROOT);
                    char[] c = colours.get(key);
                    if (c == null) colours.put(key, c = new char[n]);
                    c[k] = SplitRules.leadingColour(ScorePlayerTeam.formatPlayerName(team, name));
                    if (inGame) {
                        roster.add(key);
                        if (teamWord != null && word(team.getRegisteredName()).equals(teamWord) && !view.isSelf(name)) {
                            mates.add(key);
                        }
                    }
                }
            }
        }

        // ------------------------------------------------------------ listener

        @Override
        public void worldLoad() {
            for (Lane l : lanes) {
                if (l != null) l.engine.worldLoad(); // SplitWatch.onWorldLoad
            }
        }

        @Override
        public void chat(IChatComponent message, byte type) {
            if (type == 2) return; // action bar
            String plain = EnumChatFormatting.getTextWithoutFormattingCodes(message.getUnformattedText());
            String formatted = message.getFormattedText();
            Line line = new Line();
            line.tick = tick;
            line.plain = plain == null ? "" : plain.trim();
            line.leading = SplitRules.leadingColour(formatted);
            String first = line.plain.isEmpty() ? "" : line.plain.split(" ", 2)[0];
            if (first.endsWith("'s")) first = first.substring(0, first.length() - 2);
            line.token = first;
            line.tokenOnRoster = view.board != null && view.board.getPlayersTeam(first) != null || inTab(first);
            line.finalKill = line.plain.endsWith(" FINAL KILL!");
            line.deathShaped = deathShaped(line);
            line.selfColour = view.boardColour(view.selfName);
            lines.add(line);
            for (Lane l : lanes) l.chat(plain, formatted, nowMs);
        }

        @Override
        public void player(RecordingGameView.PlayerEvent kind, UUID uuid, double x, double y, double z) {
            PlayerEv e = new PlayerEv();
            e.tick = tick;
            String name = view.tabNames.get(uuid);
            e.name = name == null ? null : name.toLowerCase(Locale.ROOT);
            e.kind = kind;
            e.x = x;
            e.y = y;
            e.z = z;
            playerEvs.add(e);
        }

        @Override
        public void forgeItem(double x, double y, double z) {
            forgeSpawns.add(new double[] {x, y, z, tick});
        }

        boolean inTab(String name) {
            for (String n : view.tabNames.values()) if (n.equalsIgnoreCase(name)) return true;
            return false;
        }

        /**
         * The parser-independent death-line shape: a system line (no {@code :} or {@code >}) whose first token is
         * a player (on the board or in the tab list), and which is not one of the other name-first broadcasts.
         */
        boolean deathShaped(Line l) {
            String p = l.plain;
            if (!l.tokenOnRoster || p.indexOf(':') >= 0 || p.indexOf('>') >= 0) return false;
            return !(p.endsWith(" disconnected.") || p.endsWith(" reconnected.") || p.contains(" purchased ")
                    || p.contains(" has joined") || p.contains(" has quit") || p.contains(" was kicked "));
        }

        String word(String team) {
            return team == null ? "" : team.replaceAll("[0-9]+$", "");
        }

        String role(String key) {
            if (key == null) return "?";
            if (view.isSelf(key)) return "self";
            String r = roles.get(key);
            if (r != null) return r;
            if (mates.contains(key)) {
                int n = 0;
                for (String v : roles.values()) if (v.startsWith("teammate")) n++;
                r = "teammate " + (char) ('A' + n);
            } else {
                int n = 0;
                for (String v : roles.values()) if (v.startsWith("enemy")) n++;
                r = "enemy " + (n + 1);
            }
            roles.put(key, r);
            return r;
        }

        long ms(int k) {
            return (tUs[k] - tUs[startTick]) / 1000L;
        }

        long msBetween(int a, int b) {
            return (tUs[b] - tUs[a]) / 1000L;
        }

        // ------------------------------------------------------------ checks

        void check(List<String> failures, Totals totals) {
            for (String m : mates) role(m); // teammates lettered first, in roster order
            findHome();
            checkStartAndForge();
            checkLines();
            checkEnemies();
            for (Ev ev : lanes[0].events) {
                if (ev.e.kind == SplitEngine.Kind.WINDOW_END) inc(windowEnds, ev.e.reason);
                if (ev.e.kind == SplitEngine.Kind.DEATH_REJECTED) inc(totals.rejected, ev.e.reason);
            }
            totals.games++;
            totals.mateDeaths += mateDeaths;
            totals.mateCounted += mateCounted;
            totals.ownDeaths += ownDeaths;
            totals.coverageTicks += coverageTicks;
            totals.coverageMisses += coverageMisses;
            totals.doubleCases += doubleCases;
            totals.deathLines += deathLines;
            totals.unparsed += unparsed;
            totals.parserExtras += parserExtras;
            for (Map.Entry<String, Integer> e : windowEnds.entrySet()) {
                for (int i = 0; i < e.getValue(); i++) inc(totals.windowEnds, e.getKey());
            }
            for (Lane l : lanes) {
                for (Ev ev : l.events) {
                    if (ev.e.kind == SplitEngine.Kind.DEATH_COUNTED && !mates.contains(key(ev.e.name))) {
                        totals.enemyCounted++;
                    }
                }
            }
            for (String f : gameFailures) failures.add(id + ": " + f);
        }

        String key(String name) {
            return name == null ? null : name.toLowerCase(Locale.ROOT);
        }

        /** Home forge: the iron/gold spawn cluster (20+ spawns) nearest the player 2 s after the game start. */
        void findHome() {
            List<double[]> clusters = new ArrayList<double[]>(); // x, y, z, n
            for (double[] s : forgeSpawns) {
                double[] hit = null;
                for (double[] c : clusters) {
                    if (Math.abs(c[0] - s[0]) < 4 && Math.abs(c[1] - s[1]) < 4 && Math.abs(c[2] - s[2]) < 4) {
                        hit = c;
                        break;
                    }
                }
                if (hit == null) clusters.add(new double[] {s[0], s[1], s[2], 1});
                else hit[3]++;
            }
            int k = startTick;
            while (k < tUs.length - 1 && tUs[k] < tUs[startTick] + 2_000_000L) k++;
            double best = Double.MAX_VALUE;
            for (double[] c : clusters) {
                if (c[3] < 20) continue;
                double d = dist(c[0], c[1], c[2], px[k], py[k], pz[k]);
                if (d < best) {
                    best = d;
                    homeX = c[0];
                    homeY = c[1];
                    homeZ = c[2];
                    homeKnown = true;
                }
            }
            homeToSpawn = best;
            if (!homeKnown) gameFailures.add("no home forge cluster found (ground truth)");
        }

        void checkStartAndForge() {
            List<String> locks = new ArrayList<String>();
            for (Lane l : lanes) {
                // (6) trusted game start: the first GAME_START at or after the recorded start's pregame
                // the gate's rise nearest the recorded start (within 10 s before it, up to the game end)
                Ev start = null;
                for (Ev ev : l.events) {
                    if (ev.e.kind == SplitEngine.Kind.GAME_START && ev.tick >= startTick - 200 && ev.tick <= endTick) {
                        start = ev;
                        break;
                    }
                }
                if (start == null) {
                    gameFailures.add("phase " + l.phase + ": no game start");
                } else {
                    if (!"trusted".equals(start.e.reason)) {
                        gameFailures.add("phase " + l.phase + ": game start " + start.e.reason + " " + start.e.detail);
                    }
                    if (l.phase == 0) startNote = start.e.reason + " at " + sec(ms(start.tick)) + " " + start.e.detail;
                }
                // (4) forge lock within 10 s, home, once
                if (l.lockTick < 0) {
                    gameFailures.add("phase " + l.phase + ": forge never locked");
                    continue;
                }
                long after = ms(l.lockTick);
                double dHome = homeKnown ? dist(l.lockX, l.lockY, l.lockZ, homeX, homeY, homeZ) : Double.NaN;
                locks.add(String.format(Locale.ROOT, "%s(%.1f)", sec(after), dHome));
                if (after < 0 || after > FORGE_LOCK_MAX_MS) {
                    gameFailures.add("phase " + l.phase + ": forge locked at " + sec(after) + " from the start");
                }
                if (!(dHome <= HOME_LOCK_RANGE)) {
                    gameFailures.add(String.format(Locale.ROOT, "phase %d: forge locked %.1f blocks from home",
                            l.phase, dHome));
                }
                int lockEvents = 0;
                for (Ev ev : l.events) {
                    if (ev.tick < startTick || ev.tick > endTick) continue;
                    if (ev.e.kind == SplitEngine.Kind.FORGE_LOCK) lockEvents++;
                    if (ev.e.kind == SplitEngine.Kind.RESET && ev.tick > l.lockTick) {
                        gameFailures.add("phase " + l.phase + ": reset " + ev.e.reason + " in game at " + sec(ms(ev.tick)));
                    }
                }
                if (lockEvents != 1 || l.relocks != 0) {
                    gameFailures.add("phase " + l.phase + ": " + lockEvents + " forge locks, " + l.relocks + " relocks");
                }
            }
            lockNote = "lock " + locks + String.format(Locale.ROOT, " home-to-spawn %.1f", homeToSpawn);
        }

        void checkLines() {
            for (int i = 0; i < lines.size(); i++) {
                Line l = lines.get(i);
                if (!l.deathShaped) {
                    if (l.tick >= startTick && l.tick <= endTick && SessionChatLine.deathVictim(l.plain) != null) {
                        parserExtras++;
                        tl.append(String.format(Locale.ROOT, "  %s not a death line, but deathVictim takes its first word"
                                + " (line colour %s): %s%n", sec(ms(l.tick)), l.leading == 0 ? "-" : l.leading, masked(l)));
                    }
                    continue;
                }
                // (5) every death line parses
                deathLines++;
                String victim = SessionChatLine.deathVictim(l.plain);
                String fin = SessionChatLine.finalKillVictim(l.plain);
                boolean ok = l.finalKill
                        ? victim == null && fin != null && fin.equalsIgnoreCase(l.token)
                        : victim != null && victim.equalsIgnoreCase(l.token) && fin == null;
                if (!ok) {
                    unparsed++;
                    gameFailures.add("death line at " + sec(ms(l.tick)) + " (" + role(key(l.token)) + ", "
                            + (l.finalKill ? "final" : "non-final") + ") does not parse: shape=" + shape(l));
                }
                if (l.tick < startTick || l.tick > endTick) continue;
                String key = key(l.token);
                if (view.isSelf(l.token)) {
                    if (!l.finalKill) ownDeaths++;
                    tl.append(String.format(Locale.ROOT, "  %s self %s%n", sec(ms(l.tick)),
                            l.finalKill ? "final" : "death"));
                    continue;
                }
                if (!mates.contains(key)) continue;
                if (l.finalKill) {
                    tl.append(String.format(Locale.ROOT, "  %s %s final%n", sec(ms(l.tick)), role(key)));
                    continue;
                }
                mateDeath(i, l, key);
            }
        }

        /** (1), (2), (3) for one teammate non-final death. */
        void mateDeath(int index, Line l, String key) {
            mateDeaths++;
            int t0 = l.tick;
            // Interval end: the teammate's next line (death, final, disconnect) or the game end cut it short.
            int cut = endTick;
            for (int j = index + 1; j < lines.size(); j++) {
                Line o = lines.get(j);
                if (o.tick > t0 && key.equals(key(o.token)) && (o.deathShaped || o.plain.endsWith(" disconnected."))) {
                    cut = Math.min(cut, o.tick);
                    break;
                }
            }
            // Back: prefix restored after grey, and the player entity back (spawn near home or visible again).
            char[] col = colours.get(key);
            int restore = -1;
            boolean grey = false;
            for (int k = t0; k < Math.min(tUs.length, t0 + 400); k++) {
                char c = col == null ? 0 : col[k];
                if (c == SplitEngine.GREY) grey = true;
                else if (grey && c != 0) {
                    restore = k;
                    break;
                }
            }
            int back = -1;
            for (PlayerEv e : playerEvs) {
                if (e.tick <= t0 || e.tick > t0 + 400 || !key.equals(e.name)) continue;
                boolean spawnHome = e.kind == RecordingGameView.PlayerEvent.SPAWN && msBetween(t0, e.tick) > 1000
                        && homeKnown && dist(e.x, e.y, e.z, homeX, homeY, homeZ) < BACK_RANGE;
                if (spawnHome || e.kind == RecordingGameView.PlayerEvent.VISIBLE) {
                    back = e.tick;
                    break;
                }
            }
            int until = Math.max(restore, back);
            String untilNote;
            if (until < 0) {
                until = t0;
                while (until < tUs.length - 1 && msBetween(t0, until) < SplitEngine.COUNTDOWN_MS) until++;
                untilNote = "no return signal, checked to the countdown";
            } else {
                untilNote = "back " + (back < 0 ? "-" : sec(msBetween(t0, back)))
                        + " restore " + (restore < 0 ? "-" : sec(msBetween(t0, restore)));
            }
            boolean cutShort = cut < until;
            until = Math.min(until, cut);

            String verdict = "counted";
            String rejectNote = "";
            for (Lane ln : lanes) {
                Ev counted = null, rejected = null;
                for (Ev ev : ln.events) {
                    if (ev.tick != t0 || !key.equals(key(ev.e.name))) continue;
                    if (ev.e.kind == SplitEngine.Kind.DEATH_COUNTED) counted = ev;
                    if (ev.e.kind == SplitEngine.Kind.DEATH_REJECTED) rejected = ev;
                }
                if (counted == null) {
                    String why = rejected == null ? "no decision" : rejected.e.reason + " " + rejected.e.detail;
                    gameFailures.add("phase " + ln.phase + ": " + role(key) + " death at " + sec(ms(t0))
                            + " not counted: " + why);
                    if (ln.phase == 0) {
                        verdict = "REJECTED";
                        rejectNote = " (" + why + ")";
                        inc(mateRejected, rejected == null ? "none" : rejected.e.reason);
                    }
                } else if (ln.phase == 0) {
                    mateCounted++;
                    rejectNote = " (" + counted.e.detail + ")";
                }
            }

            // (2) coverage: the cue on every tick within 32 blocks of the forge until the teammate is back
            int near = 0, shown = 0, cross = 0, world = 0;
            String firstMiss = null;
            for (Lane ln : lanes) {
                for (int k = t0; k <= until; k++) {
                    double fx = ln.lockTick >= 0 && ln.lockTick <= k ? ln.lockX : homeX;
                    double fy = ln.lockTick >= 0 && ln.lockTick <= k ? ln.lockY : homeY;
                    double fz = ln.lockTick >= 0 && ln.lockTick <= k ? ln.lockZ : homeZ;
                    if (dist(px[k], py[k], pz[k], fx, fy, fz) > SplitEngine.WORLD_RANGE) continue;
                    boolean on = ln.where[k] != 0;
                    if (ln.phase == 0) {
                        near++;
                        if (on) shown++;
                        if (ln.where[k] == SplitEngine.Where.CROSSHAIR.ordinal()) cross++;
                        if (ln.where[k] == SplitEngine.Where.WORLD.ordinal()) world++;
                        coverageTicks++;
                        if (!on) coverageMisses++;
                    }
                    if (!on && firstMiss == null) {
                        firstMiss = "phase " + ln.phase + " at " + sec(msBetween(t0, k));
                    }
                }
            }
            if (firstMiss != null) {
                gameFailures.add(role(key) + " death at " + sec(ms(t0)) + ": no cue within "
                        + (int) SplitEngine.WORLD_RANGE + " blocks of the forge, first " + firstMiss + " (until "
                        + sec(msBetween(t0, until)) + ")");
            }

            // (3) the known misses: own death shortly before, own prefix grey at the line
            String doubleNote = "";
            int ownDeath = -1;
            for (Line o : lines) {
                if (o.tick >= t0) break;
                if (o.deathShaped && !o.finalKill && view.isSelf(o.token) && msBetween(o.tick, t0) <= DOUBLE_DEATH_MS) {
                    ownDeath = o.tick;
                }
            }
            if (ownDeath >= 0 && l.selfColour == SplitEngine.GREY) {
                doubleCases++;
                int respawn = -1;
                boolean wasDead = false;
                for (int k = ownDeath; k <= until; k++) {
                    if (!canLearn[k]) wasDead = true;
                    else if (wasDead && k >= t0) {
                        respawn = k;
                        break;
                    }
                }
                int atForge = 0, crossAtForge = 0;
                for (Lane ln : lanes) {
                    for (int k = Math.max(respawn, t0); respawn >= 0 && k <= until; k++) {
                        if (ln.lockTick < 0 || ln.lockTick > k) continue;
                        if (dist(px[k], py[k], pz[k], ln.lockX, ln.lockY, ln.lockZ) > SplitEngine.CROSSHAIR_RANGE) continue;
                        atForge++;
                        if (ln.where[k] == SplitEngine.Where.CROSSHAIR.ordinal()) crossAtForge++;
                    }
                }
                doubleNote = String.format(Locale.ROOT, " | OWN-GREY DOUBLE DEATH: own death %s before, respawn %s,"
                                + " crosshair %d/%d at-forge ticks (4 phases)", sec(msBetween(ownDeath, t0)),
                        respawn < 0 ? "-" : sec(msBetween(t0, respawn)), crossAtForge, atForge);
                if (atForge == 0 || crossAtForge != atForge) {
                    gameFailures.add(role(key) + " death at " + sec(ms(t0)) + " (own-grey double death): crosshair "
                            + crossAtForge + "/" + atForge + " at-forge ticks after respawn");
                }
            }

            String windowNote = "";
            for (Ev ev : lanes[0].events) {
                if (ev.tick < t0 || !key.equals(key(ev.e.name))) continue;
                if (ev.e.kind == SplitEngine.Kind.WINDOW_END) {
                    windowNote = " window-end " + ev.e.reason + " " + sec(msBetween(t0, ev.tick));
                    break;
                }
            }
            tl.append(String.format(Locale.ROOT, "  %s %s death: %s%s; %s%s;%s near-forge ticks %d, shown %d"
                            + " (crosshair %d, world %d)%s%n", sec(ms(t0)), role(key), verdict, rejectNote, untilNote,
                    cutShort ? " (cut by next line/game end)" : "", windowNote, near, shown, cross, world, doubleNote));
        }

        /** (6) no enemy death counted; tally enemy outcomes. */
        void checkEnemies() {
            for (Lane ln : lanes) {
                for (Ev ev : ln.events) {
                    String k = key(ev.e.name);
                    if (k == null || mates.contains(k) || view.isSelf(k)) continue;
                    if (ev.e.kind == SplitEngine.Kind.DEATH_COUNTED || ev.e.kind == SplitEngine.Kind.RECONNECT_COUNTED) {
                        gameFailures.add("phase " + ln.phase + ": " + role(k) + " (not a teammate) counted at "
                                + sec(ms(ev.tick)) + ": " + ev.e.detail);
                    }
                    if (ln.phase == 0 && ev.e.kind == SplitEngine.Kind.DEATH_REJECTED) {
                        enemyDeaths++;
                        inc(enemyOutcome, ev.e.reason);
                    }
                }
            }
        }

        /** The line with every tab-list name replaced by its role. */
        String masked(Line l) {
            String t = l.plain;
            for (String nm : view.tabNames.values()) {
                t = t.replaceAll("(?i)(?<![A-Za-z0-9_])" + java.util.regex.Pattern.quote(nm) + "(?![A-Za-z0-9_])",
                        "<" + role(nm.toLowerCase(Locale.ROOT)) + ">");
            }
            return t;
        }

        /** A line's shape with every roster name replaced by its role (for a failure message). */
        String shape(Line l) {
            StringBuilder sb = new StringBuilder();
            for (String tok : l.plain.split(" ")) {
                String bare = tok.replaceAll("('s)?[.!,]*$", "");
                String k = bare.toLowerCase(Locale.ROOT);
                if (roster.contains(k) || colours.containsKey(k)) sb.append('<').append(role(k)).append('>');
                else if (bare.matches("[A-Za-z0-9_]{3,16}") && Character.isUpperCase(bare.charAt(0))) sb.append("<Name?>");
                else sb.append(tok);
                sb.append(' ');
            }
            return sb.toString().trim();
        }

        String summary() {
            int len = (int) (msBetween(startTick, endTick) / 1000L);
            return String.format(Locale.ROOT, "%s %s %ds | start %s | %s | teammates %d: deaths %d counted %d"
                            + " rejected %s | own deaths %d | enemy deaths rejected %s | windows %s | near-forge ticks"
                            + " %d uncovered %d | own-grey double deaths %d | death lines %d unparsed %d | non-death lines the parser"
                            + " takes %d%s%n",
                    id, mode, len, startNote, lockNote, mates.size(), mateDeaths, mateCounted, mateRejected, ownDeaths,
                    enemyOutcome, windowEnds, coverageTicks, coverageMisses, doubleCases, deathLines, unparsed, parserExtras,
                    gameFailures.isEmpty() ? "" : " | FAILURES " + gameFailures.size());
        }

        String timeline() {
            return "game " + id + " " + mode + " (times from the game start)\n" + tl;
        }
    }
}

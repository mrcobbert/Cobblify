package com.bedwarsqol.feature;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The Split module's decisions, with no Minecraft state: clock values and positions are passed in.
 *
 * <p><b>Inputs.</b> On every scan the platform calls {@link #gate} with the raw in-game and pregame signals, then
 * {@link #observe} once per member of every scoreboard team (the whole roster, the player flagged {@code self}).
 * Chat feeds {@link #onDeathLine} (non-final and final), {@link #onReconnect} and {@link #onDisconnect}; a world
 * load calls {@link #worldLoad}. Forge items go to {@link #offerResource} (the {@link SplitRules} learner). Each frame
 * asks {@link #cue} what to draw.
 *
 * <p><b>Team colours.</b> Each name's colour is latched for the game. Hypixel greys ({@code §7}) a dead player's
 * prefix until they respawn, so a grey reading never overwrites a latched colour. A grey-only name becomes a trusted
 * {@code 7} (the 8-team Gray team) only when read in the trusted window: from a game start that followed at least
 * {@link #PREGAME_MIN_MS} of seen pregame queue board in this world ({@link #isQueueBoard}; a false gate with no board
 * is no pregame), last seen at most {@link #PREGAME_GAP_MAX_MS} before the start, until the game's first death line.
 * Any other grey-only name is
 * unknown-grey and never matches. A victim with no latched colour falls back to the death line's colour, then the
 * board colour, when non-grey; one that is on no scoreboard team as well is no player and never counts (Hypixel
 * prints name-first system lines the death-line parser accepts, such as {@code Contents of X's Ender Chest ...}).
 *
 * <p><b>Windows.</b> A counted teammate death opens a window: {@code SPLIT 5..1}, then plain {@code SPLIT} while the
 * teammate's board colour is grey, ending {@link #RESTORE_TAIL_MS} after it comes back; at {@link #NO_GREY_END_MS} if
 * no grey was seen; never past {@link #CAP_MS}. A reconnect of a latched teammate opens the same with the rejoin
 * times. A disconnect or final kill of that teammate cancels theirs. With several open, the one whose countdown ends
 * last gives the number.
 *
 * <p><b>Gate.</b> A false in-game signal resets only after {@link #GATE_GRACE_MS} continuously false.
 *
 * <p><b>Diagnostics.</b> Every decision goes to the {@link Sink} with a reason. Names are raw: the platform masks
 * them before logging.
 */
public final class SplitEngine {

    public static final char GREY = '7';
    public static final long COUNTDOWN_MS = 5_000L;
    public static final long NO_GREY_END_MS = 7_000L;
    public static final long CAP_MS = 12_000L;
    public static final long REJOIN_COUNTDOWN_MS = 10_000L;
    public static final long REJOIN_NO_GREY_END_MS = 12_000L;
    public static final long REJOIN_CAP_MS = 17_000L;
    public static final long RESTORE_TAIL_MS = 1_000L;
    /** Within this (3-D, inclusive) of the forge: above the crosshair. */
    public static final double CROSSHAIR_RANGE = 8.0;
    /** Beyond {@link #CROSSHAIR_RANGE} and within this (inclusive): the world label over the forge. */
    public static final double WORLD_RANGE = 32.0;
    public static final long GATE_GRACE_MS = 3_000L;
    /**
     * The pregame signal must have been true this long, continuously (scan to scan), in this world before a rise
     * counts as a trusted game start.
     */
    public static final long PREGAME_MIN_MS = 3_000L;

    /**
     * The active board must come up within this of the last pregame sighting. Hypixel removes the queue sidebar
     * 0.45-4.0 s before the game board appears (10 of 10 recordings).
     */
    public static final long PREGAME_GAP_MAX_MS = 6_000L;

    private static final long NONE = Long.MIN_VALUE;

    /**
     * The pregame signal's board test, on colour-stripped text: a Bed Wars pregame <b>queue</b> board has a
     * {@code BED WARS} (or {@code BEDWARS}) sidebar with a {@code Mode: <label>} line and no below-name objective. The
     * game's own sidebar has no {@code Mode:} line, so a reconnect board whose sidebar arrives before its below-name
     * objective is never taken for a pregame.
     */
    public static boolean isQueueBoard(String sidebarTitle, boolean belowName, Iterable<String> sidebarLines) {
        if (sidebarTitle == null || sidebarLines == null || belowName) return false;
        String u = sidebarTitle.toUpperCase(Locale.ROOT);
        if (!u.contains("BED WARS") && !u.contains("BEDWARS")) return false;
        for (String line : sidebarLines) {
            if (line == null) continue;
            int i = line.indexOf("Mode:");
            if (i >= 0 && !line.substring(i + 5).trim().isEmpty()) return true;
        }
        return false;
    }

    /** Where the cue is drawn. */
    public enum Where { NONE, CROSSHAIR, WORLD }

    /** What to draw now. */
    public static final class Cue {
        public static final Cue NONE = new Cue(Where.NONE, 0);
        public final Where where;
        /** Countdown seconds left, or 0 for the plain hold. */
        public final int seconds;

        Cue(Where where, int seconds) {
            this.where = where;
            this.seconds = seconds;
        }

        /** {@code "SPLIT n"}, {@code "SPLIT"}, or {@code ""} for {@link Where#NONE}; no formatting codes. */
        public String text() {
            if (where == Where.NONE) return "";
            return seconds > 0 ? "SPLIT " + seconds : "SPLIT";
        }

        @Override
        public String toString() {
            return where + " " + text();
        }
    }

    public enum Kind { GAME_START, DEATH_COUNTED, DEATH_REJECTED, RECONNECT_COUNTED, RECONNECT_REJECTED, WINDOW_END,
        FORGE_LOCK, RESET }

    /** One diagnostic event. {@link #name} is a raw player name (or null). */
    public static final class Event {
        public final Kind kind;
        public final String reason;
        public final String name;
        public final String detail;

        Event(Kind kind, String reason, String name, String detail) {
            this.kind = kind;
            this.reason = reason;
            this.name = name;
            this.detail = detail == null ? "" : detail;
        }

        /** {@code split: <kind> reason=<r> name=<n> <detail>}, for the diagnostic log after masking. */
        public String line() {
            StringBuilder sb = new StringBuilder("split: ").append(kind.name().toLowerCase(Locale.ROOT).replace('_', '-'));
            if (reason != null) sb.append(" reason=").append(reason);
            if (name != null) sb.append(" name=").append(name);
            if (!detail.isEmpty()) sb.append(' ').append(detail);
            return sb.toString();
        }

        @Override
        public String toString() {
            return line();
        }
    }

    public interface Sink {
        void event(Event e);
    }

    private static final class Window {
        final String name;
        final long start;
        final long countdownMs, noGreyEndMs, capMs;
        /** Gray-team teammate: a grey board is their colour, not a respawn signal. */
        final boolean grayTeam;
        boolean greySeen;
        long restoredAt = NONE;

        Window(String name, long start, long countdownMs, long noGreyEndMs, long capMs, boolean grayTeam) {
            this.name = name;
            this.start = start;
            this.countdownMs = countdownMs;
            this.noGreyEndMs = noGreyEndMs;
            this.capMs = capMs;
            this.grayTeam = grayTeam;
        }

        long countdownEnd() {
            return start + countdownMs;
        }

        long end() {
            long cap = start + capMs;
            long e;
            if (restoredAt != NONE) e = Math.max(countdownEnd(), restoredAt + RESTORE_TAIL_MS);
            else if (greySeen) e = cap;
            else e = start + noGreyEndMs;
            return Math.min(e, cap);
        }

        String endReason() {
            long cap = start + capMs;
            if (restoredAt != NONE) return Math.max(countdownEnd(), restoredAt + RESTORE_TAIL_MS) < cap ? "restored" : "cap";
            return greySeen ? "cap" : "fallback";
        }
    }

    private final Sink sink;
    private final SplitRules forge = new SplitRules();
    /** Lower-case name -> latched colour: non-grey, or a trusted {@link #GREY}. */
    private final Map<String, Character> latch = new HashMap<String, Character>();
    /** Lower-case names read only grey outside the trusted window. */
    private final Set<String> unknownGrey = new HashSet<String>();
    private final Map<String, Window> windows = new LinkedHashMap<String, Window>();
    private char ownLatched;
    private boolean ownUnknownGrey;
    private boolean gameOn;
    private boolean trusted;
    /** A world was loaded and no game has started in it yet. */
    private boolean startEligible = true;
    private long falseSince = NONE;
    /** Start of the current unbroken run of scans with the pregame signal true, or {@link #NONE}. */
    private long pregameSince = NONE;
    /** Last scan with the pregame signal true in this world, or {@link #NONE}. */
    private long pregameLast = NONE;
    /** Longest unbroken pregame run in this world (start to the first scan without it). */
    private long pregameLongest;

    public SplitEngine(Sink sink) {
        this.sink = sink;
    }

    /** A world load: forgets everything; the next rise of the gate after a pregame may be a trusted game start. */
    public void worldLoad() {
        reset("world-load");
        startEligible = true;
        falseSince = NONE;
        pregameSince = NONE;
        pregameLast = NONE;
        pregameLongest = 0L;
    }

    /**
     * The raw in-game signal and the pregame signal, once per scan, also outside games. {@code pregame} is positive
     * evidence of a Bed Wars pregame: its queue board is up now ({@link #isQueueBoard}); false whenever the world, the
     * player or the board is missing. A rise is a trusted game start once per world when a pregame run of at least
     * {@link #PREGAME_MIN_MS} was seen and the last pregame scan is at most {@link #PREGAME_GAP_MAX_MS} old. Returns
     * whether this call reset the engine (in-game false for {@link #GATE_GRACE_MS} continuously).
     */
    public boolean gate(long nowMs, boolean inActiveGame, boolean pregame) {
        expire(nowMs);
        if (inActiveGame) {
            if (!gameOn) {
                gameOn = true;
                endPregameRun(nowMs);
                long gap = pregameLast == NONE ? -1L : nowMs - pregameLast;
                trusted = startEligible && pregameLongest >= PREGAME_MIN_MS && gap >= 0 && gap <= PREGAME_GAP_MAX_MS;
                startEligible = false;
                emit(Kind.GAME_START, trusted ? "trusted" : "untrusted", null,
                        "pregame=" + pregameLongest + "ms gap=" + (gap < 0 ? "-" : gap + "ms"));
            }
            falseSince = NONE;
            return false;
        }
        if (!pregame) {
            endPregameRun(nowMs);
        } else {
            if (pregameSince == NONE) pregameSince = nowMs;
            pregameLast = nowMs;
        }
        if (falseSince == NONE) falseSince = nowMs;
        if (gameOn && nowMs - falseSince >= GATE_GRACE_MS) {
            reset("gate-off");
            return true;
        }
        return false;
    }

    /** Whether a game is on: the gate rose and has not been reset since. */
    public boolean inGame() {
        return gameOn;
    }

    /**
     * One roster member's board colour this scan ({@code 0} = none). Ignored outside a game. Updates the latch and the
     * respawn tracking of an open window.
     */
    public void observe(String name, char boardColour, boolean self, long nowMs) {
        expire(nowMs);
        if (!gameOn || name == null) return;
        char c = norm(boardColour);
        if (c == 0) return;
        if (self) {
            if (c != GREY) {
                ownLatched = c;
                ownUnknownGrey = false;
            } else if (ownLatched == 0) {
                if (trusted) {
                    ownLatched = GREY;
                    ownUnknownGrey = false;
                } else {
                    ownUnknownGrey = true;
                }
            }
            return;
        }
        String key = key(name);
        if (c != GREY) {
            latch.put(key, c);
            unknownGrey.remove(key);
        } else if (!latch.containsKey(key)) {
            if (trusted) {
                latch.put(key, GREY);
                unknownGrey.remove(key);
            } else {
                unknownGrey.add(key);
            }
        }
        Window w = windows.get(key);
        if (w != null && !w.grayTeam) {
            if (c == GREY) w.greySeen = true;
            else if (w.greySeen && w.restoredAt == NONE) w.restoredAt = nowMs;
        }
    }

    /**
     * A death line. {@code boardColour} is the victim's live board colour (0 = not on the board), {@code lineColour}
     * the line's first colour code. A final kill cancels that player's window. Returns whether a teammate's
     * non-final death was counted. Outside a game: ignored, not logged (other games have death-shaped lines).
     */
    public boolean onDeathLine(String victim, boolean victimIsSelf, char boardColour, char lineColour,
                               boolean finalKill, long nowMs) {
        expire(nowMs);
        if (victim == null || !gameOn) return false;
        trusted = false; // the game's first death line closes the trusted window
        String key = key(victim);
        if (finalKill) {
            cancel(key, "final", nowMs);
            return false;
        }
        char board = norm(boardColour), line = norm(lineColour);
        String colours = " board=" + show(board) + " line=" + show(line);
        if (victimIsSelf) {
            emit(Kind.DEATH_REJECTED, "self", victim, "own=" + ownText() + colours);
            return false;
        }
        char victimColour = 0;
        String src = null;
        Character l = latch.get(key);
        if (l != null) {
            victimColour = l;
            src = "latch";
        } else if (line != 0 && line != GREY) {
            victimColour = line;
            src = "line";
        } else if (board != 0 && board != GREY) {
            victimColour = board;
            src = "board";
        }
        String victimText = victimColour != 0 ? victimColour + "/" + src : unknownGrey.contains(key) ? "7?" : "-";
        String detail = "victim=" + victimText + " own=" + ownText() + colours;
        if (l == null && board == 0) {
            // On no team and never latched: no player in this game (a system line whose first word the parser took).
            emit(Kind.DEATH_REJECTED, "victim-not-on-board", victim, detail);
            return false;
        }
        char own = ownLatched;
        if (own == 0) {
            emit(Kind.DEATH_REJECTED, "own-colour-unknown", victim, detail);
            return false;
        }
        if (victimColour == 0) {
            emit(Kind.DEATH_REJECTED, "victim-colour-unknown", victim, detail);
            return false;
        }
        if (victimColour != own) {
            emit(Kind.DEATH_REJECTED, "other-team", victim, detail);
            return false;
        }
        Window w = new Window(victim, nowMs, COUNTDOWN_MS, NO_GREY_END_MS, CAP_MS, victimColour == GREY);
        if (board == GREY && !w.grayTeam) w.greySeen = true;
        windows.put(key, w);
        emit(Kind.DEATH_COUNTED, null, victim, detail);
        return true;
    }

    /** {@code X reconnected.}: a latched teammate gets the rejoin window. Returns whether it opened. */
    public boolean onReconnect(String name, long nowMs) {
        expire(nowMs);
        if (name == null || !gameOn) return false;
        String key = key(name);
        Character l = latch.get(key);
        String detail = "victim=" + (l != null ? l + "/latch" : unknownGrey.contains(key) ? "7?" : "-")
                + " own=" + ownText();
        if (ownLatched == 0) {
            emit(Kind.RECONNECT_REJECTED, "own-colour-unknown", name, detail);
            return false;
        }
        if (l == null) {
            emit(Kind.RECONNECT_REJECTED, "victim-colour-unknown", name, detail);
            return false;
        }
        if (l != ownLatched) {
            emit(Kind.RECONNECT_REJECTED, "other-team", name, detail);
            return false;
        }
        windows.put(key, new Window(name, nowMs, REJOIN_COUNTDOWN_MS, REJOIN_NO_GREY_END_MS, REJOIN_CAP_MS,
                l == GREY));
        emit(Kind.RECONNECT_COUNTED, null, name, detail);
        return true;
    }

    /** {@code X disconnected.}: cancels X's window, if open. */
    public void onDisconnect(String name, long nowMs) {
        expire(nowMs);
        if (name == null) return;
        cancel(key(name), "disconnect", nowMs);
    }

    /**
     * One iron/gold item position for the forge learner ({@link SplitRules#offerResource}); only in a game. Returns
     * whether the forge locked now.
     */
    public boolean offerResource(boolean canLearn, double px, double py, double pz, double ix, double iy, double iz) {
        if (!gameOn) return false;
        boolean locked = forge.offerResource(canLearn, px, py, pz, ix, iy, iz);
        if (locked) {
            emit(Kind.FORGE_LOCK, null, null,
                    "at=" + Math.round(ix) + "," + Math.round(iy) + "," + Math.round(iz));
        }
        return locked;
    }

    public boolean hasForge() {
        return forge.hasForge();
    }

    public double forgeX() {
        return forge.forgeX();
    }

    public double forgeY() {
        return forge.forgeY();
    }

    public double forgeZ() {
        return forge.forgeZ();
    }

    /** The player's latched team colour (lower-case), or 0 while unknown. */
    public char ownColour() {
        return ownLatched;
    }

    /** Whether {@code name}'s latched colour equals the player's known colour. */
    public boolean isTeammate(String name) {
        if (name == null || ownLatched == 0) return false;
        Character l = latch.get(key(name));
        return l != null && l == ownLatched;
    }

    /** Whether any teammate's window is open now. */
    public boolean windowOpen(long nowMs) {
        expire(nowMs);
        return !windows.isEmpty();
    }

    /**
     * What to draw at {@code nowMs} with the player at (px, py, pz): nothing without an open window; no forge locked
     * or within {@link #CROSSHAIR_RANGE}: the crosshair cue; up to {@link #WORLD_RANGE}: the world label; else
     * nothing. Ends windows that are due (and logs them).
     */
    public Cue cue(long nowMs, double px, double py, double pz) {
        expire(nowMs);
        Window last = null;
        for (Window w : windows.values()) {
            if (last == null || w.countdownEnd() > last.countdownEnd()) last = w;
        }
        if (last == null) return Cue.NONE;
        Where where;
        if (!forge.hasForge()) {
            where = Where.CROSSHAIR;
        } else {
            double dx = px - forge.forgeX(), dy = py - forge.forgeY(), dz = pz - forge.forgeZ();
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 <= CROSSHAIR_RANGE * CROSSHAIR_RANGE) where = Where.CROSSHAIR;
            else if (d2 <= WORLD_RANGE * WORLD_RANGE) where = Where.WORLD;
            else return Cue.NONE;
        }
        long left = last.countdownEnd() - nowMs;
        int seconds = left > 0 ? (int) ((left + 999L) / 1000L) : 0;
        return new Cue(where, seconds);
    }

    /** Closes the current pregame run at the first scan without the signal, keeping the longest in this world. */
    private void endPregameRun(long nowMs) {
        if (pregameSince == NONE) return;
        pregameLongest = Math.max(pregameLongest, nowMs - pregameSince);
        pregameSince = NONE;
    }

    private void expire(long nowMs) {
        if (windows.isEmpty()) return;
        Iterator<Window> it = windows.values().iterator();
        while (it.hasNext()) {
            Window w = it.next();
            long end = w.end();
            if (nowMs < end) continue;
            it.remove();
            emit(Kind.WINDOW_END, w.endReason(), w.name, "after=" + (end - w.start) + "ms");
        }
    }

    private void cancel(String key, String by, long nowMs) {
        Window w = windows.remove(key);
        if (w == null) return;
        emit(Kind.WINDOW_END, "cancel", w.name, "by=" + by + " after=" + (nowMs - w.start) + "ms");
    }

    private void reset(String reason) {
        emit(Kind.RESET, reason, null, "windows=" + windows.size());
        windows.clear();
        latch.clear();
        unknownGrey.clear();
        ownLatched = 0;
        ownUnknownGrey = false;
        trusted = false;
        gameOn = false;
        forge.reset();
    }

    private String ownText() {
        if (ownLatched != 0) return String.valueOf(ownLatched);
        return ownUnknownGrey ? "7?" : "-";
    }

    private void emit(Kind kind, String reason, String name, String detail) {
        if (sink == null) return;
        try {
            sink.event(new Event(kind, reason, name, detail));
        } catch (Throwable ignored) {
            // a failing sink never breaks a decision
        }
    }

    private static String show(char c) {
        return c == 0 ? "-" : String.valueOf(c);
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    /** A lower-case {@code [0-9a-f]} colour code, or 0. */
    private static char norm(char c) {
        char l = Character.toLowerCase(c);
        return (l >= '0' && l <= '9') || (l >= 'a' && l <= 'f') ? l : 0;
    }
}

package com.bedwarsqol.feature;

import com.bedwarsqol.feature.SplitEngine.Cue;
import com.bedwarsqol.feature.SplitEngine.Event;
import com.bedwarsqol.feature.SplitEngine.Kind;
import com.bedwarsqol.feature.SplitEngine.Where;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Scripted scenarios for {@link SplitEngine}. Times in a script are ms after the game start (or after the rejoin);
 * the timings come from the replay of 10 real team games ({@code research/replay-probe.md}): a dead player's prefix
 * turns grey ~0.5 s after the death line (up to 38 ms before it, 3 of 97), and comes back 5.0-6.0 s after it (7.9 s
 * once, under lag). The home forge sits at (0, 64, 0) and the player stands {@code dist} blocks east of it.
 */
public class SplitEngineTest {

    private static final long T0 = 1_000_000L;
    private static final String ME = "Me";

    /**
     * The event script. {@link #until} advances the clock in 50 ms client ticks: every 200 ms (the adapter's
     * 4-tick scan) the gate and the whole current roster go to the engine, and every tick the cue the player would
     * see is sampled for {@link #cueAt}. {@link #put} changes a board colour from the next scan on.
     */
    private static final class Script {
        final List<Event> events = new ArrayList<Event>();
        final SplitEngine engine = new SplitEngine(new SplitEngine.Sink() {
            @Override
            public void event(Event e) {
                events.add(e);
            }
        });
        final Map<String, Character> roster = new LinkedHashMap<String, Character>();
        final TreeMap<Long, Cue> samples = new TreeMap<Long, Cue>();
        long now;
        boolean gateOn;
        /** The pregame signal: a BED WARS sidebar on the board and no active game. */
        boolean pregameOn;
        double dist = 2.0;
        boolean counted;

        /**
         * World load, {@code pregameMs} of pregame (gate false, pregame sidebar seen), then the game starts at 0 with
         * this roster.
         */
        static Script game(long pregameMs, String... members) {
            Script s = new Script();
            s.put(members);
            s.now = T0 - pregameMs;
            s.engine.worldLoad();
            s.gateOn = false;
            s.pregameOn = true;
            s.scanNow();
            s.until(-50);
            s.gateOn = true;
            s.pregameOn = false;
            s.until(0);
            return s;
        }

        /** A normal game: 10 s of pregame. */
        static Script game(String... members) {
            return game(10_000L, members);
        }

        /** A world load in the middle of a game (reconnect): the gate is already true at the first scan, at 0. */
        static Script rejoin(String... members) {
            Script s = new Script();
            s.put(members);
            s.now = T0;
            s.engine.worldLoad();
            s.gateOn = true;
            s.scanNow();
            s.samples.put(0L, s.cueNow());
            return s;
        }

        /** "Name:c" board colours from the next scan on; colour '-' takes the name off the board. */
        Script put(String... members) {
            for (String m : members) {
                String[] p = m.split(":");
                if (p[1].charAt(0) == '-') roster.remove(p[0]);
                else roster.put(p[0], p[1].charAt(0));
            }
            return this;
        }

        Script gate(boolean on) {
            gateOn = on;
            return this;
        }

        Script pregame(boolean on) {
            pregameOn = on;
            return this;
        }

        Script stand(double blocks) {
            dist = blocks;
            return this;
        }

        /** The player walks over the forge items: the forge locks at (0, 64, 0). */
        Script lockForge() {
            assertTrue("forge locks", engine.offerResource(true, 0, 64, 0, 0, 64, 0));
            return this;
        }

        /** One scan now: the gate, then every roster member ("Me" is the player). */
        Script scanNow() {
            engine.gate(now, gateOn, pregameOn);
            for (Map.Entry<String, Character> m : roster.entrySet()) {
                engine.observe(m.getKey(), m.getValue(), m.getKey().equals(ME), now);
            }
            return this;
        }

        /** Ticks every 50 ms (a scan on every 200 ms) up to {@code ms}, then the clock stands at {@code ms}. */
        Script until(long ms) {
            long target = T0 + ms;
            assertTrue("script time runs forward", target >= now);
            long t = now - Math.floorMod(now - T0, 50L) + 50L;
            for (; t <= target; t += 50L) {
                now = t;
                if (Math.floorMod(t - T0, 200L) == 0) scanNow();
                samples.put(t - T0, cueNow());
            }
            now = target;
            return this;
        }

        /** A death line now: the victim's board colour (0 = not on the board) and the line's leading colour. */
        Script death(String victim, char board, char line) {
            counted = engine.onDeathLine(victim, victim.equals(ME), board, line, false, now);
            return this;
        }

        /** A teammate death line with their real colour on the board and the line. */
        Script death(String victim, char colour) {
            return death(victim, colour, colour);
        }

        Script finalKill(String victim, char colour) {
            engine.onDeathLine(victim, victim.equals(ME), colour, colour, true, now);
            return this;
        }

        Script reconnect(String name) {
            counted = engine.onReconnect(name, now);
            return this;
        }

        Script disconnect(String name) {
            engine.onDisconnect(name, now);
            return this;
        }

        Cue cueNow() {
            return engine.cue(now, dist, 64, 0);
        }

        Cue cueAt(long ms) {
            Cue c = samples.get(ms);
            assertNotNull("no sample at " + ms, c);
            return c;
        }

        Event last(Kind kind) {
            for (int i = events.size() - 1; i >= 0; i--) {
                if (events.get(i).kind == kind) return events.get(i);
            }
            return null;
        }

        int count(Kind kind) {
            int n = 0;
            for (Event e : events) if (e.kind == kind) n++;
            return n;
        }
    }

    private static void assertCue(Where where, String text, Cue cue) {
        assertEquals(where + " " + text, cue.where + " " + cue.text());
    }

    private static void assertNone(Cue cue) {
        assertEquals(Where.NONE, cue.where);
    }

    private static void assertReason(String reason, Event e) {
        assertNotNull("event missing", e);
        assertEquals(reason, e.reason);
    }

    // ---- A1: the two observed misses (own death, own prefix grey, then a teammate death) ----

    /**
     * Own death at 20 s, own prefix grey 0.47 s later; teammate dies {@code gapMs} after; the player respawns at
     * 25 s (spectating 60 blocks off until then) and is at the forge {@code atForgeMs} into the window.
     */
    private static void observedMiss(long gapMs, long atForgeMs, double dist, String expected) {
        Script s = Script.game("Me:e", "Mate:e", "Mate2:e", "Foe:c").lockForge().stand(60);
        s.until(20_000).death(ME, 'e');
        s.until(20_470).put("Me:7");
        long line = 20_000 + gapMs;
        s.until(line).death("Mate", 'e');
        assertTrue("teammate death counts while own prefix is grey", s.counted);
        assertReason(null, s.last(Kind.DEATH_COUNTED));
        s.until(line + 500).put("Mate:7");
        s.until(25_000).stand(40);                    // respawned at base, running to the forge
        s.until(line + atForgeMs).stand(dist);
        s.until(line + atForgeMs + 50);
        assertCue(Where.CROSSHAIR, expected, s.cueAt(line + atForgeMs + 50));
        s.until(25_500).put("Me:e");                  // own prefix back
        s.until(line + 5_500).put("Mate:e").scanNow(); // teammate back
        s.until(line + 6_450);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(line + 6_450));
        s.until(line + 6_500);
        assertNone(s.cueAt(line + 6_500));
        assertReason("restored", s.last(Kind.WINDOW_END));
    }

    @Test
    public void observedMissTeammateDiesThreePointFourSecondsAfterOwnDeath() {
        // at the forge 1.75 s into the window: 3.25 s left -> SPLIT 4 (sampled one tick later: 3.20 s)
        observedMiss(3_400L, 1_750L, 0.9, "SPLIT 4");
    }

    @Test
    public void observedMissTeammateDiesFourPointFourSecondsAfterOwnDeath() {
        // at the forge 0.65 s into the window: 4.30 s left at the sample -> SPLIT 5
        observedMiss(4_400L, 650L, 0.7, "SPLIT 5");
    }

    // ---- A2: the victim's grey prefix lands before their first death line ----

    @Test
    public void victimGreyThirtyEightMsBeforeTheirFirstDeathLineStillCounts() {
        Script s = Script.game("Me:c", "Mate:c", "Foe:9").lockForge();
        s.until(29_962).put("Mate:7").scanNow();      // a scan between the grey update and the line
        s.until(30_000).death("Mate", '7', '7');      // first death line of the game, board and line grey
        assertTrue(s.counted);
        assertTrue(s.last(Kind.DEATH_COUNTED).detail.contains("victim=c/latch"));
        assertCue(Where.CROSSHAIR, "SPLIT 5", s.cueNow());
        // grey was already seen at the line: the window holds past the countdown until the restore
        s.until(35_400);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(35_400));
        s.until(35_450).put("Mate:c").scanNow();
        s.until(36_400);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(36_400));
        s.until(36_450);
        assertNone(s.cueAt(36_450));
        assertReason("restored", s.last(Kind.WINDOW_END));
    }

    // ---- Cold victims ----

    @Test
    public void coldVictimUsesLineColourThenBoardColourElseRejects() {
        Script s = Script.game("Me:c", "Foe:9").lockForge();
        s.until(10_000).death("Late1", '7', 'c');      // on the board (grey), never scanned
        assertTrue("line colour", s.counted);
        assertTrue(s.last(Kind.DEATH_COUNTED).detail.contains("victim=c/line"));
        s.until(11_000).death("Late2", 'c', '7');
        assertTrue("board colour when the line is grey", s.counted);
        assertTrue(s.last(Kind.DEATH_COUNTED).detail.contains("victim=c/board"));
        s.until(12_000).death("Late3", '7', '7');
        assertFalse(s.counted);
        assertReason("victim-colour-unknown", s.last(Kind.DEATH_REJECTED));
        s.until(13_000).death("Late4", '7', '9');
        assertFalse("cold enemy by line colour", s.counted);
        assertReason("other-team", s.last(Kind.DEATH_REJECTED));
    }

    /**
     * A real Hypixel line (replay Phase 3, game a028), green like the player's team: the death-line parser takes its
     * first word as the victim. A name with no latch entry and on no scoreboard team is no player in this game, so
     * its line colour must not count it.
     */
    @Test
    public void aSystemLineWhoseFirstWordIsOnNoTeamNeverCounts() {
        Script s = Script.game("Me:a", "Mate:a", "Foe:c").lockForge();
        String victim = SessionChatLine.deathVictim(
                "Contents of Foe's Ender Chest have been dropped into their fountain.");
        assertEquals("Contents", victim);
        s.until(20_000).death(victim, (char) 0, 'a');
        assertFalse(s.counted);
        assertReason("victim-not-on-board", s.last(Kind.DEATH_REJECTED));
        assertNone(s.cueNow());
        s.until(21_000);
        assertNone(s.cueAt(21_000));
    }

    @Test
    public void deadGreyEnemyNeverCountsForAGrayTeamPlayer() {
        // 8-team game, the player is on Gray: own '7' is trusted from the game-start window
        Script s = Script.game("Me:7", "Foe:9").lockForge();
        s.until(10_000).death("Foe", '9');            // first death: closes the trusted window
        assertFalse(s.counted);
        assertReason("other-team", s.last(Kind.DEATH_REJECTED));
        s.until(15_000).death("Foe", '7', '7');       // latched blue enemy, grey before the line
        assertFalse(s.counted);
        assertReason("other-team", s.last(Kind.DEATH_REJECTED));
        s.until(20_000).put("Ghost:7");               // first seen grey after the window: unknown-grey
        s.until(21_000).death("Ghost", '7', '7');
        assertFalse(s.counted);
        assertReason("victim-colour-unknown", s.last(Kind.DEATH_REJECTED));
        s.until(22_000).death("Cold", '7', '7');      // never seen at all
        assertFalse(s.counted);
        assertReason("victim-colour-unknown", s.last(Kind.DEATH_REJECTED));
        s.until(30_000);
        for (Cue c : s.samples.values()) assertNone(c);
    }

    // ---- Round-2 B1: rejoin mid-game, own and an enemy first scanned grey ----

    @Test
    public void rejoinWithOwnAndEnemyGreyNeverMatches() {
        Script s = Script.rejoin("Me:7");             // rejoined while dead: own prefix grey
        assertReason("untrusted", s.last(Kind.GAME_START));
        s.until(1_000).put("Foe:7").scanNow();        // enemy's grey update, scanned before their line
        s.until(1_038).death("Foe", '7', '9');        // their blue death line
        assertFalse(s.counted);
        assertReason("own-colour-unknown", s.last(Kind.DEATH_REJECTED));
        assertTrue(s.last(Kind.DEATH_REJECTED).detail.contains("own=7?"));
        s.until(1_100).death("Foe2", '7', '7');
        assertFalse(s.counted);
        s.until(8_000);
        for (Cue c : s.samples.values()) assertNone(c);
        assertEquals(0, s.engine.ownColour());
        // once own colour reads for real, teammates count again
        s.until(10_000).put("Me:9", "Mate:9");
        s.until(10_200);
        assertEquals('9', s.engine.ownColour());
        s.until(12_000).death("Mate", '9');
        assertTrue(s.counted);
    }

    // ---- Code review round 1 B1: a trusted start needs a seen pregame, not only a false gate ----

    /**
     * The reviewer's sequence: a reconnect into an ongoing game while the player (Red) is dead, and the active board
     * arrives only 3.2 s after the world load. The false gate in between had no board at all (world, player or
     * sidebar missing), which is no evidence of a pregame, so the start is untrusted and the dead-grey enemy's blue
     * death line never counts.
     */
    @Test
    public void delayedBoardAfterAReconnectIsNoTrustedStart() {
        final List<Event> events = new ArrayList<Event>();
        SplitEngine e = new SplitEngine(new SplitEngine.Sink() {
            @Override
            public void event(Event ev) {
                events.add(ev);
            }
        });
        e.worldLoad();
        for (long t = 0; t < 3_200; t += 200) e.gate(t, false, false);   // no board yet
        e.gate(3_200, true, false);
        e.observe("Self", '7', true, 3_200);
        e.observe("Enemy", '7', false, 3_200);
        assertFalse("enemy death counted", e.onDeathLine("Enemy", false, '7', '9', false, 3_238));
        Event start = null, rejected = null;
        for (Event ev : events) {
            if (ev.kind == Kind.GAME_START) start = ev;
            if (ev.kind == Kind.DEATH_REJECTED) rejected = ev;
        }
        assertReason("untrusted", start);
        assertReason("own-colour-unknown", rejected);
        assertEquals(0, e.ownColour());
        assertFalse(e.windowOpen(3_238));
        assertNone(e.cue(3_238, 0, 64, 0));
    }

    /**
     * A seen queue board whose last sighting is more than {@link SplitEngine#PREGAME_GAP_MAX_MS} before the active
     * board is no evidence for this start.
     */
    @Test
    public void pregameEndingMoreThanSixSecondsBeforeTheStartIsUntrusted() {
        Script s = new Script();
        s.put("Me:7", "Foe:7");
        s.now = T0 - 11_400;
        s.engine.worldLoad();
        s.gate(false).pregame(true).scanNow();
        s.until(-6_250);                              // queue board seen until -6 400 (5 s)
        s.pregame(false).until(-50);                  // then 6.4 s with no board
        s.gate(true).until(0);
        assertReason("untrusted", s.last(Kind.GAME_START));
        assertEquals(0, s.engine.ownColour());
        s.until(38).death("Foe", '7', '9');
        assertFalse(s.counted);
        assertReason("own-colour-unknown", s.last(Kind.DEATH_REJECTED));
    }

    /**
     * Hypixel removes the queue sidebar 0.45-4.0 s before the game board comes up (all 10 recordings): 3 s of queue
     * board, the sidebar gone for 4.0 s, then the active board is a trusted start.
     */
    @Test
    public void queueBoardThenSidebarGoneFourSecondsIsTrusted() {
        Script s = new Script();
        s.put("Me:7", "Gray2:7", "Foe:9");
        s.now = T0 - 7_000;
        s.engine.worldLoad();
        s.gate(false).pregame(true).scanNow();
        s.until(-4_050);                              // queue board -7 000 .. -4 200 (3.0 s to the first scan without)
        s.pregame(false).until(-50);                  // sidebar gone 4.0 s
        s.gate(true).until(0);
        assertReason("trusted", s.last(Kind.GAME_START));
        assertEquals('7', s.engine.ownColour());
        assertTrue(s.engine.isTeammate("Gray2"));
    }

    /**
     * The reconnect board the queue check guards against: the game's BED WARS sidebar (no {@code Mode:} line) is on the
     * board 3.4 s before the below-name objective. That is no queue board, so the start is untrusted and a dead-grey
     * enemy's blue death line never counts.
     */
    @Test
    public void reconnectBoardWithoutModeBeforeBelowNameIsUntrusted() {
        List<String> gameSidebar = Arrays.asList("Diamond II in 0:42", "R Red: \u2714", "B Blue: 1");
        assertFalse(SplitEngine.isQueueBoard("BED WARS", false, gameSidebar));
        Script s = new Script();
        s.put("Me:7", "Foe:7");
        s.now = T0 - 3_400;
        s.engine.worldLoad();
        s.gate(false).pregame(SplitEngine.isQueueBoard("BED WARS", false, gameSidebar)).scanNow();
        s.until(-50);
        s.gate(true).until(0);                        // below-name arrives: active
        assertReason("untrusted", s.last(Kind.GAME_START));
        assertEquals(0, s.engine.ownColour());
        s.until(38).death("Foe", '7', '9');
        assertFalse(s.counted);
        assertReason("own-colour-unknown", s.last(Kind.DEATH_REJECTED));
    }

    @Test
    public void queueBoardIsBedWarsWithAModeLineAndNoBelowName() {
        List<String> queue = Arrays.asList("Map: Lighthouse", "Players: 8/8", "Mode: Doubles",
                "Version: v1.9");
        assertTrue(SplitEngine.isQueueBoard("BED WARS", false, queue));
        assertTrue(SplitEngine.isQueueBoard("bedwars", false, queue));
        assertFalse("below-name: active game", SplitEngine.isQueueBoard("BED WARS", true, queue));
        assertFalse("no Mode line", SplitEngine.isQueueBoard("BED WARS", false,
                Arrays.asList("Map: Lighthouse", "Players: 8/8")));
        assertFalse("empty Mode value", SplitEngine.isQueueBoard("BED WARS", false, Arrays.asList("Mode:")));
        assertFalse("another game", SplitEngine.isQueueBoard("SKYWARS", false, queue));
        assertFalse(SplitEngine.isQueueBoard(null, false, queue));
        assertFalse(SplitEngine.isQueueBoard("BED WARS", false, null));
    }

    @Test
    public void pregameOfThreeSecondsRightBeforeTheStartIsTrusted() {
        Script s = Script.game(3_000L, "Me:7", "Gray2:7");
        assertReason("trusted", s.last(Kind.GAME_START));
        assertEquals('7', s.engine.ownColour());
        Script t = Script.game(2_800L, "Me:7", "Gray2:7");
        assertReason("untrusted", t.last(Kind.GAME_START));
        assertEquals(0, t.engine.ownColour());
    }

    // ---- Gray team: grey is trusted only in the game-start window ----

    @Test
    public void grayTeammateCountsWhenSeenInTheGameStartWindow() {
        Script s = Script.game("Me:7", "Gray2:7", "Foe:9").lockForge();
        assertReason("trusted", s.last(Kind.GAME_START));
        assertTrue(s.engine.isTeammate("Gray2"));
        s.until(20_000).death("Gray2", '7');
        assertTrue(s.counted);
        // a Gray teammate's grey board is not a respawn signal: no hold, ends at +7 s
        s.until(26_950);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(26_950));
        s.until(27_000);
        assertNone(s.cueAt(27_000));
        assertReason("fallback", s.last(Kind.WINDOW_END));
    }

    @Test
    public void grayAfterRejoinIsUnknown() {
        Script s = Script.rejoin("Me:7", "Gray2:7", "Foe:9");
        s.until(5_000).death("Gray2", '7');
        assertFalse(s.counted);
        assertReason("own-colour-unknown", s.last(Kind.DEATH_REJECTED));
        assertFalse(s.engine.isTeammate("Gray2"));
    }

    @Test
    public void grayFirstSeenAfterTheFirstDeathIsUnknown() {
        Script s = Script.game("Me:7", "Foe:9").lockForge();
        s.until(10_000).death("Foe", '9');
        s.until(12_000).put("NewGray:7");
        s.until(13_000).death("NewGray", '7');
        assertFalse(s.counted);
        assertReason("victim-colour-unknown", s.last(Kind.DEATH_REJECTED));
    }

    @Test
    public void shortPregameIsNotATrustedGameStart() {
        Script s = Script.game(1_000L, "Me:7", "Gray2:7");
        assertReason("untrusted", s.last(Kind.GAME_START));
        s.until(5_000).death("Gray2", '7');
        assertFalse(s.counted);
        assertReason("own-colour-unknown", s.last(Kind.DEATH_REJECTED));
    }

    @Test
    public void greyNeverOverwritesALatchedColourInTheTrustedWindow() {
        Script s = Script.game("Me:c", "Mate:c");
        s.until(1_000).put("Mate:7", "Me:7");
        s.until(1_200);
        assertEquals('c', s.engine.ownColour());
        assertTrue(s.engine.isTeammate("Mate"));
    }

    // ---- A5: window timing ----

    @Test
    public void countdownFiveToOneThenHoldsWhileGreyAndEndsOneSecondAfterRestore() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(10_000).death("Mate", 'c');
        assertCue(Where.CROSSHAIR, "SPLIT 5", s.cueNow());
        s.until(10_470).put("Mate:7");
        s.until(10_999);
        assertCue(Where.CROSSHAIR, "SPLIT 5", s.cueNow());
        s.until(11_000);
        assertCue(Where.CROSSHAIR, "SPLIT 4", s.cueNow());
        s.until(14_999);
        assertCue(Where.CROSSHAIR, "SPLIT 1", s.cueNow());
        s.until(15_000);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueNow());
        s.until(15_450).put("Mate:c").scanNow();      // restored 5.45 s after the line
        s.until(16_400);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(16_400));
        assertTrue(s.engine.windowOpen(s.now));
        s.until(16_450);
        assertNone(s.cueAt(16_450));
        assertFalse(s.engine.windowOpen(s.now));
        assertReason("restored", s.last(Kind.WINDOW_END));
    }

    @Test
    public void noGreySeenEndsAtSevenSeconds() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(10_000).death("Mate", 'c');           // grey update missed: board stays red
        s.until(16_950);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(16_950));
        s.until(17_000);
        assertNone(s.cueAt(17_000));
        assertReason("fallback", s.last(Kind.WINDOW_END));
        // a grey reading after the window ended does not reopen it
        s.until(17_400).put("Mate:7");
        s.until(18_000);
        assertNone(s.cueAt(18_000));
    }

    @Test
    public void lagCaseRestoredAtSevenPointNineIsVisibleAtSevenPointFourFive() {
        Script s = Script.game("Me:c", "Mate:c").lockForge().stand(60);
        s.until(10_000).death("Mate", 'c');
        s.until(10_500).put("Mate:7");
        s.until(17_450).stand(1);                     // the player reaches the forge at +7.45 s
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueNow());
        s.until(17_900).put("Mate:c").scanNow();      // teammate's prefix restored at +7.9 s
        s.until(18_850);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(18_850));
        s.until(18_900);
        assertNone(s.cueAt(18_900));
        assertReason("restored", s.last(Kind.WINDOW_END));
    }

    @Test
    public void neverPastTwelveSeconds() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(10_000).death("Mate", 'c');
        s.until(10_500).put("Mate:7");                // stays grey
        s.until(21_950);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(21_950));
        s.until(22_000);
        assertNone(s.cueAt(22_000));
        assertReason("cap", s.last(Kind.WINDOW_END));
    }

    @Test
    public void restoreLateInTheWindowIsCappedAtTwelveSeconds() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(10_000).death("Mate", 'c');
        s.until(10_500).put("Mate:7");
        s.until(21_500).put("Mate:c").scanNow();
        s.until(22_000);
        assertNone(s.cueAt(22_000));
        assertReason("cap", s.last(Kind.WINDOW_END));
    }

    @Test
    public void twoDeathsTheLaterRespawnDrivesTheNumber() {
        Script s = Script.game("Me:c", "A:c", "B:c").lockForge().stand(1);
        s.until(10_000).death("A", 'c');
        s.until(10_500).put("A:7");
        s.until(12_000).death("B", 'c');
        s.until(12_500).put("B:7");
        s.until(13_000);
        assertCue(Where.CROSSHAIR, "SPLIT 4", s.cueAt(13_000));   // B's countdown, not A's SPLIT 2
        s.until(15_500).put("A:c").scanNow();         // A back
        s.until(16_000);
        assertCue(Where.CROSSHAIR, "SPLIT 1", s.cueAt(16_000));
        s.until(17_000);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(17_000));
        s.until(17_500).put("B:c").scanNow();         // B back
        s.until(18_450);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(18_450));
        s.until(18_500);
        assertNone(s.cueAt(18_500));
        assertEquals(2, s.count(Kind.WINDOW_END));
    }

    @Test
    public void reconnectStartsATenSecondCountdown() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(5_000).disconnect("Mate").put("Mate:-");
        assertEquals(0, s.count(Kind.WINDOW_END));
        s.until(30_000).reconnect("Mate");
        assertTrue(s.counted);
        assertCue(Where.CROSSHAIR, "SPLIT 10", s.cueNow());
        s.until(39_999);
        assertCue(Where.CROSSHAIR, "SPLIT 1", s.cueNow());
        s.until(41_950);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(41_950));
        s.until(42_000);
        assertNone(s.cueAt(42_000));
        assertReason("fallback", s.last(Kind.WINDOW_END));
    }

    @Test
    public void reconnectHoldsWhileGreyAndIsCappedAtSeventeenSeconds() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(30_000).reconnect("Mate").put("Mate:7");
        s.until(40_500).put("Mate:c").scanNow();
        s.until(41_450);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(41_450));
        s.until(41_500);
        assertNone(s.cueAt(41_500));
        assertReason("restored", s.last(Kind.WINDOW_END));

        s.until(60_000).reconnect("Mate").put("Mate:7");   // stays grey
        s.until(76_950);
        assertCue(Where.CROSSHAIR, "SPLIT", s.cueAt(76_950));
        s.until(77_000);
        assertNone(s.cueAt(77_000));
        assertReason("cap", s.last(Kind.WINDOW_END));
    }

    @Test
    public void reconnectOfAnEnemyOrAnUnknownNameDoesNothing() {
        Script s = Script.game("Me:c", "Foe:9").lockForge();
        s.until(10_000).reconnect("Foe");
        assertFalse(s.counted);
        assertEquals(Kind.RECONNECT_REJECTED, s.events.get(s.events.size() - 1).kind);
        assertReason("other-team", s.last(Kind.RECONNECT_REJECTED));
        s.until(11_000).reconnect("Nobody");
        assertFalse(s.counted);
        assertReason("victim-colour-unknown", s.last(Kind.RECONNECT_REJECTED));
        assertNone(s.cueNow());
    }

    @Test
    public void disconnectCancelsOnlyThatTeammatesWindow() {
        Script s = Script.game("Me:c", "A:c", "B:c").lockForge();
        s.until(10_000).death("A", 'c');
        s.until(11_000).death("B", 'c');
        s.until(12_000).disconnect("B");
        assertReason("cancel", s.last(Kind.WINDOW_END));
        assertEquals("B", s.last(Kind.WINDOW_END).name);
        assertCue(Where.CROSSHAIR, "SPLIT 3", s.cueNow());   // A's countdown remains
        s.until(13_000).disconnect("A");
        assertNone(s.cueNow());
    }

    @Test
    public void finalKillCancelsThatTeammatesWindow() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(30_000).reconnect("Mate");
        s.until(32_000).finalKill("Mate", 'c');
        assertNone(s.cueNow());
        assertReason("cancel", s.last(Kind.WINDOW_END));
        assertTrue(s.last(Kind.WINDOW_END).detail.contains("final"));
    }

    /**
     * Code review round 1 I1: a possessive cosmetic final ({@code Mate's heart was pierced by ...}) of a teammate who
     * reconnected cancels their window, through the same victim helper the adapter uses.
     */
    @Test
    public void possessiveFinalKillCancelsAReconnectWindow() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(30_000).reconnect("Mate");
        assertTrue(s.counted);
        String victim = SessionChatLine.finalKillVictim("Mate's heart was pierced by Foe. FINAL KILL!");
        assertEquals("Mate", victim);
        s.until(32_000).finalKill(victim, 'c');
        assertNone(s.cueNow());
        assertFalse(s.engine.windowOpen(s.now));
        assertReason("cancel", s.last(Kind.WINDOW_END));
        assertTrue(s.last(Kind.WINDOW_END).detail.contains("by=final"));
    }

    // ---- A3 / A4: where it shows ----

    @Test
    public void nearTheForgeFacingAwayGetsTheCrosshairCueWithoutAnOwnDeath() {
        // report 2: the engine has no facing input, and no own death is needed
        Script s = Script.game("Me:c", "Mate:c").lockForge().stand(3);
        s.until(40_000).death("Mate", 'c');
        assertCue(Where.CROSSHAIR, "SPLIT 5", s.cueNow());
        assertEquals(0, s.count(Kind.DEATH_REJECTED));
    }

    @Test
    public void crosshairWithinEightBlocksWorldLabelToThirtyTwoThenNothing() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(10_000).death("Mate", 'c');
        assertCue(Where.CROSSHAIR, "SPLIT 5", s.engine.cue(s.now, 8.0, 64, 0));
        assertCue(Where.WORLD, "SPLIT 5", s.engine.cue(s.now, 8.01, 64, 0));
        assertCue(Where.WORLD, "SPLIT 5", s.engine.cue(s.now, 32.0, 64, 0));
        assertNone(s.engine.cue(s.now, 32.01, 64, 0));
        assertCue(Where.CROSSHAIR, "SPLIT 5", s.engine.cue(s.now, 0, 72, 0));   // 3-D distance
        assertCue(Where.WORLD, "SPLIT 5", s.engine.cue(s.now, 6, 64, 6));
        s.until(15_200);
        assertCue(Where.WORLD, "SPLIT", s.engine.cue(s.now, 20, 64, 0));
    }

    @Test
    public void noForgeLockedShowsTheCrosshairCue() {
        Script s = Script.game("Me:c", "Mate:c").stand(100);
        assertFalse(s.engine.hasForge());
        s.until(10_000).death("Mate", 'c');
        assertCue(Where.CROSSHAIR, "SPLIT 5", s.cueNow());
    }

    @Test
    public void nothingWithoutAWindow() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(10_000);
        for (Cue c : s.samples.values()) assertNone(c);
        assertEquals("", Cue.NONE.text());
    }

    // ---- Gate grace ----

    @Test
    public void gateOffForTwoPointNineSecondsKeepsEverything() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(10_000).death("Mate", 'c');
        s.until(11_000).gate(false).scanNow();
        s.until(12_000);
        assertCue(Where.CROSSHAIR, "SPLIT 3", s.cueAt(12_000));   // still shown inside the grace
        s.until(13_800);
        s.until(13_900).scanNow();                    // 2.9 s continuously false
        assertEquals(1, s.count(Kind.RESET));         // only the world load
        s.gate(true).until(14_000);                   // the next scan sees the game again
        assertTrue(s.engine.hasForge());
        assertTrue(s.engine.inGame());
        assertCue(Where.CROSSHAIR, "SPLIT 1", s.cueNow());
    }

    @Test
    public void gateOffForThreeSecondsResets() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(10_000).death("Mate", 'c');
        s.until(11_000).gate(false).scanNow();
        s.until(13_800);
        assertTrue(s.engine.hasForge());
        s.until(14_000);                              // 3.0 s continuously false: scan at 14 000 resets
        assertReason("gate-off", s.last(Kind.RESET));
        assertFalse(s.engine.hasForge());
        assertFalse(s.engine.inGame());
        assertNone(s.cueAt(14_000));
        assertEquals(0, s.engine.ownColour());
        // back on in the same world: not a trusted game start
        s.until(15_000).gate(true).scanNow();
        assertReason("untrusted", s.last(Kind.GAME_START));
    }

    @Test
    public void worldLoadResets() {
        Script s = Script.game("Me:c", "Mate:c").lockForge();
        s.until(10_000).death("Mate", 'c');
        s.engine.worldLoad();
        assertReason("world-load", s.last(Kind.RESET));
        assertFalse(s.engine.hasForge());
        assertFalse(s.engine.windowOpen(s.now));
        assertNone(s.cueNow());
    }

    @Test
    public void deathsOutsideAGameAreIgnored() {
        Script s = new Script();
        s.now = T0;
        s.engine.worldLoad();
        s.gate(false).scanNow();
        s.death("Mate", 'c');
        assertFalse(s.counted);
        assertFalse(s.engine.offerResource(true, 0, 64, 0, 0, 64, 0));
        assertNone(s.cueNow());
    }

    // ---- A8: diagnostics ----

    @Test
    public void diagnosticsNameEveryReason() {
        Script s = Script.game("Me:c", "Mate:c", "Foe:9");
        assertReason("world-load", s.last(Kind.RESET));
        assertReason("trusted", s.last(Kind.GAME_START));
        s.until(1_000);
        assertTrue(s.engine.offerResource(true, 0.4, 64, 0.2, 10.4, 64.6, -3.5));
        Event lock = s.last(Kind.FORGE_LOCK);
        assertNotNull(lock);
        assertTrue(lock.line(), lock.line().contains("10,65,-3"));

        s.until(5_000).death("Foe", '9');
        Event r = s.last(Kind.DEATH_REJECTED);
        assertReason("other-team", r);
        assertEquals("Foe", r.name);
        assertTrue(r.detail, r.detail.contains("victim=9/latch") && r.detail.contains("own=c"));
        assertTrue(r.line(), r.line().startsWith("split: "));
        assertTrue(r.line(), r.line().contains("reason=other-team") && r.line().contains("Foe"));

        s.until(6_000).death(ME, 'c');
        assertReason("self", s.last(Kind.DEATH_REJECTED));
        s.until(7_000).death("Ghost", '7', '7');
        assertReason("victim-colour-unknown", s.last(Kind.DEATH_REJECTED));

        s.until(10_000).death("Mate", 'c');
        assertEquals("Mate", s.last(Kind.DEATH_COUNTED).name);
        s.until(17_000);
        assertReason("fallback", s.last(Kind.WINDOW_END));

        s.until(20_000).death("Mate", 'c');
        s.until(20_400).put("Mate:7");
        s.until(25_600).put("Mate:c");                // read at the 25 800 scan
        s.until(26_800);
        assertReason("restored", s.last(Kind.WINDOW_END));

        s.until(30_000).death("Mate", 'c').put("Mate:7");
        s.until(42_000);
        assertReason("cap", s.last(Kind.WINDOW_END));

        s.until(50_000).put("Mate:c");
        s.until(51_000).death("Mate", 'c');
        s.until(52_000).disconnect("Mate");
        assertReason("cancel", s.last(Kind.WINDOW_END));
        assertTrue(s.last(Kind.WINDOW_END).line().contains("reason=cancel"));

        s.until(60_000).gate(false);                  // first false scan at 60 200
        s.until(63_200);
        assertReason("gate-off", s.last(Kind.RESET));
        assertEquals(4, s.count(Kind.WINDOW_END));
    }
}

package com.bedwarsqol.feature;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Pins the Practice dummy rules: Hypixel's melee knockback (measured, see
 * {@code .ai/research/hypixel-melee-knockback-measured.md}), the server's shadow motion, the key and
 * the return home.
 */
public class PracticeRulesTest {

    private static final double EPS = 1.0E-4;
    /** Lifts in the recordings match a shadow-sequence value within this (packets step by 0.000125). */
    private static final double LIFT_TOL = 0.0006;
    /** A recorded sprint hit agrees with a rule when its base speed is within this. */
    private static final double SPEED_TOL = 0.006;

    private static double lookX(double yaw) {
        return -Math.sin(Math.toRadians(yaw));
    }

    private static double lookZ(double yaw) {
        return Math.cos(Math.toRadians(yaw));
    }

    // ---- the rule on synthetic inputs ----

    @Test
    public void standingHitIsPointFourAwayAndPoint3608Up() {
        // Spike E8: owner yaw -15.3, dummy 3 blocks ahead on +z (attacker - victim = (0, -3)).
        double[] v = PracticeRules.meleeKnockback(PracticeRules.GROUND_SHADOW_Y, 0, -3, -15.3, 0);
        assertEquals(0.0, v[0], EPS);
        assertEquals(0.3608, v[1], EPS);
        assertEquals(0.4, v[2], EPS);
        // Away from the attacker's position, not along its look.
        v = PracticeRules.meleeKnockback(PracticeRules.GROUND_SHADOW_Y, 3, 4, 90, 0);
        assertEquals(-0.24, v[0], EPS);
        assertEquals(-0.32, v[2], EPS);
    }

    @Test
    public void sprintAddsPointFiveAlongYawAndPoint07Lift() {
        double[] v = PracticeRules.meleeKnockback(PracticeRules.GROUND_SHADOW_Y, 0, -3, -15.3, 1);
        assertEquals(0.1319, v[0], EPS);
        assertEquals(0.3608 + 0.07, v[1], EPS);
        assertEquals(0.4 + 0.4823, v[2], EPS);
    }

    @Test
    public void spikeVanillaSprintHitDiffersOnlyInTheLift() {
        // The spike ran vanilla 1.8: 0.1319, 0.4608, 0.8823 (lift +0.1). Hypixel's horizontal part is the
        // same; its sprint lift is 0.07, so 0.03 lower.
        double[] v = PracticeRules.meleeKnockback(PracticeRules.GROUND_SHADOW_Y, 0, -3, -15.3, 1);
        assertEquals(0.1319, v[0], EPS);
        assertEquals(0.8823, v[2], EPS);
        assertEquals(0.4608 - 0.03, v[1], EPS);
        assertTrue(Math.abs(v[1] - 0.4608) > 0.029);
    }

    @Test
    public void knockbackLevelsAddPointFiveEachAndOneLift() {
        double[] sprint = PracticeRules.meleeKnockback(PracticeRules.GROUND_SHADOW_Y, 0, -3, 0, 1);
        double[] kb1Sprint = PracticeRules.meleeKnockback(PracticeRules.GROUND_SHADOW_Y, 0, -3, 0, 2);
        double[] kb2Sprint = PracticeRules.meleeKnockback(PracticeRules.GROUND_SHADOW_Y, 0, -3, 0, 3);
        assertEquals(0.9, sprint[2], EPS);
        assertEquals(1.4, kb1Sprint[2], EPS);
        assertEquals(1.9, kb2Sprint[2], EPS);
        assertEquals(0.4308, sprint[1], EPS);
        assertEquals(0.4308, kb1Sprint[1], EPS);
        assertEquals(0.4308, kb2Sprint[1], EPS);
    }

    @Test
    public void liftFollowsTheShadowMotionAndIsCapped() {
        assertEquals(0.4, PracticeRules.meleeKnockback(PracticeRules.JUMP_SHADOW_Y, 0, -3, 0, 0)[1], EPS);
        assertEquals(0.4, PracticeRules.meleeKnockback(0.3332, 0, -3, 0, 0)[1], EPS);
        assertEquals(0.3623, PracticeRules.meleeKnockback(-0.0754, 0, -3, 0, 0)[1], EPS);
        assertEquals(0.47, PracticeRules.meleeKnockback(PracticeRules.JUMP_SHADOW_Y, 0, -3, 0, 1)[1], EPS);
    }

    @Test
    public void attackerOnTheVictimPushesAlongTheLook() {
        double[] v = PracticeRules.meleeKnockback(PracticeRules.GROUND_SHADOW_Y, 0, 0, 90, 0);
        assertEquals(-0.4, v[0], EPS);
        assertEquals(0.0, v[2], EPS);
    }

    // ---- shadow motion ----

    /** Lifts of the shadow sequences: [0] standing, then a jump from lift-off, then a walk off an edge. */
    private static List<Double> jumpSequence(int ticks) {
        List<Double> ys = new ArrayList<Double>();
        double y = PracticeRules.shadowStep(0, true, true, false);
        y = PracticeRules.shadowStep(y, false, true, true);
        for (int i = 0; i < ticks; i++) {
            ys.add(y);
            y = PracticeRules.shadowStep(y, false, false, false);
        }
        return ys;
    }

    private static List<Double> fallSequence(int ticks) {
        List<Double> ys = new ArrayList<Double>();
        double y = PracticeRules.shadowStep(0, true, true, false);
        ys.add(y);
        y = PracticeRules.shadowStep(y, false, true, false);
        for (int i = 1; i < ticks; i++) {
            ys.add(y);
            y = PracticeRules.shadowStep(y, false, false, false);
        }
        return ys;
    }

    private static double lift(double shadowY) {
        return PracticeRules.meleeKnockback(shadowY, 0, -3, 0, 0)[1];
    }

    @Test
    public void shadowStepIsWhatAServerKeepsForARealPlayer() {
        assertEquals(-0.0784, PracticeRules.shadowStep(0.3, true, false, false), 1.0E-9);
        assertEquals(0.42, PracticeRules.shadowStep(-0.0784, false, true, true), 1.0E-9);
        // Falling off an edge is not a jump.
        assertEquals((-0.0784 - 0.08) * 0.98, PracticeRules.shadowStep(-0.0784, false, true, false), 1.0E-9);
        assertEquals((0.42 - 0.08) * 0.98, PracticeRules.shadowStep(0.42, false, false, true), 1.0E-9);
    }

    @Test
    public void shadowSequenceGivesTheRecordedLifts() {
        List<Double> jump = jumpSequence(12);
        List<Double> fall = fallSequence(4);
        assertEquals(0.3608, lift(fall.get(0)), LIFT_TOL);   // standing
        assertEquals(0.4, lift(jump.get(0)), LIFT_TOL);      // rising
        assertEquals(0.3623, lift(jump.get(6)), LIFT_TOL);   // jump ticks 6-9
        assertEquals(0.3237, lift(jump.get(7)), LIFT_TOL);
        assertEquals(0.2861, lift(jump.get(8)), LIFT_TOL);
        assertEquals(0.2491, lift(jump.get(9)), LIFT_TOL);
        assertEquals(0.3224, lift(fall.get(1)), LIFT_TOL);   // fall tick 2
    }

    // ---- recorded Hypixel sprint hits (all 195 of E9) ----

    private static List<double[]> samples() throws IOException {
        InputStream in = PracticeRulesTest.class.getResourceAsStream("/practice/hypixel-melee-samples.csv");
        assertNotNull("fixture missing: practice/hypixel-melee-samples.csv", in);
        List<double[]> rows = new ArrayList<double[]>();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        try {
            String header = null;
            for (String line; (line = r.readLine()) != null; ) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (header == null) {
                    header = line;
                    assertEquals("vx,vy,vz,yaw,yawLo,yawHi,dx,dz", header);
                    continue;
                }
                String[] f = line.split(",");
                assertEquals(line, 8, f.length);
                double[] row = new double[8];
                for (int i = 0; i < 8; i++) row[i] = Double.parseDouble(f[i]);
                rows.add(row);
            }
        } finally {
            r.close();
        }
        return rows;
    }

    private static final int VX = 0, VY = 1, VZ = 2, YAW = 3, YAW_LO = 4, YAW_HI = 5, DX = 6, DZ = 7;

    /** Rows with a yaw in their seen range for which {@code abs(|v - factor * look| - base) <= SPEED_TOL}. */
    private static int agreeing(List<double[]> rows, double factor, double base) {
        int n = 0;
        for (double[] s : rows) {
            for (int i = 0; i <= 400; i++) {
                double yaw = s[YAW_LO] + (s[YAW_HI] - s[YAW_LO]) * i / 400.0;
                double bx = s[VX] - factor * lookX(yaw);
                double bz = s[VZ] - factor * lookZ(yaw);
                if (Math.abs(Math.hypot(bx, bz) - base) <= SPEED_TOL) {
                    n++;
                    break;
                }
            }
        }
        return n;
    }

    @Test
    public void fixtureIsTheWholePopulation() throws IOException {
        assertEquals(195, samples().size());
    }

    @Test
    public void recordedSprintHitsAgreeWithTheConstants() throws IOException {
        List<double[]> rows = samples();
        int rule = agreeing(rows, PracticeRules.SPRINT_SPEED, PracticeRules.BASE_SPEED);
        assertTrue("rule agrees with " + rule + " of " + rows.size(), rule >= 0.85 * rows.size());
        // The statistic tells the constants apart.
        int lowFactor = agreeing(rows, 0.45, PracticeRules.BASE_SPEED);
        int lowBase = agreeing(rows, PracticeRules.SPRINT_SPEED, 0.35);
        assertTrue("factor 0.45 agrees with " + lowFactor, lowFactor < 0.30 * rows.size());
        assertTrue("base 0.35 agrees with " + lowBase, lowBase < 0.30 * rows.size());
    }

    @Test
    public void recordedBasePointsAwayFromTheAttacker() throws IOException {
        List<double[]> rows = samples();
        double[] angles = new double[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            double[] s = rows.get(i);
            double[] plain = PracticeRules.meleeKnockback(PracticeRules.GROUND_SHADOW_Y, s[DX], s[DZ], s[YAW], 0);
            double[] sprint = PracticeRules.meleeKnockback(PracticeRules.GROUND_SHADOW_Y, s[DX], s[DZ], s[YAW], 1);
            // The recorded velocity minus the rule's sprint part, against the rule's own base direction.
            double bx = s[VX] - (sprint[0] - plain[0]);
            double bz = s[VZ] - (sprint[2] - plain[2]);
            double dot = bx * plain[0] + bz * plain[2];
            double cos = dot / (Math.hypot(bx, bz) * Math.hypot(plain[0], plain[2]));
            angles[i] = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, cos))));
        }
        Arrays.sort(angles);
        double median = (angles[(angles.length - 1) / 2] + angles[angles.length / 2]) / 2;
        assertTrue("median angle " + median, median < 5.0);
    }

    @Test
    public void everyRecordedSprintLiftIsOnTheShadowSequence() throws IOException {
        List<Double> lifts = new ArrayList<Double>();
        for (double y : jumpSequence(30)) lifts.add(PracticeRules.meleeKnockback(y, 0, -3, 0, 1)[1]);
        for (double y : fallSequence(30)) lifts.add(PracticeRules.meleeKnockback(y, 0, -3, 0, 1)[1]);
        for (double[] s : samples()) {
            double best = Double.MAX_VALUE;
            for (double l : lifts) best = Math.min(best, Math.abs(l - s[VY]));
            assertTrue("lift " + s[VY] + " off the shadow sequence by " + best, best <= LIFT_TOL);
        }
    }

    // ---- key ----

    @Test
    public void keyActionTruthTable() {
        // practiceOn, hasDummy, aimsAtDummy, hasBlock
        for (boolean dummy : new boolean[]{false, true}) {
            for (boolean aims : new boolean[]{false, true}) {
                for (boolean block : new boolean[]{false, true}) {
                    assertEquals(PracticeRules.KeyAction.NONE, PracticeRules.keyAction(false, dummy, aims, block));
                }
            }
        }
        assertEquals(PracticeRules.KeyAction.NONE, PracticeRules.keyAction(true, false, false, false));
        assertEquals(PracticeRules.KeyAction.PLACE, PracticeRules.keyAction(true, false, false, true));
        assertEquals(PracticeRules.KeyAction.NONE, PracticeRules.keyAction(true, true, false, false));
        assertEquals(PracticeRules.KeyAction.MOVE, PracticeRules.keyAction(true, true, false, true));
        assertEquals(PracticeRules.KeyAction.REMOVE, PracticeRules.keyAction(true, true, true, false));
        assertEquals(PracticeRules.KeyAction.REMOVE, PracticeRules.keyAction(true, true, true, true));
        // Aiming at a dummy that does not exist cannot happen; it falls back to the block.
        assertEquals(PracticeRules.KeyAction.NONE, PracticeRules.keyAction(true, false, true, false));
        assertEquals(PracticeRules.KeyAction.PLACE, PracticeRules.keyAction(true, false, true, true));
    }

    // ---- return home ----

    @Test
    public void shouldReturnTruthTable() {
        assertEquals(30, PracticeRules.RETURN_DELAY_TICKS);
        assertTrue(PracticeRules.shouldReturn(30, 30, false));
        assertTrue(PracticeRules.shouldReturn(100, 40, false));
        assertFalse(PracticeRules.shouldReturn(100, 40, true));
        assertFalse(PracticeRules.shouldReturn(100, 29, false));
        assertFalse(PracticeRules.shouldReturn(29, 40, false));
        assertFalse(PracticeRules.shouldReturn(0, 0, false));
    }

    @Test
    public void longFlightReturnsThirtyTicksAfterLanding() {
        // Last hit at tick 0, lands at tick 45: back home at tick 75, not 45.
        int landing = 45, returned = -1;
        for (int tick = 0; tick <= 200 && returned < 0; tick++) {
            int grounded = tick >= landing ? tick - landing : 0;
            if (PracticeRules.shouldReturn(tick, grounded, false)) returned = tick;
        }
        assertEquals(75, returned);
        // A short combo (landing at tick 10) returns at tick 40.
        landing = 10;
        returned = -1;
        for (int tick = 0; tick <= 200 && returned < 0; tick++) {
            int grounded = tick >= landing ? tick - landing : 0;
            if (PracticeRules.shouldReturn(tick, grounded, false)) returned = tick;
        }
        assertEquals(40, returned);
    }

    // ---- facing ----

    @Test
    public void facingYawLooksAtTheTarget() {
        assertEquals(0.0, PracticeRules.facingYaw(0, 5), EPS);
        assertEquals(90.0, PracticeRules.facingYaw(-5, 0), EPS);
        assertEquals(-90.0, PracticeRules.facingYaw(5, 0), EPS);
        float yaw = PracticeRules.facingYaw(3, -4);
        assertEquals(0.6, lookX(yaw), EPS);
        assertEquals(-0.8, lookZ(yaw), EPS);
    }
}

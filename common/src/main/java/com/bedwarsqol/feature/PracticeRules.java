package com.bedwarsqol.feature;

/**
 * Pure rules behind the Practice dummy: Hypixel's melee knockback, the shadow motion a 1.8 server keeps
 * for a real player, what the Practice key does, and when the dummy walks home. Knockback measured from
 * 614 melee hits in the owner's own Hypixel Bed Wars recordings (2026-11), see
 * {@code .ai/research/hypixel-melee-knockback-measured.md}: vanilla 1.8 knockback with a 0.07 sprint lift.
 * A close fit, not an exact one (169 of 195 recorded sprint hits agree).
 */
public final class PracticeRules {

    /** Horizontal push away from the attacker's position, blocks per tick (Hypixel and vanilla). */
    public static final double BASE_SPEED = 0.4;
    /** Added to half the victim's shadow motion Y, and the cap on the result (Hypixel and vanilla). */
    public static final double BASE_LIFT = 0.4;
    /** Extra push per sprint or Knockback level, along the attacker's yaw (Hypixel and vanilla). */
    public static final double SPRINT_SPEED = 0.5;
    /**
     * Lift added once when sprint or Knockback adds a push (Hypixel; vanilla adds 0.1). Hypixel's
     * Knockback enchant is a guess from 3 samples: +0.5 per level, the same lift.
     */
    public static final double SPRINT_LIFT = 0.07;
    /** Shadow motion Y of a player standing on the ground: {@code (0 - 0.08) * 0.98}. */
    public static final double GROUND_SHADOW_Y = -0.0784;
    /** Shadow motion Y on a lift-off the server takes for a jump ({@code EntityLivingBase.jump}). */
    public static final double JUMP_SHADOW_Y = 0.42;
    /** Vanilla gravity per tick. */
    public static final double GRAVITY = 0.08;
    /** Vanilla vertical drag per tick. */
    public static final double DRAG = 0.98;
    /** The dummy walks home after this many ticks on the ground with no hit (1.5 s). */
    public static final int RETURN_DELAY_TICKS = 30;

    /** What a press of the Practice key does. */
    public enum KeyAction { NONE, PLACE, MOVE, REMOVE }

    private PracticeRules() {
    }

    /**
     * Velocity a melee hit sets on the dummy, {@code {x, y, z}}; it replaces the old motion. {@code dx, dz}
     * = attacker minus victim position; {@code attackerYaw} in degrees (look {@code (-sin, cos)});
     * {@code extra} = (attacker sprinting ? 1 : 0) + Knockback level. The AFK dummy's horizontal shadow
     * motion is zero, so only the Y half of vanilla's "halve the old motion" remains. An attacker standing
     * exactly on the victim pushes along its look.
     */
    public static double[] meleeKnockback(double shadowMotionY, double dx, double dz, double attackerYaw, int extra) {
        double lookX = -Math.sin(Math.toRadians(attackerYaw));
        double lookZ = Math.cos(Math.toRadians(attackerYaw));
        double d = Math.sqrt(dx * dx + dz * dz);
        double x, z;
        if (d < 1.0E-4) {
            x = lookX * BASE_SPEED;
            z = lookZ * BASE_SPEED;
        } else {
            x = -dx / d * BASE_SPEED;
            z = -dz / d * BASE_SPEED;
        }
        double y = Math.min(shadowMotionY / 2 + BASE_LIFT, BASE_LIFT);
        if (extra > 0) {
            x += lookX * SPRINT_SPEED * extra;
            z += lookZ * SPRINT_SPEED * extra;
            y += SPRINT_LIFT;
        }
        return new double[]{x, y, z};
    }

    /**
     * The dummy's next shadow motion Y, as a 1.8 server keeps it for a real player: {@link #GROUND_SHADOW_Y}
     * on the ground, {@link #JUMP_SHADOW_Y} when it leaves the ground moving up (the server takes that for a
     * jump), else gravity and drag.
     */
    public static double shadowStep(double shadowY, boolean onGround, boolean wasOnGround, boolean movedUp) {
        if (onGround) return GROUND_SHADOW_Y;
        if (wasOnGround && movedUp) return JUMP_SHADOW_Y;
        return (shadowY - GRAVITY) * DRAG;
    }

    /**
     * What the key does: nothing with Practice off; remove the dummy when aimed at; otherwise place it on
     * the aimed block, or move it there when one exists; nothing when aiming at neither.
     */
    public static KeyAction keyAction(boolean practiceOn, boolean hasDummy, boolean aimsAtDummy, boolean hasBlock) {
        if (!practiceOn) return KeyAction.NONE;
        if (hasDummy && aimsAtDummy) return KeyAction.REMOVE;
        if (!hasBlock) return KeyAction.NONE;
        return hasDummy ? KeyAction.MOVE : KeyAction.PLACE;
    }

    /**
     * True when the dummy, away from home, has been on the ground {@link #RETURN_DELAY_TICKS} ticks in a row
     * and was not hit in as long. The clock starts at the landing, not at the hit.
     */
    public static boolean shouldReturn(int ticksSinceHit, int groundedTicks, boolean atHome) {
        return !atHome && groundedTicks >= RETURN_DELAY_TICKS && ticksSinceHit >= RETURN_DELAY_TICKS;
    }

    /** Yaw in degrees that looks along ({@code dx, dz}) = target minus position. */
    public static float facingYaw(double dx, double dz) {
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }
}

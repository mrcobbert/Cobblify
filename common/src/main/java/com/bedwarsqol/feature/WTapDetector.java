package com.bedwarsqol.feature;

/**
 * Tells which of the player's hits landed, how many in a row, and which of them a W tap made. The server drops an attacker's sprint on every hit that lands, and the client only says
 * it sprints again after it stopped, so a second hit in a row has no sprint knockback unless the player reset their
 * sprint. A W tap worked when, after a landed hit, forward was let go and sprint started again, and the next hit went
 * out sprinting and landed too.
 *
 * <p>Fed by the client thread: {@link #attack} for every attack sent, then at the end of each client tick
 * {@link #hurtTime} for the player {@link #waitingFor} names (they flash red when the server took a hit) and
 * {@link #tick}. No Minecraft types.
 *
 * <p>Which click of a burst landed is not told by the server, and it matters: a click before the reset has no sprint,
 * one after it does. The flash comes one round trip after the click that landed, so the round trip is learned (the
 * shortest wait seen lately) and the newest click that old is taken. Checked on 11 recorded Hypixel games
 * (2026-12-28): hits called W taps threw the player about as far as an opening sprint hit, while taking the first
 * click of the burst called 40 hits W taps that threw nobody.
 */
public final class WTapDetector {

    /** Ticks a hit player takes no further hit for: 10 on the server, less what two learned times can be off by. */
    static final int HIT_GAP = 8;
    /** The next hit must go out within this many ticks of the last: later it is a new exchange, not a combo. */
    static final int COMBO_TICKS = 40;
    /** The red flash must follow the click within this many ticks. */
    static final int CONFIRM_TICKS = 20;
    /** A flash more than this many ticks after the newest click's round trip is someone else's hit. */
    static final int LATE_TICKS = 2;

    private static final int NEVER = -100000;
    /** Clicks remembered: more than anyone sends in {@link #CONFIRM_TICKS}. */
    private static final int CLICKS = 64;
    private static final int WAITS = 8;

    /** Ticks finished so far; a click at {@code n} went out between the ends of ticks {@code n} and {@code n + 1}. */
    private int now;
    private boolean sprinting;
    private boolean released;
    /** The tick whose end told the server about a sprint that followed a release of forward. */
    private int tapAt = NEVER;

    /** The last hit that landed: when its click went out, and on whom. */
    private int landedAt = NEVER;
    private int landedOn = -1;
    private boolean wTap;
    private int combo;

    /** The clicks on {@link #target}, a ring: when each went out, and the tap it had behind it (NEVER: no sprint). */
    private int target = -1;
    private final int[] clickAt = new int[CLICKS];
    private final int[] clickTap = new int[CLICKS];
    private int clicks;
    /** The target's hurt time when last seen: it counts down, and jumps up when they flash red. */
    private int hurtTime;

    /** The last waits from the first click that could land to the flash, a ring. */
    private final int[] waits = new int[WAITS];
    private int waitCount;

    /** An attack on another player, whose hurt time is {@code hurtTime} now, was sent. */
    public void attack(int entityId, int hurtTime) {
        if (waitingFor() != entityId) {
            target = entityId;
            clicks = 0;
            this.hurtTime = hurtTime;
        }
        clickAt[clicks % CLICKS] = now;
        clickTap[clicks % CLICKS] = sprinting ? tapAt : NEVER;
        clicks++;
    }

    /** The hurt time of the player waited for; true when they just flashed red from the player's own hit. */
    public boolean hurtTime(int hurtTime) {
        boolean flashed = hurtTime > this.hurtTime;
        this.hurtTime = hurtTime;
        return flashed && hurt();
    }

    private boolean hurt() {
        int first = -1;
        for (int i = Math.max(0, clicks - CLICKS); i < clicks && first < 0; i++) {
            int at = clickAt[i % CLICKS];
            if (now - at <= CONFIRM_TICKS && (target != landedOn || at - landedAt >= HIT_GAP)) first = i;
        }
        if (first < 0) return false; // someone else's hit
        int wait = learn(now - clickAt[first % CLICKS]);
        int hit = first;
        for (int i = first; i < clicks && clickAt[i % CLICKS] <= now - wait; i++) hit = i;
        if (now - wait - clickAt[hit % CLICKS] > LATE_TICKS) return false;
        int at = clickAt[hit % CLICKS], tap = clickTap[hit % CLICKS];
        boolean sameFight = at - landedAt <= COMBO_TICKS;
        wTap = tap > landedAt && sameFight;
        combo = (sameFight ? combo : 0) + 1;
        landedAt = at;
        landedOn = target;
        clicks = 0;
        return true;
    }

    /** The last hit that landed came from a W tap that worked. */
    public boolean wTap() {
        return wTap;
    }

    /** The player was hurt: the combo is over. */
    public void hurtSelf() {
        combo = 0;
    }

    /** Hits landed in a row, each within {@link #COMBO_TICKS} of the last, since the player was last hurt. */
    public int combo() {
        return combo;
    }

    /** Remembers this wait and returns the shortest of the last few: the round trip, in ticks. */
    private int learn(int wait) {
        waits[waitCount++ % WAITS] = wait;
        int least = wait;
        for (int i = 0; i < Math.min(waitCount, WAITS); i++) least = Math.min(least, waits[i]);
        return least;
    }

    /**
     * The end of a client tick.
     *
     * @param forward   the forward key is down
     * @param sprinting the player sprints, as the server was told this tick
     */
    public void tick(boolean forward, boolean sprinting) {
        now++;
        if (!forward) released = true;
        if (sprinting && !this.sprinting && released) tapAt = now;
        if (sprinting) released = false;
        this.sprinting = sprinting;
    }

    /** The player whose {@link #hurtTime} to pass, or -1: the last one attacked, while a flash can still come. */
    public int waitingFor() {
        return clicks == 0 || now - clickAt[(clicks - 1) % CLICKS] > CONFIRM_TICKS ? -1 : target;
    }

    /** A new world: nothing carries over. The round trip neither: a practice dummy answers at once, a server does not. */
    public void reset() {
        now = clicks = hurtTime = combo = waitCount = 0;
        sprinting = released = wTap = false;
        tapAt = landedAt = NEVER;
        landedOn = target = -1;
    }
}

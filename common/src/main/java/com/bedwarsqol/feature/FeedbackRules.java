package com.bedwarsqol.feature;

/**
 * The Feedback module's choices: what plays and what shows when a technique lands. The sounds are the game's own. Each
 * plays together with the hit player's hurt sound (about 3 kHz, 40 ms), so each sits away from it: Ding and Snap
 * above, Thump far below. (Measured from the 1.8.9 sound files.)
 */
public final class FeedbackRules {

    public static final boolean DEFAULT_ENABLED = false;
    public static final boolean DEFAULT_W_TAP = true;

    /** The sound choices, in the settings' order; 0 is none. */
    private static final String[] SOUNDS = {"Off", "Ding", "Snap", "Thump"};
    private static final String[] SOUND_EVENTS = {null, "random.successful_hit", "note.snare", "note.bd"};
    private static final float[] SOUND_PITCHES = {0f, 1.25f, 1.5f, 1.1f};
    public static final int DEFAULT_SOUND = 1;

    public static final int VISUAL_OFF = 0;
    /** Four short diagonals around the crosshair. */
    public static final int VISUAL_MARKER = 1;
    /** The technique's name under the crosshair. */
    public static final int VISUAL_TEXT = 2;
    /** The left and right screen edges light up. */
    public static final int VISUAL_GLOW = 3;
    /** The count of the combo pops off the hit player ({@link ComboPop}); in the world, so it has no time here. */
    public static final int VISUAL_COMBO = 4;
    private static final String[] VISUALS = {"Off", "Marker", "Text", "Glow", "Combo"};
    private static final int[] VISUAL_MS = {0, 300, 600, 350, 0};
    public static final int DEFAULT_VISUAL = VISUAL_OFF;

    /** A major scale, in semitones. */
    private static final int[] SCALE = {0, 2, 4, 5, 7, 9, 11, 12};

    private FeedbackRules() {
    }

    public static String[] sounds() {
        return SOUNDS.clone();
    }

    public static String[] visuals() {
        return VISUALS.clone();
    }

    /** A stored sound choice, or the default when it is none of them. */
    public static int cleanSound(int sound) {
        return sound < 0 || sound >= SOUNDS.length ? DEFAULT_SOUND : sound;
    }

    /** A stored visual choice, or the default when it is none of them. */
    public static int cleanVisual(int visual) {
        return visual < 0 || visual >= VISUALS.length ? DEFAULT_VISUAL : visual;
    }

    /** The vanilla sound event of a choice; null for Off. */
    public static String soundEvent(int sound) {
        return SOUND_EVENTS[cleanSound(sound)];
    }

    public static float soundPitch(int sound) {
        return SOUND_PITCHES[cleanSound(sound)];
    }

    /** The pitch with the Combo visual: it starts lower and climbs a major scale, one note per step, for an octave. */
    public static float comboPitch(int sound, int combo) {
        int note = SCALE[Math.max(0, Math.min(SCALE.length, combo) - 1)];
        return Math.min(2f, soundPitch(sound) * 0.7f * (float) Math.pow(2, note / 12.0));
    }

    /** How strong a HUD visual is {@code ageMs} after it started: full for the first third, then a fade to 0. */
    public static float strength(int visual, long ageMs) {
        int length = VISUAL_MS[cleanVisual(visual)];
        if (ageMs < 0 || ageMs >= length) return 0f;
        float hold = length / 3f;
        return ageMs <= hold ? 1f : 1f - (ageMs - hold) / (length - hold);
    }
}

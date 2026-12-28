package com.bedwarsqol.feature;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class FeedbackRulesTest {

    @Test
    public void everySoundButOffHasAnEventAndAPitchTheGamePlays() {
        String[] sounds = FeedbackRules.sounds();
        assertEquals("Off and three to choose from", 4, sounds.length);
        assertNull(FeedbackRules.soundEvent(0));
        for (int i = 1; i < sounds.length; i++) {
            assertNotNull(sounds[i], FeedbackRules.soundEvent(i));
            float pitch = FeedbackRules.soundPitch(i);
            assertTrue(sounds[i], pitch >= 0.5f && pitch <= 2f);
        }
    }

    @Test
    public void aStoredChoiceOutsideTheListIsTheDefault() {
        for (int bad : new int[]{-1, 5, 99, Integer.MIN_VALUE}) {
            assertEquals(FeedbackRules.DEFAULT_SOUND, FeedbackRules.cleanSound(bad));
            assertEquals(FeedbackRules.DEFAULT_VISUAL, FeedbackRules.cleanVisual(bad));
        }
        for (int i = 0; i < FeedbackRules.sounds().length; i++) assertEquals(i, FeedbackRules.cleanSound(i));
        for (int i = 0; i < FeedbackRules.visuals().length; i++) assertEquals(i, FeedbackRules.cleanVisual(i));
    }

    @Test
    public void aVisualHoldsThenFadesToNothing() {
        assertEquals(0f, FeedbackRules.strength(FeedbackRules.VISUAL_OFF, 0), 0f);
        for (int v : new int[]{FeedbackRules.VISUAL_MARKER, FeedbackRules.VISUAL_TEXT, FeedbackRules.VISUAL_GLOW}) {
            assertEquals(1f, FeedbackRules.strength(v, 0), 0f);
            assertEquals(1f, FeedbackRules.strength(v, 90), 0f);
            float last = 1f;
            for (long t = 0; t < 700; t += 10) {
                float s = FeedbackRules.strength(v, t);
                assertTrue(s >= 0f && s <= last);
                last = s;
            }
            assertEquals(0f, FeedbackRules.strength(v, 600), 0f);
            assertEquals("a clock set back", 0f, FeedbackRules.strength(v, -5), 0f);
        }
        assertEquals("drawn in the world instead", 0f, FeedbackRules.strength(FeedbackRules.VISUAL_COMBO, 0), 0f);
    }

    @Test
    public void theComboClimbsOneNoteAStepForAnOctave() {
        for (int sound = 1; sound < FeedbackRules.sounds().length; sound++) {
            float last = 0f;
            for (int combo = 1; combo <= 7; combo++) {
                float pitch = FeedbackRules.comboPitch(sound, combo);
                assertTrue(FeedbackRules.sounds()[sound] + " " + combo, pitch > last && pitch >= 0.5f && pitch <= 2f);
                last = pitch;
            }
            assertEquals(FeedbackRules.comboPitch(sound, 8), FeedbackRules.comboPitch(sound, 50), 0f);
        }
    }
}

package com.bedwarsqol.config;

import com.google.gson.Gson;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The dev builds' one "Feedback" module becomes Combo Counter and W Tap Sound, each as it was set. */
public class ComboCounterMigrationTest {

    private static final Gson GSON = new Gson();

    private static ClientSettings load(String json) {
        ClientSettings c = GSON.fromJson(json, ClientSettings.class);
        c.sanitize();
        return c;
    }

    private static void is(ClientSettings c, boolean counter, boolean sound, int size) {
        assertEquals("counter", counter, c.comboCounter);
        assertEquals("sound", sound, c.wTapSound);
        assertEquals("size", size, c.comboSize);
        assertTrue("the W key showed whatever was set", c.comboWTaps);
        String saved = GSON.toJson(c);
        assertFalse("the old keys are gone", saved.contains("feedback") || saved.contains("fbWTap") || saved.contains("fbCombo"));
    }

    @Test
    public void whatWasOnStaysOn() {
        is(load("{\"feedback\":true,\"fbWTap\":true,\"fbCombo\":true,\"fbComboSize\":100}"), true, true, 100);
        is(load("{\"feedback\":true,\"fbWTap\":false,\"fbCombo\":true,\"fbComboSize\":40}"), true, false, 40);
        is(load("{\"feedback\":true,\"fbWTap\":true,\"fbCombo\":false,\"fbComboSize\":100}"), false, true, 100);
        is(load("{\"feedback\":true,\"fbWTap\":true}"), true, true, 50);
    }

    @Test
    public void whoNeverHadItStartsWithTheDefaults() {
        is(load("{}"), false, false, 50);
        is(load("{\"feedback\":false,\"fbWTap\":true,\"fbCombo\":true,\"fbComboSize\":100}"), false, false, 50);
        is(load("{\"feedback\":false,\"fbWTap\":true,\"fbCombo\":true,\"fbComboSize\":35}"), false, false, 35);
    }

    @Test
    public void aLaterChoiceIsNotUndone() {
        ClientSettings c = load("{\"feedback\":true,\"fbWTap\":true,\"fbCombo\":true,\"fbComboSize\":100}");
        c.wTapSound = false;
        c.comboSize = 30;
        c.comboWTaps = false;
        c = load(GSON.toJson(c));
        assertTrue(c.comboCounter);
        assertFalse(c.wTapSound || c.comboWTaps);
        assertEquals(30, c.comboSize);
    }
}

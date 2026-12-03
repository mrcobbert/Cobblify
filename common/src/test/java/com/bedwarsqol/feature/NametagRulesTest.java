package com.bedwarsqol.feature;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Own Nametag (Ornithe build): on by default, and the player's own tag is drawn only in third person, under the
 * rules vanilla applies to other players' tags (hidden with the HUD, while invisible, while ridden) and never in
 * the inventory screen's player preview.
 */
public class NametagRulesTest {

    @Test
    public void onByDefault() {
        assertTrue(NametagRules.DEFAULT_OWN_NAMETAG);
    }

    @Test
    public void showsInThirdPersonWhenNothingHidesIt() {
        assertTrue(NametagRules.showOwn(true, true, true, false, false, false));
    }

    @Test
    public void eachConditionHidesItOnItsOwn() {
        assertFalse("switched off", NametagRules.showOwn(false, true, true, false, false, false));
        assertFalse("first person", NametagRules.showOwn(true, false, true, false, false, false));
        assertFalse("HUD hidden (F1)", NametagRules.showOwn(true, true, false, false, false, false));
        assertFalse("invisible", NametagRules.showOwn(true, true, true, true, false, false));
        assertFalse("ridden", NametagRules.showOwn(true, true, true, false, true, false));
        assertFalse("inventory preview", NametagRules.showOwn(true, true, true, false, false, true));
    }
}

package com.bedwarsqol.stats;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** PLAN Phase 4 / TASK A9: the fake-Hypixel switch is inert outside the dev environment and only reaches Split. */
public class DevFakeHypixelTest {

    @Test
    public void splitPassesInTheDevEnvironmentInSingleplayer() {
        assertTrue(DevFakeHypixel.allows("split", true, true, "split"));
    }

    @Test
    public void ignoredOutsideTheDevEnvironment() {
        // A release jar (isDevelopmentEnvironment false) ignores the property whatever it says.
        assertFalse(DevFakeHypixel.allows("split", false, true, "split"));
        assertFalse(DevFakeHypixel.allows("split", false, false, "split"));
    }

    @Test
    public void ignoredForEveryFeatureButSplit() {
        for (String other : new String[]{"stats", "urchin", "relay", "party-roster", "session-stats", "", "SPLIT",
                "split,stats", null}) {
            assertFalse("feature " + other, DevFakeHypixel.allows(other, true, true, "split"));
        }
    }

    @Test
    public void ignoredWhenThePropertyIsAbsentOrAnotherValue() {
        for (String value : new String[]{null, "", " ", "true", "1", "stats", "Split", "split,stats", "splits",
                "all"}) {
            assertFalse("property " + value, DevFakeHypixel.allows("split", true, true, value));
        }
    }

    @Test
    public void ignoredOnAServer() {
        // Singleplayer only: on any server (real Hypixel answers the real check itself) the switch does nothing.
        assertFalse(DevFakeHypixel.allows("split", true, false, "split"));
    }

    @Test
    public void surroundingWhitespaceInThePropertyIsTolerated() {
        assertTrue(DevFakeHypixel.allows("split", true, true, " split "));
    }
}

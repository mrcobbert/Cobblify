package com.bedwarsqol.game;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;

/**
 * TASK A9 (plan-1 B2, plan-2 I1): whether a surface may start a lookup. The predicates here are the two games'
 * rules: Duels looks up a valid name whose tab entry, if any, is not version 2; Bed Wars looks up everything.
 */
public class LookupGuardTest {

    static final UUID V4 = UUID.fromString("0f8e2c3a-1b4d-4e6f-8a9b-0c1d2e3f4a5b");
    static final UUID V2 = UUID.fromString("0f8e2c3a-1b4d-2e6f-8a9b-0c1d2e3f4a5b");

    /** Duels' rule, as {@code DuelsGame.looksUp} answers it. */
    static final LookupGuard.Rule DUELS = DuelsRules::looksUp;
    /** Bed Wars' rule: the {@code GameModule} default. */
    static final LookupGuard.Rule BEDWARS = (name, uuid) -> true;

    /** Records what the guard asked, so a test can see a refused tab entry is never retried as a name. */
    static final class Asked implements LookupGuard.Rule {
        final LookupGuard.Rule rule;
        final List<String> asked = new ArrayList<String>();

        Asked(LookupGuard.Rule rule) {
            this.rule = rule;
        }

        public boolean looksUp(String name, UUID tabUuid) {
            asked.add(name + "/" + (tabUuid == null ? "none" : "v" + tabUuid.version()));
            return rule.looksUp(name, tabUuid);
        }
    }

    // ---- hover ----

    @Test
    public void hoverOnARealPlayersTabEntryLooksUpByUuid() {
        assertEquals(LookupGuard.Hover.BY_UUID, LookupGuard.hover("Steve", V4, DUELS));
        assertEquals(LookupGuard.Hover.BY_UUID, LookupGuard.hover("Steve", V4, BEDWARS));
    }

    @Test
    public void hoverOnAnNpcTabEntryIsRefusedAndNeverFallsThroughToTheName() {
        Asked duels = new Asked(DUELS);
        assertEquals(LookupGuard.Hover.REFUSE, LookupGuard.hover("Steve", V2, duels));
        assertEquals("asked once, with the tab entry", 1, duels.asked.size());
        assertEquals("Steve/v2", duels.asked.get(0));
    }

    @Test
    public void hoverOnAPinnedUuidIsGuardedTheSameWay() {
        // The pinned UUID of an earlier hover is passed as the tab UUID: a version-2 pin is refused.
        assertEquals(LookupGuard.Hover.REFUSE, LookupGuard.hover("Steve", V2, DUELS));
        assertEquals(LookupGuard.Hover.BY_UUID, LookupGuard.hover("Steve", V4, DUELS));
    }

    @Test
    public void hoverOnARemotePlayerWithNoTabEntryLooksUpByName() {
        assertEquals(LookupGuard.Hover.BY_NAME, LookupGuard.hover("Alex", null, DUELS));
        assertEquals(LookupGuard.Hover.BY_NAME, LookupGuard.hover("Alex", null, BEDWARS));
    }

    @Test
    public void hoverOnAnInvalidNameWithNoTabEntryIsRefusedInDuelsOnly() {
        assertEquals(LookupGuard.Hover.REFUSE, LookupGuard.hover("bad-name", null, DUELS));
        assertEquals(LookupGuard.Hover.BY_NAME, LookupGuard.hover("bad-name", null, BEDWARS));
    }

    @Test
    public void bedWarsHoverIsUnchangedForEveryEntry() {
        assertEquals(LookupGuard.Hover.BY_UUID, LookupGuard.hover("Steve", V2, BEDWARS));
        assertEquals(LookupGuard.Hover.BY_UUID, LookupGuard.hover("bad-name", V4, BEDWARS));
    }

    // ---- command ----

    @Test
    public void theCommandRefusesInvalidNamesInDuelsEvenWithNoTabEntry() {
        assertEquals(LookupGuard.Command.REFUSE, LookupGuard.command("bad-name", null, DUELS));
        assertEquals(LookupGuard.Command.REFUSE, LookupGuard.command("Alex_1234567890ab", null, DUELS)); // 17
        assertEquals(LookupGuard.Command.REFUSE, LookupGuard.command("", null, DUELS));
        assertEquals(LookupGuard.Command.REFUSE, LookupGuard.command(null, null, DUELS));
    }

    @Test
    public void theCommandRefusesANameThatIsAnNpcTabEntryInDuels() {
        assertEquals(LookupGuard.Command.REFUSE, LookupGuard.command("Steve", V2, DUELS));
    }

    @Test
    public void theCommandLooksUpAValidRemoteNameOrARealTabEntryInDuels() {
        assertEquals(LookupGuard.Command.LOOK_UP, LookupGuard.command("Alex", null, DUELS));
        assertEquals(LookupGuard.Command.LOOK_UP, LookupGuard.command("Steve", V4, DUELS));
    }

    @Test
    public void bedWarsCommandLooksUpEverythingAsToday() {
        assertEquals(LookupGuard.Command.LOOK_UP, LookupGuard.command("bad-name", null, BEDWARS));
        assertEquals(LookupGuard.Command.LOOK_UP, LookupGuard.command("Alex_1234567890ab", null, BEDWARS));
        assertEquals(LookupGuard.Command.LOOK_UP, LookupGuard.command("Steve", V2, BEDWARS));
        assertEquals(LookupGuard.Command.LOOK_UP, LookupGuard.command("Steve", V4, BEDWARS));
    }

    // ---- Duels' rule itself ----

    @Test
    public void duelsRuleIsAValidNameAndNoVersionTwoTabEntry() {
        assertEquals(true, DuelsRules.looksUp("Steve", null));
        assertEquals(true, DuelsRules.looksUp("Steve", V4));
        assertEquals(false, DuelsRules.looksUp("Steve", V2));
        assertEquals(false, DuelsRules.looksUp("bad-name", null));
        assertEquals(false, DuelsRules.looksUp("bad-name", V4));
    }
}

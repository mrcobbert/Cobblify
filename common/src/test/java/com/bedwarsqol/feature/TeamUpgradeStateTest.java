package com.bedwarsqol.feature;

import com.bedwarsqol.feature.TeamUpgradeShop.Slot;
import com.bedwarsqol.feature.TeamUpgradeShop.Snapshot;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Pins the Team Upgrades state rules (PLAN "TeamUpgradeState"): tiers never go down from a purchase,
 * the trap queue is FIFO with at most three entries and allows duplicates, a fired trap leaves (first
 * of its name, else the head) with a 5 s dedupe, a removal takes the last of its name, and a shop
 * snapshot sets what it shows and keeps what it does not.
 */
public class TeamUpgradeStateTest {

    private static List<String> traps(String... names) {
        return Arrays.asList(names);
    }

    @Test
    public void purchaseSetsTheTier() {
        TeamUpgradeState s = new TeamUpgradeState();
        assertTrue(s.isEmpty());
        s.purchase("Reinforced Armor I", 0);
        assertEquals(1, s.tier("Reinforced Armor"));
        s.purchase("Reinforced Armor II", 0);
        assertEquals(2, s.tier("Reinforced Armor"));
        s.purchase("Golden Forge", 0);
        assertEquals(2, s.tier("Forge"));
        assertFalse(s.isEmpty());
    }

    @Test
    public void aLowerTierNeverReplacesAHigherOne() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Reinforced Armor III", 0);
        s.purchase("Reinforced Armor I", 0);
        assertEquals(3, s.tier("Reinforced Armor"));
    }

    @Test
    public void anExplicitTierSeenTwiceStaysThatTier() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Reinforced Armor II", 0);
        s.purchase("Reinforced Armor II", 0);
        assertEquals(2, s.tier("Reinforced Armor"));
        s.purchase("DeadShot II", 0);
        s.purchase("DeadShot II", 0);
        assertEquals(2, s.tier("DeadShot"));
    }

    @Test
    public void aTierlessPurchaseGoesUpByOneAndStopsAtTheTop() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Reinforced Armor", 0);
        assertEquals(1, s.tier("Reinforced Armor"));
        s.purchase("Reinforced Armor III", 0);
        s.purchase("Reinforced Armor", 0);
        assertEquals(4, s.tier("Reinforced Armor"));
        s.purchase("Reinforced Armor", 0);
        assertEquals(4, s.tier("Reinforced Armor"));
        s.purchase("DeadShot", 0);
        s.purchase("DeadShot", 0);
        assertEquals(2, s.tier("DeadShot"));
        s.purchase("Heal Pool", 0);
        s.purchase("Heal Pool", 0);
        assertEquals(1, s.tier("Heal Pool"));
    }

    @Test
    public void sharpenedSwordsTwiceStaysOneUntilTheShopShowsASecondTier() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Sharpened Swords", 0);
        s.purchase("Sharpened Swords", 0);
        assertEquals(1, s.tier("Sharpened Swords"));
        s.purchase("Sharpened Swords II", 0);
        assertEquals(2, s.tier("Sharpened Swords"));

        TeamUpgradeState t = new TeamUpgradeState();
        List<Slot> one = new ArrayList<Slot>();
        one.add(TeamUpgradeShopTest.slot("§aSharpened Swords", 1,
                "§aTier 1: Sharpness I§7, §b4 Diamonds", "§7Tier 2: Sharpness II§7, §b16 Diamonds"));
        t.snapshot(TeamUpgradeShop.parse("Upgrades & Traps", one), 0);
        assertEquals(1, t.tier("Sharpened Swords"));
        t.purchase("Sharpened Swords", 0);
        assertEquals(2, t.tier("Sharpened Swords"));
        t.purchase("Sharpened Swords", 0);
        assertEquals(2, t.tier("Sharpened Swords"));
    }

    @Test
    public void maxUpgradesRaisesEveryStandardUpgradeOnly() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Blindness Trap", 0);
        s.apply(TeamUpgradeChat.classify("- Max Team Upgrades", "- Max Team Upgrades", null), 0);
        assertEquals(1, s.tier("Sharpened Swords"));
        assertEquals(4, s.tier("Reinforced Armor"));
        assertEquals(2, s.tier("Maniac Miner"));
        assertEquals(4, s.tier("Forge"));
        assertEquals(1, s.tier("Heal Pool"));
        assertEquals(2, s.tier("Cushioned Boots"));
        assertEquals(0, s.tier("DeadShot"));
        assertEquals(0, s.tier("Dragon Buff"));
        assertEquals(traps("Blindness Trap"), s.traps());
        s.maxUpgrades();
        assertEquals(4, s.tier("Reinforced Armor"));
    }

    @Test
    public void unknownPurchaseChangesNothing() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Wool", 0);
        s.purchase(null, 0);
        assertTrue(s.isEmpty());
    }

    @Test
    public void legacyPurchasesMapToCurrentNames() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("It's a trap!", 0);
        s.purchase("Alarm Trap", 0);
        s.purchase("Dragon Buff", 0);
        assertEquals(traps("Blindness Trap", "Reveal Trap"), s.traps());
        assertEquals(1, s.tier("Dragon Buff"));
    }

    @Test
    public void keysAreInShopOrder() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Heal Pool", 0);
        s.purchase("Iron Forge", 0);
        s.purchase("Sharpened Swords", 0);
        assertEquals(Arrays.asList("Sharpened Swords", "Forge", "Heal Pool"), s.keys());
    }

    @Test
    public void trapsQueueInPurchaseOrderWithDuplicates() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Miner Fatigue Trap", 0);
        s.purchase("Miner Fatigue Trap", 0);
        s.purchase("Blindness Trap", 0);
        assertEquals(traps("Miner Fatigue Trap", "Miner Fatigue Trap", "Blindness Trap"), s.traps());
    }

    @Test
    public void aPurchaseIntoAFullQueueDropsTheHeadItMustHaveMissed() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Blindness Trap", 0);
        s.purchase("Reveal Trap", 0);
        s.purchase("Miner Fatigue Trap", 0);
        s.purchase("Counter-Offensive Trap", 0);
        assertEquals(traps("Reveal Trap", "Miner Fatigue Trap", "Counter-Offensive Trap"), s.traps());
    }

    @Test
    public void firedRemovesTheFirstOfThatName() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Blindness Trap", 0);
        s.purchase("Reveal Trap", 0);
        s.purchase("Reveal Trap", 0);
        s.trapFired("Reveal Trap", 1000);
        assertEquals(traps("Blindness Trap", "Reveal Trap"), s.traps());
    }

    @Test
    public void firedWithoutAMatchingNameRemovesTheHead() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Blindness Trap", 0);
        s.purchase("Reveal Trap", 0);
        s.trapFired(null, 1000);
        assertEquals(traps("Reveal Trap"), s.traps());
        s.trapFired("Illusion Trap", 60000); // a name the catalogue does not know: the head
        assertEquals(traps(), s.traps());
    }

    // --- reliability: one trigger, one entry, whichever signal comes first ---

    private static TeamUpgradeState queued(String... names) {
        TeamUpgradeState s = new TeamUpgradeState();
        for (String n : names) s.purchase(n, 0);
        return s;
    }

    private static void title(TeamUpgradeState s, long now) {
        s.apply(TeamUpgradeChat.classifyTitle("§cTRAP TRIGGERED!"), now);
    }

    private static void subtitle(TeamUpgradeState s, String trap, long now) {
        s.apply(TeamUpgradeChat.classifyTitle("Your " + trap + " has been set off!"), now);
    }

    private static void chat(TeamUpgradeState s, String trap, long now) {
        s.apply(TeamUpgradeChat.classify(trap + " was set off!", "§c§l" + trap + " was set off!", null), now);
    }

    @Test
    public void titleThenNamedRemovesTheNamedTrapNotTheHead() {
        TeamUpgradeState s = queued("Blindness Trap", "Miner Fatigue Trap");
        title(s, 1000);
        subtitle(s, "Miner Fatigue Trap", 1000);
        chat(s, "Miner Fatigue Trap", 1000);
        assertEquals(traps("Blindness Trap"), s.traps());
        assertEquals("Miner Fatigue Trap", s.firedTrap(1000));
        assertEquals(1, s.firedIndex());
    }

    @Test
    public void namedThenTitleRemovesTheNamedTrapOnce() {
        TeamUpgradeState s = queued("Blindness Trap", "Miner Fatigue Trap");
        chat(s, "Miner Fatigue Trap", 1000);
        subtitle(s, "Miner Fatigue Trap", 1000);
        title(s, 1000);
        assertEquals(traps("Blindness Trap"), s.traps());
        assertEquals("Miner Fatigue Trap", s.firedTrap(1000));
    }

    @Test
    public void everyOrderOfTheThreeSignalsRemovesExactlyTheNamedTrap() {
        String[][] queues = {{"Blindness Trap", "Miner Fatigue Trap"}, {"Miner Fatigue Trap", "Blindness Trap"},
                {"Reveal Trap", "Miner Fatigue Trap", "Blindness Trap"}};
        int[][] orders = {{0, 1, 2}, {0, 2, 1}, {1, 0, 2}, {1, 2, 0}, {2, 0, 1}, {2, 1, 0}};
        for (String[] q : queues) {
            for (int[] order : orders) {
                TeamUpgradeState s = queued(q);
                long now = 1000;
                for (int signal : order) {
                    if (signal == 0) title(s, now);
                    else if (signal == 1) subtitle(s, "Miner Fatigue Trap", now);
                    else chat(s, "Miner Fatigue Trap", now);
                    now += 40;
                }
                List<String> want = new ArrayList<String>(Arrays.asList(q));
                want.remove("Miner Fatigue Trap");
                assertEquals(Arrays.toString(q) + " " + Arrays.toString(order), want, s.traps());
            }
        }
    }

    @Test
    public void aTitleAloneRemovesTheHead() {
        TeamUpgradeState s = queued("Blindness Trap", "Miner Fatigue Trap");
        title(s, 1000);
        assertEquals(traps("Miner Fatigue Trap"), s.traps());
        assertEquals("Blindness Trap", s.firedTrap(1000));
        title(s, 40000); // the next trigger, also title only
        assertEquals(traps(), s.traps());
    }

    @Test
    public void theNextTriggerAfterFiveSecondsRemovesTheNextTrap() {
        TeamUpgradeState s = queued("Blindness Trap", "Miner Fatigue Trap", "Counter-Offensive Trap");
        title(s, 1000);
        chat(s, "Blindness Trap", 1010);
        chat(s, "Blindness Trap", 5999);      // still the first trigger
        assertEquals(traps("Miner Fatigue Trap", "Counter-Offensive Trap"), s.traps());
        chat(s, "Miner Fatigue Trap", 6000);  // five seconds on: a new one
        title(s, 6010);
        assertEquals(traps("Counter-Offensive Trap"), s.traps());
    }

    @Test
    public void aNamedCatalogueTrapThatIsNotQueuedRemovesNothing() {
        TeamUpgradeState s = queued("Blindness Trap");
        chat(s, "Miner Fatigue Trap", 1000);  // its purchase was missed; Blindness is still queued
        title(s, 1010);
        assertEquals(traps("Blindness Trap"), s.traps());
        assertNull(s.firedTrap(1010));

        TeamUpgradeState t = queued("Blindness Trap", "Reveal Trap");
        title(t, 1000);                        // takes the head for now
        assertEquals(traps("Reveal Trap"), t.traps());
        subtitle(t, "Miner Fatigue Trap", 1010); // ... which was not the trap: put back
        assertEquals(traps("Blindness Trap", "Reveal Trap"), t.traps());
        assertNull(t.firedTrap(1010));
    }

    @Test
    public void anUnknownNameAfterATitleLeavesTheHeadRemoved() {
        TeamUpgradeState s = queued("Blindness Trap", "Reveal Trap");
        title(s, 1000);
        subtitle(s, "Illusion Trap", 1010);
        assertEquals(traps("Reveal Trap"), s.traps());
        assertEquals("Blindness Trap", s.firedTrap(1010));
    }

    @Test
    public void anUnknownQueuedTrapIsRemovedByItsOwnName() {
        TeamUpgradeState s = queued("Blindness Trap");
        s.snapshot(TeamUpgradeShop.parse("Upgrades & Traps", Arrays.asList(
                TeamUpgradeShopTest.slot("§aTrap #1: Blindness Trap", 1),
                TeamUpgradeShopTest.slot("§aTrap #2: Illusion Trap", 2),
                TeamUpgradeShopTest.slot("§cTrap #3: No Trap!", 3))), 0);
        title(s, 10000);
        subtitle(s, "Illusion Trap", 10010);
        assertEquals(traps("Blindness Trap"), s.traps());
    }

    @Test
    public void twoDifferentNamesAreTwoTriggers() {
        TeamUpgradeState s = queued("Blindness Trap", "Miner Fatigue Trap");
        chat(s, "Blindness Trap", 1000);
        chat(s, "Miner Fatigue Trap", 2000);
        assertEquals(traps(), s.traps());
    }

    @Test
    public void theRevealTrapsOwnSignalsFireItOnce() {
        TeamUpgradeState s = queued("Reveal Trap", "Blindness Trap");
        s.apply(TeamUpgradeChat.classifyTitle("§c§lALARM!!!"), 1000);
        s.apply(TeamUpgradeChat.classifyTitle("Reveal trap set off by Red team!"), 1000);
        s.apply(TeamUpgradeChat.classify("Reveal trap set off by Notch from Red team!",
                "§c§lReveal trap set off by §7§lNotch §c§lfrom Red team!", null), 1000);
        assertEquals(traps("Blindness Trap"), s.traps());
    }

    @Test
    public void aCompleteShopQueueSettlesTheTriggerInProgress() {
        TeamUpgradeState s = queued("Blindness Trap", "Miner Fatigue Trap", "Miner Fatigue Trap");
        title(s, 1000);                        // head (Blindness) taken
        // the window, drawn after the trap went off, already shows the queue without the fired trap
        s.snapshot(TeamUpgradeShop.parse("Upgrades & Traps", Arrays.asList(
                TeamUpgradeShopTest.slot("§aTrap #1: Blindness Trap", 1),
                TeamUpgradeShopTest.slot("§aTrap #2: Miner Fatigue Trap", 2),
                TeamUpgradeShopTest.slot("§cTrap #3: No Trap!", 3))), 1100);
        subtitle(s, "Miner Fatigue Trap", 1200); // the same trigger's late name: nothing more, nothing put back
        chat(s, "Miner Fatigue Trap", 1250);
        assertEquals(traps("Blindness Trap", "Miner Fatigue Trap"), s.traps());
        chat(s, "Blindness Trap", 40000);      // a later trigger works as usual
        assertEquals(traps("Miner Fatigue Trap"), s.traps());
    }

    @Test
    public void aPurchaseBetweenTheTitleAndTheNameStillLeavesTheRightQueue() {
        TeamUpgradeState s = queued("Blindness Trap", "Miner Fatigue Trap");
        title(s, 1000);
        s.purchase("Reveal Trap", 1005);
        subtitle(s, "Miner Fatigue Trap", 1010);
        assertEquals(traps("Blindness Trap", "Reveal Trap"), s.traps());
    }

    @Test
    public void aPurchaseThatFillsTheQueueBetweenTheTitleAndTheNameLosesNoExtraTrap() {
        // review code-1 I1
        TeamUpgradeState s = queued("Blindness Trap", "Miner Fatigue Trap", "Reveal Trap");
        title(s, 1000);                              // head (Blindness) taken for now
        s.purchase("Counter-Offensive Trap", 1005);  // fills the queue again
        subtitle(s, "Miner Fatigue Trap", 1010);
        assertEquals(traps("Blindness Trap", "Reveal Trap", "Counter-Offensive Trap"), s.traps());
        assertEquals("Miner Fatigue Trap", s.firedTrap(1010));
    }

    @Test
    public void aFullQueueAndANameThatIsNotQueuedNeverExceedsThreeTraps() {
        TeamUpgradeState s = queued("Blindness Trap", "Reveal Trap", "Reveal Trap");
        title(s, 1000);
        s.purchase("Counter-Offensive Trap", 1005);
        subtitle(s, "Miner Fatigue Trap", 1010);     // not queued: nothing to swap, no room to put the head back
        assertEquals(traps("Reveal Trap", "Reveal Trap", "Counter-Offensive Trap"), s.traps());
    }

    @Test
    public void aBuyerRemovalBetweenTheTitleAndTheNameIsNotUndone() {
        // review code-2 I1
        TeamUpgradeState s = queued("Blindness Trap", "Miner Fatigue Trap");
        title(s, 1000);                              // head (Blindness) taken for now
        s.apply(TeamUpgradeChat.classify("Removed Blindness Trap from the queue!",
                "§cRemoved §6Blindness Trap §cfrom the queue!", null), 1005);
        subtitle(s, "Miner Fatigue Trap", 1010);     // the trap that fired
        assertEquals(traps(), s.traps());
        assertEquals("Miner Fatigue Trap", s.firedTrap(1010));
    }

    @Test
    public void aBuyerRemovalOfAnotherTrapBetweenTheTitleAndTheNameKeepsTheHead() {
        TeamUpgradeState s = queued("Blindness Trap", "Miner Fatigue Trap", "Reveal Trap");
        title(s, 1000);
        s.trapRemoved("Reveal Trap", 1005);
        subtitle(s, "Miner Fatigue Trap", 1010);
        assertEquals(traps("Blindness Trap"), s.traps());
    }

    @Test
    public void aBuyerRemovalOfTheTitleTakenHeadWithNoNameLeavesItGoneOnce() {
        TeamUpgradeState s = queued("Blindness Trap", "Miner Fatigue Trap");
        title(s, 1000);
        s.trapRemoved("Blindness Trap", 1005);
        assertEquals(traps("Miner Fatigue Trap"), s.traps());
        assertNull(s.firedTrap(1005));
    }

    @Test
    public void firedOnAnEmptyQueueIsHarmless() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.trapFired(null, 1000);
        assertTrue(s.traps().isEmpty());
        assertNull(s.firedTrap(1000));
    }

    @Test
    public void aSecondFiredSignalWithinFiveSecondsIsTheSameTrigger() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Blindness Trap", 0);
        s.purchase("Counter-Offensive Trap", 0);
        s.purchase("Miner Fatigue Trap", 0);
        s.trapFired(null, 10000);                     // title TRAP TRIGGERED!
        s.trapFired("Blindness Trap", 10050);         // subtitle, same tick
        s.trapFired("Blindness Trap", 14999);         // chat line, still within 5 s
        assertEquals(traps("Counter-Offensive Trap", "Miner Fatigue Trap"), s.traps());
        s.trapFired("Counter-Offensive Trap", 40100); // the next trigger, ~30 s later
        assertEquals(traps("Miner Fatigue Trap"), s.traps());
    }

    @Test
    public void dedupeAlsoCoversAnEarlierChatLineThenTitle() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Reveal Trap", 0);
        s.purchase("Blindness Trap", 0);
        s.trapFired("Reveal Trap", 5000);
        s.trapFired(null, 5100);
        assertEquals(traps("Blindness Trap"), s.traps());
    }

    @Test
    public void firedTrapFlashesForAboutOneAndAHalfSeconds() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Blindness Trap", 0);
        s.purchase("Reveal Trap", 0);
        s.trapFired("Reveal Trap", 10000);
        assertEquals("Reveal Trap", s.firedTrap(10000));
        assertEquals(1, s.firedIndex());
        assertEquals(10000, s.firedAt());
        assertEquals("Reveal Trap", s.firedTrap(11499));
        assertNull(s.firedTrap(11500));
        assertNull(s.firedTrap(9999));
    }

    @Test
    public void removedTakesTheLastOfThatName() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Miner Fatigue Trap", 0);
        s.purchase("Blindness Trap", 0);
        s.purchase("Miner Fatigue Trap", 0);
        s.trapRemoved("Miner Fatigue Trap", 0);
        assertEquals(traps("Miner Fatigue Trap", "Blindness Trap"), s.traps());
        s.trapRemoved("Reveal Trap", 0);
        assertEquals(traps("Miner Fatigue Trap", "Blindness Trap"), s.traps());
    }

    @Test
    public void aCompleteSnapshotSetsTiersAndQueueExactly() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Reinforced Armor IV", 0);
        s.purchase("Maniac Miner II", 0);
        s.purchase("Reveal Trap", 0);
        Snapshot snap = TeamUpgradeShop.parse("Upgrades & Traps", TeamUpgradeShopTest.fullWindow());
        s.snapshot(snap, 1000);
        assertEquals(2, s.tier("Reinforced Armor")); // the window rules, even downward
        assertEquals(0, s.tier("Maniac Miner"));
        assertEquals(1, s.tier("Forge"));
        assertEquals(1, s.tier("Heal Pool"));
        assertEquals(traps("Blindness Trap", "Miner Fatigue Trap"), s.traps());
        assertEquals(8, s.learnedCost("Reinforced Armor", 3));
        assertEquals(4, s.learnedTierCount("Reinforced Armor"));
        assertEquals(-1, s.learnedCost("Maniac Miner", 3));
    }

    @Test
    public void nullSnapshotChangesNothing() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Heal Pool", 0);
        s.snapshot(null, 0);
        assertEquals(1, s.tier("Heal Pool"));
    }

    @Test
    public void unknownUpgradeFromSnapshotComesAfterKnownOnes() {
        List<Slot> slots = new ArrayList<Slot>(TeamUpgradeShopTest.fullWindow());
        slots.add(0, TeamUpgradeShopTest.slot("§aLucky Charm", 1, "§7Cost: §b3 Diamonds", "§aUNLOCKED"));
        TeamUpgradeState s = new TeamUpgradeState();
        s.snapshot(TeamUpgradeShop.parse("Upgrades & Traps", slots), 0);
        List<String> keys = s.keys();
        assertEquals("Lucky Charm", keys.get(keys.size() - 1));
        assertEquals(1, s.tier("Lucky Charm"));
    }

    @Test
    public void gearRaisesOnlyAlsoAfterASnapshot() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Reinforced Armor III", 0);
        Map<String, Integer> raises = new LinkedHashMap<String, Integer>();
        raises.put("Reinforced Armor", 2);
        raises.put("Heal Pool", 1);
        s.gear(raises);
        assertEquals(3, s.tier("Reinforced Armor"));
        assertEquals(1, s.tier("Heal Pool"));

        TeamUpgradeState t = new TeamUpgradeState();
        List<Slot> one = new ArrayList<Slot>();
        one.add(TeamUpgradeShopTest.slot("§eHeal Pool", 1, "§7Cost: §b1 Diamond"));
        t.snapshot(TeamUpgradeShop.parse("Upgrades & Traps", one), 0);
        assertEquals(0, t.tier("Heal Pool"));
        t.gear(Collections.singletonMap("Heal Pool", 1)); // a teammate bought it; the chat line was missed
        assertEquals(1, t.tier("Heal Pool"));
        t.gear(Collections.singletonMap("Reinforced Armor", 2));
        assertEquals(2, t.tier("Reinforced Armor"));
    }

    // --- reliability: a shop look says only what it showed ---

    private static Snapshot shop(Slot... slots) {
        return TeamUpgradeShop.parse("Upgrades & Traps", Arrays.asList(slots));
    }

    @Test
    public void aOneItemWindowKeepsEveryOtherTierCostAndTheQueue() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.snapshot(TeamUpgradeShop.parse("Upgrades & Traps", TeamUpgradeShopTest.fullWindow()), 0);
        s.purchase("Sharpened Swords", 0);
        s.purchase("Reveal Trap", 0);
        s.snapshot(shop(TeamUpgradeShopTest.slot("§aHeal Pool", 1)), 1000);
        assertEquals(1, s.tier("Sharpened Swords"));
        assertEquals(2, s.tier("Reinforced Armor"));
        assertEquals(1, s.tier("Forge"));
        assertEquals(1, s.tier("Heal Pool"));
        assertEquals(traps("Blindness Trap", "Miner Fatigue Trap", "Reveal Trap"), s.traps());
        assertEquals(8, s.learnedCost("Reinforced Armor", 3));
        assertEquals(4, s.learnedTierCount("Reinforced Armor"));
    }

    @Test
    public void aShownZeroLowersButAMissingUpgradeDoesNot() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Heal Pool", 0);
        s.purchase("Maniac Miner II", 0);
        s.snapshot(shop(TeamUpgradeShopTest.slot("§eHeal Pool", 1, "§7Cost: §b1 Diamond")), 0);
        assertEquals(0, s.tier("Heal Pool"));
        assertEquals(2, s.tier("Maniac Miner"));
    }

    @Test
    public void theQueueIsReplacedOnlyByACompleteOne() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Blindness Trap", 0);
        s.purchase("Reveal Trap", 0);
        // entry #3 has not arrived yet
        s.snapshot(shop(TeamUpgradeShopTest.slot("§aHeal Pool", 1),
                TeamUpgradeShopTest.slot("§aTrap #1: Miner Fatigue Trap", 1),
                TeamUpgradeShopTest.slot("§cTrap #2: No Trap!", 2)), 0);
        assertEquals(traps("Blindness Trap", "Reveal Trap"), s.traps());
        // no queue entries at all
        s.snapshot(shop(TeamUpgradeShopTest.slot("§aHeal Pool", 1)), 0);
        assertEquals(traps("Blindness Trap", "Reveal Trap"), s.traps());
        // all three
        s.snapshot(shop(TeamUpgradeShopTest.slot("§aTrap #1: Miner Fatigue Trap", 1),
                TeamUpgradeShopTest.slot("§cTrap #2: No Trap!", 2),
                TeamUpgradeShopTest.slot("§cTrap #3: No Trap!", 3)), 0);
        assertEquals(traps("Miner Fatigue Trap"), s.traps());
    }

    @Test
    public void aCompleteEmptyQueueClearsOldEntries() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Blindness Trap", 0);
        s.snapshot(shop(TeamUpgradeShopTest.slot("§cTrap #1: No Trap!", 1),
                TeamUpgradeShopTest.slot("§cTrap #2: No Trap!", 2),
                TeamUpgradeShopTest.slot("§cTrap #3: No Trap!", 3)), 0);
        assertTrue(s.traps().isEmpty());
    }

    @Test
    public void costsMergePerTierAndNeverShrink() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.snapshot(shop(TeamUpgradeShopTest.slot("§eSharpened Swords", 1,
                "§7Tier 1: Sharpness I§7, §b4 Diamonds", "§7Tier 2: Sharpness II§7, §b16 Diamonds")), 0);
        assertEquals(2, s.learnedTierCount("Sharpened Swords"));
        // a later look that shows only the single cost keeps the second tier
        s.snapshot(shop(TeamUpgradeShopTest.slot("§eSharpened Swords", 1, "§7Cost: §b8 Diamonds")), 0);
        assertEquals(2, s.learnedTierCount("Sharpened Swords"));
        assertEquals(8, s.learnedCost("Sharpened Swords", 1));
        assertEquals(16, s.learnedCost("Sharpened Swords", 2));
        // and one that shows no cost at all keeps both
        s.snapshot(shop(TeamUpgradeShopTest.slot("§aSharpened Swords", 1)), 0);
        assertEquals(8, s.learnedCost("Sharpened Swords", 1));
        assertEquals(16, s.learnedCost("Sharpened Swords", 2));
    }

    @Test
    public void applyDispatchesChatEvents() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.apply(TeamUpgradeChat.classify("Steve purchased Blindness Trap", "§aSteve purchased §6Blindness Trap", null), 0);
        s.apply(TeamUpgradeChat.classify("Steve purchased Heal Pool", "§aSteve purchased §6Heal Pool", null), 0);
        assertEquals(traps("Blindness Trap"), s.traps());
        s.apply(TeamUpgradeChat.classifyTitle("TRAP TRIGGERED!"), 1000);
        assertTrue(s.traps().isEmpty());
        s.apply(null, 2000);
        assertEquals(1, s.tier("Heal Pool"));
    }

    @Test
    public void copyIsIndependent() {
        TeamUpgradeState s = new TeamUpgradeState();
        s.purchase("Heal Pool", 0);
        s.purchase("Blindness Trap", 0);
        TeamUpgradeState c = s.copy();
        s.purchase("Reinforced Armor I", 0);
        s.trapFired(null, 1000);
        assertEquals(0, c.tier("Reinforced Armor"));
        assertEquals(traps("Blindness Trap"), c.traps());
        assertEquals(1, c.tier("Heal Pool"));
    }
}

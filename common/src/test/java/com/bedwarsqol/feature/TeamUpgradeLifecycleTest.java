package com.bedwarsqol.feature;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Pins which game the Team Upgrades state belongs to (PLAN "TeamUpgradeLifecycle", rev 3). Every
 * sequence is driven through the same observation calls the Ornithe watcher makes: world loads,
 * the queue/active flags each tick, Mod API locations as they arrive, titles, and the gated
 * ingestion calls. The HUD must never show a previous game's upgrades (A4).
 */
public class TeamUpgradeLifecycleTest {

    private static final String SOLO = "BEDWARS_EIGHT_ONE";
    private TeamUpgradeLifecycle lc;

    @Before
    public void setUp() {
        lc = new TeamUpgradeLifecycle();
    }

    private void buy(String item, long now) {
        lc.chat(TeamUpgradeChat.classify("Steve purchased " + item, "§aSteve purchased §6" + item, null), now);
    }

    private void gameLocation(String server, long now) {
        lc.location(server, SOLO, "Lighthouse", null, now);
    }

    private void lobbyLocation(long now) {
        lc.location("lobby7", "LOBBY", null, "bedwarslobby7", now);
    }

    private void active(long now) {
        lc.tick(false, true, now);
    }

    private void idle(long now) {
        lc.tick(false, false, now);
    }

    private void queue(long now) {
        lc.tick(true, false, now);
    }

    private int tier(String key) {
        TeamUpgradeState s = lc.visible();
        return s == null ? -1 : s.tier(key);
    }

    private void assertEmptyOrHidden() {
        TeamUpgradeState s = lc.visible();
        assertTrue("expected nothing, got " + (s == null ? null : s.keys() + " " + s.traps()),
                s == null || s.isEmpty());
    }

    /** World load, pregame queue on {@code server}, game starts; Heal Pool bought at {@code t + 3000}. */
    private void playGameOn(String server, long t) {
        lc.worldLoad(t);
        gameLocation(server, t + 100);
        queue(t + 200);
        active(t + 1000);
        buy("Heal Pool", t + 3000);
        assertEquals(1, tier("Heal Pool"));
    }

    @Test
    public void aNormalGameDecidesOnItsLocationAndPrices() {
        playGameOn("mini1A", 0);
        assertFalse(lc.pending());
        assertEquals(SOLO, lc.mode());
        assertTrue(lc.ingestionAllowed());
    }

    @Test
    public void nothingIsIngestedInALobbyAQueueOrAfterTheEnd() {
        lc.worldLoad(0);
        lobbyLocation(50);
        idle(100);
        assertFalse(lc.ingestionAllowed());
        buy("Heal Pool", 200);            // a lobby: dropped, not held
        assertNull(lc.visible());
        active(300);
        assertEmptyOrHidden();
        queue(400);
        buy("Heal Pool", 500);            // held, then dropped by the queue
        queue(600);
        assertNull(lc.visible());
        active(700);
        assertEmptyOrHidden();
        lc.title("VICTORY!", 800);
        buy("Heal Pool", 900);
        active(1000);
        assertEmptyOrHidden();
    }

    @Test
    public void newGameAfterLobbyAndQueueIsCleared() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);             // back to the lobby
        lobbyLocation(10200);
        idle(10300);
        assertNull(lc.visible());        // never drawn outside a game
        lc.worldLoad(20000);
        gameLocation("mini2B", 20100);
        queue(20200);
        active(30000);
        assertEmptyOrHidden();
        buy("Iron Forge", 31000);
        assertEquals(1, tier("Forge"));
        assertEquals(0, tier("Heal Pool"));
    }

    @Test
    public void aQueueClearsAKeptCopyEvenOnTheSameServer() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        lc.worldLoad(20000);
        gameLocation("mini1A", 20100);   // same server name as the kept copy
        queue(20200);
        active(25000);
        assertEmptyOrHidden();
        active(40000);
        assertEmptyOrHidden();
    }

    @Test
    public void rejoinWithTheLocationAfterTheWorldLoadKeepsTheGame() {
        playGameOn("mini1A", 0);
        buy("Blindness Trap", 4000);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        lc.worldLoad(20000);              // /rejoin
        active(20100);
        assertTrue(lc.pending());
        assertEmptyOrHidden();            // nothing from before shows while pending
        buy("Reinforced Armor I", 20200); // logged while pending, shown on the empty state
        assertEquals(1, tier("Reinforced Armor"));
        assertEquals(0, tier("Heal Pool"));
        gameLocation("mini1A", 20500);
        assertFalse(lc.pending());
        assertEquals(1, tier("Heal Pool"));
        assertEquals(1, tier("Reinforced Armor"));
        assertEquals(1, lc.visible().traps().size());
        assertEquals(SOLO, lc.mode());
    }

    @Test
    public void rejoinWithTheLocationJustBeforeTheWorldLoadKeepsTheGame() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        gameLocation("mini1A", 19900);    // names another server than the lobby: announces the next world
        lc.worldLoad(20000);
        active(20100);
        assertFalse(lc.pending());
        assertEquals(1, tier("Heal Pool"));
        buy("Reinforced Armor I", 20200);
        assertEquals(1, tier("Reinforced Armor"));
        assertEquals(SOLO, lc.mode());
    }

    @Test
    public void anotherGamesLocationClearsTheKeptCopy() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        lc.worldLoad(20000);
        active(20100);
        buy("Reinforced Armor I", 20200);
        gameLocation("mini9Z", 20500);
        assertFalse(lc.pending());
        assertEquals(0, tier("Heal Pool"));
        assertEquals(1, tier("Reinforced Armor"));
        // and the dropped copy never comes back
        lc.worldLoad(30000);
        gameLocation("mini1A", 30100);
        active(30200);
        assertEmptyOrHidden();
    }

    @Test
    public void noLocationAtAllStaysPendingWithThisGamesEventsOnly() {
        lc.worldLoad(0);
        active(1000);
        buy("Heal Pool", 2000);
        active(12000);
        active(600000);
        assertTrue(lc.pending());         // nothing ever names this game
        assertEquals(1, tier("Heal Pool"));
        assertNull(lc.mode());
        lc.worldLoad(700000);
        active(700100);
        buy("Reinforced Armor I", 701000);
        active(1400000);
        assertTrue(lc.pending());
        assertEquals(0, tier("Heal Pool")); // the earlier pending game is gone for good
        assertEquals(1, tier("Reinforced Armor"));
        assertNull(lc.mode());
    }

    @Test
    public void endTitleClearsAndGearInTheSameWorldStaysEmpty() {
        playGameOn("mini1A", 0);
        lc.title("§6§lVICTORY!", 50000);
        assertEmptyOrHidden();
        assertFalse(lc.ingestionAllowed());
        active(50050);
        lc.gear(new int[]{2, 2, 2, 2}, 0, -1, 0, 0, 51000); // Protection II after the game ended
        buy("Heal Pool", 51100);
        assertEmptyOrHidden();
        idle(52000);                       // the flag flickering after the end changes nothing
        active(52100);
        lc.gear(new int[]{2, 2, 2, 2}, 0, -1, 0, 0, 53000);
        active(70000);
        assertEmptyOrHidden();
    }

    @Test
    public void gameOverTitleAlsoEndsAndAWorldLoadReEnables() {
        playGameOn("mini1A", 0);
        lc.title("GAME OVER!", 50000);
        assertEmptyOrHidden();
        lc.worldLoad(60000);
        gameLocation("mini2B", 60100);
        active(61000);
        assertTrue(lc.ingestionAllowed());
        buy("Iron Forge", 62000);
        assertEquals(1, tier("Forge"));
        assertEquals(0, tier("Heal Pool"));
    }

    @Test
    public void endTitleDropsTheKeptCopyToo() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);              // left: kept copy exists
        lobbyLocation(10100);
        idle(10200);
        lc.worldLoad(20000);
        gameLocation("mini1A", 20100);
        active(20200);
        assertEquals(1, tier("Heal Pool")); // rejoined
        lc.title("VICTORY!", 30000);
        lc.worldLoad(40000);
        gameLocation("mini1A", 40100);
        active(40200);
        assertEmptyOrHidden();
    }

    @Test
    public void otherTitlesDoNotEndTheGame() {
        playGameOn("mini1A", 0);
        lc.title("§cTRAP TRIGGERED!", 5000);
        lc.title("§c§lBED DESTRUCTION!", 6000);
        assertEquals(1, tier("Heal Pool"));
        assertTrue(lc.ingestionAllowed());
    }

    @Test
    public void deathAndRespawnInTheSameWorldKeepTheState() {
        playGameOn("mini1A", 0);
        buy("Blindness Trap", 4000);
        for (long t = 5000; t <= 20000; t += 50) active(t); // dead, spectating, respawned
        assertEquals(1, tier("Heal Pool"));
        assertEquals(1, lc.visible().traps().size());
    }

    @Test
    public void activeFlagFlickerWithoutAWorldLoadKeepsTheStateAndItsEvents() {
        playGameOn("mini1A", 0);
        idle(5000);
        assertNull(lc.visible());         // nothing is drawn while the flag is off
        assertTrue(lc.ingestionAllowed());
        buy("Iron Forge", 5100);          // ... but the purchase is not lost
        lc.chat(TeamUpgradeChat.classifyTitle("TRAP TRIGGERED!"), 5150);
        active(5200);
        assertEquals(1, tier("Heal Pool"));
        assertEquals(1, tier("Forge"));
        assertTrue(lc.ingestionAllowed());
    }

    @Test
    public void flagOffBeforeTheWorldLoadStillKeepsTheCopyForARejoin() {
        playGameOn("mini1A", 0);
        idle(9000);                       // sidebar cleared before the transfer
        lc.worldLoad(10000);
        lobbyLocation(10100);
        lc.worldLoad(20000);
        gameLocation("mini1A", 20100);
        active(20200);
        assertEquals(1, tier("Heal Pool"));
    }

    @Test
    public void aLobbyLocationNeverDecidesAGame() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        active(10100);
        lc.location("mini1A", SOLO, "Lighthouse", "bedwarslobby1", 10200); // has a lobbyName
        lobbyLocation(10300);
        assertTrue(lc.pending());
        assertEquals(0, tier("Heal Pool"));
    }

    @Test
    public void aTrapFiredWhilePendingIsReplayedOntoTheKeptCopy() {
        playGameOn("mini1A", 0);
        buy("Blindness Trap", 3500);
        buy("Reveal Trap", 3600);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        lc.worldLoad(20000);
        active(20100);
        lc.chat(TeamUpgradeChat.classifyTitle("TRAP TRIGGERED!"), 20200);
        gameLocation("mini1A", 20500);
        assertEquals(1, tier("Heal Pool"));
        assertEquals(java.util.Collections.singletonList("Reveal Trap"), lc.visible().traps());
    }

    @Test
    public void aSnapshotWhilePendingIsReplayedAndGearStillRaises() {
        playGameOn("mini1A", 0);
        buy("Reveal Trap", 3500);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        lc.worldLoad(20000);
        active(20100);
        lc.shop(TeamUpgradeShop.parse("Upgrades & Traps", TeamUpgradeShopTest.fullWindow()), 20300);
        assertEquals(2, tier("Reinforced Armor"));  // shown at once, on the pending state
        gameLocation("mini1A", 20500);
        assertEquals(2, tier("Reinforced Armor"));
        assertEquals(1, tier("Heal Pool"));
        assertEquals(java.util.Arrays.asList("Blindness Trap", "Miner Fatigue Trap"), lc.visible().traps());
        lc.gear(new int[]{4, 4, 4, 4}, 2, 1, 72000, 32767, 21000);
        assertEquals(4, tier("Reinforced Armor"));
        assertEquals(2, tier("Maniac Miner"));
    }

    @Test
    public void gearRaisesTiersInAStandardModeGame() {
        playGameOn("mini1A", 0);
        lc.gear(new int[]{0, 2, 0, 0}, 1, 0, 72000, 0, 5000);
        assertEquals(2, tier("Reinforced Armor"));
        assertEquals(1, tier("Cushioned Boots"));
        assertEquals(1, tier("Maniac Miner"));
        assertEquals(0, tier("Sharpened Swords"));
    }

    @Test
    public void gearNeedsAStandardModeLocation() {
        lc.worldLoad(0);
        active(1000);
        active(12000);                     // no location: no mode
        lc.gear(new int[]{3, 3, 3, 3}, 0, -1, 0, 0, 13000);
        assertEquals(0, tier("Reinforced Armor"));

        lc.worldLoad(20000);
        lc.location("mini3C", "BEDWARS_EIGHT_TWO_RUSH", "Lighthouse", null, 20100);
        active(20200);
        lc.gear(new int[]{3, 3, 3, 3}, 0, -1, 0, 0, 21000);
        assertEquals(0, tier("Reinforced Armor"));
    }

    @Test
    public void aWorldLoadWhilePendingKeepsTheEarlierCopy() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        lc.worldLoad(20000);
        active(20100);                     // pending, nothing decides yet
        lc.worldLoad(20500);               // a second world load of the same transfer
        gameLocation("mini1A", 20600);
        active(20700);
        assertEquals(1, tier("Heal Pool"));
    }

    @Test
    public void endTitleRecognition() {
        assertTrue(TeamUpgradeLifecycle.isGameEndTitle("VICTORY!"));
        assertTrue(TeamUpgradeLifecycle.isGameEndTitle("§6§lVICTORY!"));
        assertTrue(TeamUpgradeLifecycle.isGameEndTitle("§c§lGAME OVER!"));
        assertFalse(TeamUpgradeLifecycle.isGameEndTitle("TRAP TRIGGERED!"));
        assertFalse(TeamUpgradeLifecycle.isGameEndTitle(null));
    }

    // ----- the open shop window, read every few ticks (review code-1 I1) -----

    /** The upgrades window with Heal Pool owned and {@code queue} as the trap slots. */
    private static TeamUpgradeShop.Snapshot window(String... queue) {
        List<TeamUpgradeShop.Slot> slots = new ArrayList<TeamUpgradeShop.Slot>();
        slots.add(new TeamUpgradeShop.Slot("§aHeal Pool", Arrays.asList("§7Cost: §b1 Diamond", "§aUNLOCKED"), 1));
        for (int i = 0; i < 3; i++) {
            String name = i < queue.length ? "§aTrap #" + (i + 1) + ": " + queue[i] : "§cTrap #" + (i + 1) + ": No Trap!";
            slots.add(new TeamUpgradeShop.Slot(name, Collections.<String>emptyList(), i + 1));
        }
        return TeamUpgradeShop.parse("Upgrades & Traps", slots);
    }

    private List<String> traps() {
        TeamUpgradeState s = lc.visible();
        return s == null ? null : s.traps();
    }

    private void fired(String subtitle, long now) {
        lc.chat(TeamUpgradeChat.classifyTitle(subtitle), now);
    }

    @Test
    public void rereadingAnUnchangedWindowDoesNotBringBackAFiredTrap() {
        playGameOn("mini1A", 0);
        TeamUpgradeShop.Snapshot open = window("Blindness Trap", "Reveal Trap");
        lc.shopWindow(7, open, 5000);
        assertEquals(Arrays.asList("Blindness Trap", "Reveal Trap"), traps());
        fired("Your Blindness Trap has been set off!", 6000);
        assertEquals(Arrays.asList("Reveal Trap"), traps());
        lc.shopWindow(7, open, 6250); // the same window, read again five ticks later
        fired("Your Blindness Trap has been set off!", 6300); // a duplicate, deduped
        assertEquals(Arrays.asList("Reveal Trap"), traps());
        lc.shopClosed();
        assertEquals(Arrays.asList("Reveal Trap"), traps());
    }

    @Test
    public void rereadingAnUnchangedWindowDoesNotUndoAPurchase() {
        playGameOn("mini1A", 0);
        TeamUpgradeShop.Snapshot open = window();
        lc.shopWindow(7, open, 5000);
        buy("Reinforced Armor II", 7000);
        lc.shopWindow(7, open, 7250);
        assertEquals(2, tier("Reinforced Armor"));
    }

    @Test
    public void aNewWindowOrChangedContentsAreApplied() {
        playGameOn("mini1A", 0);
        lc.shopWindow(7, window("Blindness Trap"), 5000);
        buy("Reinforced Armor II", 6000);
        fired("Your Blindness Trap has been set off!", 6100);
        assertEquals(Collections.<String>emptyList(), traps());
        // Hypixel reopens the window after a purchase: a new window, the server's word on what it shows
        lc.shopWindow(8, window("Blindness Trap"), 6200);
        assertEquals(Arrays.asList("Blindness Trap"), traps());
        assertEquals(2, tier("Reinforced Armor")); // not shown by this window: kept
        // the same window updated in place
        lc.shopWindow(8, window("Blindness Trap", "Reveal Trap"), 6400);
        assertEquals(Arrays.asList("Blindness Trap", "Reveal Trap"), traps());
    }

    @Test
    public void closingOrAWorldLoadMakesTheNextLookNews() {
        playGameOn("mini1A", 0);
        TeamUpgradeShop.Snapshot open = window("Blindness Trap");
        lc.shopWindow(7, open, 5000);
        fired("Your Blindness Trap has been set off!", 6000);
        lc.shopClosed();
        lc.shopWindow(7, open, 7000); // reopened, even with the same id
        assertEquals(Arrays.asList("Blindness Trap"), traps());

        fired("Your Blindness Trap has been set off!", 20000);
        assertEquals(Collections.<String>emptyList(), traps());
        lc.worldLoad(21000);
        active(21100);
        lc.shopWindow(7, open, 21200);
        assertEquals(Arrays.asList("Blindness Trap"), traps());
    }

    @Test
    public void aWindowOutsideAGameIsNotRememberedAsApplied() {
        TeamUpgradeShop.Snapshot open = window("Blindness Trap");
        lc.shopWindow(7, open, 100); // no game yet: ignored
        lc.worldLoad(200);
        active(300);
        lc.shopWindow(7, open, 400);
        assertEquals(Arrays.asList("Blindness Trap"), traps());
    }

    // ----- reliability: a window that fills in, and looks that show only part -----

    private static TeamUpgradeShop.Snapshot parsed(TeamUpgradeShop.Slot... slots) {
        return TeamUpgradeShop.parse("Upgrades & Traps", Arrays.asList(slots));
    }

    private static TeamUpgradeShop.Slot item(String name, String... lore) {
        return new TeamUpgradeShop.Slot(name, Arrays.asList(lore), 1);
    }

    @Test
    public void aOneItemLookKeepsWhatChatAlreadyTold() {
        playGameOn("mini1A", 0);
        buy("Sharpened Swords", 3100);
        buy("Miner Fatigue Trap", 3200);
        lc.shopWindow(7, parsed(item("§aHeal Pool")), 4000);
        assertEquals(1, tier("Sharpened Swords"));
        assertEquals(1, tier("Heal Pool"));
        assertEquals(Arrays.asList("Miner Fatigue Trap"), traps());
    }

    @Test
    public void aPartialThenCompleteReadOfOneWindowEndsComplete() {
        playGameOn("mini1A", 0);
        buy("Sharpened Swords", 3100);
        buy("Reveal Trap", 3200);
        lc.shopWindow(7, parsed(item("§eHeal Pool", "§7Cost: §b1 Diamond")), 4000);
        assertEquals(0, tier("Heal Pool"));                       // shown: not owned
        assertEquals(Arrays.asList("Reveal Trap"), traps());      // queue not shown yet
        buy("Heal Pool", 4100);                                   // bought between the two reads
        lc.shopWindow(7, TeamUpgradeShop.parse("Upgrades & Traps", TeamUpgradeShopTest.fullWindow()), 4250);
        assertEquals(1, tier("Heal Pool"));
        assertEquals(0, tier("Sharpened Swords"));                // now shown, not owned
        assertEquals(2, tier("Reinforced Armor"));
        assertEquals(1, tier("Forge"));
        assertEquals(Arrays.asList("Blindness Trap", "Miner Fatigue Trap"), traps());
        assertEquals(8, lc.visible().learnedCost("Reinforced Armor", 3));
    }

    @Test
    public void aChangedEntryInTheSameWindowIsAppliedAlone() {
        playGameOn("mini1A", 0);
        lc.shopWindow(7, parsed(item("§eHeal Pool", "§7Cost: §b1 Diamond"),
                item("§eManiac Miner I", "§7Tier 1: Haste I§7, §b2 Diamonds", "§7Tier 2: Haste II§7, §b4 Diamonds")), 4000);
        buy("Heal Pool", 4100);
        // Maniac Miner changes in place; Heal Pool is drawn as before
        lc.shopWindow(7, parsed(item("§eHeal Pool", "§7Cost: §b1 Diamond"),
                item("§eManiac Miner II", "§aTier 1: Haste I§7, §b2 Diamonds", "§7Tier 2: Haste II§7, §b4 Diamonds")), 4250);
        assertEquals(1, tier("Maniac Miner"));
        assertEquals(1, tier("Heal Pool"));
    }

    @Test
    public void aLongerCostTableOnALaterReadIsLearnedAtTheSameTier() {
        playGameOn("mini1A", 0);
        lc.shopWindow(7, parsed(item("§eSharpened Swords", "§7Cost: §b4 Diamonds")), 4000);
        assertEquals(1, lc.visible().learnedTierCount("Sharpened Swords"));
        lc.shopWindow(7, parsed(item("§eSharpened Swords",
                "§7Tier 1: Sharpness I§7, §b4 Diamonds", "§7Tier 2: Sharpness II§7, §b16 Diamonds")), 4250);
        assertEquals(2, lc.visible().learnedTierCount("Sharpened Swords"));
        assertEquals(16, lc.visible().learnedCost("Sharpened Swords", 2));
        lc.shopWindow(7, parsed(item("§eSharpened Swords")), 4500); // a look with no cost lore
        assertEquals(16, lc.visible().learnedCost("Sharpened Swords", 2));
        buy("Sharpened Swords", 5000);
        buy("Sharpened Swords", 5100);
        assertEquals(2, tier("Sharpened Swords"));
    }

    @Test
    public void gearStillRaisesAfterAShopLook() {
        playGameOn("mini1A", 0);
        lc.shopWindow(7, TeamUpgradeShop.parse("Upgrades & Traps", TeamUpgradeShopTest.fullWindow()), 4000);
        assertEquals(2, tier("Reinforced Armor"));
        lc.gear(new int[]{0, 3, 3, 3}, 0, -1, 0, 0, 5000);
        assertEquals(3, tier("Reinforced Armor"));
    }

    // ----- reliability: events around scoreboard gaps -----

    @Test
    public void anEventBeforeTheFirstActiveTickIsInTheGame() {
        lc.worldLoad(0);
        buy("Heal Pool", 50);             // the scoreboard has not been seen yet
        lc.chat(TeamUpgradeChat.classify("Steve unlocked Miner Fatigue Trap",
                "§aSteve unlocked §6Miner Fatigue Trap", null), 60);
        gameLocation("mini1A", 100);
        idle(150);
        assertNull(lc.visible());
        active(200);
        assertEquals(1, tier("Heal Pool"));
        assertEquals(Arrays.asList("Miner Fatigue Trap"), traps());
        assertFalse(lc.pending());
    }

    @Test
    public void anEventDuringOneInactiveTickIsInTheGame() {
        playGameOn("mini1A", 0);
        idle(5000);
        buy("Miner Fatigue Trap", 5010);
        active(5050);
        assertEquals(Arrays.asList("Miner Fatigue Trap"), traps());
    }

    @Test
    public void earlyEventsAreReplayedOntoTheKeptCopyOnARejoin() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        lc.worldLoad(20000);              // /rejoin
        buy("Reinforced Armor I", 20050); // before the first active tick
        active(20100);
        assertEquals(1, tier("Reinforced Armor"));
        assertEquals(0, tier("Heal Pool"));
        gameLocation("mini1A", 20500);
        assertEquals(1, tier("Heal Pool"));
        assertEquals(1, tier("Reinforced Armor"));
    }

    @Test
    public void aLobbyLocationDropsHeldEvents() {
        lc.worldLoad(0);
        buy("Heal Pool", 50);
        lobbyLocation(100);
        active(200);                      // even if a board looked like a game
        assertEmptyOrHidden();
    }

    @Test
    public void aWorldLoadDropsHeldEvents() {
        lc.worldLoad(0);
        buy("Heal Pool", 50);
        lc.worldLoad(1000);
        active(1100);
        assertEmptyOrHidden();
    }

    @Test
    public void theMaxLineInThePregameReachesTheGame() {
        lc.worldLoad(0);
        gameLocation("mini1A", 100);
        queue(200);
        lc.chat(TeamUpgradeChat.classify("- Max Team Upgrades", "§7- §aMax Team Upgrades", null), 300);
        buy("Heal Pool", 310);            // cannot happen in a pregame: dropped
        queue(400);
        assertNull(lc.visible());
        active(1000);
        assertEquals(4, tier("Reinforced Armor"));
        assertEquals(4, tier("Forge"));
        assertEquals(0, tier("DeadShot"));
    }

    @Test
    public void theMaxLineInAGameRaisesAtOnce() {
        playGameOn("mini1A", 0);
        lc.chat(TeamUpgradeChat.classify("- Max Team Upgrades", "- Max Team Upgrades", null), 4000);
        assertEquals(2, tier("Maniac Miner"));
        assertEquals(1, tier("Heal Pool"));
    }

    // ----- reliability: whose location it is -----

    @Test
    public void aRepeatLocationOfTheGameBeingLeftNeverNamesTheNextGame() {
        // plan-1 B1
        playGameOn("mini1A", 0);
        assertEquals(TeamUpgradeLifecycle.Attribution.REPEAT, lc.location("mini1A", SOLO, "Lighthouse", null, 1000 + 5000));
        gameLocation("mini1A", 9000);     // again, one second before the transfer
        lc.worldLoad(10000);              // game B's world; B never gets a location
        active(10100);
        assertTrue(lc.pending());
        assertEquals(0, tier("Heal Pool"));
        assertNull(lc.mode());
        active(700000);
        assertTrue(lc.pending());
        assertEquals(0, tier("Heal Pool"));
        assertNull(lc.mode());
    }

    @Test
    public void aLateOwnLocationRestoresTheKeptGame() {
        // plan-2 B1a
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        lc.worldLoad(20000);              // the rejoin world
        active(20100);
        buy("Reinforced Armor I", 25000);
        active(30900);
        assertTrue(lc.pending());
        assertEquals(0, tier("Heal Pool"));
        assertEquals(TeamUpgradeLifecycle.Attribution.OWN, lc.location("mini1A", SOLO, "Lighthouse", null, 31000));
        assertFalse(lc.pending());
        assertEquals(1, tier("Heal Pool"));
        assertEquals(1, tier("Reinforced Armor"));
        assertEquals(SOLO, lc.mode());
    }

    @Test
    public void aLateOwnLocationIsNotCarriedIntoAnUnrelatedGame() {
        // plan-2 B1b
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        lc.worldLoad(20000);
        active(20100);
        gameLocation("mini1A", 31000);    // late, this world's own
        assertEquals(1, tier("Heal Pool"));
        lc.worldLoad(32000);              // unrelated game B, one second later, no location
        active(32100);
        assertTrue(lc.pending());
        assertEquals(0, tier("Heal Pool"));
        assertNull(lc.mode());
        active(900000);
        assertEquals(0, tier("Heal Pool"));
        assertNull(lc.mode());
    }

    @Test
    public void anImmediateNewGameOnAnotherServerStartsEmpty() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        active(10050);
        gameLocation("mini2B", 10100);
        assertFalse(lc.pending());
        assertEmptyOrHidden();
        buy("Iron Forge", 11000);
        assertEquals(1, tier("Forge"));
        assertEquals(0, tier("Heal Pool"));
    }

    @Test
    public void anAnnouncementOlderThanFiveSecondsIsNotCarried() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        assertEquals(TeamUpgradeLifecycle.Attribution.NEXT, lc.location("mini1A", SOLO, "Lighthouse", null, 14000));
        lc.worldLoad(19001);
        active(19100);
        assertTrue(lc.pending());
        assertEquals(0, tier("Heal Pool"));
        gameLocation("mini1A", 19200);    // its own, after the load: decided normally
        assertEquals(1, tier("Heal Pool"));
    }

    @Test
    public void aLocationBetweenTwoLoadsOfOneTransferIsNotCarried() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        lc.worldLoad(20000);              // first load of the transfer
        gameLocation("mini1A", 20010);    // taken as that world's own
        lc.worldLoad(20020);              // second load: an own location is never carried
        active(20100);
        assertTrue(lc.pending());         // unknown, never another game's
        assertEquals(0, tier("Heal Pool"));
        assertNull(lc.mode());
    }

    @Test
    public void aNewConnectionForgetsLocations() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        gameLocation("mini1A", 19900);    // announced ...
        lc.connectionReset();             // ... on a connection that then ended
        lc.worldLoad(20000);
        active(20100);
        assertTrue(lc.pending());
        assertEquals(0, tier("Heal Pool"));
        gameLocation("mini1A", 20200);    // the new connection's own location still restores
        assertEquals(1, tier("Heal Pool"));
    }

    @Test
    public void aPendingLogPastItsCapDropsTheKeptCopy() {
        playGameOn("mini1A", 0);
        lc.worldLoad(10000);
        lobbyLocation(10100);
        idle(10200);
        lc.worldLoad(20000);
        active(20100);
        for (int i = 0; i <= TeamUpgradeLifecycle.LOG_MAX; i++) buy("Reinforced Armor I", 21000 + i);
        assertFalse(lc.pending());
        assertEquals(1, tier("Reinforced Armor"));
        gameLocation("mini1A", 40000);    // too late to restore, but the mode is this game's
        assertEquals(0, tier("Heal Pool"));
        assertEquals(SOLO, lc.mode());
    }

    @Test
    public void nothingIsDrawnWhileTheActiveFlagIsOff() {
        playGameOn("mini1A", 0);
        idle(5000);
        assertNull(lc.visible());
        lc.worldLoad(6000);
        buy("Heal Pool", 6100);
        assertNull(lc.visible());
    }
}

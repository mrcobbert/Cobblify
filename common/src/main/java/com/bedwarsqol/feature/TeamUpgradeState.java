package com.bedwarsqol.feature;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One team's upgrades and trap queue, built from events. Pure event application: it knows nothing
 * about games or time beyond the {@code now} each event carries (the Lifecycle decides which game a
 * state belongs to).
 *
 * <ul>
 *   <li>Purchase: sets that upgrade's tier, a lower tier never replacing a higher one; an upgrade
 *       named without a tier goes up by one, never past its top tier; a trap is appended (a purchase
 *       into a full queue proves a trigger was missed, so the head goes).</li>
 *   <li>Max Team Upgrades: every current standard upgrade goes to its top tier.</li>
 *   <li>Trap fired: one trigger is every fired signal within 5 s of its first (Hypixel spaces triggers
 *       about 30 s apart) and removes one entry. A signal that names the trap removes the first queued
 *       trap of that name; a title that names none removes the head, and a name that follows it puts
 *       the head back when the head was not that trap. A catalogue trap that is not queued removes
 *       nothing (its purchase was missed); a name the catalogue does not know falls back to the head.</li>
 *   <li>Trap removed: removes the last queued trap of that name.</li>
 *   <li>Shop snapshot: each upgrade it shows is set exactly (down as well as up), the ones it does not
 *       show are kept; costs it shows are learned; the queue is replaced only by a complete one.</li>
 *   <li>Gear: raises only.</li>
 * </ul>
 */
public final class TeamUpgradeState {

    /** A second fired signal this soon after the last is the same trigger. */
    public static final long FIRED_DEDUPE_MS = 5000;
    /** How long a fired trap stays on the HUD, fading out. */
    public static final long FIRED_FLASH_MS = 1500;

    private final Map<String, Integer> tiers = new LinkedHashMap<String, Integer>();
    private final Map<String, int[]> learnedCosts = new HashMap<String, int[]>();
    private final List<String> traps = new ArrayList<String>();
    private boolean triggered;
    private long triggerAt;
    private String triggerName;
    private boolean triggerClosed;
    private String triggerRemoved;
    private int triggerRemovedIndex = -1;
    private String firedTrap;
    private int firedIndex = -1;
    private long firedAt;

    public TeamUpgradeState() {}

    /** An independent copy. */
    public TeamUpgradeState copy() {
        TeamUpgradeState c = new TeamUpgradeState();
        c.tiers.putAll(tiers);
        for (Map.Entry<String, int[]> e : learnedCosts.entrySet()) c.learnedCosts.put(e.getKey(), e.getValue().clone());
        c.traps.addAll(traps);
        c.triggered = triggered;
        c.triggerAt = triggerAt;
        c.triggerName = triggerName;
        c.triggerClosed = triggerClosed;
        c.triggerRemoved = triggerRemoved;
        c.triggerRemovedIndex = triggerRemovedIndex;
        c.firedTrap = firedTrap;
        c.firedIndex = firedIndex;
        c.firedAt = firedAt;
        return c;
    }

    /** Applies one chat/title event; null is ignored. */
    public void apply(TeamUpgradeChat.Event e, long now) {
        if (e == null) return;
        switch (e.kind) {
            case PURCHASE: purchase(e.item, now); break;
            case TRAP_FIRED: trapFired(e.item, now); break;
            case TRAP_REMOVED: trapRemoved(e.item, now); break;
            case MAX_UPGRADES: maxUpgrades(); break;
            default: break;
        }
    }

    /**
     * A purchase of {@code item}: a trap name (legacy names accepted), an upgrade key (tierless: one tier
     * up, at most the top tier the catalogue or the shop window knows), or an exact tier name.
     */
    public void purchase(String item, long now) {
        if (item == null) return;
        String trap = TeamUpgradeCatalog.trapName(item);
        if (trap != null) {
            if (traps.size() >= TeamUpgradeCatalog.TRAP_QUEUE_MAX) traps.remove(0);
            traps.add(trap);
            return;
        }
        TeamUpgradeCatalog.Upgrade u = TeamUpgradeCatalog.upgrade(item);
        if (u != null && !u.namedTiers) {
            int top = Math.max(u.baseTiers, learnedTierCount(u.key));
            raise(u.key, Math.min(tier(u.key) + 1, top));
            return;
        }
        TeamUpgradeCatalog.Tiered t = TeamUpgradeCatalog.upgradeTier(item);
        if (t != null) raise(t.upgrade.key, t.tier);
    }

    /** The Max Team Upgrades modifier: every current standard upgrade at its top tier (raises only). */
    public void maxUpgrades() {
        for (TeamUpgradeCatalog.Upgrade u : TeamUpgradeCatalog.upgrades()) {
            if (!u.legacy) raise(u.key, u.baseTiers);
        }
    }

    /** A trap went off: {@code trap} names it, or null when only "a trap" is known (the title). */
    public void trapFired(String trap, long now) {
        if (trap != null) {
            String canonical = TeamUpgradeCatalog.trapName(trap);
            if (canonical != null) trap = canonical;
        }
        boolean same = triggered && now >= triggerAt && now - triggerAt < FIRED_DEDUPE_MS;
        if (same) {
            if (triggerClosed || trap == null) return; // already counted
            if (triggerName == null) {
                nameTrigger(trap, now);
                return;
            }
            if (triggerName.equals(trap)) return; // chat and subtitle both name it
            // a different trap: another trigger
        }
        triggered = true;
        triggerAt = now;
        triggerName = trap;
        triggerClosed = false;
        triggerRemoved = null;
        triggerRemovedIndex = -1;
        fire(trap == null ? (traps.isEmpty() ? -1 : 0) : indexToFire(trap), now);
    }

    /** Queue index a named trigger removes: the first of that name; the head for an unknown name; else -1. */
    private int indexToFire(String trap) {
        int i = traps.indexOf(trap);
        if (i >= 0 || traps.isEmpty()) return i;
        return TeamUpgradeCatalog.trapName(trap) == null ? 0 : -1;
    }

    private void fire(int i, long now) {
        if (i < 0) return;
        triggerRemoved = traps.remove(i);
        triggerRemovedIndex = i;
        firedTrap = triggerRemoved;
        firedIndex = i;
        firedAt = now;
    }

    /** The trigger a title started is now named: keep the head it removed only if that was the trap. */
    private void nameTrigger(String trap, long now) {
        triggerName = trap;
        if (trap.equals(triggerRemoved)) return;
        if (traps.indexOf(trap) < 0 && TeamUpgradeCatalog.trapName(trap) == null) return; // unknown: the head stands
        if (triggerRemoved != null) {
            // Back where it was. The named trap leaves right after, so a queue a purchase filled in the
            // meantime is no reason to lose the head; only with nothing to remove must there be room.
            if (traps.contains(trap) || traps.size() < TeamUpgradeCatalog.TRAP_QUEUE_MAX) {
                traps.add(Math.min(triggerRemovedIndex, traps.size()), triggerRemoved);
            }
            triggerRemoved = null;
            triggerRemovedIndex = -1;
            firedTrap = null;
            firedIndex = -1;
        }
        fire(traps.indexOf(trap), now);
    }

    /** A trap was taken out of the queue by its buyer. */
    public void trapRemoved(String trap, long now) {
        if (trap == null) return;
        int i = traps.lastIndexOf(trap);
        if (i >= 0) {
            traps.remove(i);
            return;
        }
        // Not queued, but it is the head a title took for now: the buyer's removal is why it is gone,
        // so the trigger's name, when it comes, must not put it back (and it did not fire).
        if (triggerName == null && trap.equals(triggerRemoved)) {
            triggerRemoved = null;
            triggerRemovedIndex = -1;
            firedTrap = null;
            firedIndex = -1;
        }
    }

    /**
     * What the shop window showed; null changes nothing. A shown upgrade is set to its shown tier, 0
     * included; an upgrade the window did not show keeps its tier. Costs are learned per tier (a tier
     * the window omits keeps its known cost). The queue is replaced only when the snapshot has all of it.
     */
    public void snapshot(TeamUpgradeShop.Snapshot s, long now) {
        if (s == null) return;
        tiers.putAll(s.tiers);
        for (Map.Entry<String, int[]> e : s.costs.entrySet()) learnCosts(e.getKey(), e.getValue());
        if (s.queueComplete) {
            traps.clear();
            traps.addAll(s.traps);
            // The window is the server's word on the queue: the trigger in progress is settled by it.
            triggerClosed = true;
            triggerRemoved = null;
            triggerRemovedIndex = -1;
        }
    }

    private void learnCosts(String key, int[] shown) {
        int[] known = learnedCosts.get(key);
        if (known == null) {
            learnedCosts.put(key, shown.clone());
            return;
        }
        int[] out = new int[Math.max(known.length, shown.length)];
        for (int i = 0; i < out.length; i++) {
            int was = i < known.length ? known[i] : -1;
            int is = i < shown.length ? shown[i] : -1;
            out[i] = is >= 0 ? is : was;
        }
        learnedCosts.put(key, out);
    }

    /** Minimum tiers read off armour and effects; raises only. */
    public void gear(Map<String, Integer> raises) {
        if (raises == null) return;
        for (Map.Entry<String, Integer> e : raises.entrySet()) {
            if (e.getKey() != null && e.getValue() != null) raise(e.getKey(), e.getValue());
        }
    }

    private void raise(String key, int tier) {
        if (tier <= 0) return;
        Integer cur = tiers.get(key);
        if (cur == null || cur < tier) tiers.put(key, tier);
    }

    /** Owned tier of an upgrade key (or unknown entry name); 0 when not owned. */
    public int tier(String key) {
        Integer t = tiers.get(key);
        return t == null ? 0 : t;
    }

    /** Every upgrade this state knows of (owned, or seen in the window): shop order, unknown names after. */
    public List<String> keys() {
        List<String> out = new ArrayList<String>();
        for (TeamUpgradeCatalog.Upgrade u : TeamUpgradeCatalog.upgrades()) {
            if (tiers.containsKey(u.key)) out.add(u.key);
        }
        for (String k : tiers.keySet()) {
            if (TeamUpgradeCatalog.order(k) < 0) out.add(k);
        }
        return out;
    }

    /** Queued traps in firing order. */
    public List<String> traps() {
        return Collections.unmodifiableList(new ArrayList<String>(traps));
    }

    /** Cost of {@code tier} read from the shop window, or -1. */
    public int learnedCost(String key, int tier) {
        int[] c = learnedCosts.get(key);
        if (c == null || tier < 1 || tier > c.length) return -1;
        return c[tier - 1];
    }

    /** How many tiers the shop window listed for {@code key}, or 0 when never seen. */
    public int learnedTierCount(String key) {
        int[] c = learnedCosts.get(key);
        return c == null ? 0 : c.length;
    }

    /** The trap that fired, while it is still flashing at {@code now}; else null. */
    public String firedTrap(long now) {
        if (firedTrap == null || now < firedAt || now - firedAt >= FIRED_FLASH_MS) return null;
        return firedTrap;
    }

    /** Queue position the last fired trap had, or -1. */
    public int firedIndex() {
        return firedIndex;
    }

    /** When the last trap fired. */
    public long firedAt() {
        return firedAt;
    }

    /** True when nothing is owned or queued. */
    public boolean isEmpty() {
        if (!traps.isEmpty()) return false;
        for (Integer t : tiers.values()) if (t != null && t > 0) return false;
        return true;
    }
}

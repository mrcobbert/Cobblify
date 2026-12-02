package com.bedwarsqol.feature;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * One same-instant run of lobby join (or leave) broadcasts, for the Party Join Alert. Broadcasts
 * within {@link #BURST_TICKS} ticks of each other accumulate; once the run falls quiet it is judged,
 * with the partymates known at that moment (later than the join lines, so the tab has caught up).
 *
 * <p>Without partymates ({@code null}: no fresh party roster) the rule is the one the Party Join
 * Alert always used: {@link #PARTY_MIN}+ names is a party, unless our own name is among them (then
 * it is our own party arriving). With partymates, names that are neither self nor a known partymate
 * are strangers, and {@link #PARTY_MIN}+ strangers is a party, except that a burst holding our own
 * join is still suppressed while fewer than {@code expected} partymates are matched by name in it
 * (one unresolved, nicked or late could be hiding among the "strangers").
 *
 * <p>Single-threaded (chat and ticks both run on the client thread).
 */
public final class JoinBurst {

    public static final int BURST_TICKS = 3; // broadcasts within ~0.15s count as the same instant
    public static final int PARTY_MIN = 3;   // 3+ names arriving/leaving at once = a premade party

    private final List<String> names = new ArrayList<>();
    private int sinceTicks = BURST_TICKS + 1; // start "closed" so the first broadcast opens fresh

    public void add(String name) {
        if (sinceTicks > BURST_TICKS) names.clear(); // a new burst (the prior one already closed)
        names.add(name);
        sinceTicks = 0;
    }

    /**
     * Advance one tick; true exactly once, on the tick a just-closed burst proves a party (not ours).
     * {@code self} and {@code partymates} are read now, at close.
     */
    public boolean closedAsParty(String self, PartyRoster.Partymates partymates) {
        if (!names.isEmpty() && ++sinceTicks > BURST_TICKS) {
            boolean party = judge(self, partymates);
            names.clear();
            return party;
        }
        return false;
    }

    /**
     * True when the next {@link #closedAsParty} call judges a burst, so a caller can bring the
     * partymates up to date right before that call only.
     */
    public boolean closesOnNextTick() {
        return !names.isEmpty() && sinceTicks >= BURST_TICKS;
    }

    public void reset() {
        names.clear();
        sinceTicks = BURST_TICKS + 1;
    }

    private boolean judge(String self, PartyRoster.Partymates partymates) {
        String selfKey = self == null ? null : self.toLowerCase(Locale.ROOT);
        boolean hasSelf = false;
        int strangers = 0;
        Set<String> matched = new HashSet<>();
        for (String name : names) {
            String key = name == null ? "" : name.toLowerCase(Locale.ROOT);
            if (selfKey != null && key.equals(selfKey)) {
                hasSelf = true;
            } else if (partymates != null && partymates.keys.contains(key)) {
                matched.add(key);
            } else {
                strangers++;
            }
        }
        if (partymates == null) return names.size() >= PARTY_MIN && !hasSelf;
        if (hasSelf && matched.size() < partymates.expected) return false;
        return strangers >= PARTY_MIN;
    }
}

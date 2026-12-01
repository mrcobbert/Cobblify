package com.bedwarsqol.feature;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * The player's party as Hypixel last reported it on this connection ({@code hypixel:party_info}),
 * with names from {@link PartyNames}. Plain client-thread state, one instance owned by the platform
 * adapter. {@code now} is passed in (milliseconds from the same clock as the replies).
 *
 * <p>A reply is {@link #fresh} for under {@link #FRESH_MS}. Without a fresh reply every reader gets
 * {@code null} and keeps its existing behavior.
 */
public final class PartyRoster {

    public static final long FRESH_MS = 3L * 60 * 1000;

    /** Partymates for the Party Join Alert: lower-case resolved names, and how many there are in all. */
    public static final class Partymates {
        /** Lower-case names of the resolved members other than self; empty when solo. */
        public final Set<String> keys;
        /** Members other than self, resolved or not. */
        public final int expected;

        public Partymates(Set<String> keys, int expected) {
            this.keys = keys == null ? Collections.<String>emptySet()
                    : Collections.unmodifiableSet(new HashSet<>(keys));
            this.expected = expected;
        }
    }

    private final PartyNames names;
    private boolean hasReply;
    private boolean inParty;
    private List<HypixelPartyCodec.Member> members = Collections.emptyList();
    private long receivedAt;
    private boolean changing;
    /** A request went out after the last {@link #markChanging()}; when, on the replies' clock. */
    private boolean sentSinceChange;
    private long sentSinceChangeAt;

    public PartyRoster(PartyNames names) {
        this.names = names;
    }

    /** A decoded reply (ours or another mod's). Error frames and {@code null} leave the roster as is. */
    public void onReply(HypixelPartyCodec.Reply reply, long now) {
        if (reply == null || !reply.success) return;
        hasReply = true;
        inParty = reply.inParty;
        members = reply.members;
        receivedAt = now;
        // Replies carry no request id: one that left Hypixel before the change line would read as
        // the new party. Only a reply after a request sent after the line ends the change.
        if (changing && sentSinceChange && now >= sentSinceChangeAt) {
            changing = false;
            sentSinceChange = false;
        }
    }

    /**
     * A party membership chat line arrived: partymates are unknown until a good reply to a request
     * sent after it (see {@link #onRequestSent}).
     */
    public void markChanging() {
        changing = true;
        sentSinceChange = false;
    }

    /** We sent a {@code party_info} request ({@code now} on the replies' clock). */
    public void onRequestSent(long now) {
        if (!changing) return;
        sentSinceChange = true;
        sentSinceChangeAt = now;
    }

    public boolean fresh(long now) {
        return hasReply && now - receivedAt < FRESH_MS;
    }

    /** Members of the last good reply in reply order; empty before one or when not in a party. */
    public List<HypixelPartyCodec.Member> members() {
        return members;
    }

    /**
     * Names for the overlay's "Your Party", or {@code null} (caller keeps today's path) when the
     * roster is not fresh, we are off Hypixel, the context is {@code MENU}, or self is unknown.
     * Not in a party gives {@code [self]}; otherwise leader, mods, then members (reply order within a
     * role), self included, unresolved members left out. Never holds a {@code null}.
     */
    public List<String> overlayNames(String self, boolean onHypixel, String context, long now) {
        if (!fresh(now) || !onHypixel || "MENU".equals(context) || self == null || self.isEmpty()) return null;
        if (!inParty) return Collections.singletonList(self);
        List<String> out = new ArrayList<>(members.size());
        for (HypixelPartyCodec.Role role : HypixelPartyCodec.Role.values()) {
            for (HypixelPartyCodec.Member m : members) {
                if (m.role != role) continue;
                String name = isSelfUuid(m) ? self : names.name(m.uuid, now);
                if (name != null && !name.isEmpty()) out.add(name);
            }
        }
        return out;
    }

    /**
     * Partymates for the Party Join Alert, or {@code null} when the roster is not fresh or a party
     * change line is not yet answered (see {@link #markChanging()}). Self is recognised by UUID or by name.
     */
    public Partymates partymates(String self, long now) {
        if (!fresh(now) || changing) return null;
        if (!inParty) return new Partymates(Collections.<String>emptySet(), 0);
        String selfKey = self == null ? null : self.toLowerCase(Locale.ROOT);
        Set<String> keys = new HashSet<>();
        int expected = 0;
        for (HypixelPartyCodec.Member m : members) {
            if (isSelfUuid(m)) continue;
            String name = names.name(m.uuid, now);
            String key = name == null || name.isEmpty() ? null : name.toLowerCase(Locale.ROOT);
            if (key != null && key.equals(selfKey)) continue;
            expected++;
            if (key != null) keys.add(key);
        }
        return new Partymates(keys, expected);
    }

    /** Forget the reply (connect / disconnect). */
    public void reset() {
        hasReply = false;
        inParty = false;
        members = Collections.emptyList();
        receivedAt = 0;
        changing = false;
        sentSinceChange = false;
        sentSinceChangeAt = 0;
    }

    private boolean isSelfUuid(HypixelPartyCodec.Member m) {
        UUID self = names.selfUuid();
        return self != null && self.equals(m.uuid);
    }
}

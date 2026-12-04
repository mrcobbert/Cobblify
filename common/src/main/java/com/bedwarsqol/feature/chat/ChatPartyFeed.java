package com.bedwarsqol.feature.chat;

import com.bedwarsqol.feature.HypixelPartyCodec;
import com.bedwarsqol.feature.PartyRoster;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The party list the client gives the relay (TASK C9; PLAN 2026-12-01 "ChatPartyFeed", Amendments 7 and 14). The
 * relay routes a party message from A to B only when each lists the other, so this list is the whole of the client's
 * say in party routing.
 *
 * <p>While the roster is fresh and settled ({@link PartyRoster#partymates} not null) the list is its members as
 * canonical UUIDs, self excluded, leader first then mods then members (reply order within a role), at most
 * {@link ChatProtocol#MAX_PARTY}. Otherwise it is empty, so the player gets no party routing. The list goes out on
 * every connect ({@link #onConnect}, in {@code hello}) and then only when its set of UUIDs changes ({@link #poll}).
 * Client-thread state.
 */
public final class ChatPartyFeed {

    private Set<String> lastSent;

    /** The UUIDs to send now (see the class comment). Never null. */
    public static List<String> members(PartyRoster roster, UUID self, long now) {
        if (roster == null || roster.partymates(null, now) == null) {
            return Collections.emptyList();
        }
        String selfId = ChatProtocol.undashed(self);
        List<String> out = new ArrayList<String>();
        for (HypixelPartyCodec.Role role : HypixelPartyCodec.Role.values()) {
            for (HypixelPartyCodec.Member m : roster.members()) {
                if (m.role != role) {
                    continue;
                }
                String id = ChatProtocol.undashed(m.uuid);
                if (id == null || id.equals(selfId) || out.contains(id)) {
                    continue;
                }
                out.add(id);
                if (out.size() == ChatProtocol.MAX_PARTY) {
                    return out;
                }
            }
        }
        return out;
    }

    /** A socket opened: the list for its {@code hello}, always. */
    public List<String> onConnect(PartyRoster roster, UUID self, long now) {
        List<String> list = members(roster, self, now);
        lastSent = new HashSet<String>(list);
        return list;
    }

    /** The list for a {@code party} frame when its set changed since the last one sent, otherwise null. */
    public List<String> poll(PartyRoster roster, UUID self, long now) {
        List<String> list = members(roster, self, now);
        Set<String> set = new HashSet<String>(list);
        if (set.equals(lastSent)) {
            return null;
        }
        lastSent = set;
        return list;
    }
}

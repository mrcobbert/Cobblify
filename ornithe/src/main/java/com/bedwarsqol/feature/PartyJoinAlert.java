package com.bedwarsqol.feature;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.stats.HypixelContext;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.EnumChatFormatting;
import com.bedwarsqol.ornithe.ChatReceivedEvent;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Party Join Alert: prints a red {@code "Party Joined"} / {@code "Party Left"} to chat when a premade
 * team drops into — or pulls out of — your Bedwars pregame lobby.
 *
 * <p><b>The signal.</b> A party is teleported in (and pulled out) as one unit, so its members'
 * broadcasts all land in the same instant — joins as {@code "<name> has joined (n/m)!"}, leaves as
 * {@code "<name> has quit!"} or {@code "<name> disconnected."}. We count broadcasts that arrive
 * together — within {@link JoinBurst#BURST_TICKS} of each other — and alert when {@link JoinBurst#PARTY_MIN}
 * or more land at once. Solo queuers trickle in and out one at a time and never reach that count; two parties moving
 * in quick succession are separated by the gap between their bursts, so each fires its own alert. Joins
 * and leaves are tracked as separate bursts, so a leaving party and an arriving solo never merge.
 *
 * <p>(Since Hypixel's pregame name obfuscation the lobby hides every enemy's name and skin, so this
 * timing signal — who arrives/leaves together — is all we have; identity-based detection is impossible.)
 *
 * <p><b>Our own party.</b> When we queue with a premade, our party is teleported in as one unit too,
 * so our partymates' joins burst together exactly like an enemy party's would. The rule lives in common
 * {@link JoinBurst} and is judged when the burst closes, with the partymates
 * {@link PartyRosterWatch#roster()} knows at that moment ({@link PartyRoster#partymates}):
 * <ul>
 *   <li><b>A fresh Hypixel party roster</b> (including a fresh solo one): our own name and every partymate
 *       matched by name are not counted, so 3+ strangers alert even when they land in the same instant as
 *       our own join. If our join is in the burst but not every partymate was matched by name (one is
 *       unresolved, nicked or late), the burst is suppressed as before, because the unmatched one could be
 *       among the "strangers".</li>
 *   <li><b>No fresh roster</b> (off the Mod API, stale, or a party change line since the last reply): the old
 *       rule exactly. Our own join tags the burst as ours and it is suppressed; an enemy party's burst never
 *       contains our join, so it alerts.</li>
 * </ul>
 * A leaving party never carries our own quit (we are gone before it broadcasts), so without a roster leave
 * bursts are judged on size alone; with one, known partymates leaving are not counted.
 *
 * <p><b>Guards.</b> A "Sending you to …" teleport drops any open burst, and we only run in the pregame
 * waiting lobby. Chat and tick events both run on the client thread (Hypixel re-queues chat packets onto
 * it), so the burst state and the roster read need no synchronisation; {@link WorldEvent.Load} resets as a
 * safety net.
 */
public final class PartyJoinAlert {

    /** "<name> has joined (n/m)!" — the per-join lobby broadcast; group 1 = name. */
    private static final Pattern JOIN =
            Pattern.compile("([A-Za-z0-9_]{3,16}) has joined \\(\\d+/\\d+\\)!");
    /** "<name> has quit!" / "<name> disconnected." — the per-leave lobby broadcasts; group 1 = name. */
    private static final Pattern LEAVE =
            Pattern.compile("([A-Za-z0-9_]{3,16}) (?:has quit!|disconnected\\.)");

    private final JoinBurst joins = new JoinBurst();  // same-instant arrivals
    private final JoinBurst leaves = new JoinBurst(); // same-instant departures
    private int partiesInLobby;               // net enemy parties currently in this lobby (reset on teleport/world load)

    /** Mirror of {@link #partiesInLobby} for out-of-instance readers (the lobby dashboard export). */
    private static volatile int lobbyPartyCount;

    /** The net enemy-party count in the current lobby; 0 when not in a pregame lobby. */
    public static int partiesInLobby() {
        return lobbyPartyCount;
    }

    public void onWorldLoad() {
        reset();
    }

    public void onChat(ChatReceivedEvent event) {
        if (event == null || event.message == null) return;
        ClientSettings cfg = BedwarsQol.config;
        if (cfg == null || !cfg.partyJoinAlert) return;
        if (!HypixelContext.isOnHypixel() || !HypixelContext.isInBedwars()
                || HypixelContext.isInActiveBedwarsGame()) return;
        String msg = EnumChatFormatting.getTextWithoutFormattingCodes(event.message.getUnformattedText());
        if (msg == null) return;
        handleChat(msg.trim());
    }

    private void handleChat(String msg) {
        if (msg.startsWith("Sending you to ")) { // teleport to a new mini-server
            reset();
            return;
        }
        Matcher j = JOIN.matcher(msg);
        if (j.matches()) { joins.add(j.group(1)); return; }
        Matcher l = LEAVE.matcher(msg);
        if (l.matches()) leaves.add(l.group(1));
    }

    public void onClientTick() {
        tick();
    }

    private void tick() {
        ClientSettings cfg = BedwarsQol.config;
        if (cfg == null || !cfg.partyJoinAlert
                || !HypixelContext.isOnHypixel()
                || !HypixelContext.isInBedwars()
                || HypixelContext.isInActiveBedwarsGame()) {
            reset();
            return;
        }
        // Once a burst goes quiet, decide with self and the partymates known now: 3+ strangers at once = a
        // party (see JoinBurst; no fresh roster = the old rule). partiesInLobby is a net count: a joining
        // party adds one, a leaving party removes one (floored at 0).
        String self = selfName();
        // A burst closes 4 quiet ticks after its last line, and the roster watch reads the tab only every
        // 10 ticks: read it now, on the closing tick only, so the partymates are as fresh as the tab.
        if (joins.closesOnNextTick() || leaves.closesOnNextTick()) PartyRosterWatch.refreshTabNames();
        PartyRoster.Partymates partymates = PartyRosterWatch.roster().partymates(self, PartyRosterWatch.now());
        if (joins.closedAsParty(self, partymates)) announce("Party Joined", ++partiesInLobby);
        if (leaves.closedAsParty(self, partymates)) {
            announce("Party Left", partiesInLobby = Math.max(0, partiesInLobby - 1));
        }
        lobbyPartyCount = partiesInLobby;
    }

    private static String selfName() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return null;
        return mc.thePlayer.getName();
    }

    private static void announce(String label, int inLobby) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return;
        mc.thePlayer.addChatMessage(ModChat.mark(new ChatComponentText(
                EnumChatFormatting.RED + label + " (" + inLobby + " in lobby)")));
    }

    private void reset() {
        joins.reset();
        leaves.reset();
        partiesInLobby = 0;
        lobbyPartyCount = 0;
    }
}

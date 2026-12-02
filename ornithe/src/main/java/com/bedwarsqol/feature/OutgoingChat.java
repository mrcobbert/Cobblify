package com.bedwarsqol.feature;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.stats.GameSessionTracker;
import com.bedwarsqol.stats.HypixelContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.EnumChatFormatting;
import com.bedwarsqol.ornithe.ChatReceivedEvent;
import com.bedwarsqol.ornithe.ServerConnectEvent;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared outgoing-chat gatekeeper for typed chat, IncSender, SweatReport, and AutoGG.
 *
 * <p>All managed sends share one Hypixel-safe pacing rule. Priority is MANUAL &gt; INC &gt; AUTO.
 * Optional automation pauses while the chat GUI is open and is cancelled on stale context or when
 * the player submits normal chat / INC. Held manual text is never silently dropped. Slash commands
 * bypass pacing but still update send clocks. Party epoch only invalidates party-targeted sends.
 * Off Hypixel nothing is intercepted: typed chat goes straight through vanilla.
 *
 * <p>Ornithe only: party chat is unpaced ({@link OutgoingChatCore#setUnpacedPartyChat}). The INC key
 * goes out on the next flush with no cooldown, and typed lines skip the gap while Hypixel's channel
 * is PARTY. Normal chat and automation keep the pacing.
 */
public final class OutgoingChat {

    /** Forge/Lunar parity; unused here while the core's unpaced party chat is on. */
    public static final long INC_COOLDOWN_MS = 2000L;

    private static final OutgoingChat INSTANCE = new OutgoingChat();

    public static OutgoingChat get() {
        return INSTANCE;
    }

    private final OutgoingChatCore core = new OutgoingChatCore();
    private final PartyEpoch partyEpoch = new PartyEpoch();
    private boolean passthrough;
    /** Bumped per login on the netty thread; the client thread resets the channel when it moves. */
    private final AtomicInteger connections = new AtomicInteger();
    private int connectionSeen;

    private final OutgoingChatCore.FeatureGate features = new OutgoingChatCore.FeatureGate() {
        public boolean enabled(OutgoingChatKind kind) {
            return featureEnabled(kind);
        }
    };

    private OutgoingChat() {
        core.setUnpacedPartyChat(true);
    }

    public boolean isPassthrough() {
        return passthrough;
    }

    public int partyEpoch() {
        return partyEpoch.current();
    }

    public OutgoingChatCore.SweatFlight sweatFlight() {
        return core.sweatFlight();
    }

    /** Resume a partly-sent report, or re-arm SweatReport to rebuild one. */
    public boolean consumeSweatRetry() {
        long now = System.currentTimeMillis();
        boolean consumed = core.consumeSweatRetry(now);
        if (consumed) flush(now);
        return consumed;
    }

    public void resetSweatForNewGame() {
        core.resetSweatForNewGame();
    }

    public void markSweatDone() {
        core.markSweatDone();
    }

    public boolean canSubmitInc(long nowMs) {
        return core.canSubmitInc(nowMs, INC_COOLDOWN_MS);
    }

    // ---- feature submit APIs ------------------------------------------------

    /**
     * Intercept a player-originated {@code sendChatMessage}. Returns true when the original call
     * should be cancelled (held, sent via passthrough, or slash-command bypass).
     */
    public boolean interceptPlayerSend(String message) {
        if (message == null || message.isEmpty()) return false;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return false;

        syncConnection();
        long now = System.currentTimeMillis();
        OutgoingChatCore.InterceptResult result =
                core.interceptPlayerSend(message, liveContext(), now);
        applyDecision(result.decision, now);
        return result.handled;
    }

    /**
     * Player submitted from the chat GUI (including client commands that never reach
     * {@code EntityPlayerSP}). Cancels optional automation and starts the quiet window.
     */
    public void onUserIntent(String message) {
        core.onUserIntent(System.currentTimeMillis());
    }

    public void cancelKind(OutgoingChatKind kind) {
        applyDecision(core.cancelKind(kind), System.currentTimeMillis());
    }

    public boolean submitInc(String text) {
        long now = System.currentTimeMillis();
        if (!core.submitInc(text, liveContext(), now, INC_COOLDOWN_MS)) return false;
        flush(now);
        return true;
    }

    /** Submit a whole report; lines are delivered one per pacing slot. */
    public void submitSweat(java.util.List<String> lines) {
        long now = System.currentTimeMillis();
        core.submitSweat(lines, liveContext(), now);
        flush(now);
    }

    public void submitAutoGg(String text) {
        long now = System.currentTimeMillis();
        core.submit(OutgoingChatKind.AUTOGG, text, liveContext(), now);
        flush(now);
    }

    // ---- tick / lifecycle ---------------------------------------------------

    public void onClientTick() {
        flush(System.currentTimeMillis());
    }

    public void onWorldLoad() {
        applyDecision(core.invalidateAll(), System.currentTimeMillis());
        partyEpoch.bump();
    }

    /**
     * A new server connection (login finished, netty thread). Hypixel's chat channel is unknown
     * until it names one, so typed chat is paced again. Not on world load: that also fires on every
     * server switch inside one Hypixel connection, and Hypixel keeps the channel across those.
     * Only counted here; {@link #syncConnection} applies it on the client thread, before the new
     * connection's first chat line or send touches the channel.
     */
    public void onServerConnect(ServerConnectEvent event) {
        connections.incrementAndGet();
    }

    /** Client thread: reset the channel once per new connection. Idempotent. */
    private void syncConnection() {
        int now = connections.get();
        if (now == connectionSeen) return;
        connectionSeen = now;
        core.resetChannel();
    }

    public void onChat(ChatReceivedEvent event) {
        if (event == null || event.message == null) return;
        syncConnection();
        String plain = EnumChatFormatting.getTextWithoutFormattingCodes(
                event.message.getUnformattedText());
        boolean ended = partyEpoch.observeChat(plain);
        if (ended) {
            // Leave/kick/disband — finalize any Sweat tied to the prior party.
            core.onPartyEpochAdvanced();
        }
        core.observeChat(plain); // "You are now in the PARTY channel" and its siblings
        // Hypixel keeps the PARTY channel after the party ends, so typed lines would land in all chat:
        // pace them again, as a not-in-party roster does.
        if (ended || PartyEpoch.isNotInPartyReply(plain)) core.observeRoster(false);
    }

    /**
     * A fresh Hypixel Mod API party roster (client thread, from {@link PartyRosterWatch}): in a party
     * restores {@code /pc}; not in a party changes nothing there, see {@link PartyEpoch#observeRoster}.
     * Not in a party does take typed chat out of the PARTY channel's unpaced path. Both idempotent.
     */
    public void onRoster(boolean inParty) {
        syncConnection();
        partyEpoch.observeRoster(inParty);
        core.observeRoster(inParty);
    }

    private void flush(long nowMs) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return;
        syncConnection();
        boolean chatOpen = mc.currentScreen instanceof GuiChat;
        // Drain until idle or waiting on pacing — at most a few steps (send + notices).
        for (int i = 0; i < 4; i++) {
            OutgoingChatCore.Decision d = core.tick(liveContext(), nowMs, chatOpen, features);
            if (d.send == null && d.notices.isEmpty()) break;
            applyDecision(d, nowMs);
            if (d.send != null) break; // one wire send per flush burst
        }
    }

    private void applyDecision(OutgoingChatCore.Decision d, long nowMs) {
        if (d == null) return;
        for (OutgoingChatRequest held : d.notices) noticeHeldManualInvalid(held, d.noticeWhy);
        if (d.send != null) dispatch(d.send, nowMs);
    }

    private void dispatch(OutgoingChatRequest request, long nowMs) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || request == null) return;
        passthrough = true;
        try {
            mc.thePlayer.sendChatMessage(request.text);
        } finally {
            passthrough = false;
        }
        core.acknowledgeDelivered(request, nowMs);
    }

    private OutgoingChatCore.LiveContext liveContext() {
        return new OutgoingChatCore.LiveContext(
                GameSessionTracker.currentSessionId(),
                currentServerKey(),
                HypixelContext.isInActiveBedwarsGame(),
                partyEpoch.current(),
                partyEpoch.inParty(),
                HypixelContext.isOnHypixel());
    }

    private static boolean featureEnabled(OutgoingChatKind kind) {
        if (kind == OutgoingChatKind.MANUAL) return true;
        ClientSettings cfg = BedwarsQol.config;
        if (cfg == null) return false;
        switch (kind) {
            case INC: return cfg.pcIncKey;
            case SWEAT: return cfg.playerStats && cfg.statsSweatReport;
            case AUTOGG: return cfg.autoGg;
            default: return false;
        }
    }

    static String currentServerKey() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.isSingleplayer()) return "";
        ServerData server = mc.getCurrentServerData();
        if (server == null || server.serverIP == null) return "";
        return server.serverIP.toLowerCase();
    }

    private static void noticeHeldManualInvalid(OutgoingChatRequest held, String why) {
        if (held == null || held.text == null) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return;
        String preview = held.text.length() > 40 ? held.text.substring(0, 40) + "..." : held.text;
        mc.thePlayer.addChatMessage(ModChat.mark(new ChatComponentText(
                "§8[Chat] §7Held message not sent (" + why + "): §f" + preview)));
    }

    // ---- test hooks ---------------------------------------------------------

    OutgoingChatCore coreForTest() { return core; }
    PartyEpoch partyEpochForTest() { return partyEpoch; }
    void resetForTest() {
        core.reset();
        passthrough = false;
    }
}

package com.bedwarsqol.feature.ping;

/**
 * Whether the Ping prober may start a probe this tick (PLAN 2026-12-04-ping, hard rule 1). Every input is the
 * current state read on the tick that would start the probe; the draw heartbeat is evidence the HUD is on screen,
 * the other inputs veto it. Pure: the caller fills {@link Inputs}.
 */
public final class PingGate {

    /** The Ping HUD must have drawn live within this long before the tick. */
    public static final long DRAWN_WITHIN_MS = 1_000L;

    private PingGate() {
    }

    /** The gate's inputs. {@link #allOpen} gives a state where every input passes (tests flip one at a time). */
    public static final class Inputs {
        public long now;
        /** When the Ping HUD last drew live (not Edit HUD, not an example, not a recording); MIN_VALUE if never. */
        public long lastDrawnAt = Long.MIN_VALUE;
        /** The Ping module's switch. */
        public boolean moduleOn;
        /** F1. */
        public boolean hideGui;
        /** F3 (the Cobblify HUD does not draw under it). */
        public boolean debugInfo;
        /** The tab-list key, read live. */
        public boolean tabKeyDown;
        /** The HUD's own tab-list decision from the last frame. */
        public boolean tabHidesHud;
        /** The Rewind clean view skips the overlay. */
        public boolean cleanView;
        /** A screen other than chat is open. */
        public boolean menuOpen;
        public boolean inWorld;
        public boolean singleplayer;
        public boolean lan;
        /** The game has server data for this connection (a multiplayer server). */
        public boolean hasServerData;
        /** The game connection is open. */
        public boolean channelOpen;
        /** The game connection's remote address is a resolved internet address. */
        public boolean resolvedAddress;
        /** A Rewind recording is playing. */
        public boolean rewindPlaying;

        public static Inputs allOpen(long now) {
            Inputs i = new Inputs();
            i.now = now;
            i.lastDrawnAt = now;
            i.moduleOn = true;
            i.inWorld = true;
            i.hasServerData = true;
            i.channelOpen = true;
            i.resolvedAddress = true;
            return i;
        }
    }

    public static boolean open(Inputs i) {
        if (i == null) return false;
        boolean drawn = i.lastDrawnAt != Long.MIN_VALUE && i.now - i.lastDrawnAt >= 0
                && i.now - i.lastDrawnAt <= DRAWN_WITHIN_MS;
        return drawn
                && i.moduleOn
                && !i.hideGui
                && !i.debugInfo
                && !i.tabKeyDown
                && !i.tabHidesHud
                && !i.cleanView
                && !i.menuOpen
                && i.inWorld
                && !i.singleplayer
                && !i.lan
                && i.hasServerData
                && i.channelOpen
                && i.resolvedAddress
                && !i.rewindPlaying;
    }
}

package com.bedwarsqol.feature.ping;

/**
 * The Ping HUD's number (PLAN 2026-12-04-ping, Display): a fresh measured reading as measured (a real 1 ms
 * included); otherwise the tab-list latency only when it is above 1 (Hypixel game servers list everyone at 1, so a
 * tab-list 1 is never shown); otherwise {@code --}.
 */
public final class PingDisplay {

    private PingDisplay() {
    }

    /**
     * @param measured {@link PingSchedule#reading}: a fresh measured median, or negative for none
     */
    public static String text(boolean singleplayer, boolean hasTab, int tabMs, int measured) {
        if (singleplayer) return "--";
        if (measured >= 0) return Integer.toString(measured);
        if (hasTab && tabMs > 1) return Integer.toString(tabMs);
        return "--";
    }
}

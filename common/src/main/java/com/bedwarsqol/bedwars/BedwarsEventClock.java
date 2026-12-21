package com.bedwarsqol.bedwars;

import com.bedwarsqol.game.DuelsRules;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The running Bed Wars game's own clock: the sidebar line that names the next event and its countdown
 * ({@code Diamond II in 5:32}), and when each event falls due after the game starts.
 *
 * <p>The schedule holds only what was measured in real recordings (33 games, 2026-12-14 to 2026-12-18), and
 * each event only for the modes it was measured in; every other (mode, event) pair has no offset. No value is
 * assumed.
 *
 * <p>Hypixel puts one stray symbol (an emoji) into the line ({@code Diamond II in 👽5:32}), so every line is
 * {@link DuelsRules#clean cleaned} before it is matched. Platform-neutral.
 */
public final class BedwarsEventClock {

    private static final Pattern EVENT_LINE = Pattern.compile("^(.+) in (\\d+):(\\d\\d)$");

    private static final String EIGHT_TWO = "BEDWARS_EIGHT_TWO";
    private static final String FOUR_FOUR = "BEDWARS_FOUR_FOUR";
    private static final String FOUR_THREE = "BEDWARS_FOUR_THREE";

    private BedwarsEventClock() {}

    /** One sample of the event line: the event's name and the seconds its countdown shows. */
    public static final class Reading {
        public final String event;
        public final int secondsLeft;

        public Reading(String event, int secondsLeft) {
            this.event = event;
            this.secondsLeft = secondsLeft;
        }

        @Override
        public String toString() {
            return event + " in " + secondsLeft + "s";
        }
    }

    /** The first line of the form {@code <event> in M:SS} (cleaned), or null when no line has that form. */
    public static Reading parse(List<String> sidebarLines) {
        if (sidebarLines == null) return null;
        for (String line : sidebarLines) {
            if (line == null) continue;
            Matcher m = EVENT_LINE.matcher(DuelsRules.clean(line));
            if (!m.matches()) continue;
            String event = m.group(1).trim();
            if (event.isEmpty()) continue;
            try {
                int minutes = Integer.parseInt(m.group(2));
                int seconds = Integer.parseInt(m.group(3));
                return new Reading(event, minutes * 60 + seconds);
            } catch (NumberFormatException e) {
                continue;                                         // an absurd minute count
            }
        }
        return null;
    }

    /**
     * Seconds after the game's start at which {@code event} falls due in {@code mode} (a Hypixel mode id), or
     * {@code -1} when that pair was not measured.
     */
    public static int offsetSeconds(String mode, String event) {
        if (mode == null || event == null) return -1;
        boolean eightTwo = mode.equals(EIGHT_TWO);
        boolean fourFour = mode.equals(FOUR_FOUR);
        boolean fourThree = mode.equals(FOUR_THREE);
        if (event.equals("Diamond II")) return eightTwo || fourFour || fourThree ? 360 : -1;
        if (event.equals("Emerald II")) return eightTwo || fourFour || fourThree ? 720 : -1;
        if (event.equals("Diamond III")) return eightTwo || fourFour ? 1080 : -1;
        if (event.equals("Emerald III")) return eightTwo ? 1440 : -1;
        if (event.equals("Bed gone")) return eightTwo ? 1800 : -1;
        if (event.equals("Sudden Death")) return eightTwo ? 2400 : -1;
        return -1;
    }
}

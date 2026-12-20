package com.bedwarsqol.feature;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads one chat line or title into a Team Upgrades event (research-hypixel.md §3): a purchase
 * broadcast, a trap set off, or a trap removed from the queue.
 *
 * <p>Only Hypixel's own broadcast counts, never a line a player typed (A5, same rule as
 * {@code GeneratorUpgradeParse}): a line with a sender is refused, a line containing {@code ": "} is
 * refused (player chat always has one; the one exception is Castle's {@code <Bed> Bed: } prefix on
 * the Reveal line), and a purchase must have its item in gold, which players cannot type. The item
 * must also be a catalogue trap, upgrade tier or upgrade name, which keeps the item shop's
 * {@code You purchased Wool} out.
 *
 * <p>A purchase reads {@code <name> purchased <item>} or {@code <name> unlocked <item>} (the free
 * upgrade line). An item that is an upgrade's own name with no tier ({@code Reinforced Armor}) is a
 * tierless purchase: the state raises that upgrade by one. {@code - Max Team Upgrades} is the
 * private-game modifier line.
 */
public final class TeamUpgradeChat {

    private TeamUpgradeChat() {}

    public enum Kind { PURCHASE, TRAP_FIRED, TRAP_REMOVED, MAX_UPGRADES }

    /**
     * One event. {@code item} is the catalogue name (traps under their current name; an upgrade's tier
     * name, or its key for a tierless purchase); null for a fired head and for {@code MAX_UPGRADES}.
     */
    public static final class Event {
        public final Kind kind;
        public final String item;

        public Event(Kind kind, String item) {
            this.kind = kind;
            this.item = item;
        }

        @Override
        public String toString() {
            return kind + "(" + item + ")";
        }
    }

    private static final char SECTION = '§';

    /** The private-game modifier line, as printed (trimmed). */
    public static final String MAX_LINE = "- Max Team Upgrades";

    private static final Pattern PURCHASE = Pattern.compile("^([A-Za-z0-9_]{1,16}) (?:purchased|unlocked) (.+)$");
    private static final Pattern SET_OFF = Pattern.compile("^(.+?) was set off!$");
    private static final Pattern REVEAL =
            Pattern.compile("^([A-Za-z]+ Bed: )?(?:Reveal|Alarm) [Tt]rap set off by \\S+ from .+ team!$");
    private static final Pattern REVEAL_SUBTITLE =
            Pattern.compile("^(?:[A-Za-z]+ Bed: )?(?:Reveal|Alarm) [Tt]rap set off by .+ team!$");
    private static final Pattern REMOVED = Pattern.compile("^Removed (.+) from the queue!$");
    private static final Pattern SUBTITLE = Pattern.compile("^Your (?:[A-Za-z]+ Bed )?(.+) has been set off!$");

    /**
     * The event in one chat line, or null. {@code plain} is the unformatted text, {@code formatted}
     * Minecraft's {@code getFormattedText()} (§ codes, possibly §r between runs), {@code sender} the
     * typed-chat player name the chat parser found, or null for a server line.
     */
    public static Event classify(String plain, String formatted, String sender) {
        if (sender != null || plain == null) return null;
        String text = TeamUpgradeCatalog.strip(plain).trim();
        if (text.isEmpty()) return null;

        Matcher reveal = REVEAL.matcher(text);
        if (reveal.matches()) {
            // Castle names the bed with "<Bed> Bed: "; nothing after that prefix may hold another ": "
            String prefix = reveal.group(1);
            String rest = prefix == null ? text : text.substring(prefix.length());
            return rest.contains(": ") ? null : new Event(Kind.TRAP_FIRED, TeamUpgradeCatalog.REVEAL_TRAP);
        }
        if (text.contains(": ")) return null;
        if (text.equals(MAX_LINE)) return new Event(Kind.MAX_UPGRADES, null);

        Matcher m = PURCHASE.matcher(text);
        if (m.matches()) {
            String item = m.group(2);
            String canonical = catalogueItem(item);
            if (canonical == null || !goldItem(formatted, item)) return null;
            return new Event(Kind.PURCHASE, canonical);
        }
        m = SET_OFF.matcher(text);
        if (m.matches()) {
            String trap = TeamUpgradeCatalog.trapName(m.group(1));
            return trap == null ? null : new Event(Kind.TRAP_FIRED, trap);
        }
        m = REMOVED.matcher(text);
        if (m.matches()) {
            String trap = TeamUpgradeCatalog.trapName(m.group(1));
            return trap == null ? null : new Event(Kind.TRAP_REMOVED, trap);
        }
        return null;
    }

    /**
     * The event in a title or subtitle, or null: {@code TRAP TRIGGERED!} fires a trap without naming it
     * (the state takes the head unless a named signal of the same trigger says otherwise);
     * {@code ALARM!!!} and {@code Reveal trap set off by <Team> team!} are the Reveal Trap's own;
     * {@code Your <Trap> has been set off!} fires that trap (an unknown name is kept as written;
     * Castle's {@code <Bed> Bed } is dropped). Players cannot send titles.
     */
    public static Event classifyTitle(String text) {
        if (text == null) return null;
        String t = TeamUpgradeCatalog.strip(text).trim();
        if (t.equals("TRAP TRIGGERED!")) return new Event(Kind.TRAP_FIRED, null);
        if (t.equals("ALARM!!!") || REVEAL_SUBTITLE.matcher(t).matches()) {
            return new Event(Kind.TRAP_FIRED, TeamUpgradeCatalog.REVEAL_TRAP);
        }
        Matcher m = SUBTITLE.matcher(t);
        if (m.matches()) {
            String name = m.group(1).trim();
            String trap = TeamUpgradeCatalog.trapName(name);
            return new Event(Kind.TRAP_FIRED, trap != null ? trap : name);
        }
        return null;
    }

    /**
     * Catalogue name of a purchased item, or null when it is no team upgrade or trap: a trap under its
     * current name, an upgrade key for a tierless purchase (never the forge, whose tiers are names), or
     * an exact tier name.
     */
    private static String catalogueItem(String item) {
        String trap = TeamUpgradeCatalog.trapName(item);
        if (trap != null) return trap;
        TeamUpgradeCatalog.Upgrade u = TeamUpgradeCatalog.upgrade(item);
        if (u != null && !u.namedTiers) return item;
        return TeamUpgradeCatalog.upgradeTier(item) != null ? item : null;
    }

    /**
     * True when the visible text of {@code formatted} ends with {@code item} (trailing space allowed) and
     * every non-space character of that item is drawn in gold (§6), however the server split it into
     * runs: {@code §6Heal Pool}, {@code §r§6Heal Pool§r}, {@code §6§lHeal Pool} and
     * {@code §6Reinforced Armor §r§6II§r} all pass; gold that ends before the item does not. The older
     * shape, an unbroken item with §6 anywhere in the codes right before it ({@code §6§rIron Forge}),
     * still passes too. Either way the line carries a §6 a player cannot type.
     */
    static boolean goldItem(String formatted, String item) {
        if (formatted == null || item == null || item.isEmpty()) return false;
        return goldThroughout(formatted, item) || goldRunBefore(formatted, item);
    }

    private static boolean goldRunBefore(String formatted, String item) {
        int end = formatted.length();
        while (true) {
            while (end > 0 && Character.isWhitespace(formatted.charAt(end - 1))) end--;
            if (end >= 2 && formatted.charAt(end - 2) == SECTION) end -= 2;
            else break;
        }
        if (!formatted.substring(0, end).endsWith(item)) return false;
        int i = end - item.length();
        boolean gold = false;
        while (i >= 2 && formatted.charAt(i - 2) == SECTION) {
            if (formatted.charAt(i - 1) == '6') gold = true;
            i -= 2;
        }
        return gold;
    }

    private static boolean goldThroughout(String formatted, String item) {
        StringBuilder visible = new StringBuilder(formatted.length());
        StringBuilder colours = new StringBuilder(formatted.length());
        char colour = 0;
        for (int i = 0; i < formatted.length(); i++) {
            char c = formatted.charAt(i);
            if (c == SECTION) {
                if (i + 1 < formatted.length()) {
                    char code = Character.toLowerCase(formatted.charAt(i + 1));
                    if ((code >= '0' && code <= '9') || (code >= 'a' && code <= 'f')) colour = code;
                    else if (code == 'r') colour = 0;
                }
                i++;
                continue;
            }
            visible.append(c);
            colours.append(colour);
        }
        int end = visible.length();
        while (end > 0 && Character.isWhitespace(visible.charAt(end - 1))) end--;
        int start = end - item.length();
        if (start < 0 || !visible.substring(start, end).equals(item)) return false;
        for (int i = start; i < end; i++) {
            if (!Character.isWhitespace(visible.charAt(i)) && colours.charAt(i) != '6') return false;
        }
        return true;
    }
}

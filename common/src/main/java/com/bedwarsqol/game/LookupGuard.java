package com.bedwarsqol.game;

import java.util.UUID;

/**
 * Whether a stats surface that can start a lookup on its own (the chat hover card, {@code /bw stats}) may start one,
 * by the game's {@link Rule}. Pure.
 *
 * <ul>
 *   <li>{@link #hover}: a name with a tab entry (or a UUID pinned from an earlier hover, passed the same way) is
 *       looked up by that UUID when the game accepts the entry, and otherwise refused outright: a refused entry
 *       (an NPC's version-2 UUID) never falls through to a lookup by name. A name with no tab entry is looked up by
 *       name when the game accepts the name alone (asked with a null UUID), so remote players (party, guild) still
 *       resolve.</li>
 *   <li>{@link #command}: the game is asked about the name and its tab entry, or with a null UUID when the name has
 *       none, before either resolution path (tab or Mojang) runs.</li>
 * </ul>
 *
 * Bed Wars' rule accepts everything, so its hover and command behave as before the guard.
 */
public final class LookupGuard {

    private LookupGuard() {}

    /** A game's lookup rule; {@code GameModule.looksUp} has this shape. */
    public interface Rule {
        /**
         * Whether {@code name} may be looked up. {@code tabUuid} is the UUID of its tab entry (or a pinned UUID), or
         * null when the name has no tab entry.
         */
        boolean looksUp(String name, UUID tabUuid);
    }

    /** What the hover card does. */
    public enum Hover {
        /** Look up the tab entry's UUID. */
        BY_UUID,
        /** Look up the bare name (no tab entry). */
        BY_NAME,
        /** Start no lookup: leave the vanilla card alone. */
        REFUSE
    }

    /** What {@code /bw stats} does. */
    public enum Command {
        /** Resolve and look up the name as usual. */
        LOOK_UP,
        /** Print the not-found card; start no request. */
        REFUSE
    }

    /** The hover card's lookup for {@code name}, whose tab entry (or pinned UUID) is {@code tabUuid}, or null. */
    public static Hover hover(String name, UUID tabUuid, Rule rule) {
        if (!rule.looksUp(name, tabUuid)) return Hover.REFUSE;
        return tabUuid != null ? Hover.BY_UUID : Hover.BY_NAME;
    }

    /** The command's lookup for {@code name}, whose tab entry is {@code tabUuid}, or null when it has none. */
    public static Command command(String name, UUID tabUuid, Rule rule) {
        return rule.looksUp(name, tabUuid) ? Command.LOOK_UP : Command.REFUSE;
    }
}

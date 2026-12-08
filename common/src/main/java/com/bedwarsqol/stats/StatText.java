package com.bedwarsqol.stats;

import java.util.List;

/**
 * The text one game draws for a player's stats on each surface, for the mode it shows now: the tab-list cell,
 * the nametag line, the chat hover card and the {@code /bw stats} card. Nicked and error results carry no
 * display name, so the command passes the name it was asked for.
 */
public interface StatText {

    /** The tab-list cell, or null to draw nothing. */
    String tab(PlayerStats stats);

    /** The nametag line, or null to draw nothing. */
    String nametag(PlayerStats stats);

    /** The lines appended to the chat hover card; empty to keep the vanilla card alone. */
    List<String> hoverCard(PlayerStats stats);

    /** The {@code /bw stats} card's lines in print order. */
    List<String> commandCard(String requestedName, PlayerStats stats);

    /** The line printed while the {@code /bw stats} lookup runs. */
    String commandFetching(String requestedName);

    /** The line the chat hover card shows while this game's stats are still loading. */
    String hoverLoading();
}

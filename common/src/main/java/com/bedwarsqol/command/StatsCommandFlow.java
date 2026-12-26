package com.bedwarsqol.command;

import com.bedwarsqol.game.LookupGuard;
import com.bedwarsqol.stats.PlayerStats;
import com.bedwarsqol.stats.StatText;

import java.util.UUID;

/**
 * The order of a {@code /bw stats} (or {@code /bw duels}) lookup, without Minecraft: first, on the client thread,
 * the game's lookup rule ({@link LookupGuard#command}) is asked about the name and its tab entry; a refused name
 * prints the game's not-found card and nothing else runs (no Mojang and no backend request). An admitted name prints
 * the fetching line and leaves a {@link Remote} step for the command's executor: the tab entry's UUID, else Mojang's
 * answer, then the backend fetch and the card. Bed Wars' rule accepts every name, so its sequence is the one the
 * command always had.
 */
public final class StatsCommandFlow {

    private StatsCommandFlow() {}

    /** Name to UUID (Mojang); null when the name is unknown. */
    public interface Resolver {
        UUID resolve(String name) throws Exception;
    }

    /** The backend lookup of the game's stats for a resolved player. */
    public interface Fetcher {
        PlayerStats fetch(UUID uuid, String name) throws Exception;
    }

    /** Where the card's lines go. */
    public interface Out {
        void line(String line);
    }

    /** The off-thread part of an admitted lookup. */
    public interface Remote {
        void run() throws Exception;
    }

    /**
     * Client thread. Asks {@code rule} about {@code name} and {@code tabUuid}, the UUID the client already knows for
     * it (the local player's or its tab entry's; null when it has none, and Mojang is asked off-thread).
     *
     * @param notFound the game's nicked / not-found result, printed through {@code text.commandCard}
     * @return null when the game refuses the name (the not-found card is already printed), else the step that
     *         resolves, fetches and prints, to run off the client thread
     */
    public static Remote start(final String name, final UUID tabUuid, LookupGuard.Rule rule, final StatText text,
                               final PlayerStats notFound, final Resolver resolver, final Fetcher fetcher,
                               final Out out) {
        if (LookupGuard.command(name, tabUuid, rule) == LookupGuard.Command.REFUSE) {
            printCard(out, text, name, notFound);
            return null;
        }
        out.line(text.commandFetching(name));
        return new Remote() {
            @Override
            public void run() throws Exception {
                UUID uuid = tabUuid != null ? tabUuid : resolver.resolve(name);
                if (uuid == null) {
                    printCard(out, text, name, notFound);
                    return;
                }
                printCard(out, text, name, fetcher.fetch(uuid, name));
            }
        };
    }

    private static void printCard(Out out, StatText text, String name, PlayerStats stats) {
        for (String line : text.commandCard(name, stats)) out.line(line);
    }
}

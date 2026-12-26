package com.bedwarsqol.command;

import com.mojang.authlib.GameProfile;
import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.feature.FeatureTasks;
import com.bedwarsqol.feature.ModChat;
import com.bedwarsqol.game.GameModule;
import com.bedwarsqol.game.Games;
import com.bedwarsqol.game.SurfaceGate;
import com.bedwarsqol.rewind.watch.PlaybackGate;
import com.bedwarsqol.stats.MojangNameResolver;
import com.bedwarsqol.stats.PlayerStats;
import com.bedwarsqol.stats.StatText;
import com.bedwarsqol.stats.StatsCache;
import com.bedwarsqol.stats.StatsGame;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.network.NetworkPlayerInfo;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.IChatComponent;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Prints a player's stats card to local chat: the game the player is in, else Bed Wars, or a named game. No longer
 * a command of its own — {@link BedwarsQolCommand} ({@code /bw}) is the single entry point and calls
 * {@link #showStats(String[])} for {@code /bw <player>} and {@code /bw stats [player]}, and
 * {@link #showStats(GameModule, String[])} with Duels for {@code /bw duels [player]} (no player defaults to
 * yourself). The game's lookup rule is asked first ({@link StatsCommandFlow}): a name it refuses prints the
 * not-found card with no Mojang and no backend request.
 */
public final class BedwarsStatsCommand {

    private BedwarsStatsCommand() {}

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BedwarsQol-BwCmd");
        t.setDaemon(true);
        return t;
    });

    /**
     * Fetch and print the stats card for {@code args[0]}, or the local player when {@code args} is empty, for the
     * game the player is in (else Bed Wars).
     */
    public static void showStats(String[] args) {
        showStats(null, args);
    }

    /**
     * Fetch and print {@code forGame}'s stats card for {@code args[0]}, or the local player when {@code args} is
     * empty; a null {@code forGame} is the game the player is in (else Bed Wars).
     */
    public static void showStats(GameModule forGame, String[] args) {
        // Every line of this card, including those printed when the lookup finishes, carries the ticket of the
        // command (Rewind's lifetime rule, FeatureTasks): none prints during or after a recording's playback.
        final PlaybackGate.Ticket ticket = PlaybackGate.ticket();
        if (BedwarsQol.config == null || !BedwarsQol.config.playerStats) {
            sendChat(ticket, "§cPlayer Stats is disabled. Enable it in /cobblify.");
            return;
        }

        boolean backend = BedwarsQol.config.backendTarget().isConfigured();
        if (!backend) {
            sendChat(ticket, "§cNo stats backend URL. Set §f/cobblify statsurl <url>§c.");
            return;
        }

        final String name = args.length > 0
                ? args[0]
                : Minecraft.getMinecraft().getSession().getUsername();

        // The game, its stats and its text are chosen here, on the client thread, never on EXEC.
        final GameModule game = forGame != null
                ? forGame
                : Games.forSurface(SurfaceGate.Surface.STATS_COMMAND); // no gate; never null
        final StatsGame<? extends PlayerStats> statsGame = game.stats();
        final StatText text = game.text(BedwarsQol.config);
        final UUID local = localUuid(name); // client state is read here, never on EXEC
        // The game's lookup rule decides here, before either resolution path (tab or Mojang) runs.
        final StatsCommandFlow.Remote remote = StatsCommandFlow.start(name, local, game::looksUp, text,
                statsGame.nicked(), MojangNameResolver::resolve,
                (uuid, n) -> StatsCache.fetchNow(statsGame, uuid, n, true),
                line -> sendChat(ticket, line));
        if (remote == null) return; // refused: the not-found card is printed, nothing is requested
        EXEC.submit(() -> {
            try {
                remote.run();
            } catch (StatsCache.RateLimitedException e) {
                String msg = e.getMessage();
                sendChat(ticket, "§eRate limited. " + (msg != null ? msg : "Try again shortly."));
            } catch (Throwable t) {
                Throwable cause = t;
                while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
                String msg = cause.getMessage();
                if (msg == null || msg.isEmpty()) msg = cause.getClass().getSimpleName();
                sendChat(ticket, "§cFailed to fetch stats: §f" + msg);
            }
        });
    }

    /**
     * The UUID for {@code name} from the local player or the tab list, or null when the name is not
     * there (the caller then asks Mojang off-thread).
     *
     * <p><b>Client thread only</b>: the tab map is a HashMap mutated by S38 packets, so iterating it
     * from the command's executor throws ConcurrentModificationException during lobby churn.
     */
    private static UUID localUuid(String name) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return null;
        if (mc.thePlayer != null && mc.thePlayer.getGameProfile() != null
                && name.equalsIgnoreCase(mc.thePlayer.getGameProfile().getName())
                && mc.thePlayer.getGameProfile().getId() != null) {
            return mc.thePlayer.getGameProfile().getId();
        }
        NetHandlerPlayClient net = mc.getNetHandler();
        if (net == null) return null;
        NetworkPlayerInfo info = net.getPlayerInfo(name);
        if (info != null && info.getGameProfile() != null && info.getGameProfile().getId() != null) {
            return info.getGameProfile().getId();
        }
        for (NetworkPlayerInfo i : net.getPlayerInfoMap()) {
            GameProfile gp = i.getGameProfile();
            if (gp != null && gp.getId() != null && gp.getName() != null
                    && gp.getName().equalsIgnoreCase(name)) {
                return gp.getId();
            }
        }
        return null;
    }

    /**
     * Print a line locally. Most calls come from the fetch executor, so the only look at client
     * state happens inside the scheduled task, on the client thread: the player can be gone by the
     * time it runs (a disconnect between fetch and reply), and checking here as well would be both
     * an off-thread read and a stale answer.
     */
    private static void sendChat(PlaybackGate.Ticket ticket, String msg) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return;
        IChatComponent c = ModChat.mark(new ChatComponentText(msg));
        FeatureTasks.schedule(ticket, () -> {
            if (mc.thePlayer != null) mc.thePlayer.addChatMessage(c);
        });
    }
}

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
 * Prints a player's stats card to local chat: the game the player is in, else Bed Wars. No longer a
 * command of its own — {@link BedwarsQolCommand} ({@code /bw}) is the single entry point and calls
 * {@link #showStats(String[])} for {@code /bw <player>} and {@code /bw stats [player]} (no player
 * defaults to yourself).
 */
public final class BedwarsStatsCommand {

    private BedwarsStatsCommand() {}

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BedwarsQol-BwCmd");
        t.setDaemon(true);
        return t;
    });

    /** Fetch and print the stats card for {@code args[0]}, or the local player when {@code args} is empty. */
    public static void showStats(String[] args) {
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
        final GameModule game = Games.forSurface(SurfaceGate.Surface.STATS_COMMAND); // no gate; never null
        final StatsGame<? extends PlayerStats> statsGame = game.stats();
        final StatText text = game.text(BedwarsQol.config);
        sendChat(ticket, text.commandFetching(name));
        final UUID local = localUuid(name); // client state is read here, never on EXEC
        EXEC.submit(() -> {
            try {
                UUID uuid = local != null ? local : MojangNameResolver.resolve(name);
                if (uuid == null) {
                    printCard(ticket, text, name, statsGame.nicked());
                    return;
                }
                printCard(ticket, text, name, StatsCache.fetchNow(statsGame, uuid, name, true));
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

    private static void printCard(PlaybackGate.Ticket ticket, StatText text, String name, PlayerStats stats) {
        for (String line : text.commandCard(name, stats)) sendChat(ticket, line);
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

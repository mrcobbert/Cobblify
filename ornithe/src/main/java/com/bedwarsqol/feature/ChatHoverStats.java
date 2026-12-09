package com.bedwarsqol.feature;

import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.config.ClientSettings;
import com.bedwarsqol.game.GameModule;
import com.bedwarsqol.game.Games;
import com.bedwarsqol.game.LookupGuard;
import com.bedwarsqol.game.SurfaceGate;
import com.bedwarsqol.stats.PlayerStats;
import com.bedwarsqol.stats.StatsCache;
import net.minecraft.event.HoverEvent;
import net.minecraft.util.ChatStyle;
import net.minecraft.util.IChatComponent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Appends a player's stats to the chat hover card: the game the player is in, else Bed Wars. Driven by
 * two mixins: {@code GuiScreenMixin} (for lines Hypixel decorates with its own rank-card hover, i.e. lobby
 * chat) and {@code GuiChatMixin} (for everything Hypixel leaves un-decorated — in-game/queue, party, guild,
 * whispers). Both call {@link #buildTooltip} every frame while the cursor sits over a chat component.
 *
 * <p>Rather than rewrite incoming chat (which would bake a stale, async-empty result into the message
 * forever), we recompute the merged card live: read Hypixel's existing hover lines, look up the cached
 * stats, and return the combined list for the mixin to draw. Stats arrive asynchronously, so a
 * still-fetching player shows a "loading" line and fills in on a later frame.
 *
 * <p>The sender is parsed from the hovered text by {@link ChatSender} and resolved preferring a
 * tab-list UUID, falling back to a name-keyed lookup so players who aren't in your tab (nicks,
 * party/guild members in another lobby) still resolve. The game's lookup rule decides first
 * ({@link LookupGuard#hover}): a sender it refuses (in Duels, an NPC's tab entry) keeps the vanilla card,
 * with no loading line and no request.
 */
public final class ChatHoverStats {

    private ChatHoverStats() {}

    /** Last tab UUID resolved per sender (lower-cased), held through tab-churn dropouts. Read-only
     *  reuse against the warm cache — see lookup(). Cleared on world change by ChatNameTags. */
    private static final Map<String, UUID> TAB_UUID_PIN = new HashMap<String, UUID>();
    /** Safety cap; a lobby is <=16 players, so this only bounds a pathological session. */
    private static final int MAX_PINS = 128;

    /** Drop all name->UUID pins (world change: tab identities reset). */
    public static void clearPins() {
        TAB_UUID_PIN.clear();
    }

    /**
     * @return the merged hover lines (Hypixel's card + our stats) to render, or {@code null} when this
     *         component is not a player name we handle — in which case the vanilla card renders as-is.
     */
    public static List<String> buildTooltip(IChatComponent hovered) {
        ClientSettings cfg = BedwarsQol.config;
        if (cfg == null || !cfg.playerStats || !cfg.playerStatsChatHover) return null;
        if (hovered == null) return null;
        GameModule game = Games.forSurface(SurfaceGate.Surface.CHAT_HOVER); // on Hypixel only
        if (game == null) return null;
        // No backend configured (user-set or baked) -> we could never fill the card; leave vanilla alone.
        if (!cfg.backendTarget().isConfigured()) return null;

        String name = ChatSender.extractName(hovered);
        if (name == null) return null;

        Lookup found = lookup(game, name);
        if (found == Lookup.REFUSED) return null; // not a player this game looks up: the vanilla card as-is

        // Start from Hypixel's own hover card (rank/guild) so we extend it instead of replacing it.
        List<String> lines = existingHoverLines(hovered);

        PlayerStats stats = found.stats;
        if (stats == null) {
            if (!lines.isEmpty()) lines.add("");
            lines.add(game.text(cfg).hoverLoading());
            return lines;
        }

        // The game's text, as every other stats surface draws it. Bed Wars: forced /bw mode, else live
        // per-game detection; a forced 4s names (4s), or (All) when the player has no 4s games.
        List<String> statLines = game.text(cfg).hoverCard(stats);
        if (statLines.isEmpty()) return lines.isEmpty() ? null : lines;
        if (!lines.isEmpty()) lines.add("");
        lines.addAll(statLines);
        return lines;
    }

    /** What {@link #lookup} found: the cached stats, null while they load, or {@link #REFUSED}. */
    private static final class Lookup {
        /** The game refuses the sender: no request was started. */
        static final Lookup REFUSED = new Lookup(null);
        /** Nothing cached yet; a fetch is on its way. */
        static final Lookup LOADING = new Lookup(null);

        final PlayerStats stats;

        Lookup(PlayerStats stats) {
            this.stats = stats;
        }

        static Lookup of(PlayerStats stats) {
            return stats == null ? LOADING : new Lookup(stats);
        }
    }

    /**
     * Resolve stats for a name, preferring a tab-list UUID (a stable key, shared with the nametag/tab
     * cache) and falling back to a name-keyed lookup for players not in your tab list (nicks, party or
     * guild members in another lobby). Triggers an async fetch when nothing is cached yet, and answers
     * {@link Lookup#LOADING} until it lands so the caller can show a "loading" line. The game's rule
     * ({@link LookupGuard#hover}) is asked before any cache read: a refused tab entry or pinned UUID is
     * {@link Lookup#REFUSED}, never retried by name.
     */
    private static Lookup lookup(GameModule game, String name) {
        String pinKey = name.toLowerCase(Locale.ROOT);
        UUID uuid = ChatSender.uuidInTab(name);
        if (uuid != null) {
            if (TAB_UUID_PIN.size() >= MAX_PINS) TAB_UUID_PIN.clear();
            TAB_UUID_PIN.put(pinKey, uuid); // pinned even when refused, so a tab blip keeps refusing it
            if (LookupGuard.hover(name, uuid, game::looksUp) == LookupGuard.Hover.REFUSE) return Lookup.REFUSED;
            PlayerStats s = StatsCache.getCached(game.stats(), uuid);
            if (s == null) StatsCache.ensureFetched(game.stats(), uuid, StatsCache.PRIORITY_USER);
            return Lookup.of(s);
        }
        // Tab churn (remove->re-add on updates, death/spectate) blips a present player out of the map
        // for a tick or two. Falling straight to the name key here flipped a resolved card back to
        // "loading" AND fired a redundant name-keyed fetch (the ChatNameTags Holder.tabUuid bug) — so
        // reuse the pinned UUID, but only to read a still-warm entry: a cold pin falls through to the
        // name path, since the player may genuinely be gone and only a name fetch can resolve them.
        UUID pinned = TAB_UUID_PIN.get(pinKey);
        if (pinned != null) {
            if (LookupGuard.hover(name, pinned, game::looksUp) == LookupGuard.Hover.REFUSE) return Lookup.REFUSED;
            PlayerStats s = StatsCache.getCached(game.stats(), pinned);
            if (s != null) return Lookup.of(s);
        }
        if (LookupGuard.hover(name, null, game::looksUp) == LookupGuard.Hover.REFUSE) return Lookup.REFUSED;
        PlayerStats s = StatsCache.getCachedByName(game.stats(), name);
        if (s == null) StatsCache.ensureFetchedByName(game.stats(), name, StatsCache.PRIORITY_USER);
        return Lookup.of(s);
    }

    /** Hypixel's existing SHOW_TEXT hover content, split into lines (empty if the name has no card). */
    private static List<String> existingHoverLines(IChatComponent hovered) {
        List<String> lines = new ArrayList<String>();
        ChatStyle style = hovered.getChatStyle();
        if (style == null) return lines;
        HoverEvent he = style.getChatHoverEvent();
        if (he == null || he.getAction() != HoverEvent.Action.SHOW_TEXT || he.getValue() == null) return lines;
        String formatted = he.getValue().getFormattedText();
        if (formatted == null || formatted.isEmpty()) return lines;
        for (String l : formatted.split("\n", -1)) lines.add(l);
        return lines;
    }
}

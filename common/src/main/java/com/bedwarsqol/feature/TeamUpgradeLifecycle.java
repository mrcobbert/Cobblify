package com.bedwarsqol.feature;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Decides which game the Team Upgrades state belongs to (PLAN "TeamUpgradeLifecycle", rev 3; reliability
 * cycle 2026-12-20 S4), so the HUD keeps a game across death and {@code /rejoin} but never shows a
 * previous game.
 *
 * <p>Observations are fed ungated, in whatever order they happen: every world load, the queue and
 * active-game flags each tick, every Mod API location, every title. Ingestion (chat events, shop
 * snapshots, gear) applies while a game state exists and the game has not ended; it does not wait for
 * the active-game flag, which a tick sets from the scoreboard and which can be off for a moment.
 * Drawing does need the flag ({@link #visible()}).
 *
 * <ul>
 *   <li>A game location has a {@code map} and no {@code lobbyName}.</li>
 *   <li>Whose location it is, by order and server name only, never by age: the first location handled
 *       after a world load is that world's <b>own</b>, however late. One that names the same server
 *       again is a repeat. One that names another server cannot be about this world: it announces the
 *       <b>next</b> one and becomes that world's own if the world loads within
 *       {@link #LOCATION_BEFORE_LOAD_MS}. A world's own location is never carried into the next world. A
 *       new connection forgets them all.</li>
 *   <li>A pregame queue or a game-end title clears everything, including the kept copy. After an end
 *       title nothing is ingested until the next world load or queue.</li>
 *   <li>Entering an active game starts a pending game: events are applied to an empty state and
 *       logged. Only this world's own game location decides it. Same server name as the kept copy: the
 *       kept copy plus the logged events (a rejoin). Otherwise only the logged events, and the kept
 *       copy is dropped. With no location it stays pending: its own events show, the mode is unknown,
 *       and no earlier game's location is ever used in its place.</li>
 *   <li>Events that arrive after a world load but before the game is seen active are held and applied
 *       when it starts. A world load, an end title or a lobby location drops them; a pregame queue
 *       drops all but the Max Team Upgrades line, which may be printed there.</li>
 *   <li>A world load while a decided game exists keeps it as the one hidden copy. A world load while
 *       still pending drops that pending game and leaves the earlier copy alone.</li>
 *   <li>The active flag going off and on without a world load keeps the state.</li>
 * </ul>
 */
public final class TeamUpgradeLifecycle {

    /** How long before a world load a location that names another server may announce that world. */
    public static final long LOCATION_BEFORE_LOAD_MS = 5000;
    /** Events held for a game that has not been seen active yet. */
    static final int EARLY_MAX = 64;
    /** Ingestions logged for a pending game; past this it is decided without an identity. */
    static final int LOG_MAX = 512;

    /** What {@link #location} made of a location. */
    public enum Attribution { OWN, REPEAT, NEXT }

    private static final class Loc {
        final String server;
        final String mode;
        final boolean game;

        Loc(String server, String mode, boolean game) {
            this.server = server;
            this.mode = mode;
            this.game = game;
        }
    }

    /** One logged ingestion, replayed onto the kept copy on a rejoin. */
    private static final class Op {
        final TeamUpgradeChat.Event event;
        final TeamUpgradeShop.Snapshot snapshot;
        final Map<String, Integer> gear;
        final long now;

        Op(TeamUpgradeChat.Event event, TeamUpgradeShop.Snapshot snapshot, Map<String, Integer> gear, long now) {
            this.event = event;
            this.snapshot = snapshot;
            this.gear = gear;
            this.now = now;
        }

        void applyTo(TeamUpgradeState s) {
            if (event != null) s.apply(event, now);
            if (snapshot != null) s.snapshot(snapshot, now);
            if (gear != null) s.gear(gear);
        }
    }

    private TeamUpgradeState live;
    private String liveServer;
    private String liveMode;
    private TeamUpgradeState kept;
    private String keptServer;
    private boolean active;
    private boolean pending;
    private boolean ended;
    private final List<Op> log = new ArrayList<Op>();
    private final List<Op> early = new ArrayList<Op>();
    private Loc worldLoc;
    private Loc nextLoc;
    private long nextLocAt;

    private static final int NO_WINDOW = Integer.MIN_VALUE;
    private int shopWindow = NO_WINDOW;
    private TeamUpgradeShop.Snapshot shopSeen;

    public TeamUpgradeLifecycle() {}

    // --- observations (ungated) ---

    /** A new server connection: no location from the last one says anything about this one. */
    public void connectionReset() {
        worldLoc = null;
        nextLoc = null;
    }

    /** Every world load (join and respawn worlds alike). */
    public void worldLoad(long now) {
        if (live != null && !pending) {
            kept = live;
            keptServer = liveServer;
        }
        live = null;
        liveServer = null;
        liveMode = null;
        pending = false;
        log.clear();
        early.clear();
        active = false;
        ended = false;
        // The world being left keeps its own location to itself; only one announced just before this
        // load (it named another server) is this world's.
        boolean announced = nextLoc != null && now >= nextLocAt && now - nextLocAt <= LOCATION_BEFORE_LOAD_MS;
        worldLoc = announced ? nextLoc : null;
        nextLoc = null;
        shopClosed();
    }

    /** Once per client tick: whether the pregame queue or an active Bed Wars game is showing. */
    public void tick(boolean inQueue, boolean inActiveGame, long now) {
        if (inQueue) {
            clearAll();
            for (int i = early.size() - 1; i >= 0; i--) {
                if (early.get(i).event.kind != TeamUpgradeChat.Kind.MAX_UPGRADES) early.remove(i);
            }
            ended = false;
            active = false;
            return;
        }
        if (inActiveGame) {
            if (!active) {
                active = true;
                if (live == null && !ended) startPending(now);
            }
        } else {
            active = false;
        }
    }

    /** Every Mod API location as it is handled; the result says whose it was taken to be. */
    public Attribution location(String serverName, String mode, String map, String lobbyName, long now) {
        boolean game = map != null && !map.isEmpty() && (lobbyName == null || lobbyName.isEmpty());
        Loc loc = new Loc(serverName, mode, game);
        if (worldLoc == null) {
            worldLoc = loc;
            nextLoc = null;
            if (!game) {
                early.clear(); // a lobby: nothing held here belongs to a game
            } else if (pending) {
                decide(loc);
            } else if (live != null && liveServer == null) {
                liveServer = loc.server; // decided without an identity (log overflow): no restore, but
                liveMode = loc.mode;     // the mode is this game's
            }
            return Attribution.OWN;
        }
        if (worldLoc.server == null ? serverName == null : worldLoc.server.equals(serverName)) {
            return Attribution.REPEAT;
        }
        nextLoc = loc;
        nextLocAt = now;
        return Attribution.NEXT;
    }

    /** Every title and subtitle; {@code VICTORY!} / {@code GAME OVER!} end the game. */
    public void title(String text, long now) {
        if (!isGameEndTitle(text)) return;
        clearAll();
        early.clear();
        ended = true;
    }

    /** True for Hypixel's game-end titles. */
    public static boolean isGameEndTitle(String text) {
        if (text == null) return false;
        String t = TeamUpgradeCatalog.strip(text).trim();
        return t.equals("VICTORY!") || t.equals("GAME OVER!");
    }

    // --- ingestion (gated) ---

    /**
     * True while events may change the state: a game is being tracked and it has not ended. The
     * active-game flag is not part of it (a scoreboard gap must not drop an event).
     */
    public boolean ingestionAllowed() {
        return !ended && live != null;
    }

    /**
     * A chat or title event. With a game tracked it is applied; with none yet (the world has loaded but
     * the game has not been seen active) it is held for that game; after an end title or in a lobby it
     * is dropped.
     */
    public void chat(TeamUpgradeChat.Event e, long now) {
        if (e == null || ended) return;
        if (live == null) {
            if (worldLoc != null && !worldLoc.game) return;
            if (early.size() >= EARLY_MAX) early.remove(0);
            early.add(new Op(e, null, null, now));
            return;
        }
        live.apply(e, now);
        logged(new Op(e, null, null, now));
    }

    /** A shop window snapshot; ignored when null or unless ingestion is allowed. */
    public void shop(TeamUpgradeShop.Snapshot s, long now) {
        if (s == null || !ingestionAllowed()) return;
        live.snapshot(s, now);
        logged(new Op(null, s, null, now));
    }

    /**
     * A look at the open {@code Upgrades & Traps} window, {@code windowId} naming that window. Only what
     * is news is applied: everything on the first look at a window (Hypixel reopens it after every
     * purchase or removal), afterwards just the entries that differ from what this window showed before.
     * Reading an unchanged entry again would undo the chat and title events that arrived after it was
     * drawn (review code-1 I1), and a window that fills in over several looks adds the rest without
     * taking anything back.
     */
    public void shopWindow(int windowId, TeamUpgradeShop.Snapshot s, long now) {
        if (s == null || !ingestionAllowed()) return;
        TeamUpgradeShop.Snapshot before = windowId == shopWindow ? shopSeen : null;
        TeamUpgradeShop.Snapshot news = TeamUpgradeShop.news(before, s);
        shopWindow = windowId;
        shopSeen = TeamUpgradeShop.seen(before, s);
        shop(news, now);
    }

    /** No upgrades window is open: the next one is news even if it shows the same. */
    public void shopClosed() {
        shopWindow = NO_WINDOW;
        shopSeen = null;
    }

    /** A gear poll (see {@link TeamUpgradeGear#infer}); priced by the decided game's mode. */
    public void gear(int[] armorProtection, int bootsFeatherFalling, int hasteAmplifier,
                     int hasteTicks, int regenTicks, long now) {
        if (!ingestionAllowed()) return;
        Map<String, Integer> raises = TeamUpgradeGear.infer(armorProtection, bootsFeatherFalling,
                hasteAmplifier, hasteTicks, regenTicks, mode());
        if (raises.isEmpty()) return;
        live.gear(raises);
        logged(new Op(null, null, raises, now));
    }

    // --- outputs ---

    /** The state to draw: null outside an active game (and after its end title). */
    public TeamUpgradeState visible() {
        return active && !ended ? live : null;
    }

    /** Mod API mode of the decided game, or null (pending, or decided without a location). */
    public String mode() {
        return pending ? null : liveMode;
    }

    /** True while the current game has no location of its own yet. */
    public boolean pending() {
        return pending;
    }

    // --- internals ---

    private void startPending(long now) {
        live = new TeamUpgradeState();
        liveServer = null;
        liveMode = null;
        pending = true;
        log.clear();
        for (Op op : early) {
            op.applyTo(live);
            log.add(op);
        }
        early.clear();
        if (worldLoc != null && worldLoc.game) decide(worldLoc);
    }

    /** Logs an ingestion of a pending game; a log past its cap decides the game without an identity. */
    private void logged(Op op) {
        if (!pending) return;
        log.add(op);
        if (log.size() > LOG_MAX) decide(null);
    }

    private void decide(Loc loc) {
        String server = loc == null ? null : loc.server;
        if (kept != null && server != null && server.equals(keptServer)) {
            TeamUpgradeState restored = kept;
            for (Op op : log) op.applyTo(restored);
            live = restored;
        }
        kept = null;
        keptServer = null;
        liveServer = server;
        liveMode = loc == null ? null : loc.mode;
        pending = false;
        log.clear();
    }

    private void clearAll() {
        live = null;
        liveServer = null;
        kept = null;
        keptServer = null;
        pending = false;
        log.clear();
    }
}

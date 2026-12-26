package com.bedwarsqol.stats;

import com.bedwarsqol.config.ConfigDir;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.bedwarsqol.BedwarsQol;
import com.bedwarsqol.feature.DiagLog;
import com.bedwarsqol.rewind.watch.PlaybackGate;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * UUID-keyed cache and scheduler for each game's stats fetched from the BedwarsQol stats
 * backend (Cloudflare Worker / forum scrape). Requests are paced by a shared
 * {@link RateLimiter}, de-duplicated, served from a priority queue (user-initiated >
 * visible players > tab-only), and persisted to disk so repeat encounters cost zero
 * network calls across sessions.
 *
 * <p>Each {@link StatsGame} has its own {@link Store}: entries, keys in flight, error streaks, dirty flag and disk
 * file. The request queue, the fetch threads and the {@link RateLimiter} are shared by every game; a task carries
 * its store, and a batch only ever holds one game's tasks. The methods without a game are Bed Wars
 * ({@link BedwarsStatsGame}), whose store keeps today's file and bare keys.
 *
 * <p>While a Rewind recording plays ({@link PlaybackGate}, PLAN "Isolation", layer 4) the dispatcher waits, and a
 * lookup whose request the gate refused or aborted ({@link PlaybackGate.PlaybackMutedException}) goes back on the
 * queue: it stays queued in its store, gets no ERROR mark and no backoff, and runs after playback.
 */
public final class StatsCache {

    /** User typed /bw: fetch immediately. */
    public static final int PRIORITY_USER = 0;
    /** A player you can physically see in the world. */
    public static final int PRIORITY_VISIBLE = 1;
    /** A player only present in the tab list. */
    public static final int PRIORITY_TAB = 2;

    private static final long OK_TTL_MS = 15L * 60L * 1000L;
    private static final long NEGATIVE_TTL_MS = 30L * 60L * 1000L;
    /** Bounded retry gap for an unresolved Urchin lookup on an eligible warm entry. */
    private static final long URCHIN_REFRESH_MS = 60L * 1000L;
    // Short so a transient fetch failure retries within a few seconds (it renders blank meanwhile,
    // never "[?]") instead of sticking for a full minute on a real, lookupable player. Doubles per
    // consecutive failure (see Store.errorStreak) so a name that keeps failing — or a backend outage —
    // backs off instead of re-scraping every few seconds for as long as the line stays rendered.
    private static final long ERROR_TTL_MS = 6L * 1000L;
    /** Ceiling for the doubled ERROR retry gap. */
    private static final long ERROR_TTL_MAX_MS = 5L * 60L * 1000L;
    private static final long FLUSH_INTERVAL_MS = 30L * 1000L;
    private static final int MAX_QUEUE = 512;

    public static final RateLimiter LIMITER = new RateLimiter();

    /** Thrown when a synchronous fetch is throttled by local request pacing. */
    public static final class RateLimitedException extends Exception {
        public RateLimitedException(String message) { super(message); }
    }

    private static final BedwarsStatsGame BEDWARS = BedwarsStatsGame.INSTANCE;

    /** One store per game, by {@link StatsGame#id()}; created (and its file loaded) on the game's first use. */
    private static final ConcurrentMap<String, Store> STORES = new ConcurrentHashMap<>();
    private static final PriorityBlockingQueue<Task> QUEUE = new PriorityBlockingQueue<>();
    private static final AtomicLong SEQ = new AtomicLong();
    /** Bumped by {@link #stripUrchinTags()} (key clear); requests capture it at dispatch so a
     *  pre-clear response is dropped at merge instead of reattaching stripped tags (B2). */
    private static final java.util.concurrent.atomic.AtomicInteger URCHIN_GEN =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final Gson GSON = new GsonBuilder().create();

    /** HTTP worker pool. The Worker backend paces its own hypixel scrapes (and backs off on 429),
     *  so the client only needs a few threads to overlap in-flight batches/lookups — NOT the old
     *  single thread + 1300ms global gap that serialized a whole lobby into ~20s. */
    private static final int FETCH_THREADS = 3;
    /** Max players per batch request (a Bedwars lobby is <=16). */
    private static final int MAX_BATCH = 16;
    /** Brief window to let a whole lobby's tab/nametag fetches coalesce into one batch. */
    private static final long COALESCE_WINDOW_MS = 80L;
    /** Max per-player lookups a partially-failed batch may fall back to (the rest retry via ERROR TTL). */
    private static final int FALLBACK_SINGLES_MAX = 5;
    /** Wall-clock budget for one batch's fallback singles; no further fetch starts past it. */
    private static final long FALLBACK_BUDGET_MS = 15_000L;
    private static final ExecutorService FETCHERS = Executors.newFixedThreadPool(FETCH_THREADS, r -> {
        Thread t = new Thread(r, "BedwarsQol-StatsFetch");
        t.setDaemon(true);
        return t;
    });

    static {
        store(BEDWARS); // registers Bed Wars and loads its file
        Thread dispatcher = new Thread(StatsCache::dispatcherLoop, "BedwarsQol-StatsDispatch");
        dispatcher.setDaemon(true);
        dispatcher.start();

        Thread flusher = new Thread(StatsCache::flushLoop, "BedwarsQol-StatsFlush");
        flusher.setDaemon(true);
        flusher.start();

        Runtime.getRuntime().addShutdownHook(new Thread(StatsCache::flush, "BedwarsQol-StatsSave"));
    }

    private StatsCache() {}

    /** Everything this cache keeps for one game. */
    private static final class Store {
        final StatsGame<?> game;
        final ConcurrentMap<String, Entry> entries = new ConcurrentHashMap<>();
        /** Consecutive ERROR results per key, cleared by any non-ERROR result; paces the ERROR TTL. */
        final ConcurrentMap<String, Integer> errorStreak = new ConcurrentHashMap<>();
        final java.util.Set<String> queued = ConcurrentHashMap.newKeySet();
        volatile boolean dirty = false;

        Store(StatsGame<?> game) {
            this.game = game;
        }
    }

    /** The store for {@code game}, registering it and loading its file on first use. */
    private static Store store(StatsGame<?> game) {
        Store s = STORES.get(game.id());
        if (s != null) return s;
        synchronized (STORES) {
            s = STORES.get(game.id());
            if (s == null) {
                s = new Store(game);
                load(s);
                STORES.put(game.id(), s);
            }
        }
        return s;
    }

    private static boolean useBackend() {
        return backendTarget() != null;
    }

    /** The resolved backend, or null when none is configured. Captured once per operation so the
     *  URL and token can never come from two different resolutions (user vs baked). */
    private static BackendTarget backendTarget() {
        if (BedwarsQol.config == null) return null;
        BackendTarget t = BedwarsQol.config.backendTarget();
        return t.isConfigured() ? t : null;
    }

    public static BedwarsStats getCached(UUID uuid) {
        return getCached(BEDWARS, uuid);
    }

    /** Stats cached under a bare player name, for players with no resolvable tab-list UUID. */
    public static BedwarsStats getCachedByName(String name) {
        return getCachedByName(BEDWARS, name);
    }

    /** {@code game}'s stats cached for {@code uuid}, or null. */
    public static <S extends PlayerStats> S getCached(StatsGame<S> game, UUID uuid) {
        if (uuid == null) return null;
        return getCachedByKey(game, uuid.toString());
    }

    /** {@code game}'s stats cached under a bare player name, for players with no resolvable tab-list UUID. */
    public static <S extends PlayerStats> S getCachedByName(StatsGame<S> game, String name) {
        if (name == null || name.isEmpty()) return null;
        return getCachedByKey(game, nameKey(name));
    }

    @SuppressWarnings("unchecked") // a store only ever holds its own game's stats type
    private static <S extends PlayerStats> S getCachedByKey(StatsGame<S> game, String k) {
        Entry e = liveEntry(store(game), k);
        return e == null ? null : (S) e.stats;
    }

    /** The non-expired cache entry for a key, evicting it if the TTL has passed. */
    private static Entry liveEntry(Store store, String k) {
        Entry e = store.entries.get(k);
        if (e == null) return null;
        long ttl = e.stats.state() == StatsState.ERROR ? errorTtl(store, k) : ttlFor(e.stats.state());
        if (System.currentTimeMillis() - e.timestamp > ttl) {
            store.entries.remove(k, e);
            return null;
        }
        return e;
    }

    /** The ERROR retry gap for a key: base TTL doubled per consecutive failure, capped. */
    private static long errorTtl(Store store, String key) {
        Integer streak = store.errorStreak.get(key);
        int doublings = streak == null ? 0 : Math.min(Math.max(streak - 1, 0), 6);
        return Math.min(ERROR_TTL_MS << doublings, ERROR_TTL_MAX_MS);
    }

    /** Track consecutive ERROR results per key so {@link #errorTtl} can back off retries. */
    private static void noteErrorStreak(Store store, String key, StatsState state) {
        if (state == StatsState.ERROR) store.errorStreak.merge(key, 1, Integer::sum);
        else store.errorStreak.remove(key);
    }

    /** Whether an eligible pair still needs an Urchin lookup: eligible && unresolved && attempt aged out. */
    private static boolean needsUrchinRefresh(boolean pairEligible, Entry e, long now) {
        if (!pairEligible) return false;
        if (e == null) return true;
        return !e.urchinResolved && now - e.urchinAttemptMs > URCHIN_REFRESH_MS;
    }

    /** Whether a task still needs ANY provider fetch (base stats OR an unresolved eligible provider). */
    private static boolean needsAnyRefresh(Task t, Entry e, long now) {
        if (e == null) return true;
        // A force task refetches past a live entry once it has aged out of the refresh window —
        // the dispatch-side mirror of the ensureFetchedByName force gate (an entry refreshed
        // since enqueue is still skipped, bounding a failing name to one refetch per window).
        if (t.force && now - e.timestamp > URCHIN_REFRESH_MS) return true;
        return needsUrchinRefresh(t.urchinEligible, e, now);
    }

    /** Undashed lowercase canonical UUID to send, or null when the send-time recheck fails (fail-closed). */
    private static String urchinSendUuid(Task t) {
        if (!t.urchinEligible || t.uuid == null) return null;
        if (!EligibilitySnapshot.current().eligible(t.playerName, t.uuid)) return null;
        return t.uuid.toString().replace("-", "").toLowerCase(java.util.Locale.ROOT);
    }

    /** Reset Urchin resolution on all entries so warm players re-enqueue (used on a successful key set). */
    public static void invalidateUrchinResolution() {
        // Advance the generation on SET too: an unavailable result from a request sent
        // while the key was missing/rejected must not re-resolve the entry after the new
        // key succeeds (it would pin the player resolved-empty for the entry lifetime).
        URCHIN_GEN.incrementAndGet();
        // replaceAll remaps each key atomically, so a concurrent per-key merge (compute) sees the
        // reset entry rather than losing this update to a stale get-then-put.
        for (Store store : STORES.values()) {
            store.entries.replaceAll((k, cur) -> new Entry(cur.stats, cur.timestamp, false, 0L));
        }
    }

    /** Immediately drop every entry's tags and mark it resolved-empty (used on a successful key clear). */
    public static void stripUrchinTags() {
        // Bump first: any request already in flight now carries an older generation and its Urchin
        // resolution is dropped at merge (mergeUrchin/putResolved), so it cannot reattach tags here.
        URCHIN_GEN.incrementAndGet();
        long now = System.currentTimeMillis();
        for (Store store : STORES.values()) {
            store.entries.replaceAll((k, cur) -> new Entry(cur.stats.withUrchinTags(null), cur.timestamp, true, now));
        }
    }

    /** Cache key for a name-only lookup, namespaced so it can't collide with a UUID key. */
    private static String nameKey(String name) {
        return "name:" + name.trim().toLowerCase(java.util.Locale.ROOT);
    }

    public static void ensureFetched(UUID uuid, int priority) {
        ensureFetched(BEDWARS, uuid, priority, false);
    }

    /** As {@link #ensureFetched(StatsGame, UUID, int, boolean)}, not Urchin-eligible. */
    public static void ensureFetched(StatsGame<?> game, UUID uuid, int priority) {
        ensureFetched(game, uuid, priority, false);
    }

    /**
     * As {@link #ensureFetched(UUID, int)} but marks the task Urchin-eligible when the flag is true
     * (only ever set from a current-session confirmed-row pair). An eligible task re-enqueues even on
     * a cache hit while the Urchin lookup is unresolved and its 60 s retry gap has passed.
     */
    public static void ensureFetched(UUID uuid, int priority, boolean urchinEligible) {
        ensureFetched(BEDWARS, uuid, priority, urchinEligible);
    }

    /** As {@link #ensureFetched(UUID, int, boolean)}, for {@code game}'s stats. */
    public static void ensureFetched(StatsGame<?> game, UUID uuid, int priority, boolean urchinEligible) {
        if (uuid == null) return;
        if (!useBackend()) return;
        Store store = store(game);
        String k = uuid.toString();
        Entry e = liveEntry(store, k);
        long now = System.currentTimeMillis();
        if (e != null && !needsUrchinRefresh(urchinEligible, e, now)) return;
        String playerName = PlayerNames.nameForUuid(uuid);
        if (playerName == null || playerName.isEmpty()) return;
        if (!store.queued.add(k)) return;
        if (QUEUE.size() >= MAX_QUEUE) {
            store.queued.remove(k);
            return;
        }
        QUEUE.add(new Task(store, k, uuid, playerName, priority, SEQ.incrementAndGet(),
                urchinEligible, false));
    }

    /**
     * Queue a fetch keyed by player name, for players whose UUID isn't in your tab list (nicks, and
     * party/guild members in another lobby). The result is cached under the name, not a UUID.
     */
    public static void ensureFetchedByName(String name, int priority) {
        ensureFetchedByName(BEDWARS, name, priority, false);
    }

    /** As {@link #ensureFetchedByName(StatsGame, String, int, boolean)}, without force. */
    public static void ensureFetchedByName(StatsGame<?> game, String name, int priority) {
        ensureFetchedByName(game, name, priority, false);
    }

    /**
     * As {@link #ensureFetchedByName(String, int)}, but when {@code force} is set a live cached entry
     * no longer short-circuits the enqueue once it has aged past {@link #URCHIN_REFRESH_MS}. The denick
     * backstop uses this to upgrade a stale pre-rankCode entry (whose provenance reads UNKNOWN) with a
     * fresh lookup instead of waiting out the full TTL; the age gate bounds a persistently-failing name
     * to one refetch per refresh window so it can never hammer the backend.
     */
    public static void ensureFetchedByName(String name, int priority, boolean force) {
        ensureFetchedByName(BEDWARS, name, priority, force);
    }

    /** As {@link #ensureFetchedByName(String, int, boolean)}, for {@code game}'s stats. */
    public static void ensureFetchedByName(StatsGame<?> game, String name, int priority, boolean force) {
        if (name == null || name.isEmpty()) return;
        if (!useBackend()) return;
        Store store = store(game);
        String key = nameKey(name);
        Entry cached = liveEntry(store, key);
        if (cached != null
                && !(force && System.currentTimeMillis() - cached.timestamp > URCHIN_REFRESH_MS)) return;
        if (!store.queued.add(key)) return;
        if (QUEUE.size() >= MAX_QUEUE) {
            store.queued.remove(key);
            return;
        }
        QUEUE.add(new Task(store, key, null, name.trim(), priority, SEQ.incrementAndGet(), false, force));
    }

    /**
     * Synchronous fetch for the /bw command. May throw on throttle/backend error.
     *
     * @param force when true, bypass both the local cache and the backend's edge cache so the
     *              returned stats are freshly scraped. /bw is invoked rarely enough that the
     *              extra scrape load is negligible; the fresh result is still written back to
     *              the local cache (and refreshes the shared edge entry) for later reuse.
     */
    public static BedwarsStats fetchNow(UUID uuid, String playerName, boolean force) throws Exception {
        return fetchNow(BEDWARS, uuid, playerName, force);
    }

    /** As {@link #fetchNow(UUID, String, boolean)}, for {@code game}'s stats. */
    public static <S extends PlayerStats> S fetchNow(StatsGame<S> game, UUID uuid, String playerName, boolean force)
            throws Exception {
        if (!force) {
            S cached = getCached(game, uuid);
            if (cached != null) return cached;
        }

        if (!LIMITER.canRequest()) {
            throw new RateLimitedException(
                    "Rate limited; try again in " + (LIMITER.pauseRemainingMs() / 1000L + 1) + "s");
        }
        LIMITER.awaitSlot();

        BackendTarget backend = backendTarget();
        if (backend == null) {
            throw new ScraperBackendClient.BackendException("Stats backend not configured");
        }
        String name = playerName != null && !playerName.isEmpty()
                ? playerName
                : PlayerNames.nameForUuid(uuid);
        if (name == null || name.isEmpty()) {
            return game.nicked();
        }
        // /bw is the player waiting on a lookup they typed: high lane, same as PRIORITY_USER queue work.
        S stats = ScraperBackendClient.fetch(game, name, backend.url, backend.token, force,
                null, null, true);
        put(store(game), uuid.toString(), stats);
        return stats;
    }

    /**
     * Drains the priority queue and dispatches work to {@link #FETCHERS}. A USER-priority task (a /bw
     * or chat-hover lookup the player is waiting on) is fetched immediately as a single request; lower
     * priority tasks (visible players, tab-only) are coalesced over a short window into one batch
     * request, so a whole 16-player lobby resolves in one round trip instead of 16 serialized ones.
     */
    /**
     * Drains the priority queue and dispatches work to {@link #FETCHERS}. A USER-priority task (a /bw
     * or chat-hover lookup the player is waiting on) is fetched immediately as a single request; lower
     * priority tasks (visible players, tab-only) are coalesced over a short window into one streaming
     * batch request, so a whole lobby resolves over one round trip and renders progressively.
     *
     * <p><b>De-dup invariant:</b> a key stays in its store's {@code queued} set from enqueue until its result lands
     * (cleared by {@link #submitSingle}/{@link #submitBatch}, NOT here at dequeue). Otherwise a player
     * being scraped — not yet in its store's entries — would be re-enqueued every render frame, firing redundant
     * scrapes that trip hypixel's ~1.7/s per-IP rate limit and slow the whole lobby down.
     */
    private static void dispatcherLoop() {
        while (true) {
            Task first;
            try {
                first = QUEUE.take();
                PlaybackGate.global().awaitUnmuted(); // queued lookups run after a Rewind recording, not during
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }

            if (first.priority == PRIORITY_USER) {
                submitSingle(first);
                continue;
            }

            // Background: let the rest of the lobby enqueue, then grab the whole batch at once.
            List<Task> drained = new ArrayList<>();
            drained.add(first);
            try {
                Thread.sleep(COALESCE_WINDOW_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            QUEUE.drainTo(drained, MAX_BATCH - 1);

            // Keep the priority lane crisp: any USER tasks swept in still go out immediately.
            // The rest split by lane so an on-screen player is never queued behind the tab-only
            // players it was coalesced with - a mixed batch would give the visible lookup the
            // latency of its position in a 16-player scrape. Each lane splits again by game, since a
            // batch request goes to one game's route.
            Map<Store, List<Task>> high = new LinkedHashMap<>();
            Map<Store, List<Task>> low = new LinkedHashMap<>();
            for (Task t : drained) {
                if (t.priority == PRIORITY_USER) submitSingle(t);
                else if (t.priority <= PRIORITY_VISIBLE) high.computeIfAbsent(t.store, k -> new ArrayList<>()).add(t);
                else low.computeIfAbsent(t.store, k -> new ArrayList<>()).add(t);
            }
            for (List<Task> batch : high.values()) submitBatch(batch);
            for (List<Task> batch : low.values()) submitBatch(batch);
        }
    }

    /**
     * A task whose request the Rewind gate refused or aborted goes back on the queue: it stays in its store's {@code queued}
     * (the caller skips its removal), with no ERROR mark and no backoff; the dispatcher holds it until playback ends.
     */
    private static void requeue(Task t) {
        QUEUE.add(t);
    }

    private static void submitSingle(Task t) {
        final int uGen = URCHIN_GEN.get(); // capture at dispatch; a later clear drops this result's tags
        FETCHERS.submit(() -> {
            long now = System.currentTimeMillis();
            boolean requeued = false;
            try {
                Entry e = liveEntry(t.store, t.key);
                if (e != null && !needsAnyRefresh(t, e, now)) return;
                BackendTarget backend = backendTarget();
                if (backend == null || t.playerName == null || t.playerName.isEmpty()) return;
                String urchinUuid = urchinSendUuid(t); // null unless send-time recheck passes
                UrchinResult[] uHolder = {null};
                PlayerStats s = ScraperBackendClient.fetch(t.store.game, t.playerName, backend.url, backend.token,
                        false, urchinUuid, r -> uHolder[0] = r, t.priority <= PRIORITY_VISIBLE);
                putResolved(t.store, t.key, s, uHolder[0], urchinUuid != null, uGen, now);
            } catch (PlaybackGate.PlaybackMutedException muted) {
                requeue(t);
                requeued = true;
            } catch (Throwable other) {
                // Never clobber a warm entry with a failure marker (mirrors the batch-fallback guard).
                if (liveEntry(t.store, t.key) == null) put(t.store, t.key, t.store.game.error());
            } finally {
                if (!requeued) t.store.queued.remove(t.key); // done (or skipped) -> allow a future re-fetch
            }
        });
    }

    /**
     * Streams a batch: each player is cached and un-marked from its store's {@code queued} set the moment its NDJSON
     * line arrives, so the HUD fills in progressively rather than waiting for the slowest scrape.
     * Names that never resolve (network error) are marked ERROR (short TTL) so they retry soon. Every task in
     * {@code batch} belongs to one game (the dispatcher groups them so).
     */
    private static void submitBatch(List<Task> batch) {
        final int uGen = URCHIN_GEN.get(); // capture at dispatch; a later clear drops these results' tags
        final Store store = batch.get(0).store;
        FETCHERS.submit(() -> {
            BackendTarget target = backendTarget(); // one capture for the batch + its fallback singles
            String backend = target == null ? null : target.url;
            String token = target == null ? null : target.token;
            long now = System.currentTimeMillis();
            // Map requested name -> task(s) (a name may back multiple keys); track who resolves.
            Map<String, List<Task>> byName = new HashMap<>();
            Set<String> names = new LinkedHashSet<>();
            for (Task t : batch) {
                Entry e = liveEntry(store, t.key);
                boolean keep = e == null || needsAnyRefresh(t, e, now);
                if (t.playerName == null || t.playerName.isEmpty() || !keep) {
                    store.queued.remove(t.key);
                    continue;
                }
                byName.computeIfAbsent(t.playerName, k -> new ArrayList<>()).add(t);
                names.add(t.playerName);
            }
            if (backend == null || names.isEmpty()) {
                for (List<Task> ts : byName.values()) for (Task t : ts) store.queued.remove(t.key);
                return;
            }
            // Index-aligned uuids param: a member's canonical UUID is emitted when it is Urchin-eligible
            // (send-time rechecked), "-" otherwise.
            List<String> nameList = new ArrayList<>(names);
            StringBuilder uuidsSb = new StringBuilder();
            boolean anyUrchin = false;
            // Per-name attempt-stamp target key (only the key whose uuid was emitted stamps its attempt
            // on the base line, B1/I6).
            Map<String, String> urchinKeyByName = new HashMap<>();
            // Canonical emitted UUID -> cache key (shared): resolutions merge by UUID identity, never by
            // name (B1). A case-varied duplicate name can't cross-attach one UUID's tags to another.
            Map<String, String> emittedKeyByUuid = new HashMap<>();
            for (String nm : nameList) {
                String send = "-";
                for (Task t : byName.get(nm)) {
                    String u = urchinSendUuid(t);
                    if (u != null) {
                        send = u;
                        emittedKeyByUuid.put(u, t.key);
                        anyUrchin = true;
                        urchinKeyByName.put(nm.toLowerCase(java.util.Locale.ROOT), t.key);
                        break;
                    }
                }
                if (uuidsSb.length() > 0) uuidsSb.append(',');
                uuidsSb.append(send);
            }
            String uuidsCsv = anyUrchin ? uuidsSb.toString() : null;
            BiConsumer<String, UrchinResult> onUrchin = anyUrchin
                    ? (name, result) -> {
                        String emittedKey = UrchinRefreshPolicy.urchinMergeTarget(
                                result == null ? null : result.uuid, emittedKeyByUuid);
                        if (emittedKey == null) return;
                        mergeUrchin(store, emittedKey, result, System.currentTimeMillis(), uGen);
                    } : null;
            Set<String> resolved = new HashSet<>();
            boolean threw = false;
            boolean refused = false; // the Rewind gate refused or aborted it: requeue, never ERROR
            // Homogeneous by construction: the dispatcher partitions each drain by lane before
            // calling here, so the first task's lane is the whole batch's lane.
            boolean high = batch.get(0).priority <= PRIORITY_VISIBLE;
            try {
                DiagLog.log("BATCH n=" + nameList.size());
                ScraperBackendClient.fetchBatchStreaming(store.game, nameList, backend, token,
                        (name, stats) -> {
                            List<Task> ts = byName.get(name);
                            if (ts == null) return;
                            resolved.add(name);
                            String lk = name.toLowerCase(java.util.Locale.ROOT);
                            String uKey = urchinKeyByName.get(lk);
                            for (Task t : ts) {
                                // Stamp the attempt only for the key whose UUID was emitted (B1);
                                // other keys sharing the name are not the target (I6).
                                putBase(store, t.key, stats,
                                        UrchinRefreshPolicy.isUrchinMergeTarget(t.key, uKey), now);
                                store.queued.remove(t.key); // clear in-flight as each player lands
                            }
                        },
                        uuidsCsv, onUrchin, high);
            } catch (PlaybackGate.PlaybackMutedException muted) {
                refused = true; // a Rewind recording is starting: no singles, unresolved names are requeued
            } catch (Throwable other) {
                threw = true; // whether singles make sense is decided below
            } finally {
                // Any player the batch didn't resolve falls back to a per-player lookup — the
                // long-standing single path — instead of leaving the tab/nametag blank. This also
                // covers a deployed Worker that predates the /bedwars/batch route: its single-route
                // fallback returns one non-NDJSON object the stream can't map, so nothing resolves and
                // everyone lands here. Once the batch Worker is deployed this branch goes quiet.
                //
                // Exception: the batch route erroring before ANY line resolved (429/5xx/transport)
                // means the backend is refusing or unreachable, so up to 16 immediate singles would
                // only amplify the failure. Mark cold keys ERROR instead — the short TTL plus streak
                // backoff paces the retry. A clean-but-unresolved stream (legacy single-route Worker,
                // server case-dedupe) and a partially-resolved stream still fall back as before.
                //
                // The singles are capped ({@link #FALLBACK_SINGLES_MAX}), paced through the shared
                // LIMITER and bounded by a wall-clock budget ({@link #FALLBACK_BUDGET_MS}), so a
                // partially-failed batch can never fan out unpaced or occupy a fetcher thread
                // indefinitely. Anything beyond the cap/budget gets the backendDown treatment.
                boolean backendDown = threw && resolved.isEmpty();
                List<Task> pending = new ArrayList<>();
                // Every key handled below enters `remaining` first and leaves it as its cleanup site
                // runs; the outermost finally sweeps whatever is left, so the enqueue-to-result
                // invariant (a key stays queued until its result lands) holds on every exit path.
                Set<String> remaining = new HashSet<>();
                for (Map.Entry<String, List<Task>> e : byName.entrySet()) {
                    if (resolved.contains(e.getKey())) continue;
                    for (Task t : e.getValue()) {
                        pending.add(t);
                        remaining.add(t.key);
                    }
                }
                try {
                    int singles = 0;
                    boolean stop = backendDown || refused; // a refusing/unreachable backend gets no singles at all
                    long fallbackStart = System.currentTimeMillis();
                    for (Task t : pending) {
                        Entry cur = liveEntry(store, t.key);
                        boolean needsFetch = cur == null || needsAnyRefresh(t, cur, now);
                        if (needsFetch && !stop) {
                            long elapsed = System.currentTimeMillis() - fallbackStart;
                            if (singles >= FALLBACK_SINGLES_MAX || elapsed >= FALLBACK_BUDGET_MS) {
                                stop = true;
                            } else {
                                boolean slot = false;
                                try {
                                    // Bounded by the remaining budget: a fetch can never start past
                                    // the deadline, and the pacing wait itself can never exceed it.
                                    slot = LIMITER.awaitSlot(FALLBACK_BUDGET_MS - elapsed);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                }
                                if (!slot) {
                                    stop = true; // deadline or interrupt: start no further fetches
                                } else if (System.currentTimeMillis() - fallbackStart >= FALLBACK_BUDGET_MS) {
                                    stop = true; // budget ran out while waiting for the slot: no fetch
                                } else {
                                    singles++;
                                    needsFetch = false;
                                    try {
                                        String urchinUuid = urchinSendUuid(t); // fallback single: recheck too
                                        UrchinResult[] uHolder = {null};
                                        PlayerStats s = ScraperBackendClient.fetch(store.game, t.playerName,
                                                backend, token, false, urchinUuid, r -> uHolder[0] = r,
                                                t.priority <= PRIORITY_VISIBLE);
                                        putResolved(store, t.key, s, uHolder[0], urchinUuid != null, uGen,
                                                System.currentTimeMillis());
                                    } catch (PlaybackGate.PlaybackMutedException muted) {
                                        refused = true; // requeued below with the rest
                                        stop = true;
                                        needsFetch = true;
                                    } catch (Throwable single) {
                                        // Never clobber a warm entry with a failure marker.
                                        if (cur == null) put(store, t.key, store.game.error());
                                    }
                                }
                            }
                        }
                        if (needsFetch && refused) {
                            requeue(t); // after playback; kept queued, no ERROR, no backoff
                            remaining.remove(t.key);
                            continue;
                        }
                        // Not fetched (backend down, past the cap/budget, or interrupted): mark cold
                        // keys ERROR so the short TTL + streak backoff re-paces them.
                        if (needsFetch && stop && cur == null) put(store, t.key, store.game.error());
                        store.queued.remove(t.key);
                        remaining.remove(t.key);
                    }
                } finally {
                    for (String k : remaining) store.queued.remove(k);
                }
            }
        });
    }

    private static void put(Store store, String key, PlayerStats stats) {
        putBase(store, key, stats, false, 0L);
    }

    /**
     * Base (non-tag) stats merge. When {@code urchinEmitted} is true the canonical UUID was actually
     * sent in the request, so the Urchin attempt is stamped to {@code now} even if no resolution line
     * follows (B1) - without marking the entry resolved. Prior tags/resolution are preserved across a
     * plain stats refresh. See {@link UrchinRefreshPolicy#attemptForBaseMerge}.
     */
    private static void putBase(Store store, String key, PlayerStats stats, boolean urchinEmitted, long now) {
        // compute remaps the key atomically so a concurrent strip/merge can't be lost to a stale
        // get-then-put; the merged entry is always built from the current value.
        store.entries.compute(key, (k, prior) -> {
            // A transient failure (a streamed batch line included) must never clobber good data: keep
            // the prior entry and let the retry happen after it expires on its own TTL.
            if (prior != null && stats.state() == StatsState.ERROR
                    && prior.stats.state() != StatsState.ERROR) {
                return prior;
            }
            PlayerStats merged = stats;
            boolean uResolved = false;
            long uAttempt = 0L;
            if (prior != null) {
                uResolved = prior.urchinResolved;
                uAttempt = prior.urchinAttemptMs;
                // A plain stats refresh (re-fetch) keeps any provider data already resolved.
                if (stats.urchinTags().isEmpty() && !prior.stats.urchinTags().isEmpty()) {
                    merged = merged.withUrchinTags(prior.stats.urchinTags());
                }
            }
            uAttempt = UrchinRefreshPolicy.attemptForBaseMerge(uAttempt, urchinEmitted, now);
            return new Entry(merged, System.currentTimeMillis(), uResolved, uAttempt);
        });
        noteErrorStreak(store, key, stats.state());
        if (stats.state() != StatsState.ERROR) store.dirty = true;
        // A newly-resolved stat should re-emit the lobby dashboard promptly (LOADING -> real value).
        com.bedwarsqol.feature.LobbyExport.markDirty();
    }

    /**
     * Put fresh stats plus the Urchin resolution from the same fetch (single / batch-fallback paths).
     * A key cleared mid-flight (its generation advanced since dispatch) drops the Urchin resolution so
     * a pre-clear response can't reattach stripped data (B2), while the base stats still merge.
     */
    private static void putResolved(Store store, String key, PlayerStats stats,
                                    UrchinResult uResult, boolean uAttempted, int uReqGen, long now) {
        // Drop a stale result up front (gen advanced since dispatch), then remap atomically so the base
        // stats merge onto the current entry, never a stale snapshot.
        final UrchinResult uR = UrchinRefreshPolicy.dropStaleUrchin(uReqGen, URCHIN_GEN.get()) ? null : uResult;
        store.entries.compute(key, (k, prior) -> {
            // Same guard as putBase: a failed refetch must not clobber a warm entry.
            if (prior != null && stats.state() == StatsState.ERROR
                    && prior.stats.state() != StatsState.ERROR) {
                return prior;
            }
            PlayerStats merged = stats;
            boolean uResolved = false;
            long uAttempt = uAttempted ? now : (prior != null ? prior.urchinAttemptMs : 0L);
            if (uR != null) {
                merged = merged.withUrchinTags(uR.tags);
                uResolved = uR.resolved();
            } else if (prior != null) {
                uResolved = prior.urchinResolved;
                if (!prior.stats.urchinTags().isEmpty()) merged = merged.withUrchinTags(prior.stats.urchinTags());
            }
            return new Entry(merged, now, uResolved, uAttempt);
        });
        noteErrorStreak(store, key, stats.state());
        if (stats.state() != StatsState.ERROR) store.dirty = true;
    }

    /** Merge a follow-up / inline Urchin resolution into an existing entry (tags are not persisted). */
    private static void mergeUrchin(Store store, String key, UrchinResult result, long now, int reqGen) {
        if (result == null) return;
        // compute reads the current entry under the key lock, so a strip racing this update can
        // neither be lost nor have its cleared data resurrected from a stale snapshot.
        store.entries.compute(key, (k, prior) -> {
            if (prior == null) return null; // documented drop: next fetch attaches inline
            // Key cleared after this request dispatched: drop the tags rather than reattach them (B2).
            if (UrchinRefreshPolicy.dropStaleUrchin(reqGen, URCHIN_GEN.get())) return prior;
            PlayerStats s = prior.stats.withUrchinTags(result.tags);
            boolean resolved = result.resolved() || prior.urchinResolved;
            return new Entry(s, prior.timestamp, resolved, now);
        });
    }

    private static long ttlFor(StatsState state) {
        switch (state) {
            case OK: return OK_TTL_MS;
            case ERROR: return ERROR_TTL_MS;
            default: return NEGATIVE_TTL_MS;
        }
    }

    // ---- Disk persistence ------------------------------------------------

    private static File cacheFile(Store store) {
        return new File(ConfigDir.get(), store.game.cacheFileName());
    }

    private static void flushLoop() {
        while (true) {
            try {
                Thread.sleep(FLUSH_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            sweep();
            if (anyDirty()) flush();
        }
    }

    private static boolean anyDirty() {
        for (Store store : STORES.values()) if (store.dirty) return true;
        return false;
    }

    /**
     * Evict expired entries and orphaned error streaks so a long session can't retain players that
     * never appear again (they are otherwise only evicted when looked up). Streaks are dropped first
     * and only for keys with no entry at all, so a just-expired ERROR entry keeps its streak until
     * the next cycle and an actively-retried player's backoff isn't reset.
     */
    private static void sweep() {
        for (Store store : STORES.values()) {
            store.errorStreak.keySet().removeIf(k -> !store.entries.containsKey(k));
            for (String k : store.entries.keySet()) liveEntry(store, k);
        }
    }

    /** Saves every store with unsaved changes, each to its own file. */
    private static synchronized void flush() {
        for (Store store : STORES.values()) flushStore(store);
    }

    /**
     * Writes one store's live, non-ERROR entries: a compact JSON array, each entry its key as {@code uuid}, the
     * game's {@link StatsGame#toDisk} fields, then {@code timestamp}.
     */
    private static void flushStore(Store store) {
        if (!store.dirty) return;
        store.dirty = false;
        JsonArray out = new JsonArray();
        long now = System.currentTimeMillis();
        for (java.util.Map.Entry<String, Entry> e : store.entries.entrySet()) {
            PlayerStats s = e.getValue().stats;
            if (s.state() == StatsState.ERROR) continue;
            if (now - e.getValue().timestamp > ttlFor(s.state())) continue;
            JsonObject o = new JsonObject();
            o.addProperty("uuid", e.getKey());
            for (Map.Entry<String, JsonElement> f : toDisk(store.game, s).entrySet()) o.add(f.getKey(), f.getValue());
            o.addProperty("timestamp", e.getValue().timestamp);
            out.add(o);
        }

        File file = cacheFile(store);
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return;
        try (Writer w = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            GSON.toJson(out, w);
        } catch (Exception ignored) {
            store.dirty = true; // retry on next flush
        }
    }

    @SuppressWarnings("unchecked") // a store only ever holds its own game's stats type
    private static <S extends PlayerStats> JsonObject toDisk(StatsGame<S> game, PlayerStats stats) {
        return game.toDisk((S) stats);
    }

    /** Loads one store's file. All or nothing: a file that does not parse as a whole loads no entry. */
    private static void load(Store store) {
        File file = cacheFile(store);
        if (!file.isFile()) return;
        try (Reader r = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            JsonElement root = new JsonParser().parse(r);
            if (root == null || root.isJsonNull()) return;
            List<String> keys = new ArrayList<>();
            List<Entry> loaded = new ArrayList<>();
            for (JsonElement el : root.getAsJsonArray()) {
                if (el == null || el.isJsonNull()) continue;
                // Both halves are decoded before either is checked, so a malformed field anywhere aborts the load.
                DiskKey dk = GSON.fromJson(el, DiskKey.class);
                PlayerStats stats = store.game.fromDisk(el.getAsJsonObject());
                if (dk == null || dk.uuid == null) continue;
                if (stats == null) continue;
                keys.add(dk.uuid);
                loaded.add(new Entry(stats, dk.timestamp));
            }
            long now = System.currentTimeMillis();
            for (int i = 0; i < keys.size(); i++) {
                Entry e = loaded.get(i);
                if (now - e.timestamp > ttlFor(e.stats.state())) continue;
                store.entries.put(keys.get(i), e);
            }
        } catch (Exception ignored) {
            // Corrupt cache file is non-fatal; start empty.
        }
    }

    /** The cache's own fields of a saved entry: its key and when its stats were fetched. */
    private static final class DiskKey {
        String uuid;
        long timestamp;
    }

    private static final class Entry {
        final PlayerStats stats;
        final long timestamp;
        /** Urchin lookup concluded (checked/unavailable) for this entry — no further Urchin retry. */
        final boolean urchinResolved;
        /** When the last Urchin lookup was attempted (bounds the 60 s refresh predicate). */
        final long urchinAttemptMs;
        Entry(PlayerStats stats, long timestamp) {
            this(stats, timestamp, false, 0L);
        }
        Entry(PlayerStats stats, long timestamp, boolean urchinResolved, long urchinAttemptMs) {
            this.stats = stats;
            this.timestamp = timestamp;
            this.urchinResolved = urchinResolved;
            this.urchinAttemptMs = urchinAttemptMs;
        }
    }

    private static final class Task implements Comparable<Task> {
        /** The game's store this task's result goes to. */
        final Store store;
        final String key;
        final UUID uuid;
        final String playerName;
        final int priority;
        final long seq;
        /** Provenance: the task was created from a current-session confirmed-row pair (send-time rechecked). */
        final boolean urchinEligible;
        /** Refetch past a live entry once aged out of the refresh window (denick upgrade path). */
        final boolean force;
        Task(Store store, String key, UUID uuid, String playerName, int priority, long seq,
             boolean urchinEligible, boolean force) {
            this.store = store;
            this.key = key;
            this.uuid = uuid;
            this.playerName = playerName;
            this.priority = priority;
            this.seq = seq;
            this.urchinEligible = urchinEligible;
            this.force = force;
        }
        @Override
        public int compareTo(Task o) {
            if (priority != o.priority) return Integer.compare(priority, o.priority);
            return Long.compare(seq, o.seq);
        }
    }
}

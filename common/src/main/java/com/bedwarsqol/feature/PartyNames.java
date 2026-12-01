package com.bedwarsqol.feature;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * UUID to name for party members. The resolution order is: our own session, then names seen in the
 * tab list on this connection, then a cached profile lookup. The platform adapter feeds the sources
 * and runs the lookups (off the client thread); this class only decides.
 *
 * <p>A lookup is started only when {@link #shouldLookup} says so, which also claims it: the caller
 * must then start exactly one lookup and report it through {@link #onLookupResult},
 * {@link #onNoSuchProfile} or {@link #onLookupRefused}. A name, or the answer that no such profile
 * exists, is cached for {@link #CACHE_MS}. Limits: one lookup in flight per UUID; after a failure none for that UUID
 * for {@link #BACKOFF_FIRST_MS}, doubling per further failure up to {@link #BACKOFF_MAX_MS}; and at
 * most {@link #MAX_LOOKUPS_PER_WINDOW} started in any rolling {@link #WINDOW_MS}.
 *
 * <p>Results arrive from the lookup thread, so every shared map is a {@link ConcurrentHashMap}.
 * {@code now} is passed in (milliseconds from any monotonic source).
 */
public final class PartyNames {

    public static final long CACHE_MS = 6L * 60 * 60 * 1000;
    public static final long BACKOFF_FIRST_MS = 60_000L;
    public static final long BACKOFF_MAX_MS = 15L * 60 * 1000;
    public static final long WINDOW_MS = 60_000L;
    public static final int MAX_LOOKUPS_PER_WINDOW = 10;

    /** A lookup answer; {@code name} is null for "no such profile". */
    private static final class Cached {
        final String name;
        final long at;

        Cached(String name, long at) {
            this.name = name;
            this.at = at;
        }
    }

    private static final class Backoff {
        final int failures;
        final long until;

        Backoff(int failures, long until) {
            this.failures = failures;
            this.until = until;
        }
    }

    private volatile UUID selfUuid;
    private volatile String selfName;
    private final Map<UUID, String> tab = new ConcurrentHashMap<>();
    private final Map<UUID, Cached> cache = new ConcurrentHashMap<>();
    private final Map<UUID, Backoff> backoff = new ConcurrentHashMap<>();
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
    private final ArrayDeque<Long> started = new ArrayDeque<>(); // guarded by itself

    /** Our own session profile. */
    public void setSelf(UUID uuid, String name) {
        selfUuid = uuid;
        selfName = name;
    }

    public UUID selfUuid() {
        return selfUuid;
    }

    /**
     * Merge a tab-list snapshot (UUID to name, real profiles only). Names are kept for the rest of the
     * connection, so a partymate seen in one server's tab stays named after a server switch.
     */
    public void rememberTab(Map<UUID, String> snapshot) {
        if (snapshot == null) return;
        for (Map.Entry<UUID, String> e : snapshot.entrySet()) {
            String name = e.getValue();
            if (e.getKey() != null && name != null && !name.isEmpty()) tab.put(e.getKey(), name);
        }
    }

    /** The member's name, or {@code null} while unresolved. */
    public String name(UUID uuid, long now) {
        if (uuid == null) return null;
        UUID self = selfUuid;
        String selfN = selfName;
        if (self != null && self.equals(uuid) && selfN != null && !selfN.isEmpty()) return selfN;
        String fromTab = tab.get(uuid);
        if (fromTab != null) return fromTab;
        Cached c = cache.get(uuid);
        return c != null && now - c.at < CACHE_MS ? c.name : null;
    }

    /**
     * True when the caller should start one lookup for {@code uuid} now; a true answer marks it in
     * flight and counts it against the rate limit.
     */
    public boolean shouldLookup(UUID uuid, long now) {
        if (uuid == null || name(uuid, now) != null || inFlight.contains(uuid)) return false;
        Cached c = cache.get(uuid);
        if (c != null && now - c.at < CACHE_MS) return false; // a cached "no such profile"
        Backoff b = backoff.get(uuid);
        if (b != null && now < b.until) return false;
        synchronized (started) {
            while (!started.isEmpty() && now - started.peekFirst() >= WINDOW_MS) started.pollFirst();
            if (started.size() >= MAX_LOOKUPS_PER_WINDOW) return false;
            if (!inFlight.add(uuid)) return false;
            started.addLast(now);
        }
        return true;
    }

    /** A finished lookup: a name is cached for {@link #CACHE_MS}; {@code null} is a failure and backs off. */
    public void onLookupResult(UUID uuid, String name, long now) {
        if (uuid == null) return;
        if (name != null && !name.isEmpty()) {
            cache.put(uuid, new Cached(name, now));
            backoff.remove(uuid);
        } else {
            Backoff prev = backoff.get(uuid);
            int failures = prev == null ? 1 : prev.failures + 1;
            backoff.put(uuid, new Backoff(failures, now + backoffFor(failures)));
        }
        inFlight.remove(uuid);
    }

    /**
     * A finished lookup that found no such profile (HTTP 204 or 404): an answer, not a failure. It is
     * cached as absent for {@link #CACHE_MS}, so no lookup runs for it until then, and no backoff is
     * armed (an earlier failure's is cleared). The tab list or our session can still name it.
     */
    public void onNoSuchProfile(UUID uuid, long now) {
        if (uuid == null) return;
        cache.put(uuid, new Cached(null, now));
        backoff.remove(uuid);
        inFlight.remove(uuid);
    }

    /** The lookup was refused before it ran (playback muted the network): no backoff. */
    public void onLookupRefused(UUID uuid) {
        if (uuid != null) inFlight.remove(uuid);
    }

    /** A new connection: forget self and the tab names. The lookup cache and backoffs stay. */
    public void resetConnection() {
        selfUuid = null;
        selfName = null;
        tab.clear();
    }

    private static long backoffFor(int failures) {
        long ms = BACKOFF_FIRST_MS;
        for (int i = 1; i < failures && ms < BACKOFF_MAX_MS; i++) ms *= 2;
        return Math.min(ms, BACKOFF_MAX_MS);
    }
}

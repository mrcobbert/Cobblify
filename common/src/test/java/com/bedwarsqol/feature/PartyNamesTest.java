package com.bedwarsqol.feature;

import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PartyNamesTest {

    private static final UUID SELF = new UUID(1, 1);
    private static final UUID BOB = new UUID(2, 2);
    private static final UUID CARL = new UUID(3, 3);

    private static Map<UUID, String> tab(Object... uuidNamePairs) {
        Map<UUID, String> m = new HashMap<>();
        for (int i = 0; i < uuidNamePairs.length; i += 2) m.put((UUID) uuidNamePairs[i], (String) uuidNamePairs[i + 1]);
        return m;
    }

    /** Claims a lookup and reports it, as the adapter's lookup thread would. */
    private static void lookedUp(PartyNames n, UUID id, String result, long now) {
        assertTrue(n.shouldLookup(id, now));
        n.onLookupResult(id, result, now);
    }

    @Test
    public void selfWinsOverTabAndCacheAndTabWinsOverCache() {
        PartyNames n = new PartyNames();
        lookedUp(n, SELF, "CachedSelf", 0);
        lookedUp(n, BOB, "CachedBob", 0);
        n.rememberTab(tab(SELF, "TabSelf", BOB, "TabBob"));
        n.setSelf(SELF, "Me");
        assertEquals("Me", n.name(SELF, 1));
        assertEquals("TabBob", n.name(BOB, 1));
        lookedUp(n, CARL, "Carl", 1);
        assertEquals("Carl", n.name(CARL, 2));
        assertEquals(SELF, n.selfUuid());
    }

    @Test
    public void unknownUuidsHaveNoName() {
        PartyNames n = new PartyNames();
        assertNull(n.name(BOB, 0));
        assertNull(n.name(null, 0));
        n.setSelf(SELF, "Me");
        assertNull(n.name(BOB, 0));
    }

    @Test
    public void tabNamesAreKeptForTheConnection() {
        PartyNames n = new PartyNames();
        n.rememberTab(tab(BOB, "Bob"));
        n.rememberTab(Collections.<UUID, String>emptyMap());     // server switch: Bob is no longer in tab
        assertEquals("Bob", n.name(BOB, 0));
        assertFalse(n.shouldLookup(BOB, 0));                     // already named, nothing to look up
        n.resetConnection();
        assertNull(n.name(BOB, 0));
    }

    @Test
    public void resetConnectionKeepsTheLookupCacheAndClearsSelf() {
        PartyNames n = new PartyNames();
        n.setSelf(SELF, "Me");
        lookedUp(n, BOB, "Bob", 0);
        n.resetConnection();
        assertNull(n.name(SELF, 1));
        assertNull(n.selfUuid());
        assertEquals("Bob", n.name(BOB, 1));
    }

    @Test
    public void cachedNamesExpireAfterSixHours() {
        PartyNames n = new PartyNames();
        lookedUp(n, BOB, "Bob", 0);
        long sixHours = 6L * 60 * 60 * 1000;
        assertEquals("Bob", n.name(BOB, sixHours - 1));
        assertFalse(n.shouldLookup(BOB, sixHours - 1));
        assertNull(n.name(BOB, sixHours));
        assertTrue(n.shouldLookup(BOB, sixHours));
    }

    @Test
    public void oneLookupInFlightPerUuid() {
        PartyNames n = new PartyNames();
        assertTrue(n.shouldLookup(BOB, 0));
        assertFalse(n.shouldLookup(BOB, 1));
        assertTrue(n.shouldLookup(CARL, 1));
        n.onLookupResult(BOB, "Bob", 2);
        assertEquals("Bob", n.name(BOB, 3));
        assertFalse(n.shouldLookup(BOB, 3));
    }

    @Test
    public void failuresBackOffFromSixtySecondsDoublingToFifteenMinutes() {
        PartyNames n = new PartyNames();
        long now = 0;
        long[] expected = {60_000, 120_000, 240_000, 480_000, 900_000, 900_000};
        for (long backoff : expected) {
            assertTrue(n.shouldLookup(BOB, now));
            n.onLookupResult(BOB, null, now);
            assertNull(n.name(BOB, now));
            assertFalse("backoff " + backoff, n.shouldLookup(BOB, now + backoff - 1));
            now += backoff;
        }
        assertTrue(n.shouldLookup(BOB, now));
        n.onLookupResult(BOB, "Bob", now);                       // success clears the backoff
        long later = now + 6L * 60 * 60 * 1000;                  // cache expired
        assertTrue(n.shouldLookup(BOB, later));
        n.onLookupResult(BOB, null, later);
        assertFalse(n.shouldLookup(BOB, later + 59_999));
        assertTrue(n.shouldLookup(BOB, later + 60_000));
    }

    @Test
    public void atMostTenLookupsStartPerRollingMinute() {
        PartyNames n = new PartyNames();
        for (int i = 0; i < 10; i++) assertTrue("start " + i, n.shouldLookup(new UUID(100, i), i * 1_000));
        assertFalse(n.shouldLookup(new UUID(100, 10), 30_000));
        assertFalse(n.shouldLookup(new UUID(100, 10), 59_999));
        assertTrue(n.shouldLookup(new UUID(100, 10), 60_000));    // the first start left the window
        assertFalse(n.shouldLookup(new UUID(100, 11), 60_500));
        assertTrue(n.shouldLookup(new UUID(100, 11), 61_000));
    }

    @Test
    public void aMutedRefusalClearsInFlightWithoutBackoff() {
        PartyNames n = new PartyNames();
        assertTrue(n.shouldLookup(BOB, 0));
        n.onLookupRefused(BOB);
        assertTrue(n.shouldLookup(BOB, 1));
        n.onLookupRefused(BOB);
        assertTrue(n.shouldLookup(BOB, 2));
    }

    /** Code review C2-O2: "no such profile" (204/404) is an answer, cached as absent for 6 h, not a failure. */
    @Test
    public void noSuchProfileIsCachedAsAbsentForSixHoursWithoutBackoff() {
        PartyNames n = new PartyNames();
        long sixHours = 6L * 60 * 60 * 1000;
        assertTrue(n.shouldLookup(BOB, 0));
        n.onNoSuchProfile(BOB, 0);
        assertNull(n.name(BOB, 1));
        // Not retried at 1, 2, 4, 8 or 15 min as a failure would be: the miss stands for 6 h.
        for (long t : new long[] {60_000, 120_000, 240_000, 480_000, 900_000, 1_800_000, sixHours - 1}) {
            assertFalse("retried at " + t, n.shouldLookup(BOB, t));
        }
        assertTrue(n.shouldLookup(BOB, sixHours));
        // Once the miss has expired, a failure starts the backoff from its first step: none was armed.
        n.onLookupResult(BOB, null, sixHours);
        assertFalse(n.shouldLookup(BOB, sixHours + 59_999));
        assertTrue(n.shouldLookup(BOB, sixHours + 60_000));
    }

    @Test
    public void noSuchProfileClearsAnEarlierFailuresBackoff() {
        PartyNames n = new PartyNames();
        lookedUp(n, BOB, null, 0);                                // IOException: backoff 60 s
        lookedUp(n, BOB, null, 60_000);                           // again: 120 s
        assertTrue(n.shouldLookup(BOB, 180_000));
        n.onNoSuchProfile(BOB, 180_000);
        long expired = 180_000 + 6L * 60 * 60 * 1000;
        assertTrue(n.shouldLookup(BOB, expired));
        n.onLookupResult(BOB, null, expired);                     // a failure after it: first step again
        assertTrue(n.shouldLookup(BOB, expired + 60_000));
    }

    @Test
    public void aMissedProfileIsStillNamedByTheTabOrSelf() {
        PartyNames n = new PartyNames();
        assertTrue(n.shouldLookup(BOB, 0));
        n.onNoSuchProfile(BOB, 0);
        n.rememberTab(tab(BOB, "Bob"));
        assertEquals("Bob", n.name(BOB, 1));
        assertTrue(n.shouldLookup(SELF, 1));
        n.onNoSuchProfile(SELF, 1);
        n.setSelf(SELF, "Me");
        assertEquals("Me", n.name(SELF, 2));
    }

    @Test
    public void failuresAndRefusalsAreUnchangedByTheMissCache() {
        PartyNames n = new PartyNames();
        lookedUp(n, BOB, null, 0);                                // a failure still backs off
        assertFalse(n.shouldLookup(BOB, 59_999));
        assertTrue(n.shouldLookup(BOB, 60_000));
        n.onLookupRefused(BOB);                                   // a muted refusal still does not
        assertTrue(n.shouldLookup(BOB, 60_001));
        n.onNoSuchProfile(BOB, 60_001);
        n.resetConnection();                                      // the miss cache outlives a connection
        assertFalse(n.shouldLookup(BOB, 60_002));
    }

    @Test
    public void resultsFromAnotherThreadAreSeen() throws Exception {
        final PartyNames n = new PartyNames();
        assertTrue(n.shouldLookup(BOB, 0));
        Thread lookup = new Thread(new Runnable() {
            @Override
            public void run() {
                n.onLookupResult(BOB, "Bob", 5);
            }
        });
        lookup.start();
        lookup.join();
        assertEquals("Bob", n.name(BOB, 6));
    }
}

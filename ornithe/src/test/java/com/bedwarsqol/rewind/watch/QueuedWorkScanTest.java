package com.bedwarsqol.rewind.watch;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.bedwarsqol.rewind.watch.PlaybackIsolationScanTest.javaFiles;
import static com.bedwarsqol.rewind.watch.PlaybackIsolationScanTest.line;
import static com.bedwarsqol.rewind.watch.PlaybackIsolationScanTest.mainRoot;
import static com.bedwarsqol.rewind.watch.PlaybackIsolationScanTest.read;
import static com.bedwarsqol.rewind.watch.PlaybackIsolationScanTest.rel;
import static com.bedwarsqol.rewind.watch.PlaybackIsolationScanTest.strip;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The inventory guard of the lifetime rule (PLAN section 5 layer 4; Phase 5b), on the Ornithe and common sources:
 * <ul>
 *   <li>no {@code addScheduledTask(} in {@code feature}, {@code stats}, {@code command}, {@code hud} or {@code spotify} outside
 *       {@code FeatureTasks}: every client-thread callback carries a ticket;</li>
 *   <li>every {@code FeatureTasks.schedule(} passes a ticket captured earlier (never one taken inline, which would
 *       be the effect-time capture of review round 2 B3), and the callers are exactly the reviewed sites;</li>
 *   <li>no {@code openConnection(} outside the five network clients and {@code Tls}, and each client takes a
 *       permit, attaches its connection and re-checks before a request starts;</li>
 *   <li>no class in those packages starts a thread or an executor unless it is on the reviewed list;</li>
 *   <li>raw sockets and the access token have their own inventory: only {@code ChatSocket} opens a
 *       {@code java.net.Socket} or layers TLS on one, and no class builds a Netty client {@code Bootstrap} or event
 *       loop group (the game's Netty is not ours to rely on); nothing calls {@code joinServer} or authlib's session service any more; the session's
 *       access token is read once, in {@code ChatRelay}, as the token handed to {@code MojangKeyClient}'s prover, and
 *       the only {@code Authorization} header in common code is that client's certificate request (Cobblify Chat,
 *       PLAN 2026-12-01 Amendment 10; PLAN 2026-12-02 rev 2 Amendments 1, 2, 8; TASK 2026-12-02 S4).</li>
 * </ul>
 * A new site fails here until a reviewer adds it to the rule (residual risk 5).
 */
public class QueuedWorkScanTest {

    private static final String[] PACKAGES = {"feature", "stats", "command", "hud", "spotify"};

    /** Classes that call {@code FeatureTasks.schedule}: the seven reviewed callback sites (PLAN section 5). */
    private static final Set<String> CALLBACK_SITES = set(
            "feature/QueueAlert.java", "feature/ChatNameTags.java", "feature/HeightLimitWatch.java",
            "feature/TeamUpgradesWatch.java", "feature/PartyRosterWatch.java", "command/BedwarsQolCommand.java",
            "command/BedwarsStatsCommand.java", "feature/ChatRelay.java", "stats/HypixelLocationWatch.java");

    /**
     * The only classes that may open a URL connection. {@code ChatAuthClient} (Cobblify Chat, PLAN 2026-12-01
     * Amendments 10 and 23) holds one permit across {@code /auth/start}, the Mojang join and {@code /auth/finish},
     * attaches each connection and re-checks before each request.
     */
    private static final Set<String> NETWORK_CLIENTS = set(
            "stats/ScraperBackendClient.java", "stats/MojangNameResolver.java", "hud/HttpRangeFetcher.java",
            "stats/ChatAuthClient.java", "spotify/SpotifyCover.java");
    private static final Set<String> OPEN_CONNECTION_ALLOWED = set(
            "stats/ScraperBackendClient.java", "stats/MojangNameResolver.java", "hud/HttpRangeFetcher.java",
            "stats/ChatAuthClient.java", "stats/MojangKeyClient.java", "stats/Tls.java", "spotify/SpotifyCover.java");

    /**
     * Network clients that open connections under a permit someone else owns, and why. The reviewed exception to the
     * admit/end rule: each must attach every connection to the handed-in permit and re-check it before a request
     * starts, and must never admit or end a permit itself, so Rewind entry still aborts the one permit that covers the
     * whole flow (PLAN 2026-12-02 rev 2, Amendment 1).
     */
    private static final Map<String, String> PERMIT_BORROWERS = new TreeMap<String, String>();

    static {
        PERMIT_BORROWERS.put("stats/MojangKeyClient.java", "Mojang's player certificate and signed profile for "
                + "Cobblify Chat sign-in, inside ChatAuthClient's one permit (start, certificate, profile, finish); "
                + "ChatAuthClient owns that permit, admits it and ends it");
    }

    /** Reviewed classes that start a thread or executor in those packages, and why their effects are covered. */
    private static final Map<String, String> THREADS = new TreeMap<String, String>();

    static {
        THREADS.put("feature/QueueAlert.java", "lookups through the gated clients; output via FeatureTasks");
        THREADS.put("stats/StatsCache.java", "fetches through the gated client; refused/aborted work is requeued");
        THREADS.put("feature/LobbyExport.java", "writes only under a permit for the snapshot's ticket");
        THREADS.put("hud/EffectIconTextures.java", "downloads through HttpRangeFetcher, which takes a permit");
        THREADS.put("stats/ProviderKeySubmitter.java", "a settings action; POST through the gated client");
        THREADS.put("command/BedwarsQolCommand.java", "command work; callbacks via FeatureTasks with its ticket");
        THREADS.put("command/BedwarsStatsCommand.java", "command work; callbacks via FeatureTasks with its ticket");
        THREADS.put("feature/ChatRelay.java", "Cobblify Chat sign-in on one daemon thread through ChatAuthClient, which "
                + "holds a permit across start, the Mojang certificate and profile requests, and finish; the result is "
                + "a hand-off the client tick polls, no callback");
        THREADS.put("feature/ChatSocket.java", "the chat WebSocket on JDK sockets: one daemon thread per socket "
                + "(cobblify-chat: lookup, connect, TLS, upgrade, reads) and one shared daemon liveness timer "
                + "(cobblify-chat-timer); it closes while a recording plays and refuses to connect then; frames reach "
                + "the client thread only through FeatureTasks with the ticket of their arrival (ChatRelay)");
        THREADS.put("feature/PartyRosterWatch.java", "UUID\u2192name lookups through MojangNameResolver under a permit; "
                + "results only fill PartyNames' concurrent map; no callbacks");
        THREADS.put("feature/PingProbe.java", "the Ping HUD's status ping: one daemon thread (Cobblify-Ping) takes one "
                + "job at a time from the client tick, only while the Ping HUD is on screen and no recording plays; "
                + "the result is a hand-off the client tick polls, no callback");
        THREADS.put("spotify/SpotifyHelper.java", "the pipes of the cobblify-media program: daemon threads that only fill "
                + "hand-offs the client tick polls, no callback; the program itself uses no network");
        THREADS.put("spotify/SpotifyCovers.java", "one cover at a time through SpotifyCover, which takes a permit; the "
                + "result is a hand-off the client tick polls, no callback");
    }

    private static final Pattern THREAD_START = Pattern.compile(
            "\\bnew\\s+Thread\\s*\\(|\\bExecutors\\s*\\.|\\bnew\\s+(?:Scheduled)?ThreadPoolExecutor\\s*\\("
                    + "|\\bnew\\s+Timer\\s*\\(|\\bCompletableFuture\\s*\\.|\\bForkJoinPool\\b"
                    + "|\\bnew\\s+NioEventLoopGroup\\s*\\(");

    /**
     * Network inventory outside {@code openConnection}: each pattern, the only classes allowed to use it, and why
     * (PLAN 2026-12-01 Amendment 10): every element but the last is an allowed class, the last is the reason.
     * Scanned over every main source file, not only the four packages.
     */
    private static final Map<String, String[]> SOCKETS = new TreeMap<String, String[]>();

    static {
        SOCKETS.put("\\bnew\\s+Socket\\s*\\(", new String[]{"feature/ChatSocket.java",
                "feature/PingProbe.java",
                "the chat WebSocket's TCP connection, on its own daemon thread (never the client thread); plain only "
                + "to a loopback ws:// URL, otherwise the base of the TLS socket; closes while a recording plays. "
                + "PingProbe: the Ping HUD's status ping (PLAN 2026-12-04-ping), a plain socket with no proxy to the "
                + "game connection's already-resolved remote address on its own daemon thread, 3 s connect and read "
                + "timeouts, closed after the pong; never while a recording plays"});
        SOCKETS.put("\\.\\s*createSocket\\s*\\(", new String[]{"feature/ChatSocket.java",
                "the chat WebSocket's TLS: Tls.sslContext() (bundled truststore), SNI and HTTPS endpoint "
                + "identification, so a certificate for another name fails the handshake"});
        SOCKETS.put("\\.\\s*getToken\\s*\\(", new String[]{"feature/ChatRelay.java",
                "the access token, read only inside the token supplier handed to MojangKeyClient's prover, whose one "
                + "use is the certificate request's Authorization header"});
    }

    /**
     * Netty client constructions no main source may contain (PLAN 2026-12-02 "ChatSocket on JDK sockets"): the game
     * and its mods load mismatched Netty versions (Minecraft's 4.0.23 next to Sarcio's nested 4.2.18), so a Netty
     * client of ours breaks at run time. Scanned over every main source file.
     */
    private static final String[] NETTY_CLIENTS = {"\\bnew\\s+Bootstrap\\s*\\(", "\\bnew\\s+NioEventLoopGroup\\s*\\(",
            "\\bnew\\s+NioSocketChannel\\s*\\(", "\\bNioSocketChannel\\s*\\.\\s*class\\b"};


    /** A {@link #SOCKETS} entry's allowed classes: every element but the last (the reason). */
    private static Set<String> allowed(String[] entry) {
        return set(java.util.Arrays.copyOf(entry, entry.length - 1));
    }

    private static Set<String> set(String... s) {
        Set<String> out = new TreeSet<String>();
        Collections.addAll(out, s);
        return out;
    }

    /** {@code common/src/main/java}, next to the Ornithe root. */
    static File commonRoot() {
        File ornithe = mainRoot().getAbsoluteFile();
        File common = new File(ornithe.getParentFile().getParentFile().getParentFile().getParentFile(),
                "common/src/main/java");
        if (!new File(common, "com/bedwarsqol/stats/ScraperBackendClient.java").isFile()) {
            throw new AssertionError("common/src/main/java not found at " + common);
        }
        return common;
    }

    private static List<File> roots() {
        List<File> out = new ArrayList<File>();
        out.add(mainRoot());
        out.add(commonRoot());
        return out;
    }

    /** Package-relative path (e.g. {@code feature/QueueAlert.java}) for files under {@code com/bedwarsqol}. */
    private static String pkgPath(File root, File f) {
        return rel(new File(root, "com/bedwarsqol"), f);
    }

    private static boolean inScannedPackage(String pkgPath) {
        for (String p : PACKAGES) {
            if (pkgPath.startsWith(p + "/")) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void everyClientThreadCallbackGoesThroughFeatureTasksWithASubmissionTicket() throws IOException {
        List<String> raw = new ArrayList<String>();
        List<String> inlineTicket = new ArrayList<String>();
        Map<String, Integer> sites = new TreeMap<String, Integer>();
        Pattern schedule = Pattern.compile("\\bFeatureTasks\\s*\\.\\s*schedule\\s*\\(");
        Pattern inline = Pattern.compile("\\bFeatureTasks\\s*\\.\\s*schedule\\s*\\(\\s*PlaybackGate\\s*\\.");
        for (File r : roots()) {
            for (File f : javaFiles(new File(r, "com/bedwarsqol"))) {
                String p = pkgPath(r, f);
                if (!inScannedPackage(p)) {
                    continue;
                }
                String src = strip(read(f));
                if (!p.equals("feature/FeatureTasks.java")) {
                    Matcher m = Pattern.compile("\\baddScheduledTask\\s*\\(").matcher(src);
                    while (m.find()) {
                        raw.add(p + ":" + line(src, m.start()));
                    }
                }
                Matcher s = schedule.matcher(src);
                while (s.find()) {
                    Integer n = sites.get(p);
                    sites.put(p, n == null ? 1 : n + 1);
                }
                Matcher i = inline.matcher(src);
                while (i.find()) {
                    inlineTicket.add(p + ":" + line(src, i.start()));
                }
            }
        }
        assertEquals("raw addScheduledTask outside FeatureTasks", Collections.<String>emptyList(), raw);
        assertEquals("tickets taken inline at the effect instead of at submission",
                Collections.<String>emptyList(), inlineTicket);
        assertEquals("the reviewed callback sites", CALLBACK_SITES, sites.keySet());
        assertEquals("HeightLimitWatch: placement", Integer.valueOf(1),
                sites.get("feature/HeightLimitWatch.java"));
        assertEquals("HypixelLocationWatch: payload", Integer.valueOf(1),
                sites.get("stats/HypixelLocationWatch.java"));
    }

    @Test
    public void onlyTheGatedNetworkClientsOpenConnections() throws IOException {
        List<String> outside = new ArrayList<String>();
        Map<String, String> clientSources = new TreeMap<String, String>();
        for (File r : roots()) {
            for (File f : javaFiles(new File(r, "com/bedwarsqol"))) {
                String p = pkgPath(r, f);
                String src = strip(read(f));
                if (NETWORK_CLIENTS.contains(p) || PERMIT_BORROWERS.containsKey(p)) {
                    clientSources.put(p, src);
                }
                Matcher m = Pattern.compile("\\bopenConnection\\s*\\(").matcher(src);
                while (m.find()) {
                    if (!OPEN_CONNECTION_ALLOWED.contains(p)) {
                        outside.add(rel(r, f) + ":" + line(src, m.start()));
                    }
                }
            }
        }
        assertEquals(Collections.<String>emptyList(), outside);
        Set<String> expected = new TreeSet<String>(NETWORK_CLIENTS);
        expected.addAll(PERMIT_BORROWERS.keySet());
        assertEquals(expected, clientSources.keySet());
        for (Map.Entry<String, String> e : clientSources.entrySet()) {
            String src = e.getValue();
            assertTrue(e.getKey() + " attaches its connection", src.contains(".attach("));
            assertTrue(e.getKey() + " re-checks before a request starts", src.contains(".check()"));
            if (PERMIT_BORROWERS.containsKey(e.getKey())) {
                assertFalse(e.getKey() + " never takes a permit of its own", src.contains("admit()"));
                assertFalse(e.getKey() + " never ends the permit it borrows", src.contains(".end()"));
            } else {
                assertTrue(e.getKey() + " takes a permit", src.contains("PlaybackGate.global().admit()"));
                assertTrue(e.getKey() + " ends its permit", src.contains(".end()"));
            }
        }
    }

    @Test
    public void onlyReviewedClassesStartThreadsOrExecutors() throws IOException {
        Set<String> found = new TreeSet<String>();
        List<String> unreviewed = new ArrayList<String>();
        for (File r : roots()) {
            for (File f : javaFiles(new File(r, "com/bedwarsqol"))) {
                String p = pkgPath(r, f);
                if (!inScannedPackage(p)) {
                    continue;
                }
                String src = strip(read(f));
                Matcher m = THREAD_START.matcher(src);
                while (m.find()) {
                    found.add(p);
                    if (!THREADS.containsKey(p)) {
                        unreviewed.add(rel(r, f) + ":" + line(src, m.start()) + " " + m.group().trim());
                    }
                }
            }
        }
        assertEquals("threads or executors not on the reviewed list", Collections.<String>emptyList(), unreviewed);
        assertEquals("stale reviewed entries", THREADS.keySet(), found);
    }

    @Test
    public void onlyTheReviewedClassesOpenSocketsOrReadTheToken() throws IOException {
        Map<String, Set<String>> found = new TreeMap<String, Set<String>>();
        List<String> outside = new ArrayList<String>();
        List<String> joins = new ArrayList<String>();
        List<String> netty = new ArrayList<String>();
        String relay = null;
        for (File r : roots()) {
            for (File f : javaFiles(new File(r, "com/bedwarsqol"))) {
                String p = pkgPath(r, f);
                String src = strip(read(f));
                if (p.equals("feature/ChatRelay.java")) {
                    relay = src;
                }
                for (String n : NETTY_CLIENTS) {
                    Matcher m = Pattern.compile(n).matcher(src);
                    while (m.find()) {
                        netty.add(rel(r, f) + ":" + line(src, m.start()) + " " + m.group().trim());
                    }
                }
                Matcher j = Pattern.compile("\\.\\s*joinServer\\s*\\(|\\bgetSessionService\\s*\\(").matcher(src);
                while (j.find()) {
                    joins.add(rel(r, f) + ":" + line(src, j.start()) + " " + j.group().trim());
                }
                for (Map.Entry<String, String[]> e : SOCKETS.entrySet()) {
                    Matcher m = Pattern.compile(e.getKey()).matcher(src);
                    while (m.find()) {
                        Set<String> where = found.get(e.getKey());
                        if (where == null) {
                            where = new TreeSet<String>();
                            found.put(e.getKey(), where);
                        }
                        where.add(p);
                        if (!allowed(e.getValue()).contains(p)) {
                            outside.add(rel(r, f) + ":" + line(src, m.start()) + " " + m.group().trim());
                        }
                    }
                }
            }
        }
        assertEquals("sockets or token reads outside the reviewed class", Collections.<String>emptyList(), outside);
        assertEquals("a Netty client in main sources", Collections.<String>emptyList(), netty);
        assertEquals("no Mojang join and no authlib session service (sign-in uses the Mojang chat key)",
                Collections.<String>emptyList(), joins);
        for (Map.Entry<String, String[]> e : SOCKETS.entrySet()) {
            assertEquals("stale entry " + e.getKey(), allowed(e.getValue()), found.get(e.getKey()));
        }
        Matcher token = Pattern.compile("\\.\\s*getToken\\s*\\(").matcher(relay);
        int reads = 0;
        int at = -1;
        while (token.find()) {
            reads++;
            at = token.start();
        }
        assertEquals("ChatRelay reads the access token once", 1, reads);
        Matcher prover = Pattern.compile("\\.\\s*prover\\s*\\(").matcher(relay);
        assertTrue("ChatRelay builds MojangKeyClient's prover", prover.find());
        int end = relay.indexOf(';', prover.end());
        assertTrue("the token is read inside the prover call's arguments", at > prover.end() && at < end);
    }

    /**
     * TASK 2026-12-02 S4 (PLAN rev 2 Amendment 8): within common code the only {@code Authorization} header is the
     * certificate request in {@code MojangKeyClient} (the access token); in this tree only {@code ChatSocket}
     * sends one (the relay ticket). Raw sources: the header name is a string literal.
     */
    @Test
    public void theAccessTokenHasOneDestination() throws IOException {
        Map<String, Integer> common = new TreeMap<String, Integer>();
        for (File f : javaFiles(new File(commonRoot(), "com/bedwarsqol"))) {
            int n = count(read(f), "\"Authorization\"");
            if (n > 0) {
                common.put(pkgPath(commonRoot(), f), n);
            }
        }
        Map<String, Integer> expected = new TreeMap<String, Integer>();
        expected.put("stats/MojangKeyClient.java", 1);
        assertEquals(expected, common);
        Set<String> ornithe = new TreeSet<String>();
        for (File f : javaFiles(new File(mainRoot(), "com/bedwarsqol"))) {
            if (read(f).contains("\"Authorization\"")) {
                ornithe.add(pkgPath(mainRoot(), f));
            }
        }
        assertEquals(set("feature/ChatSocket.java"), ornithe);
        String client = read(new File(commonRoot(), "com/bedwarsqol/stats/MojangKeyClient.java"));
        String header = client.substring(client.indexOf("\"Authorization\""));
        header = header.substring(0, header.indexOf(';'));
        assertTrue("the header carries the bearer token: " + header, header.contains("\"Bearer \""));
        String code = strip(client);
        assertTrue("redirects refused", code.contains("setInstanceFollowRedirects(false)"));
        assertFalse(code.contains("setInstanceFollowRedirects(true)"));
        assertTrue("the bundled truststore", code.contains("Tls.apply("));
        assertTrue("fixed production URLs",
                client.contains("static final String CERTIFICATES_URL = \"https://api.minecraftservices.com/player/certificates\""));
    }

    private static int count(String s, String needle) {
        int n = 0;
        for (int i = s.indexOf(needle); i >= 0; i = s.indexOf(needle, i + 1)) {
            n++;
        }
        return n;
    }

    @Test
    public void theWritersAndTheCacheFollowTheRule() throws IOException {
        String lobby = strip(read(new File(commonRoot(), "com/bedwarsqol/feature/LobbyExport.java")));
        assertTrue("LobbyExport writes under a permit for the snapshot's ticket", lobby.contains(".tryBegin("));
        String cache = strip(read(new File(mainRoot(), "com/bedwarsqol/stats/StatsCache.java")));
        assertTrue("StatsCache requeues refused or aborted work", cache.contains("PlaybackMutedException"));
        assertTrue("StatsCache's dispatcher waits while muted", cache.contains(".awaitUnmuted()"));
    }
}

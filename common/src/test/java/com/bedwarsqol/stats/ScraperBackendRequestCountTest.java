package com.bedwarsqol.stats;

import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;

/**
 * {@link ScraperBackendClient#REQUESTS} counts every request the stats client opens: the dev loop's Practice check
 * (cycle 2026-12-10-practice, PLAN Phase 4) reads it to show that no request leaves while the dummy stands in the
 * tab list, so it must count each kind of request exactly once, as the server sees it.
 */
public class ScraperBackendRequestCountTest {

    private static final String PLAYER = "{\"name\":\"Steve\",\"success\":true,\"state\":\"OK\",\"displayName\":\"Steve\","
            + "\"overall\":{\"finalKills\":1,\"finalDeaths\":1,\"kills\":1,\"deaths\":1,\"wins\":1,\"losses\":1}}";

    private HttpServer server;
    private final AtomicInteger served = new AtomicInteger();
    private String base;

    @Before
    public void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            served.incrementAndGet();
            String path = ex.getRequestURI().getPath();
            byte[] body = (path.startsWith("/urchin/") ? "{\"success\":true,\"player\":\"Steve\",\"tags\":[]}"
                    : path.endsWith("/batch") ? PLAYER + "\n" : PLAYER).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @After
    public void stop() {
        server.stop(0);
    }

    @Test
    public void aSingleLookupCountsOneRequest() throws Exception {
        long before = ScraperBackendClient.REQUESTS.get();
        ScraperBackendClient.fetch("Steve", base, "", false);
        assertEquals(1, served.get());
        assertEquals(1L, ScraperBackendClient.REQUESTS.get() - before);
    }

    @Test
    public void aBatchCountsOneRequest() throws Exception {
        long before = ScraperBackendClient.REQUESTS.get();
        ScraperBackendClient.fetchBatchStreaming(Arrays.asList("Steve", "Alex"), base, "", (name, stats) -> { });
        assertEquals(1, served.get());
        assertEquals(1L, ScraperBackendClient.REQUESTS.get() - before);
    }

    @Test
    public void anUrchinLookupCountsOneRequest() throws Exception {
        long before = ScraperBackendClient.REQUESTS.get();
        ScraperBackendClient.getUrchin(base, "", "Steve");
        assertEquals(1, served.get());
        assertEquals(1L, ScraperBackendClient.REQUESTS.get() - before);
    }

    @Test
    public void aRefusedConnectionStillCountsTheAttempt() throws Exception {
        long before = ScraperBackendClient.REQUESTS.get();
        server.stop(0);
        try {
            ScraperBackendClient.fetch("Steve", base, "", false);
        } catch (java.io.IOException expected) {
            // nothing listens any more: the attempt is what counts
        }
        assertEquals(1L, ScraperBackendClient.REQUESTS.get() - before);
        start(); // so @After has a server to stop
    }

    @Test
    public void noRequestWithoutABackendCountsNothing() {
        long before = ScraperBackendClient.REQUESTS.get();
        try {
            ScraperBackendClient.fetch("Steve", "", "", false);
        } catch (java.io.IOException expected) {
            // no backend configured
        }
        assertEquals(0L, ScraperBackendClient.REQUESTS.get() - before);
    }
}

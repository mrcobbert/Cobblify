package com.bedwarsqol.harness;

import com.bedwarsqol.stats.BedwarsStats;
import com.bedwarsqol.stats.ScraperBackendClient;
import com.bedwarsqol.stats.StatsState;
import com.bedwarsqol.stats.UrchinResult;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;

/**
 * Pins the traffic the stats Worker sees from {@link ScraperBackendClient}: the request line (method, path,
 * query) and every request header except {@code Host} (its port is the test server's), for each public
 * overload of the single lookup ({@code fetch}) and the streaming batch ({@code fetchBatchStreaming}),
 * including the fresh, Urchin ({@code uuid}/{@code uuids} + {@code X-BWQOL-Urchin}) and priority
 * ({@code prio=1}) variants and the token / name normalisation.
 *
 * <p>The expected literals were captured once from the code on {@code main} @ 95ff7f8 and frozen (game seam
 * cycle, phase 1): the seam must leave the Worker's view of a Bed Wars lookup byte-identical.
 */
public class BackendTrafficTest {

    private static final String UUID = "0123456789abcdef0123456789abcdef";

    private static final String SINGLE_HEADERS_TOKEN =
            "{accept=application/json, connection=keep-alive, user-agent=BedwarsQol/0.1 ScraperBackendClient,"
                    + " x-bedwarsqol-token=tok}";
    private static final String SINGLE_HEADERS_NO_TOKEN =
            "{accept=application/json, connection=keep-alive, user-agent=BedwarsQol/0.1 ScraperBackendClient}";
    private static final String SINGLE_HEADERS_URCHIN =
            "{accept=application/json, connection=keep-alive, user-agent=BedwarsQol/0.1 ScraperBackendClient,"
                    + " x-bedwarsqol-token=tok, x-bwqol-urchin=1}";
    private static final String BATCH_HEADERS =
            "{accept=application/x-ndjson, accept-encoding=identity, connection=keep-alive,"
                    + " user-agent=BedwarsQol/0.1 ScraperBackendClient, x-bedwarsqol-token=tok}";
    private static final String BATCH_HEADERS_URCHIN =
            "{accept=application/x-ndjson, accept-encoding=identity, connection=keep-alive,"
                    + " user-agent=BedwarsQol/0.1 ScraperBackendClient, x-bedwarsqol-token=tok, x-bwqol-urchin=1}";

    private FakeStatsBackend backend;
    private String base;

    private final Consumer<UrchinResult> onUrchin = r -> { };
    private final BiConsumer<String, UrchinResult> onBatchUrchin = (n, r) -> { };
    private final List<String> streamed = new ArrayList<String>();
    private final BiConsumer<String, BedwarsStats> onResult = (n, s) -> {
        synchronized (streamed) {
            streamed.add(n + ":" + s.state);
        }
    };

    @Before
    public void setUp() throws Exception {
        backend = new FakeStatsBackend(0, 0);
        backend.start();
        base = backend.baseUrl();
    }

    @After
    public void tearDown() {
        backend.stop();
    }

    // ---- single lookup ----

    @Test
    public void plainSingleLookup() throws Exception {
        ScraperBackendClient.fetch("Steve", base, "tok", false);
        assertLast("GET /bedwars/Steve " + SINGLE_HEADERS_TOKEN);
    }

    @Test
    public void freshSingleLookup() throws Exception {
        ScraperBackendClient.fetch("Steve", base, "tok", true);
        assertLast("GET /bedwars/Steve?fresh=1 " + SINGLE_HEADERS_TOKEN);
    }

    @Test
    public void nameIsTrimmedBaseSlashDroppedAndNoTokenHeaderWithoutToken() throws Exception {
        ScraperBackendClient.fetch("  Steve  ", base + "//", null, false);
        assertLast("GET /bedwars/Steve " + SINGLE_HEADERS_NO_TOKEN);
        ScraperBackendClient.fetch("Steve", base, "   ", false);
        assertLast("GET /bedwars/Steve " + SINGLE_HEADERS_NO_TOKEN);
    }

    @Test
    public void tokenIsTrimmed() throws Exception {
        ScraperBackendClient.fetch("Steve", base, "  tok  ", false);
        assertLast("GET /bedwars/Steve " + SINGLE_HEADERS_TOKEN);
    }

    @Test
    public void urchinSingleLookupSendsUuidAndOptInHeader() throws Exception {
        ScraperBackendClient.fetch("Steve", base, "tok", false, UUID, onUrchin);
        assertLast("GET /bedwars/Steve?uuid=" + UUID + " " + SINGLE_HEADERS_URCHIN);
        ScraperBackendClient.fetch("Steve", base, "tok", true, UUID, onUrchin);
        assertLast("GET /bedwars/Steve?fresh=1&uuid=" + UUID + " " + SINGLE_HEADERS_URCHIN);
        // The uuid alone decides Urchin on the single route: no consumer still sends it.
        ScraperBackendClient.fetch("Steve", base, "tok", false, UUID, null);
        assertLast("GET /bedwars/Steve?uuid=" + UUID + " " + SINGLE_HEADERS_URCHIN);
    }

    @Test
    public void nullOrEmptyUuidIsALegacyLookup() throws Exception {
        ScraperBackendClient.fetch("Steve", base, "tok", false, null, onUrchin);
        assertLast("GET /bedwars/Steve " + SINGLE_HEADERS_TOKEN);
        ScraperBackendClient.fetch("Steve", base, "tok", true, "", onUrchin);
        assertLast("GET /bedwars/Steve?fresh=1 " + SINGLE_HEADERS_TOKEN);
    }

    @Test
    public void prioritySingleLookup() throws Exception {
        ScraperBackendClient.fetch("Steve", base, "tok", false, null, null, true);
        assertLast("GET /bedwars/Steve?prio=1 " + SINGLE_HEADERS_TOKEN);
        ScraperBackendClient.fetch("Steve", base, "tok", true, null, null, true);
        assertLast("GET /bedwars/Steve?fresh=1&prio=1 " + SINGLE_HEADERS_TOKEN);
        ScraperBackendClient.fetch("Steve", base, "tok", true, UUID, onUrchin, true);
        assertLast("GET /bedwars/Steve?fresh=1&uuid=" + UUID + "&prio=1 " + SINGLE_HEADERS_URCHIN);
        ScraperBackendClient.fetch("Steve", base, "tok", false, null, null, false);
        assertLast("GET /bedwars/Steve " + SINGLE_HEADERS_TOKEN);
    }

    @Test
    public void singleLookupParsesTheFakeBody() throws Exception {
        BedwarsStats s = ScraperBackendClient.fetch("Steve", base, "tok", false);
        assertEquals(StatsState.OK, s.state);
        assertEquals(FakeStatsBackend.EXPECTED_FKDR, s.fkdr, 1e-9);
    }

    // ---- streaming batch ----

    @Test
    public void plainBatch() throws Exception {
        ScraperBackendClient.fetchBatchStreaming(Arrays.asList("Alice", "Bob"), base, "tok", onResult);
        assertLast("GET /bedwars/batch?names=Alice,Bob " + BATCH_HEADERS);
        assertEquals(Arrays.asList("Alice:OK", "Bob:OK"), sortedStreamed());
    }

    @Test
    public void batchNamesAreTrimmedAndBlanksSkipped() throws Exception {
        ScraperBackendClient.fetchBatchStreaming(Arrays.asList(" Carol ", null, "", "  ", "Dave"),
                base + "/", "tok", onResult);
        assertLast("GET /bedwars/batch?names=Carol,Dave " + BATCH_HEADERS);
    }

    @Test
    public void emptyOrBlankBatchSendsNothing() throws Exception {
        ScraperBackendClient.fetchBatchStreaming(Collections.<String>emptyList(), base, "tok", onResult);
        ScraperBackendClient.fetchBatchStreaming(Arrays.asList(null, " "), base, "tok", onResult);
        assertEquals(0, backend.recordedRequests().size());
    }

    @Test
    public void urchinBatchSendsUuidsAndOptInHeader() throws Exception {
        ScraperBackendClient.fetchBatchStreaming(Arrays.asList("Alice", "Bob"), base, "tok", onResult,
                UUID + ",-", onBatchUrchin);
        assertLast("GET /bedwars/batch?names=Alice,Bob&uuids=" + UUID + ",- " + BATCH_HEADERS_URCHIN);
    }

    @Test
    public void batchUuidsWithoutAConsumerAreNotSent() throws Exception {
        ScraperBackendClient.fetchBatchStreaming(Arrays.asList("Alice", "Bob"), base, "tok", onResult,
                UUID + ",-", null);
        assertLast("GET /bedwars/batch?names=Alice,Bob " + BATCH_HEADERS);
        ScraperBackendClient.fetchBatchStreaming(Arrays.asList("Alice", "Bob"), base, "tok", onResult,
                "", onBatchUrchin);
        assertLast("GET /bedwars/batch?names=Alice,Bob " + BATCH_HEADERS);
    }

    @Test
    public void priorityBatch() throws Exception {
        ScraperBackendClient.fetchBatchStreaming(Arrays.asList("Alice", "Bob"), base, "tok", onResult,
                null, null, true);
        assertLast("GET /bedwars/batch?names=Alice,Bob&prio=1 " + BATCH_HEADERS);
        ScraperBackendClient.fetchBatchStreaming(Arrays.asList("Alice", "Bob"), base, "tok", onResult,
                UUID + ",-", onBatchUrchin, true);
        assertLast("GET /bedwars/batch?names=Alice,Bob&uuids=" + UUID + ",-&prio=1 " + BATCH_HEADERS_URCHIN);
        ScraperBackendClient.fetchBatchStreaming(Arrays.asList("Alice", "Bob"), base, "tok", onResult,
                null, null, false);
        assertLast("GET /bedwars/batch?names=Alice,Bob " + BATCH_HEADERS);
    }

    // ---- helpers ----

    /** The newest request as {@code METHOD /path?query {headers except host}}. */
    private void assertLast(String expected) {
        List<FakeStatsBackend.RecordedRequest> all = backend.recordedRequests();
        FakeStatsBackend.RecordedRequest r = all.get(all.size() - 1);
        Map<String, String> headers = new java.util.TreeMap<String, String>(r.headers);
        headers.remove("host");
        assertEquals(expected, r.line() + " " + headers);
    }

    private List<String> sortedStreamed() {
        synchronized (streamed) {
            List<String> out = new ArrayList<String>(streamed);
            Collections.sort(out);
            return out;
        }
    }
}

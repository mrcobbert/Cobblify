package com.bedwarsqol.stats;

import com.bedwarsqol.feature.chat.ChatFixture;
import com.bedwarsqol.feature.chat.MojangKeys;
import com.bedwarsqol.feature.chat.PlayerKeys;
import com.bedwarsqol.rewind.watch.PlaybackGate;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * {@link ChatAuthClient} against a local relay stand-in (TASK 2026-12-02 S2; PLAN rev 2 Amendments 1, 3, 5, 7, 13):
 * the prover gets the nonce's hex and the one permit, the {@code /auth/finish} body is the shared fixture's bytes,
 * the epoch is re-checked around the proof, the relay's 401 code and the ticket's {@code ttl} are read, and every
 * status and proof failure has its outcome.
 */
public class ChatAuthClientTest {

    private static final JsonObject HTTP = ChatFixture.object("http");
    private static final JsonObject AUTH = ChatFixture.object("auth");

    private static final class Request {
        final String method;
        final String path;
        final String body;
        final Map<String, String> headers = new HashMap<String, String>();

        Request(HttpExchange ex, String body) {
            this.method = ex.getRequestMethod();
            this.path = ex.getRequestURI().getPath();
            this.body = body;
            for (String h : new String[]{"Content-Type", "Authorization", "Cookie"}) {
                headers.put(h, ex.getRequestHeaders().getFirst(h));
            }
        }
    }

    private HttpServer server;
    private String base;
    private final List<Request> requests = new CopyOnWriteArrayList<Request>();
    private volatile int startStatus;
    private volatile String startBody;
    private volatile int finishStatus;
    private volatile String finishBody;
    private final List<String> proved = new CopyOnWriteArrayList<String>();
    private final List<PlaybackGate.Permit> permits = new CopyOnWriteArrayList<PlaybackGate.Permit>();

    @Before
    public void start() throws IOException {
        startStatus = 200;
        startBody = HTTP.get("authStartResponse").toString();
        finishStatus = 200;
        finishBody = HTTP.get("authFinishResponse").toString();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                requests.add(new Request(ex, read(ex.getRequestBody())));
                String path = ex.getRequestURI().getPath();
                int status;
                String body;
                if (path.equals("/auth/start")) {
                    status = startStatus;
                    body = startBody;
                } else if (path.equals("/auth/finish")) {
                    status = finishStatus;
                    body = finishBody;
                } else {
                    status = 404;
                    body = "{\"code\":\"not-found\"}";
                }
                if (status == 302) {
                    ex.getResponseHeaders().add("Location", "http://127.0.0.1:" + ex.getLocalAddress().getPort()
                            + "/elsewhere");
                }
                byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
                OutputStream out = ex.getResponseBody();
                out.write(b);
                out.close();
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @After
    public void stop() {
        server.stop(0);
        PlaybackGate g = PlaybackGate.global();
        if (g.isMuted() || g.isEntering()) {
            g.exit();
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static List<String> testKeys() {
        List<String> out = new ArrayList<String>();
        for (JsonElement e : AUTH.getAsJsonArray("mojangTestPublicKeys")) {
            out.add(e.getAsString());
        }
        return out;
    }

    /** The fixture's player: its certificate and signed profile, through PlayerKeys (no network). */
    private final ChatAuthClient.Prover fixtureProver = new ChatAuthClient.Prover() {
        @Override
        public ChatAuthClient.Proof proof(String nonceHex, PlaybackGate.Permit permit)
                throws ChatAuthClient.ProofException {
            proved.add(nonceHex);
            permits.add(permit);
            PlayerKeys.Certificate c = PlayerKeys.parse(AUTH.get("certificateResponse").toString(), l -> { });
            return PlayerKeys.proof(c, AUTH.get("uuid").getAsString(), nonceHex,
                    AUTH.get("profileResponse").toString(), MojangKeys.of(testKeys(), testKeys()), l -> { });
        }
    };

    private static final BooleanSupplier CURRENT = () -> true;

    private ChatAuthClient client() {
        return new ChatAuthClient(base);
    }

    private ChatAuthClient.Result auth() {
        return client().authenticate("Alice", fixtureProver, CURRENT);
    }

    private List<String> paths() {
        List<String> out = new ArrayList<String>();
        for (Request r : requests) {
            out.add(r.method + " " + r.path);
        }
        return out;
    }

    private static ChatAuthClient.Prover failing(final ChatAuthClient.ProofException e) {
        return (nonceHex, permit) -> {
            throw e;
        };
    }

    // ------------------------------------------------------------------ the flow

    @Test
    public void startProveFinishSendsTheFixturesExactBody() {
        ChatAuthClient.Result r = auth();
        assertEquals(r.toString(), ChatAuthClient.Outcome.OK, r.outcome);
        assertEquals(Arrays.asList("POST /auth/start", "POST /auth/finish"), paths());
        assertEquals("the prover gets the nonce's hex", Collections.singletonList(AUTH.get("nonceHex").getAsString()),
                proved);
        assertNotNull("and the one permit", permits.get(0));
        Request finish = requests.get(1);
        assertEquals("byte for byte", AUTH.get("finishBody").getAsString(), finish.body);
        assertTrue(finish.headers.get("Content-Type").startsWith("application/json"));
        for (Request req : requests) {
            assertNull("no credentials of any kind go to the relay", req.headers.get("Authorization"));
            assertNull(req.headers.get("Cookie"));
        }
        JsonObject response = HTTP.getAsJsonObject("authFinishResponse");
        assertEquals(response.get("ticket").getAsString(), r.ticket);
        assertEquals(response.get("uuid").getAsString(), r.uuid);
        assertEquals(response.get("name").getAsString(), r.name);
        assertEquals(response.get("exp").getAsLong(), r.exp);
        assertEquals("the relay's ttl", response.get("ttl").getAsLong(), r.ttl);
        assertNull(r.code);
    }

    @Test
    public void theResultNeverPrintsTheTicket() {
        ChatAuthClient.Result r = auth();
        assertFalse(r.toString(), r.toString().contains(r.ticket));
        assertFalse(r.toString().contains("eyJ"));
    }

    @Test
    public void aTrailingSlashOnTheBaseIsFine() {
        assertEquals(ChatAuthClient.Outcome.OK,
                new ChatAuthClient(base + "/").authenticate("Alice", fixtureProver, CURRENT).outcome);
        assertEquals("POST /auth/start", paths().get(0));
    }

    // ------------------------------------------------------------------ the epoch

    @Test
    public void aChangedEpochBeforeTheProofDropsTheAttempt() {
        ChatAuthClient.Result r = client().authenticate("Alice", fixtureProver, () -> false);
        assertEquals(ChatAuthClient.Outcome.DISCARDED, r.outcome);
        assertTrue("never proved", proved.isEmpty());
        assertEquals(Collections.singletonList("POST /auth/start"), paths());
    }

    @Test
    public void aChangedEpochAfterTheProofDiscardsTheResult() {
        final AtomicInteger checks = new AtomicInteger();
        ChatAuthClient.Result r = client().authenticate("Alice", fixtureProver, () -> checks.incrementAndGet() == 1);
        assertEquals(ChatAuthClient.Outcome.DISCARDED, r.outcome);
        assertEquals(1, proved.size());
        assertEquals(2, checks.get());
        assertEquals("no finish", Collections.singletonList("POST /auth/start"), paths());
    }

    // ------------------------------------------------------------------ the prover (Amendment 7)

    @Test
    public void proofFailuresMapToTheirOutcomes() {
        for (final boolean refused : new boolean[]{true, false}) {
            requests.clear();
            ChatAuthClient.Result r = client().authenticate("Alice",
                    failing(new ChatAuthClient.ProofException(refused, "x")), CURRENT);
            assertEquals(refused ? ChatAuthClient.Outcome.JOIN_REFUSED : ChatAuthClient.Outcome.JOIN_UNAVAILABLE,
                    r.outcome);
            assertEquals("no finish", Collections.singletonList("POST /auth/start"), paths());
        }
    }

    @Test
    public void aProverThatThrowsUncheckedIsUnavailable() {
        ChatAuthClient.Result r = client().authenticate("Alice", (nonceHex, permit) -> {
            throw new IllegalStateException("boom");
        }, CURRENT);
        assertEquals(ChatAuthClient.Outcome.JOIN_UNAVAILABLE, r.outcome);
        ChatAuthClient.Result nul = client().authenticate("Alice", (nonceHex, permit) -> null, CURRENT);
        assertEquals(ChatAuthClient.Outcome.JOIN_UNAVAILABLE, nul.outcome);
    }

    @Test
    public void anInvalidNameMakesNoRequest() {
        for (String name : new String[]{null, "", "bad name", "abcdefghijklmnopq"}) {
            assertEquals(ChatAuthClient.Outcome.JOIN_REFUSED,
                    client().authenticate(name, fixtureProver, CURRENT).outcome);
        }
        assertTrue(requests.isEmpty());
        assertTrue(proved.isEmpty());
    }

    // ------------------------------------------------------------------ the failure reason (code review 1, I1)

    /** A Mojang stand-in for MojangKeyClient: the certificate and profile endpoints answer these statuses. */
    private HttpServer mojang(final int certStatus, final int profileStatus) throws IOException {
        HttpServer m = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        m.createContext("/", ex -> {
            read(ex.getRequestBody());
            boolean cert = ex.getRequestURI().getPath().equals("/player/certificates");
            int status = cert ? certStatus : profileStatus;
            String body = cert ? AUTH.get("certificateResponse").toString() : AUTH.get("profileResponse").toString();
            byte[] b = status == 200 ? body.getBytes(StandardCharsets.UTF_8) : "{\"error\":\"x\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, b.length);
            OutputStream out = ex.getResponseBody();
            out.write(b);
            out.close();
        });
        m.start();
        return m;
    }

    private static final String TOKEN = "secret-access-token";

    /** The one DiagLog line ChatRelay writes for a sign-in through MojangKeyClient at {@code certUrl}/{@code profileUrl}. */
    private String signInLine(String certUrl, String profileUrl, String uuid, String token) {
        MojangKeyClient keys = new MojangKeyClient(certUrl, profileUrl);
        long now = AUTH.get("now").getAsLong();
        ChatAuthClient.Prover prover = keys.prover(uuid, () -> token, new PlayerKeys.Cache(),
                MojangKeys.of(testKeys(), testKeys()), l -> { }, () -> now);
        String line = client().authenticate("Alice", prover, CURRENT).toString();
        for (String secret : new String[]{TOKEN, AUTH.get("uuid").getAsString(), "Alice",
                AUTH.getAsJsonObject("certificateResponse").getAsJsonObject("keyPair").get("publicKey").getAsString()
                        .substring(40, 80)}) {
            assertFalse(line + " shows no token, UUID, name or key", line.contains(secret));
        }
        return line;
    }

    private String signInLine(int certStatus, int profileStatus) throws IOException {
        HttpServer m = mojang(certStatus, profileStatus);
        try {
            String b = "http://127.0.0.1:" + m.getAddress().getPort();
            return signInLine(b + "/player/certificates", b + "/session/minecraft/profile/",
                    AUTH.get("uuid").getAsString(), TOKEN);
        } finally {
            m.stop(0);
        }
    }

    @Test
    public void aCertificateFailureKeepsWhichRequestAndItsStatusForTheLog() throws IOException {
        for (int status : new int[]{400, 415, 429, 500}) {
            assertEquals("ChatAuthClient.Result(JOIN_UNAVAILABLE, certificate HTTP " + status + ")",
                    signInLine(status, 200));
        }
        for (int status : new int[]{401, 403}) {
            assertEquals("ChatAuthClient.Result(JOIN_REFUSED, certificate HTTP " + status + ")",
                    signInLine(status, 200));
        }
    }

    @Test
    public void aProfileFailureSaysProfile() throws IOException {
        assertEquals("ChatAuthClient.Result(JOIN_UNAVAILABLE, profile HTTP 404)", signInLine(200, 404));
        assertEquals("ChatAuthClient.Result(JOIN_UNAVAILABLE, profile HTTP 500)", signInLine(200, 500));
    }

    @Test
    public void aBlankTokenOrABadSessionUuidSaysSoWithoutARequest() throws IOException {
        HttpServer m = mojang(200, 200);
        try {
            String b = "http://127.0.0.1:" + m.getAddress().getPort();
            for (String token : new String[]{null, "", "  "}) {
                assertEquals("ChatAuthClient.Result(JOIN_REFUSED, blank token)", signInLine(
                        b + "/player/certificates", b + "/session/minecraft/profile/", AUTH.get("uuid").getAsString(),
                        token));
            }
            assertEquals("ChatAuthClient.Result(JOIN_REFUSED, bad uuid)", signInLine(b + "/player/certificates",
                    b + "/session/minecraft/profile/", "not-a-uuid", TOKEN));
        } finally {
            m.stop(0);
        }
    }

    @Test
    public void aNetworkOrTlsFailureNamesTheExceptionClass() throws IOException {
        // TLS-style: an https URL whose server answers the ClientHello in plain HTTP fails the handshake.
        final java.net.ServerSocket plain = new java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"));
        Thread answer = new Thread(() -> {
            try (java.net.Socket sock = plain.accept()) {
                sock.getInputStream().read(new byte[512]);
                sock.getOutputStream().write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                sock.getOutputStream().flush();
            } catch (IOException ignored) {
                // the test reads the client's side
            }
        }, "test-plain-http");
        answer.start();
        String line;
        try {
            line = signInLine("https://127.0.0.1:" + plain.getLocalPort() + "/player/certificates",
                    base + "/session/minecraft/profile/", AUTH.get("uuid").getAsString(), TOKEN);
        } finally {
            plain.close();
        }
        assertTrue(line, line.matches("ChatAuthClient\\.Result\\(JOIN_UNAVAILABLE, certificate SSL[A-Za-z]*Exception\\)"));
        // A host that is down.
        HttpServer gone = mojang(200, 200);
        String b = "http://127.0.0.1:" + gone.getAddress().getPort();
        gone.stop(0);
        assertEquals("ChatAuthClient.Result(JOIN_UNAVAILABLE, certificate ConnectException)", signInLine(
                b + "/player/certificates", b + "/session/minecraft/profile/", AUTH.get("uuid").getAsString(), TOKEN));
    }

    @Test
    public void onlyAShortPlainReasonIsKept() {
        String[] kept = {"certificate HTTP 429", "no textures"};
        for (String reason : kept) {
            assertEquals("ChatAuthClient.Result(JOIN_UNAVAILABLE, " + reason + ")", client().authenticate("Alice",
                    failing(new ChatAuthClient.ProofException(false, reason)), CURRENT).toString());
        }
        char[] longReason = new char[65];
        Arrays.fill(longReason, 'a');
        for (String reason : new String[]{null, "", "two\nlines", "{\"json\":1}", new String(longReason)}) {
            ChatAuthClient.Result r = client().authenticate("Alice",
                    failing(new ChatAuthClient.ProofException(false, reason)), CURRENT);
            assertNull(String.valueOf(reason), r.reason);
            assertEquals("ChatAuthClient.Result(JOIN_UNAVAILABLE)", r.toString());
        }
        assertEquals("an unchecked failure names its class", "ChatAuthClient.Result(JOIN_UNAVAILABLE, proof "
                + "IllegalStateException)", client().authenticate("Alice", (nonceHex, permit) -> {
                    throw new IllegalStateException("boom Alice");
                }, CURRENT).toString());
    }

    // ------------------------------------------------------------------ statuses

    @Test
    public void everyFixtureFinishStatusHasItsOutcome() {
        Map<String, ChatAuthClient.Outcome> expected = new HashMap<String, ChatAuthClient.Outcome>();
        expected.put("200", ChatAuthClient.Outcome.OK);
        expected.put("400", ChatAuthClient.Outcome.REJECTED);
        expected.put("401", ChatAuthClient.Outcome.REJECTED);
        expected.put("403", ChatAuthClient.Outcome.BANNED);
        expected.put("503", ChatAuthClient.Outcome.UNAVAILABLE);
        JsonObject statuses = HTTP.getAsJsonObject("statuses").getAsJsonObject("authFinish");
        assertEquals(expected.keySet(), statuses.entrySet().stream().map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toSet()));
        for (Map.Entry<String, JsonElement> e : statuses.entrySet()) {
            ChatAuthClient.Outcome want = expected.get(e.getKey());
            int status = Integer.parseInt(e.getKey());
            finishStatus = status;
            finishBody = status == 200 ? HTTP.get("authFinishResponse").toString()
                    : status == 403 ? HTTP.get("authFinishBanned").toString()
                    : status == 401 ? HTTP.get("authFinishRefused").toString() : "{\"code\":\"bad\"}";
            ChatAuthClient.Result r = auth();
            assertEquals(e.getKey(), want, r.outcome);
            if (status != 200) {
                assertEquals(status, r.status);
                assertNull(r.ticket);
            }
        }
    }

    @Test
    public void theRelaysRefusalCodeIsKeptForTheLog() {
        finishStatus = 401;
        for (String code : new String[]{"nonce", "key-expired", "key", "sig", "profile"}) {
            finishBody = "{\"code\":\"" + code + "\"}";
            ChatAuthClient.Result r = auth();
            assertEquals(ChatAuthClient.Outcome.REJECTED, r.outcome);
            assertEquals(code, r.code);
            assertEquals("ChatAuthClient.Result(REJECTED, 401, " + code + ")", r.toString());
        }
        for (String body : new String[]{"", "not json", "{}", "{\"code\":5}", "{\"code\":\"Key\"}",
                "{\"code\":\"a very long code that is not one of ours\"}", "{\"code\":\"6b8a5e1c2d3f\"}"}) {
            finishBody = body;
            ChatAuthClient.Result r = auth();
            assertEquals(body, ChatAuthClient.Outcome.REJECTED, r.outcome);
            assertNull(body, r.code);
        }
    }

    @Test
    public void otherFinishStatusesAndRedirectsAreUnavailable() {
        for (int status : new int[]{500, 502, 404, 429, 302}) {
            finishStatus = status;
            finishBody = "{}";
            assertEquals(String.valueOf(status), ChatAuthClient.Outcome.UNAVAILABLE, auth().outcome);
        }
        for (Request r : requests) {
            assertFalse("redirects are not followed", r.path.equals("/elsewhere"));
        }
    }

    @Test
    public void aRefusedStartNeverProves() {
        for (int status : new int[]{503, 500, 429, 401}) {
            startStatus = status;
            startBody = "{\"code\":\"unavailable\"}";
            assertEquals(ChatAuthClient.Outcome.UNAVAILABLE, auth().outcome);
        }
        assertTrue(proved.isEmpty());
    }

    @Test
    public void aMalformedStartNeverProves() {
        for (String body : new String[]{"not json", "{}", "{\"nonce\":5}", "{\"nonce\":\"short.1.x\"}",
                "{\"nonce\":\"00112233445566778899AABBCCDDEEFF00112233.1.x\"}", "[]"}) {
            startBody = body;
            assertEquals(body, ChatAuthClient.Outcome.UNAVAILABLE, auth().outcome);
        }
        assertTrue(proved.isEmpty());
    }

    @Test
    public void aMalformedTicketReplyIsUnavailable() {
        String ok = "\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\",\"exp\":1";
        String[] bodies = {
                "not json",
                "{" + ok + ",\"ttl\":5}",
                "{\"ticket\":\"a.b\",\"uuid\":\"nope\",\"name\":\"Alice\",\"exp\":1,\"ttl\":5}",
                "{\"ticket\":\"a.b\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"bad name\",\"exp\":1,\"ttl\":5}",
                "{\"ticket\":\"a.b\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\",\"ttl\":5}",
                "{\"ticket\":\"a b\"," + ok + ",\"ttl\":5}",
                "{\"ticket\":\"\"," + ok + ",\"ttl\":5}",
                "{\"ticket\":\"a.b\"," + ok + "}",
                "{\"ticket\":\"a.b\"," + ok + ",\"ttl\":0}",
                "{\"ticket\":\"a.b\"," + ok + ",\"ttl\":-5}",
                "{\"ticket\":\"a.b\"," + ok + ",\"ttl\":\"5\"}",
        };
        for (String body : bodies) {
            finishBody = body;
            assertEquals(body, ChatAuthClient.Outcome.UNAVAILABLE, auth().outcome);
        }
    }

    @Test
    public void aDownRelayIsUnavailable() {
        server.stop(0);
        assertEquals(ChatAuthClient.Outcome.UNAVAILABLE, auth().outcome);
        assertTrue(proved.isEmpty());
    }

    // ------------------------------------------------------------------ the gate (Amendment 1)

    @Test(timeout = 20_000)
    public void whilePlaybackIsMutedNothingIsRequested() {
        PlaybackGate.global().enter();
        assertEquals(ChatAuthClient.Outcome.MUTED, auth().outcome);
        assertTrue(requests.isEmpty());
        assertTrue(proved.isEmpty());
        PlaybackGate.global().exit();
        assertEquals(ChatAuthClient.Outcome.OK, auth().outcome);
    }

    @Test(timeout = 20_000)
    public void playbackStartingDuringTheProofAbortsItsPermitAndStopsTheFinish() {
        final List<Boolean> abortedInProof = new CopyOnWriteArrayList<Boolean>();
        ChatAuthClient.Result r = client().authenticate("Alice", (nonceHex, permit) -> {
            Thread entry = new Thread(() -> PlaybackGate.global().enter(), "test-playback-entry");
            entry.start(); // drains for DRAIN_MS, then aborts the permit the prover holds
            try {
                entry.join();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            abortedInProof.add(permit.aborted());
            permit.check(); // what MojangKeyClient does before each request
            throw new AssertionError("not reached");
        }, CURRENT);
        assertEquals(ChatAuthClient.Outcome.MUTED, r.outcome);
        assertEquals("the prover's permit is the one entry aborts", Collections.singletonList(true), abortedInProof);
        assertEquals("no finish", Collections.singletonList("POST /auth/start"), paths());
    }

    @Test(timeout = 20_000)
    public void playbackStartingAfterTheProofStopsTheFinish() {
        ChatAuthClient.Result r = client().authenticate("Alice", (nonceHex, permit) -> {
            ChatAuthClient.Proof p = fixtureProver.proof(nonceHex, permit);
            Thread entry = new Thread(() -> PlaybackGate.global().enter(), "test-playback-entry");
            entry.start();
            try {
                entry.join();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            return p;
        }, CURRENT);
        assertEquals(ChatAuthClient.Outcome.MUTED, r.outcome);
        assertEquals("no finish", Collections.singletonList("POST /auth/start"), paths());
    }
}

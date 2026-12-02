package com.bedwarsqol.stats;

import com.bedwarsqol.feature.chat.ChatFixture;
import com.bedwarsqol.feature.chat.MojangKeys;
import com.bedwarsqol.feature.chat.PlayerKeys;
import com.bedwarsqol.rewind.watch.PlaybackGate;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@link MojangKeyClient} (TASK 2026-12-02 S2, S4; PLAN rev 2 Amendments 1, 2, 6, 7): the production URLs are fixed
 * constants, the certificate request is a POST with {@code Authorization: Bearer <token>} and nothing else carries
 * the token, redirects are refused, bodies are capped, every connection is attached to and checked against the
 * permit it is handed, statuses map to refused (401/403 only) or unavailable, and the prover reuses a cached
 * certificate.
 */
public class MojangKeyClientTest {

    private static final JsonObject AUTH = ChatFixture.object("auth");
    private static final String UUID = AUTH.get("uuid").getAsString();

    private static final class Request {
        final String method;
        final String uri;
        final String body;
        final String authorization;
        final String cookie;

        Request(HttpExchange ex, String body) {
            this.method = ex.getRequestMethod();
            this.uri = ex.getRequestURI().toString();
            this.body = body;
            this.authorization = ex.getRequestHeaders().getFirst("Authorization");
            this.cookie = ex.getRequestHeaders().getFirst("Cookie");
        }
    }

    private HttpServer server;
    private String base;
    private final List<Request> requests = new CopyOnWriteArrayList<Request>();
    private volatile int certStatus;
    private volatile String certBody;
    private volatile int profileStatus;
    private volatile String profileBody;
    private PlaybackGate.Permit permit;

    @Before
    public void start() throws IOException {
        certStatus = 200;
        certBody = AUTH.get("certificateResponse").toString();
        profileStatus = 200;
        profileBody = AUTH.get("profileResponse").toString();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            requests.add(new Request(ex, read(ex.getRequestBody())));
            String path = ex.getRequestURI().getPath();
            int status;
            String body;
            if (path.equals("/player/certificates")) {
                status = certStatus;
                body = certBody;
            } else if (path.startsWith("/session/minecraft/profile/")) {
                status = profileStatus;
                body = profileBody;
            } else {
                status = 404;
                body = "{}";
            }
            if (status == 302) {
                ex.getResponseHeaders().add("Location", base + "/elsewhere");
            }
            byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
            OutputStream out = ex.getResponseBody();
            out.write(b);
            out.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        permit = PlaybackGate.global().admit();
    }

    @After
    public void stop() {
        permit.end();
        server.stop(0);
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

    private MojangKeyClient client() {
        return new MojangKeyClient(base + "/player/certificates", base + "/session/minecraft/profile/");
    }

    // ------------------------------------------------------------------ fixed hosts (Amendment 2)

    @Test
    public void thePublicConstructorTargetsExactlyMojangsHosts() throws Exception {
        MojangKeyClient real = new MojangKeyClient();
        assertEquals("https://api.minecraftservices.com/player/certificates", real.certificatesUrl());
        assertEquals("https://sessionserver.mojang.com/session/minecraft/profile/", real.profileUrl());
        for (String name : new String[]{"CERTIFICATES_URL", "PROFILE_URL"}) {
            Field f = MojangKeyClient.class.getDeclaredField(name);
            assertTrue(name + " is static final", Modifier.isStatic(f.getModifiers()) && Modifier.isFinal(f.getModifiers()));
        }
        List<Constructor<?>> open = new ArrayList<Constructor<?>>();
        for (Constructor<?> c : MojangKeyClient.class.getDeclaredConstructors()) {
            if (!Modifier.isPrivate(c.getModifiers()) && c.getParameterTypes().length > 0) {
                assertFalse("the URL seam is not public", Modifier.isPublic(c.getModifiers())
                        || Modifier.isProtected(c.getModifiers()));
            }
            if (Modifier.isPublic(c.getModifiers())) {
                open.add(c);
            }
        }
        assertEquals("one public constructor, with no URL", 1, open.size());
        assertEquals(0, open.get(0).getParameterTypes().length);
        for (Field f : MojangKeyClient.class.getDeclaredFields()) {
            if (f.getType() == String.class) {
                assertTrue(f.getName() + " is final", Modifier.isFinal(f.getModifiers()));
            }
        }
    }

    // ------------------------------------------------------------------ the certificate request

    @Test
    public void theCertificateRequestIsAPostWithTheBearerTokenOnly() throws Exception {
        String json = client().certificate("access-token-123", permit);
        assertEquals(certBody, json);
        assertEquals(1, requests.size());
        Request r = requests.get(0);
        assertEquals("POST", r.method);
        assertEquals("/player/certificates", r.uri);
        assertEquals("Bearer access-token-123", r.authorization);
        assertEquals("an empty body", "", r.body);
        assertNull(r.cookie);
    }

    @Test
    public void theProfileRequestIsAGetForTheUuidWithoutTheToken() throws Exception {
        String json = client().profile(UUID, permit);
        assertEquals(profileBody, json);
        Request r = requests.get(0);
        assertEquals("GET", r.method);
        assertEquals("/session/minecraft/profile/" + UUID + "?unsigned=false", r.uri);
        assertNull("the token goes only to the certificate request", r.authorization);
        assertNull(r.cookie);
    }

    @Test
    public void certificate401And403AreRefusedEverythingElseIsUnavailable() {
        for (int status : new int[]{401, 403}) {
            certStatus = status;
            assertEquals(String.valueOf(status), Boolean.TRUE, certificateRefused());
        }
        for (int status : new int[]{429, 400, 404, 500, 502, 503, 204, 302}) {
            certStatus = status;
            assertEquals(String.valueOf(status), Boolean.FALSE, certificateRefused());
        }
        for (Request r : requests) {
            assertFalse("redirects are not followed", r.uri.startsWith("/elsewhere"));
        }
    }

    /** TRUE refused, FALSE unavailable, null when it succeeded. */
    private Boolean certificateRefused() {
        try {
            client().certificate("tok", permit);
            return null;
        } catch (ChatAuthClient.ProofException e) {
            return e.refused;
        } catch (PlaybackGate.PlaybackMutedException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void everyProfileFailureIsUnavailable() {
        for (int status : new int[]{204, 404, 429, 400, 500, 302, 401, 403}) {
            profileStatus = status;
            try {
                client().profile(UUID, permit);
                fail(String.valueOf(status));
            } catch (ChatAuthClient.ProofException e) {
                assertFalse(String.valueOf(status), e.refused);
            } catch (PlaybackGate.PlaybackMutedException e) {
                throw new AssertionError(e);
            }
        }
        for (Request r : requests) {
            assertFalse("redirects are not followed", r.uri.startsWith("/elsewhere"));
        }
    }

    @Test
    public void aBodyOverEightKilobytesIsUnavailable() {
        char[] pad = new char[9000];
        Arrays.fill(pad, 'x');
        certBody = "{\"pad\":\"" + new String(pad) + "\"}";
        assertEquals(Boolean.FALSE, certificateRefused());
        profileBody = certBody;
        try {
            client().profile(UUID, permit);
            fail();
        } catch (Exception e) {
            assertTrue(e instanceof ChatAuthClient.ProofException);
        }
    }

    @Test
    public void aMissingTokenOrUuidMakesNoRequest() throws Exception {
        for (String token : new String[]{null, "", "  "}) {
            try {
                client().certificate(token, permit);
                fail();
            } catch (ChatAuthClient.ProofException e) {
                assertTrue("no token: this account cannot get chat keys", e.refused);
            }
        }
        for (String uuid : new String[]{null, "", "nope", "6b8a5e1c-2d3f-4a5b-9c8d-7e6f5a4b3c2d", UUID + "/x"}) {
            try {
                client().profile(uuid, permit);
                fail(uuid);
            } catch (ChatAuthClient.ProofException e) {
                assertFalse(e.refused);
            }
        }
        assertTrue(requests.isEmpty());
    }

    @Test
    public void aDownHostIsUnavailable() {
        server.stop(0);
        assertEquals(Boolean.FALSE, certificateRefused());
    }

    // ------------------------------------------------------------------ the permit (Amendment 1)

    @Test(timeout = 20_000)
    public void anAbortedPermitMakesNoRequest() throws Exception {
        PlaybackGate gate = new PlaybackGate(50);
        PlaybackGate.Permit p = gate.admit();
        Thread entry = new Thread(gate::enter, "test-entry");
        entry.start();
        entry.join();
        assertTrue(p.aborted());
        try {
            client().certificate("tok", p);
            fail();
        } catch (PlaybackGate.PlaybackMutedException expected) {
            // muted, not a proof failure
        }
        try {
            client().profile(UUID, p);
            fail();
        } catch (PlaybackGate.PlaybackMutedException expected) {
            // muted
        }
        assertTrue(requests.isEmpty());
        p.end();
        gate.exit();
    }

    // ------------------------------------------------------------------ the prover and its cache (Amendment 6)

    @Test
    public void theProverFetchesACertificateOnceAndTheProfileEveryTime() throws Exception {
        PlayerKeys.Cache cache = new PlayerKeys.Cache();
        final AtomicInteger tokenReads = new AtomicInteger();
        Supplier<String> token = () -> {
            tokenReads.incrementAndGet();
            return "tok";
        };
        List<String> logs = new CopyOnWriteArrayList<String>();
        MojangKeys keys = MojangKeys.of(testKeys(), testKeys());
        long now = AUTH.get("now").getAsLong();
        ChatAuthClient.Prover prover = client().prover(UUID, token, cache, keys, logs::add, () -> now);
        ChatAuthClient.Proof first = prover.proof(AUTH.get("nonceHex").getAsString(), permit);
        assertEquals(AUTH.get("sig").getAsString(), first.sig);
        assertEquals(AUTH.get("finishBody").getAsString(), ChatAuthClient.finishBody(AUTH.get("nonce").getAsString(),
                first));
        prover.proof("ffffffffffffffffffffffffffffffffffffffff", permit);
        List<String> uris = new ArrayList<String>();
        for (Request r : requests) {
            uris.add(r.method + " " + r.uri);
        }
        String profile = "GET /session/minecraft/profile/" + UUID + "?unsigned=false";
        assertEquals(Arrays.asList("POST /player/certificates", profile, profile), uris);
        assertEquals("the token is read only for the one certificate request", 1, tokenReads.get());
        assertTrue(logs.toString(), logs.contains("chat: key cached"));
        assertTrue(logs.contains("chat: key check ok"));
    }

    @Test
    public void theProverMapsRefusalsAndKeepsNothingFromAFailedFetch() throws Exception {
        PlayerKeys.Cache cache = new PlayerKeys.Cache();
        MojangKeys keys = MojangKeys.of(testKeys(), testKeys());
        long now = AUTH.get("now").getAsLong();
        ChatAuthClient.Prover prover = client().prover(UUID, () -> "tok", cache, keys, l -> { }, () -> now);
        certStatus = 403;
        assertProofFails(prover, true);
        certStatus = 429;
        assertProofFails(prover, false);
        certStatus = 200;
        certBody = "{\"keyPair\":{}}";
        assertProofFails(prover, false);
        assertNull("a malformed certificate is not cached", cache.get(UUID, now));
        certBody = AUTH.get("certificateResponse").toString();
        profileStatus = 404;
        assertProofFails(prover, false);
        assertNotNull("the certificate was good, so it is cached", cache.get(UUID, now));
        ChatAuthClient.Prover noAccount = client().prover(null, () -> "tok", cache, keys, l -> { }, () -> now);
        assertProofFails(noAccount, true);
    }

    private void assertProofFails(ChatAuthClient.Prover prover, boolean refused) throws Exception {
        try {
            prover.proof(AUTH.get("nonceHex").getAsString(), permit);
            fail("expected a proof failure");
        } catch (ChatAuthClient.ProofException e) {
            assertEquals(refused, e.refused);
        }
    }

    private static List<String> testKeys() {
        List<String> out = new ArrayList<String>();
        for (JsonElement e : AUTH.getAsJsonArray("mojangTestPublicKeys")) {
            out.add(e.getAsString());
        }
        return out;
    }
}

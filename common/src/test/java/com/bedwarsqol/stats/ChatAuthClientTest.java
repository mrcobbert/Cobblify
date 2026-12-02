package com.bedwarsqol.stats;

import com.bedwarsqol.feature.chat.ChatFixture;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * {@link ChatAuthClient} against a local relay stand-in (TASK C5; PLAN Amendments 1, 6, 19, 23, 26): the request
 * shapes match the Worker's fixture, the joiner gets exactly the salted serverId (the shared vector), the epoch is
 * re-checked before and after the join, one gate permit covers the whole flow, and every status has its outcome.
 */
public class ChatAuthClientTest {

    private static final JsonObject HTTP = ChatFixture.object("http");
    private static final JsonObject VECTOR = ChatFixture.object("serverId");

    /** A salt source that yields the fixture's salt bytes. */
    private static final class FixtureSalt extends Random {
        @Override
        public void nextBytes(byte[] bytes) {
            String hex = VECTOR.get("salt").getAsString();
            for (int i = 0; i < bytes.length; i++) {
                bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
            }
        }
    }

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
    private final List<String> joined = new CopyOnWriteArrayList<String>();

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

    private final ChatAuthClient.Joiner recordingJoiner = new ChatAuthClient.Joiner() {
        @Override
        public void join(String serverId) {
            joined.add(serverId);
        }
    };

    private static final BooleanSupplier CURRENT = new BooleanSupplier() {
        @Override
        public boolean getAsBoolean() {
            return true;
        }
    };

    private ChatAuthClient client() {
        return new ChatAuthClient(base, new FixtureSalt());
    }

    private ChatAuthClient.Result auth() {
        return client().authenticate("Alice", recordingJoiner, CURRENT);
    }

    private List<String> paths() {
        List<String> out = new java.util.ArrayList<String>();
        for (Request r : requests) {
            out.add(r.method + " " + r.path);
        }
        return out;
    }

    // ------------------------------------------------------------------ the flow

    @Test
    public void theSaltedServerIdMatchesTheSharedVector() {
        assertEquals(VECTOR.get("prefix").getAsString(), ChatAuthClient.SERVER_ID_PREFIX);
        assertEquals(VECTOR.get("serverId").getAsString(),
                ChatAuthClient.serverId(VECTOR.get("nonceHex").getAsString(), VECTOR.get("salt").getAsString()));
    }

    @Test
    public void startJoinFinishWithTheFixturesShapes() {
        ChatAuthClient.Result r = auth();
        assertEquals(ChatAuthClient.Outcome.OK, r.outcome);
        assertEquals(java.util.Arrays.asList("POST /auth/start", "POST /auth/finish"), paths());
        assertEquals("the joiner gets the salted serverId, not the nonce",
                java.util.Collections.singletonList(VECTOR.get("serverId").getAsString()), joined);
        Request finish = requests.get(1);
        assertEquals(HTTP.get("authFinishRequest"), ChatFixture.json(finish.body));
        assertTrue(finish.headers.get("Content-Type").startsWith("application/json"));
        for (Request req : requests) {
            assertNull("no credentials of any kind", req.headers.get("Authorization"));
            assertNull(req.headers.get("Cookie"));
        }
        JsonObject response = HTTP.getAsJsonObject("authFinishResponse");
        assertEquals(response.get("ticket").getAsString(), r.ticket);
        assertEquals(response.get("uuid").getAsString(), r.uuid);
        assertEquals(response.get("name").getAsString(), r.name);
        assertEquals(response.get("exp").getAsLong(), r.exp);
    }

    @Test
    public void theResultNeverPrintsTheTicket() {
        ChatAuthClient.Result r = auth();
        assertFalse(r.toString(), r.toString().contains(r.ticket));
        assertFalse(r.toString().contains("eyJ"));
    }

    @Test
    public void everyAttemptMakesAFreshSalt() {
        ChatAuthClient real = new ChatAuthClient(base);
        assertEquals(ChatAuthClient.Outcome.OK, real.authenticate("Alice", recordingJoiner, CURRENT).outcome);
        assertEquals(ChatAuthClient.Outcome.OK, real.authenticate("Alice", recordingJoiner, CURRENT).outcome);
        String a = ChatFixture.json(requests.get(1).body).getAsJsonObject().get("salt").getAsString();
        String b = ChatFixture.json(requests.get(3).body).getAsJsonObject().get("salt").getAsString();
        assertTrue(a, a.matches("[0-9a-f]{32}"));
        assertNotEquals(a, b);
        assertNotEquals(joined.get(0), joined.get(1));
    }

    @Test
    public void aTrailingSlashOnTheBaseIsFine() {
        assertEquals(ChatAuthClient.Outcome.OK,
                new ChatAuthClient(base + "/", new FixtureSalt()).authenticate("Alice", recordingJoiner, CURRENT)
                        .outcome);
        assertEquals("POST /auth/start", paths().get(0));
    }

    // ------------------------------------------------------------------ the epoch (Amendments 6, 26)

    @Test
    public void aChangedEpochBeforeTheJoinDropsTheAttempt() {
        ChatAuthClient.Result r = client().authenticate("Alice", recordingJoiner, new BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return false;
            }
        });
        assertEquals(ChatAuthClient.Outcome.DISCARDED, r.outcome);
        assertTrue("never joined", joined.isEmpty());
        assertEquals(java.util.Collections.singletonList("POST /auth/start"), paths());
    }

    @Test
    public void aChangedEpochAfterTheJoinDiscardsTheResult() {
        final AtomicInteger checks = new AtomicInteger();
        ChatAuthClient.Result r = client().authenticate("Alice", recordingJoiner, new BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return checks.incrementAndGet() == 1; // current before the join, changed after
            }
        });
        assertEquals(ChatAuthClient.Outcome.DISCARDED, r.outcome);
        assertEquals(1, joined.size());
        assertEquals(2, checks.get());
        assertEquals("no finish", java.util.Collections.singletonList("POST /auth/start"), paths());
    }

    // ------------------------------------------------------------------ the joiner (Amendment 11)

    @Test
    public void joinerFailuresMapToTheirOutcomes() {
        for (final boolean unavailable : new boolean[]{true, false}) {
            requests.clear();
            ChatAuthClient.Result r = client().authenticate("Alice", new ChatAuthClient.Joiner() {
                @Override
                public void join(String serverId) throws ChatAuthClient.JoinException {
                    throw new ChatAuthClient.JoinException(unavailable, "authlib said no");
                }
            }, CURRENT);
            assertEquals(unavailable ? ChatAuthClient.Outcome.JOIN_UNAVAILABLE : ChatAuthClient.Outcome.JOIN_REFUSED,
                    r.outcome);
            assertEquals("no finish", java.util.Collections.singletonList("POST /auth/start"), paths());
        }
    }

    @Test
    public void aJoinerThatThrowsUncheckedIsUnavailable() {
        ChatAuthClient.Result r = client().authenticate("Alice", new ChatAuthClient.Joiner() {
            @Override
            public void join(String serverId) {
                throw new IllegalStateException("boom");
            }
        }, CURRENT);
        assertEquals(ChatAuthClient.Outcome.JOIN_UNAVAILABLE, r.outcome);
    }

    @Test
    public void anInvalidNameMakesNoRequest() {
        for (String name : new String[]{null, "", "bad name", "abcdefghijklmnopq"}) {
            assertEquals(ChatAuthClient.Outcome.JOIN_REFUSED,
                    client().authenticate(name, recordingJoiner, CURRENT).outcome);
        }
        assertTrue(requests.isEmpty());
        assertTrue(joined.isEmpty());
    }

    // ------------------------------------------------------------------ statuses (Amendment 19)

    @Test
    public void everyFixtureFinishStatusHasItsOutcome() {
        Map<String, ChatAuthClient.Outcome> expected = new HashMap<String, ChatAuthClient.Outcome>();
        expected.put("200", ChatAuthClient.Outcome.OK);
        expected.put("400", ChatAuthClient.Outcome.REJECTED);
        expected.put("401", ChatAuthClient.Outcome.REJECTED);
        expected.put("403", ChatAuthClient.Outcome.BANNED);
        expected.put("502", ChatAuthClient.Outcome.UNAVAILABLE);
        expected.put("503", ChatAuthClient.Outcome.UNAVAILABLE);
        JsonObject statuses = HTTP.getAsJsonObject("statuses").getAsJsonObject("authFinish");
        for (Map.Entry<String, JsonElement> e : statuses.entrySet()) {
            ChatAuthClient.Outcome want = expected.get(e.getKey());
            assertTrue("an outcome for " + e.getKey(), want != null);
            int status = Integer.parseInt(e.getKey());
            finishStatus = status;
            finishBody = status == 200 ? HTTP.get("authFinishResponse").toString()
                    : status == 403 ? HTTP.get("authFinishBanned").toString() : "{\"code\":\"x\"}";
            ChatAuthClient.Result r = auth();
            assertEquals(e.getKey(), want, r.outcome);
            if (status != 200) {
                assertEquals(status, r.status);
                assertNull(r.ticket);
            }
        }
    }

    @Test
    public void otherFinishStatusesAndRedirectsAreUnavailable() {
        for (int status : new int[]{500, 404, 429, 302}) {
            finishStatus = status;
            finishBody = "{}";
            assertEquals(String.valueOf(status), ChatAuthClient.Outcome.UNAVAILABLE, auth().outcome);
        }
        for (Request r : requests) {
            assertFalse("redirects are not followed", r.path.equals("/elsewhere"));
        }
    }

    @Test
    public void aRefusedStartNeverJoins() {
        for (int status : new int[]{503, 500, 429, 401}) {
            startStatus = status;
            startBody = "{\"code\":\"unavailable\"}";
            assertEquals(ChatAuthClient.Outcome.UNAVAILABLE, auth().outcome);
        }
        assertTrue(joined.isEmpty());
        for (Request r : requests) {
            assertEquals("/auth/start", r.path);
        }
    }

    @Test
    public void aMalformedStartNeverJoins() {
        for (String body : new String[]{"not json", "{}", "{\"nonce\":5}", "{\"nonce\":\"short.1.x\"}",
                "{\"nonce\":\"00112233445566778899AABBCCDDEEFF00112233.1.x\"}", "[]"}) {
            startBody = body;
            assertEquals(body, ChatAuthClient.Outcome.UNAVAILABLE, auth().outcome);
        }
        assertTrue(joined.isEmpty());
    }

    @Test
    public void aMalformedTicketReplyIsUnavailable() {
        String[] bodies = {
                "not json",
                "{\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\",\"exp\":1}",
                "{\"ticket\":\"a.b\",\"uuid\":\"nope\",\"name\":\"Alice\",\"exp\":1}",
                "{\"ticket\":\"a.b\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"bad name\",\"exp\":1}",
                "{\"ticket\":\"a.b\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\"}",
                "{\"ticket\":\"a b\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\",\"exp\":1}",
                "{\"ticket\":\"\",\"uuid\":\"6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d\",\"name\":\"Alice\",\"exp\":1}",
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
        assertTrue(joined.isEmpty());
    }

    // ------------------------------------------------------------------ the gate (Amendment 23)

    @Test(timeout = 20_000)
    public void whilePlaybackIsMutedNothingIsRequested() {
        PlaybackGate.global().enter();
        assertEquals(ChatAuthClient.Outcome.MUTED, auth().outcome);
        assertTrue(requests.isEmpty());
        assertTrue(joined.isEmpty());
        PlaybackGate.global().exit();
        assertEquals(ChatAuthClient.Outcome.OK, auth().outcome);
    }

    @Test(timeout = 20_000)
    public void playbackStartingDuringTheJoinStopsTheFinish() {
        ChatAuthClient.Result r = client().authenticate("Alice", new ChatAuthClient.Joiner() {
            @Override
            public void join(String serverId) {
                Thread entry = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        PlaybackGate.global().enter(); // drains for DRAIN_MS, then aborts our permit
                    }
                }, "test-playback-entry");
                entry.start();
                try {
                    entry.join();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
        }, CURRENT);
        assertEquals(ChatAuthClient.Outcome.MUTED, r.outcome);
        assertEquals("no finish", java.util.Collections.singletonList("POST /auth/start"), paths());
    }
}

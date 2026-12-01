package com.bedwarsqol.stats;

import com.bedwarsqol.rewind.watch.PlaybackGate;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@link MojangNameResolver#nameOf} against a local server through its session base-URL seam: the request carries
 * only the undashed UUID, 200 gives the profile's {@code name}, 204/404 give null, anything else is an
 * {@link IOException}, and nothing is cached here (the cache lives in {@code PartyNames}).
 */
public class MojangNameResolverTest {

    private static final UUID ID = UUID.fromString("0123abcd-4567-89ef-0123-456789abcdef");
    private static final String UNDASHED = "0123abcd456789ef0123456789abcdef";

    private HttpServer server;
    private String oldBase;
    private final List<String> paths = new CopyOnWriteArrayList<String>();
    private final List<String> queries = new CopyOnWriteArrayList<String>();
    private volatile int status;
    private volatile String body;

    @Before
    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange ex) throws IOException {
                paths.add(ex.getRequestURI().getPath());
                queries.add(String.valueOf(ex.getRequestURI().getQuery()));
                byte[] b = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
                OutputStream out = ex.getResponseBody();
                out.write(b);
                out.close();
            }
        });
        server.start();
        oldBase = MojangNameResolver.sessionBase;
        MojangNameResolver.sessionBase = "http://127.0.0.1:" + server.getAddress().getPort()
                + "/session/minecraft/profile/";
    }

    @After
    public void stop() {
        MojangNameResolver.sessionBase = oldBase;
        server.stop(0);
    }

    private void reply(int code, String json) {
        status = code;
        body = json;
    }

    @Test
    public void productionBaseIsTheSessionServer() {
        assertEquals("https://sessionserver.mojang.com/session/minecraft/profile/", oldBase);
    }

    @Test
    public void okGivesTheProfileNameAndSendsOnlyTheUndashedUuid() throws IOException {
        reply(200, "{\"id\":\"" + UNDASHED + "\",\"name\":\"Partymate_1\",\"properties\":[]}");
        assertEquals("Partymate_1", MojangNameResolver.nameOf(ID));
        assertEquals(1, paths.size());
        assertEquals("/session/minecraft/profile/" + UNDASHED, paths.get(0));
        assertEquals("no query string", "null", queries.get(0));
    }

    @Test
    public void noContentAndNotFoundGiveNull() throws IOException {
        reply(204, null);
        assertNull(MojangNameResolver.nameOf(ID));
        reply(404, "{}");
        assertNull(MojangNameResolver.nameOf(ID));
        assertEquals(2, paths.size());
    }

    @Test
    public void anOkProfileWithoutANameGivesNull() throws IOException {
        reply(200, "{\"id\":\"" + UNDASHED + "\"}");
        assertNull(MojangNameResolver.nameOf(ID));
    }

    @Test
    public void otherStatusesAreIoExceptionsNotMutedRefusals() {
        for (int code : new int[]{429, 500, 503, 301}) {
            reply(code, "{}");
            try {
                MojangNameResolver.nameOf(ID);
                fail(code + " must throw");
            } catch (PlaybackGate.PlaybackMutedException m) {
                fail(code + " is not a muted refusal");
            } catch (IOException expected) {
                // fine
            }
        }
    }

    @Test
    public void anUnreadableOkBodyIsAnIoException() {
        reply(200, "not json");
        try {
            MojangNameResolver.nameOf(ID);
            fail("must throw");
        } catch (IOException expected) {
            // fine
        }
    }

    @Test
    public void nothingIsCachedHere() throws IOException {
        reply(200, "{\"id\":\"" + UNDASHED + "\",\"name\":\"Partymate_1\"}");
        MojangNameResolver.nameOf(ID);
        MojangNameResolver.nameOf(ID);
        assertEquals("each call is one request", 2, paths.size());
    }

    @Test
    public void aNullUuidMakesNoRequest() throws IOException {
        assertNull(MojangNameResolver.nameOf(null));
        assertTrue(paths.isEmpty());
    }
}

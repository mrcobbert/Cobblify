package com.bedwarsqol.feature;

import com.bedwarsqol.feature.chat.ChatProtocol;
import com.bedwarsqol.feature.chat.MojangKeys;
import com.bedwarsqol.feature.chat.PlayerKeys;
import com.bedwarsqol.stats.ChatAuthClient;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * The Java client against a live local relay (TASK C4; PLAN 2026-12-01 Phase 3, Amendments 18 and 25). Runs only
 * with {@code CHAT_SMOKE_URL} set to the {@code ws://127.0.0.1:<port>} that
 * {@code cd server/chat-worker && npm run smoke -- --keep} prints; the tickets come from the
 * {@code .wrangler/smoke-relay.json} it writes (or {@code CHAT_SMOKE_INFO} naming that file). Run it with
 * {@code --rerun} so Gradle never reports a cached result.
 *
 * <p>It signs a third player in through {@link ChatAuthClient} with a prover built from {@link PlayerKeys} and the
 * test certificate and signed profile the smoke wrote for {@code SmokeJava} (signed by the smoke's test "Mojang" key,
 * which the local relay trusts through {@code MOJANG_TEST_KEYS}; PLAN 2026-12-02 rev 2, Amendment 2), connects two
 * {@link ChatSocket}s that list each other, exchanges a party message both ways, checks that a protocol ping gets a
 * pong, then opens a second socket on the first ticket and checks that close 4009 reaches the first one. That is at
 * most two upgrades per UUID per run, well under the relay's six a minute. The textures in the info file are fresh
 * for 1 h, so restart the smoke relay after that.
 */
public class ChatSocketSmokeTest {

    private static final long WAIT_MS = 10_000;

    private static String wsUrl;
    private static String httpUrl;
    private static JsonObject alice;
    private static JsonObject bob;
    private static JsonObject players;
    private static MojangKeys testKeys;

    @BeforeClass
    public static void relay() throws Exception {
        String url = System.getenv("CHAT_SMOKE_URL");
        Assume.assumeTrue("CHAT_SMOKE_URL is not set", url != null && !url.trim().isEmpty());
        url = url.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        wsUrl = url + "/ws";
        httpUrl = url.replaceFirst("^ws", "http");
        File info = infoFile();
        assertNotNull("smoke-relay.json not found (set CHAT_SMOKE_INFO)", info);
        JsonObject o = new JsonParser().parse(new String(Files.readAllBytes(info.toPath()), StandardCharsets.UTF_8))
                .getAsJsonObject();
        alice = o.getAsJsonObject("tickets").getAsJsonObject("SmokeAlice");
        bob = o.getAsJsonObject("tickets").getAsJsonObject("SmokeBob");
        players = o.getAsJsonObject("players");
        List<String> keys = new ArrayList<String>();
        for (com.google.gson.JsonElement e : o.getAsJsonArray("mojangTestPublicKeys")) {
            keys.add(e.getAsString());
        }
        testKeys = MojangKeys.of(keys, keys);
        assertTrue("the info file is for this relay", o.get("chatSmokeUrl").getAsString().equals(url));
    }

    private static File infoFile() {
        String named = System.getenv("CHAT_SMOKE_INFO");
        if (named != null && !named.trim().isEmpty()) {
            File f = new File(named.trim());
            return f.isFile() ? f : null;
        }
        for (File d = new File(System.getProperty("user.dir")).getAbsoluteFile(); d != null; d = d.getParentFile()) {
            File f = new File(d, "server/chat-worker/.wrangler/smoke-relay.json");
            if (f.isFile()) {
                return f;
            }
        }
        return null;
    }

    /** Every text frame a socket got, parsed. */
    static final class Inbox implements ChatSocket.Listener {
        final BlockingQueue<ChatProtocol.Frame> frames = new LinkedBlockingQueue<ChatProtocol.Frame>();
        final List<String> raw = Collections.synchronizedList(new ArrayList<String>());

        @Override
        public void onText(ChatSocket socket, String text) {
            raw.add(text);
            ChatProtocol.Frame f = ChatProtocol.parse(text);
            if (f != null) {
                frames.add(f);
            }
        }

        @SuppressWarnings("unchecked")
        <T extends ChatProtocol.Frame> T next(Class<T> type) throws InterruptedException {
            long end = System.currentTimeMillis() + WAIT_MS;
            while (System.currentTimeMillis() < end) {
                ChatProtocol.Frame f = frames.poll(100, TimeUnit.MILLISECONDS);
                if (type.isInstance(f)) {
                    return (T) f;
                }
            }
            throw new AssertionError("no " + type.getSimpleName() + " frame; got " + raw);
        }
    }

    /**
     * The smoke player's sign-in: PlayerKeys parses its test certificate and builds the proof from its signed profile,
     * exactly as the production prover does after fetching them; the self-check lines go to {@code log}.
     */
    private static ChatAuthClient.Prover prover(String name, List<String> log) {
        JsonObject p = players.getAsJsonObject(name);
        return (nonceHex, permit) -> PlayerKeys.proof(PlayerKeys.parse(p.get("certificate").toString(), log::add),
                p.get("uuid").getAsString(), nonceHex, p.get("profile").toString(), testKeys, log::add);
    }

    private static ChatSocket connect(String ticket, int gen, Inbox inbox) throws InterruptedException {
        ChatSocket s = ChatSocket.open(wsUrl, ticket, gen, () -> false, inbox);
        ChatSocketTest.awaitTrue("handshake with the relay (refused " + s.refusedStatus() + ")",
                () -> s.opened() || s.ended());
        assertTrue("opened, not refused (" + s.refusedStatus() + ", " + s.closeCode() + ")", s.opened());
        return s;
    }

    @Test
    public void javaSocketsAuthenticateExchangeAPartyMessageGetAPongAndSeeClose4009() throws Exception {
        // 1. Sign-in through ChatAuthClient (start, the PlayerKeys proof, finish) with the smoke's test certificate.
        final List<String> log = new ArrayList<String>();
        ChatAuthClient.Result r = new ChatAuthClient(httpUrl).authenticate("SmokeJava", prover("SmokeJava", log),
                () -> true);
        assertEquals(r.toString(), ChatAuthClient.Outcome.OK, r.outcome);
        assertEquals("SmokeJava", r.name);
        assertEquals(players.getAsJsonObject("SmokeJava").get("uuid").getAsString(), r.uuid);
        assertTrue("the relay reports the ticket's ttl: " + r.ttl, r.ttl > 11 * 3600_000L && r.ttl <= 12 * 3600_000L);
        assertTrue("every self-check stage passed: " + log, log.contains("chat: key check ok"));
        Inbox j = new Inbox();
        ChatSocket js = connect(r.ticket, 1, j);
        ChatProtocol.Welcome jw = j.next(ChatProtocol.Welcome.class);
        assertEquals("SmokeJava", jw.name);
        assertEquals(r.uuid, jw.uuid);
        js.close();

        // 2. Two sockets that list each other.
        Inbox a = new Inbox();
        Inbox b = new Inbox();
        ChatSocket as = connect(alice.get("ticket").getAsString(), 1, a);
        ChatSocket bs = connect(bob.get("ticket").getAsString(), 1, b);
        String aliceId = ChatProtocol.normalizeUuid(alice.get("uuid").getAsString());
        String bobId = ChatProtocol.normalizeUuid(bob.get("uuid").getAsString());
        assertEquals(aliceId, a.next(ChatProtocol.Welcome.class).uuid);
        assertEquals(bobId, b.next(ChatProtocol.Welcome.class).uuid);
        assertTrue(as.send(ChatProtocol.hello(Collections.singletonList(bobId), false)));
        assertTrue(bs.send(ChatProtocol.hello(Collections.singletonList(aliceId), false)));
        barrier(as, a);
        barrier(bs, b);

        assertTrue(as.send(ChatProtocol.say(ChatProtocol.Channel.PARTY, 1, "hello from java")));
        ChatProtocol.Msg m = b.next(ChatProtocol.Msg.class);
        assertEquals(ChatProtocol.Channel.PARTY, m.channel);
        assertEquals("SmokeAlice", m.name);
        assertEquals(aliceId, m.uuid);
        assertEquals("hello from java", m.text);
        ChatProtocol.Ack ack = a.next(ChatProtocol.Ack.class);
        assertEquals(1, ack.id);
        assertEquals(1, ack.n);

        assertTrue(bs.send(ChatProtocol.say(ChatProtocol.Channel.PARTY, 2, "and back")));
        assertEquals("and back", a.next(ChatProtocol.Msg.class).text);
        assertEquals(1, b.next(ChatProtocol.Ack.class).n);

        // 3. A protocol ping gets a pong.
        int before = as.pongs();
        assertTrue(as.sendPing());
        ChatSocketTest.awaitTrue("a pong from the relay", () -> as.pongs() > before);

        // 4. A second socket on Alice's ticket: close 4009 reaches the first socket.
        Inbox a2 = new Inbox();
        ChatSocket as2 = connect(alice.get("ticket").getAsString(), 2, a2);
        a2.next(ChatProtocol.Welcome.class);
        ChatSocketTest.awaitTrue("the first socket closes", as::ended);
        assertEquals(ChatProtocol.CLOSE_REPLACED, as.closeCode());
        assertFalse(as.closedForPlayback());
        assertTrue(as2.isOpen());

        as2.close();
        bs.close();
        ChatSocketTest.awaitTrue("closed", () -> as2.ended() && bs.ended());
    }

    /**
     * Code review 1, O1 (not reproduced): a socket that has sent no frame at all, replaced 300 ms after its welcome,
     * still gets close 4009 from the local relay. The lost close the review measured came from Node's built-in
     * WebSocket client; raw-socket and Netty clients get it. One sign-in and two upgrades for SmokeEarly (the relay
     * allows six a minute per UUID, so up to three runs a minute).
     */
    @Test
    public void aSocketReplacedRightAfterItsUpgradeStillSeesClose4009() throws Exception {
        ChatAuthClient.Result r = new ChatAuthClient(httpUrl).authenticate("SmokeEarly",
                prover("SmokeEarly", new ArrayList<String>()), () -> true);
        assertEquals(r.toString(), ChatAuthClient.Outcome.OK, r.outcome);
        Inbox first = new Inbox();
        ChatSocket s1 = ChatSocket.open(wsUrl, r.ticket, 1, () -> false, first);
        ChatSocketTest.awaitTrue("first upgrade", () -> s1.opened() || s1.ended());
        assertTrue("first opened (" + s1.refusedStatus() + ", " + s1.closeCode() + ")", s1.opened());
        first.next(ChatProtocol.Welcome.class);
        Thread.sleep(300); // the relay has settled the first socket (the gap where the close was lost)

        Inbox second = new Inbox();
        ChatSocket s2 = connect(r.ticket, 2, second);
        second.next(ChatProtocol.Welcome.class);
        long end = System.currentTimeMillis() + 5_000;
        while (!s1.ended() && System.currentTimeMillis() < end) {
            Thread.sleep(10);
        }
        assertTrue("the replaced socket was told (got " + first.raw + ")", s1.ended());
        assertEquals(ChatProtocol.CLOSE_REPLACED, s1.closeCode());
        s1.close();
        s2.close();
        ChatSocketTest.awaitTrue("closed", s2::ended);
    }

    /** A malformed frame always gets {@code err bad} with no id, so its answer proves earlier frames were handled. */
    private static void barrier(ChatSocket s, Inbox in) throws InterruptedException {
        assertTrue(s.send("sync"));
        while (true) {
            ChatProtocol.Err e = in.next(ChatProtocol.Err.class);
            if (e.id == null && "bad".equals(e.code)) {
                return;
            }
        }
    }
}

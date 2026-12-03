package com.bedwarsqol.feature;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshaker;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshakerFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * {@link ChatSocket} on its JDK sockets against a loopback WebSocket server built from Netty's own server codec
 * (PLAN 2026-12-01 Amendments 5, 9 and 18) and a raw {@link ServerSocket} for the framing edge cases (PLAN
 * 2026-12-02 "ChatSocket on JDK sockets"): the close code (4009) reaches the socket, a server ping gets a pong, a
 * pong counts as a read so it keeps the link alive, a silent link closes as dead, a recording that plays closes it,
 * a refused upgrade reports its HTTP status, and every attempt ends (failed connect, handshake that never answers,
 * plain {@code ws} to a non-loopback host). The socket uses no Netty class (P1) and runs with none on its class
 * path (P3). The liveness clock is a fake one, so nothing here waits for real minutes.
 */
public class ChatSocketTest {

    private static final long CHECK_MS = 20;
    private static final long WAIT_MS = 5_000;

    private FakeServer server;
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final AtomicBoolean muted = new AtomicBoolean(false);
    private final Frames frames = new Frames();

    @Before
    public void start() throws Exception {
        server = new FakeServer();
    }

    @After
    public void stop() {
        server.close();
    }

    /** What the listener got, on the socket's thread. */
    static final class Frames implements ChatSocket.Listener {
        final BlockingQueue<String> texts = new LinkedBlockingQueue<String>();
        final AtomicReference<Thread> thread = new AtomicReference<Thread>();

        @Override
        public void onText(ChatSocket socket, String text) {
            thread.set(Thread.currentThread());
            texts.add(text);
        }
    }

    private ChatSocket open(String url) {
        return ChatSocket.open(url, "T1", 7, muted::get, frames, clock::get, CHECK_MS);
    }

    private ChatSocket openToServer() throws InterruptedException {
        ChatSocket s = open(server.url());
        awaitTrue("handshake completes", s::opened);
        return s;
    }

    @Test
    public void textFramesReachTheListenerAndTheTicketGoesAsBearer() throws Exception {
        ChatSocket s = openToServer();
        assertEquals(7, s.generation());
        assertTrue(s.isOpen());
        assertEquals("Bearer T1", server.authorization.get());
        server.send(new TextWebSocketFrame("{\"t\":\"welcome\"}"));
        assertEquals("{\"t\":\"welcome\"}", frames.texts.poll(WAIT_MS, TimeUnit.MILLISECONDS));
        assertTrue(s.send("{\"t\":\"hello\"}"));
        assertEquals("{\"t\":\"hello\"}", server.texts.poll(WAIT_MS, TimeUnit.MILLISECONDS));
        assertFalse(s.ended());
    }

    @Test
    public void aCloseFrameCodeReachesTheSocket() throws Exception {
        ChatSocket s = openToServer();
        server.send(new CloseWebSocketFrame(4009, "replaced"));
        awaitTrue("ended", s::ended);
        assertEquals(4009, s.closeCode());
        assertEquals(0, s.refusedStatus());
        assertFalse(s.isOpen());
        assertFalse(s.send("x"));
        assertEquals("the socket answered the close with a close", 4009, server.closeReplies.poll(WAIT_MS,
                TimeUnit.MILLISECONDS).intValue());
    }

    @Test
    public void aServerPingGetsAPong() throws Exception {
        openToServer();
        server.send(new PingWebSocketFrame(Unpooled.wrappedBuffer(new byte[]{1, 2, 3})));
        awaitTrue("the server got a pong", () -> server.pongs.get() == 1);
    }

    @Test
    public void aPongKeepsTheLinkAliveAndSilenceClosesItAsDead() throws Exception {
        ChatSocket s = openToServer();
        clock.addAndGet(31_000);
        awaitTrue("a ping after 30 s", () -> server.pings.get() >= 1);
        awaitTrue("its pong arrived", () -> s.pongs() >= 1);
        // 81 s since the open, 50 s since the pong: alive only because the pong counted as a read.
        clock.addAndGet(50_000);
        Thread.sleep(CHECK_MS * 10);
        assertFalse("a pong resets liveness", s.ended());
        assertTrue(s.isOpen());

        server.answerPings.set(false);
        clock.addAndGet(76_000);
        awaitTrue("silence closes as dead", s::ended);
        assertEquals(ChatSocket.ABNORMAL, s.closeCode());
        assertFalse(s.closedForPlayback());
    }

    @Test
    public void aRecordingThatStartsPlayingClosesTheSocket() throws Exception {
        ChatSocket s = openToServer();
        muted.set(true);
        awaitTrue("closed for playback", s::ended);
        assertTrue(s.closedForPlayback());
    }

    @Test
    public void noConnectionWhileARecordingPlays() throws Exception {
        muted.set(true);
        ChatSocket s = open(server.url());
        assertTrue("ended at once", s.ended());
        assertTrue(s.closedForPlayback());
        Thread.sleep(CHECK_MS * 5);
        assertEquals("never reached the server", 0, server.connections.get());
    }

    @Test
    public void aRefusedUpgradeReportsItsStatus() throws Exception {
        server.status.set(401);
        ChatSocket s = open(server.url());
        awaitTrue("ended", s::ended);
        assertEquals(401, s.refusedStatus());
        assertFalse(s.opened());
    }

    @Test
    public void aFailedConnectEndsTheAttempt() throws Exception {
        int port;
        ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        port = probe.getLocalPort();
        probe.close();
        ChatSocket s = open("ws://127.0.0.1:" + port + "/ws");
        awaitTrue("ended", s::ended);
        assertEquals(ChatSocket.ABNORMAL, s.closeCode());
        assertEquals(0, s.refusedStatus());
    }

    @Test
    public void anUpgradeThatIsNeverAnsweredTimesOut() throws Exception {
        server.answer.set(false);
        ChatSocket s = open(server.url());
        awaitTrue("connected", () -> server.connections.get() == 1);
        Thread.sleep(CHECK_MS * 5);
        assertFalse(s.ended());
        clock.addAndGet(ChatSocket.HANDSHAKE_TIMEOUT_MS + 1);
        awaitTrue("handshake timeout", s::ended);
        assertEquals(ChatSocket.ABNORMAL, s.closeCode());
        assertFalse(s.opened());
    }

    @Test
    public void plainWsIsOnlyForLoopback() throws Exception {
        ChatSocket s = open("ws://example.com/ws");
        assertTrue(s.ended());
        assertEquals(ChatSocket.ABNORMAL, s.closeCode());
        ChatSocket junk = open("not a url");
        assertTrue(junk.ended());
    }

    @Test
    public void aLocalCloseEndsTheAttempt() throws Exception {
        ChatSocket s = openToServer();
        s.close();
        awaitTrue("ended", s::ended);
        assertFalse(s.isOpen());
    }

    @Test
    public void theProductionSocketThreadIsADaemonNamedCobblifyChat() throws Exception {
        ChatSocket s = ChatSocket.open(server.url(), "T1", 1, muted::get, frames);
        awaitTrue("handshake completes", s::opened);
        server.send(new TextWebSocketFrame("x"));
        assertEquals("x", frames.texts.poll(WAIT_MS, TimeUnit.MILLISECONDS));
        Thread t = frames.thread.get();
        assertNotNull(t);
        assertEquals("cobblify-chat", t.getName());
        assertTrue(t.isDaemon());
        s.close();
        awaitTrue("ended", s::ended);
    }

    // ------------------------------------------------------------------ code review 1

    /** A lookup that waits for the test to answer it, recording the thread that asked. */
    static final class SlowResolver implements ChatSocket.Resolver {
        final java.util.concurrent.CountDownLatch answer = new java.util.concurrent.CountDownLatch(1);
        final AtomicReference<Thread> thread = new AtomicReference<Thread>();
        final AtomicReference<String> host = new AtomicReference<String>();
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public InetAddress resolve(String h) throws java.io.IOException {
            calls.incrementAndGet();
            thread.set(Thread.currentThread());
            host.set(h);
            try {
                if (!answer.await(WAIT_MS * 2, TimeUnit.MILLISECONDS)) {
                    throw new java.net.UnknownHostException(h);
                }
            } catch (InterruptedException e) {
                throw new java.net.UnknownHostException(h);
            }
            return InetAddress.getLoopbackAddress();
        }
    }

    private int serverPort() {
        return ((InetSocketAddress) server.channel.localAddress()).getPort();
    }

    /**
     * I2: the host name lookup never runs on the caller (the client thread): {@code open} returns while a slow lookup
     * is still waiting, the lookup runs on the socket's thread, and the upgrade still names the original host.
     */
    @Test
    public void aSlowHostLookupNeverBlocksTheCaller() throws Exception {
        SlowResolver dns = new SlowResolver();
        long t0 = System.nanoTime();
        ChatSocket s = ChatSocket.open("ws://localhost:" + serverPort() + "/ws", "T1", 7,  muted::get, frames,
                clock::get, CHECK_MS, dns);
        long tookMs = (System.nanoTime() - t0) / 1_000_000L;
        try {
            assertTrue("open returned while the lookup waits (" + tookMs + " ms)", tookMs < 1_000);
            awaitTrue("the lookup started", () -> dns.calls.get() == 1);
            assertTrue("the lookup is not on the caller's thread", dns.thread.get() != Thread.currentThread());
            assertEquals("localhost", dns.host.get());
            assertFalse(s.ended());
            assertFalse(s.opened());
        } finally {
            dns.answer.countDown();
        }
        awaitTrue("handshake completes with the resolved address", s::opened);
        assertEquals("the upgrade names the host from the URL", "localhost:" + serverPort(), server.host.get());
        s.close();
        awaitTrue("ended", s::ended);
    }

    /** I2: a close that arrives while the lookup runs (no channel yet) ends the attempt and never connects. */
    @Test
    public void aCloseDuringTheLookupNeverConnects() throws Exception {
        SlowResolver dns = new SlowResolver();
        ChatSocket s = ChatSocket.open("ws://localhost:" + serverPort() + "/ws", "T1", 7,  muted::get, frames,
                clock::get, CHECK_MS, dns);
        try {
            awaitTrue("the lookup started", () -> dns.calls.get() == 1);
            s.close();
        } finally {
            dns.answer.countDown();
        }
        awaitTrue("ended", s::ended);
        assertEquals(ChatSocket.ABNORMAL, s.closeCode());
        assertFalse(s.opened());
        Thread.sleep(CHECK_MS * 5);
        assertEquals("never reached the server", 0, server.connections.get());
    }

    /** I2: a failed lookup ends the attempt like a failed connect. */
    @Test
    public void aFailedLookupEndsTheAttempt() throws Exception {
        ChatSocket s = ChatSocket.open("ws://localhost:" + serverPort() + "/ws", "T1", 7,  muted::get, frames,
                clock::get, CHECK_MS, h -> {
                    throw new java.net.UnknownHostException(h);
                });
        awaitTrue("ended", s::ended);
        assertEquals(ChatSocket.ABNORMAL, s.closeCode());
        assertEquals(0, server.connections.get());
    }

    /**
     * The wss socket's TLS setup, without a handshake (the CHAT_TLS_PROBE test runs it against Cloudflare): client
     * mode, HTTPS endpoint identification, SNI for the URL's host, and the JDK's default protocol versions (no TLS 1.2
     * pin: that existed only for Netty 4.0.23's SslHandler).
     */
    @Test
    public void theTlsSocketChecksTheHostNameSendsSniAndUsesTheJdkDefaultVersions() throws Exception {
        String host = "cobblify-chat.example.workers.dev";
        try (ServerSocket listen = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             Socket raw = new Socket(InetAddress.getLoopbackAddress(), listen.getLocalPort());
             javax.net.ssl.SSLSocket s = ChatSocket.tlsSocket(raw, host, 443)) {
            assertTrue(s.getUseClientMode());
            javax.net.ssl.SSLParameters p = s.getSSLParameters();
            assertEquals("HTTPS", p.getEndpointIdentificationAlgorithm());
            assertEquals(java.util.Collections.<javax.net.ssl.SNIServerName>singletonList(
                    new javax.net.ssl.SNIHostName(host)), p.getServerNames());
            javax.net.ssl.SSLSocket plain = (javax.net.ssl.SSLSocket) com.bedwarsqol.stats.Tls.sslContext()
                    .getSocketFactory().createSocket();
            assertEquals("the JDK's default versions", java.util.Arrays.asList(plain.getEnabledProtocols()),
                    java.util.Arrays.asList(s.getEnabledProtocols()));
            plain.close();
        }
    }

    // ------------------------------------------------------------------ JDK sockets (TASK 2026-12-02 P1-P3)

    /** P1: the socket uses no Netty class at all, so whatever Netty the game or its mods load cannot break it. */
    @Test
    public void theSocketReferencesNoNettyClass() throws Exception {
        File src = null;
        for (String p : new String[]{"src/main/java", "ornithe/src/main/java"}) {
            File f = new File(p, "com/bedwarsqol/feature/ChatSocket.java");
            if (f.isFile()) {
                src = f;
            }
        }
        assertNotNull("ChatSocket.java not found from " + new File(".").getAbsolutePath(), src);
        String text = new String(Files.readAllBytes(src.toPath()), StandardCharsets.UTF_8);
        assertFalse("ChatSocket.java names io.netty", text.contains("io.netty"));
        File classes = new File(ChatSocket.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        File[] compiled = new File(classes, "com/bedwarsqol/feature").listFiles(
                (d, n) -> n.equals("ChatSocket.class") || n.startsWith("ChatSocket$"));
        assertNotNull(compiled);
        assertTrue(compiled.length > 0);
        for (File c : compiled) {
            String bytes = new String(Files.readAllBytes(c.toPath()), StandardCharsets.ISO_8859_1);
            assertFalse(c.getName() + " references io/netty", bytes.contains("io/netty"));
        }
    }

    /**
     * P3: ChatSocket loaded by a class loader that sees only the mod's compiled classes over the JDK (no Netty, no
     * Minecraft, nothing from this test's class path) still upgrades, gets a text frame and sends one.
     */
    @Test
    public void itWorksWithNoNettyOnTheClassPath() throws Exception {
        URL classes = ChatSocket.class.getProtectionDomain().getCodeSource().getLocation();
        URL common = com.bedwarsqol.feature.chat.ChatLink.class.getProtectionDomain().getCodeSource().getLocation();
        try (URLClassLoader isolated = new URLClassLoader(new URL[]{classes, common}, null)) {
            for (String absent : new String[]{"io.netty.channel.Channel", "io.netty.buffer.ByteBuf",
                    "net.minecraft.client.Minecraft", "org.junit.Test"}) {
                try {
                    isolated.loadClass(absent);
                    throw new AssertionError(absent + " is visible to the isolated loader");
                } catch (ClassNotFoundException expected) {
                    // the point of the test
                }
            }
            Class<?> socketClass = isolated.loadClass(ChatSocket.class.getName());
            assertTrue("loaded in isolation", socketClass.getClassLoader() == isolated);
            Class<?> listenerClass = isolated.loadClass(ChatSocket.Listener.class.getName());
            final BlockingQueue<String> got = new LinkedBlockingQueue<String>();
            Object listener = Proxy.newProxyInstance(isolated, new Class<?>[]{listenerClass}, (proxy, m, args) -> {
                if (m.getName().equals("onText")) {
                    got.add((String) args[1]);
                }
                return null;
            });
            Method open = socketClass.getMethod("open", String.class, String.class, int.class,
                    java.util.function.BooleanSupplier.class, listenerClass);
            final Object s = open.invoke(null, server.url(), "T1", 3,
                    (java.util.function.BooleanSupplier) () -> false, listener);
            final Method opened = socketClass.getMethod("opened");
            final Method ended = socketClass.getMethod("ended");
            awaitTrue("isolated handshake", () -> (Boolean) opened.invoke(s) || (Boolean) ended.invoke(s));
            assertTrue("isolated socket opened", (Boolean) opened.invoke(s));
            assertEquals("Bearer T1", server.authorization.get());
            server.send(new TextWebSocketFrame("from server"));
            assertEquals("from server", got.poll(WAIT_MS, TimeUnit.MILLISECONDS));
            assertTrue((Boolean) socketClass.getMethod("send", String.class).invoke(s, "from isolated"));
            assertEquals("from isolated", server.texts.poll(WAIT_MS, TimeUnit.MILLISECONDS));
            socketClass.getMethod("close").invoke(s);
            awaitTrue("isolated socket ended", () -> (Boolean) ended.invoke(s));
        }
    }

    /** The upgrade request: GET on the URL's path, Host, WebSocket headers, the ticket as Bearer, a 16-byte key. */
    @Test
    public void theUpgradeRequestIsAnRfc6455HandshakeWithTheBearerTicket() throws Exception {
        try (RawServer raw = new RawServer()) {
            ChatSocket s = ChatSocket.open(raw.url(), "T1", 1, () -> false, frames);
            String head = raw.accept();
            String[] lines = head.split("\r\n");
            assertEquals("GET /ws HTTP/1.1", lines[0]);
            assertEquals("127.0.0.1:" + raw.port(), RawServer.header(head, "Host"));
            assertEquals("websocket", RawServer.header(head, "Upgrade").toLowerCase(java.util.Locale.ROOT));
            assertTrue(RawServer.header(head, "Connection").toLowerCase(java.util.Locale.ROOT).contains("upgrade"));
            assertEquals("13", RawServer.header(head, "Sec-WebSocket-Version"));
            assertEquals("Bearer T1", RawServer.header(head, "Authorization"));
            assertEquals(16, java.util.Base64.getDecoder().decode(RawServer.header(head, "Sec-WebSocket-Key")).length);
            raw.upgrade(head);
            awaitTrue("opened", s::opened);
            s.close();
            awaitTrue("ended", s::ended);
        }
    }

    @Test
    public void fragmentedServerTextIsReassembledAndAPingBetweenFragmentsIsAnswered() throws Exception {
        try (RawServer raw = new RawServer()) {
            ChatSocket s = raw.openUpgraded(frames);
            raw.write(RawServer.frame(false, 0x1, "hel".getBytes(StandardCharsets.UTF_8)));
            raw.write(RawServer.frame(true, 0x9, new byte[]{9}));
            raw.write(RawServer.frame(false, 0x0, "lo ".getBytes(StandardCharsets.UTF_8)));
            raw.write(RawServer.frame(true, 0x0, "wörld".getBytes(StandardCharsets.UTF_8)));
            RawServer.Frame pong = raw.readFrame();
            assertEquals(0xA, pong.opcode);
            assertArrayEquals(new byte[]{9}, pong.payload);
            assertEquals("hello wörld", frames.texts.poll(WAIT_MS, TimeUnit.MILLISECONDS));
            assertTrue(frames.texts.isEmpty());
            assertTrue(s.isOpen());
        }
    }

    /** RFC 6455 5.1: a client fails the connection on a masked server frame (close 1002), and the text is dropped. */
    @Test
    public void aMaskedServerFrameIsAProtocolError() throws Exception {
        try (RawServer raw = new RawServer()) {
            ChatSocket s = raw.openUpgraded(frames);
            raw.write(RawServer.masked(RawServer.frame(true, 0x1, "hi".getBytes(StandardCharsets.UTF_8))));
            RawServer.Frame close = raw.readFrame();
            assertEquals(0x8, close.opcode);
            assertEquals(1002, close.code());
            awaitTrue("ended", s::ended);
            assertEquals(ChatSocket.ABNORMAL, s.closeCode());
            assertTrue(frames.texts.isEmpty());
        }
    }

    /** Frames up to 64 KB are read; a longer one is refused with close 1009 before its payload is read. */
    @Test
    public void aFrameOver64KbIsRefusedAndA20KbFrameIsRead() throws Exception {
        try (RawServer raw = new RawServer()) {
            ChatSocket s = raw.openUpgraded(frames);
            StringBuilder big = new StringBuilder();
            for (int i = 0; i < 20_000; i++) {
                big.append('a');
            }
            raw.write(RawServer.frame(true, 0x1, big.toString().getBytes(StandardCharsets.UTF_8)));
            assertEquals(big.toString(), frames.texts.poll(WAIT_MS, TimeUnit.MILLISECONDS));
            raw.write(new byte[]{(byte) 0x81, 127, 0, 0, 0, 0, 0, 1, 0, 1}); // 65537 bytes announced
            RawServer.Frame close = raw.readFrame();
            assertEquals(0x8, close.opcode);
            assertEquals(1009, close.code());
            awaitTrue("ended", s::ended);
            assertEquals(ChatSocket.ABNORMAL, s.closeCode());
        }
    }

    @Test
    public void aWrongSecWebSocketAcceptNeverOpens() throws Exception {
        try (RawServer raw = new RawServer()) {
            ChatSocket s = ChatSocket.open(raw.url(), "T1", 1, () -> false, frames);
            raw.accept();
            raw.respond("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                    + "Sec-WebSocket-Accept: " + RawServer.accept("not the key") + "\r\n\r\n");
            awaitTrue("ended", s::ended);
            assertFalse(s.opened());
            assertEquals(0, s.refusedStatus());
            assertEquals(ChatSocket.ABNORMAL, s.closeCode());
        }
    }

    @Test
    public void aNon101AnswerReportsItsStatus() throws Exception {
        try (RawServer raw = new RawServer()) {
            ChatSocket s = ChatSocket.open(raw.url(), "T1", 1, () -> false, frames);
            raw.accept();
            raw.respond("HTTP/1.1 429 Too Many Requests\r\nContent-Type: application/json\r\n"
                    + "Content-Length: 16\r\n\r\n{\"error\":\"rate\"}");
            awaitTrue("ended", s::ended);
            assertEquals(429, s.refusedStatus());
            assertFalse(s.opened());
        }
    }

    /** 4001 (expired), 4003 (refused) and 4009 (replaced) reach the socket, and each is answered with a close. */
    @Test
    public void theRelaysCloseCodesReachTheSocketAndAreAnswered() throws Exception {
        for (int code : new int[]{4001, 4003, 4009}) {
            try (RawServer raw = new RawServer()) {
                ChatSocket s = raw.openUpgraded(frames);
                raw.write(RawServer.frame(true, 0x8, RawServer.closePayload(code)));
                RawServer.Frame reply = raw.readFrame();
                assertEquals(0x8, reply.opcode);
                assertTrue("the reply is masked", reply.masked);
                assertEquals(code, reply.code());
                awaitTrue("ended", s::ended);
                assertEquals(code, s.closeCode());
                assertFalse(s.isOpen());
            }
        }
    }

    @Test
    public void aCloseWithoutACodeIs1005AndIsAnsweredWithAnEmptyClose() throws Exception {
        try (RawServer raw = new RawServer()) {
            ChatSocket s = raw.openUpgraded(frames);
            raw.write(RawServer.frame(true, 0x8, new byte[0]));
            RawServer.Frame reply = raw.readFrame();
            assertEquals(0x8, reply.opcode);
            assertEquals(0, reply.payload.length);
            awaitTrue("ended", s::ended);
            assertEquals(ChatSocket.NO_STATUS, s.closeCode());
        }
    }

    @Test
    public void aConnectionDroppedWithoutACloseIsAbnormal() throws Exception {
        try (RawServer raw = new RawServer()) {
            ChatSocket s = raw.openUpgraded(frames);
            raw.peer.close();
            awaitTrue("ended", s::ended);
            assertEquals(ChatSocket.ABNORMAL, s.closeCode());
        }
    }

    /** Every client frame is masked; text over 1 KB (UTF-8 bytes) is never sent. */
    @Test
    public void clientFramesAreMaskedAndTextOver1KbIsNeverSent() throws Exception {
        try (RawServer raw = new RawServer()) {
            ChatSocket s = raw.openUpgraded(frames);
            String max = repeat("x", 1024);
            assertTrue(s.send(max));
            RawServer.Frame f = raw.readFrame();
            assertEquals(0x1, f.opcode);
            assertTrue(f.masked);
            assertEquals(max, new String(f.payload, StandardCharsets.UTF_8));
            assertFalse("1025 bytes", s.send(repeat("x", 1025)));
            assertFalse("513 two-byte characters", s.send(repeat("é", 513)));
            assertTrue(s.send("after"));
            RawServer.Frame next = raw.readFrame();
            assertTrue(next.masked);
            assertEquals("after", new String(next.payload, StandardCharsets.UTF_8));
            assertTrue(s.sendPing());
            RawServer.Frame ping = raw.readFrame();
            assertEquals(0x9, ping.opcode);
            assertTrue(ping.masked);
        }
    }

    @Test
    public void invalidUtf8TextIsAProtocolError() throws Exception {
        try (RawServer raw = new RawServer()) {
            ChatSocket s = raw.openUpgraded(frames);
            raw.write(RawServer.frame(true, 0x1, new byte[]{(byte) 0xC3, (byte) 0x28}));
            RawServer.Frame close = raw.readFrame();
            assertEquals(0x8, close.opcode);
            assertEquals(1007, close.code());
            awaitTrue("ended", s::ended);
            assertTrue(frames.texts.isEmpty());
        }
    }

    /** The shared liveness timer is one named daemon thread next to the socket's own. */
    @Test
    public void theLivenessTimerIsADaemonThreadNamedCobblifyChatTimer() throws Exception {
        ChatSocket s = ChatSocket.open(server.url(), "T1", 1, muted::get, frames);
        awaitTrue("handshake completes", s::opened);
        Thread timer = null;
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.getName().equals("cobblify-chat-timer")) {
                timer = t;
            }
        }
        assertNotNull("a cobblify-chat-timer thread", timer);
        assertTrue(timer.isDaemon());
        s.close();
        awaitTrue("ended", s::ended);
    }

    static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append(s);
        }
        return b.toString();
    }

    /** A one-connection loopback server on a plain ServerSocket that speaks raw RFC 6455 bytes. */
    static final class RawServer implements Closeable {
        final ServerSocket socket = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Socket peer;
        private InputStream in;
        private OutputStream out;

        RawServer() throws IOException {
        }

        int port() {
            return socket.getLocalPort();
        }

        String url() {
            return "ws://127.0.0.1:" + port() + "/ws";
        }

        /** Accepts the client and reads its request head. */
        String accept() throws IOException {
            socket.setSoTimeout((int) WAIT_MS);
            peer = socket.accept();
            peer.setSoTimeout((int) WAIT_MS);
            in = new DataInputStream(new BufferedInputStream(peer.getInputStream()));
            out = peer.getOutputStream();
            StringBuilder head = new StringBuilder();
            while (!head.toString().endsWith("\r\n\r\n")) {
                int b = in.read();
                if (b < 0) {
                    throw new EOFException("request head");
                }
                head.append((char) b);
            }
            return head.toString();
        }

        /** Opens a production socket to this server and completes its upgrade. */
        ChatSocket openUpgraded(ChatSocket.Listener l) throws Exception {
            ChatSocket s = ChatSocket.open(url(), "T1", 1, () -> false, l);
            upgrade(accept());
            awaitTrue("opened", s::opened);
            return s;
        }

        void upgrade(String head) throws IOException {
            respond("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                    + "Sec-WebSocket-Accept: " + accept(header(head, "Sec-WebSocket-Key")) + "\r\n\r\n");
        }

        void respond(String s) throws IOException {
            write(s.getBytes(StandardCharsets.ISO_8859_1));
        }

        void write(byte[] b) throws IOException {
            out.write(b);
            out.flush();
        }

        static String header(String head, String name) {
            for (String line : head.split("\r\n")) {
                int c = line.indexOf(':');
                if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase(name)) {
                    return line.substring(c + 1).trim();
                }
            }
            return null;
        }

        static String accept(String key) {
            try {
                byte[] sha = java.security.MessageDigest.getInstance("SHA-1").digest(
                        (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1));
                return java.util.Base64.getEncoder().encodeToString(sha);
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new AssertionError(e);
            }
        }

        static byte[] frame(boolean fin, int opcode, byte[] payload) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            b.write((fin ? 0x80 : 0) | opcode);
            int n = payload.length;
            if (n < 126) {
                b.write(n);
            } else if (n < 65536) {
                b.write(126);
                b.write(n >>> 8);
                b.write(n & 0xFF);
            } else {
                b.write(127);
                for (int i = 7; i >= 0; i--) {
                    b.write((int) (((long) n >>> (8 * i)) & 0xFF));
                }
            }
            b.write(payload, 0, n);
            return b.toByteArray();
        }

        /** The same frame with the mask bit set and its (short) payload masked. */
        static byte[] masked(byte[] frame) {
            int n = frame[1] & 0x7F;
            byte[] key = {1, 2, 3, 4};
            byte[] out = new byte[frame.length + 4];
            out[0] = frame[0];
            out[1] = (byte) (0x80 | n);
            System.arraycopy(key, 0, out, 2, 4);
            for (int i = 0; i < n; i++) {
                out[6 + i] = (byte) (frame[2 + i] ^ key[i % 4]);
            }
            return out;
        }

        static byte[] closePayload(int code) {
            return new byte[]{(byte) (code >>> 8), (byte) code};
        }

        /** One client frame, unmasked. */
        static final class Frame {
            int opcode;
            boolean masked;
            byte[] payload;

            int code() {
                return payload.length >= 2 ? ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF) : -1;
            }
        }

        Frame readFrame() throws IOException {
            DataInputStream d = (DataInputStream) in;
            int b0 = d.readUnsignedByte();
            int b1 = d.readUnsignedByte();
            Frame f = new Frame();
            f.opcode = b0 & 0x0F;
            f.masked = (b1 & 0x80) != 0;
            long n = b1 & 0x7F;
            if (n == 126) {
                n = d.readUnsignedShort();
            } else if (n == 127) {
                n = d.readLong();
            }
            byte[] key = new byte[4];
            if (f.masked) {
                d.readFully(key);
            }
            f.payload = new byte[(int) n];
            d.readFully(f.payload);
            if (f.masked) {
                for (int i = 0; i < f.payload.length; i++) {
                    f.payload[i] ^= key[i % 4];
                }
            }
            return f;
        }

        @Override
        public void close() throws IOException {
            if (peer != null) {
                peer.close();
            }
            socket.close();
        }
    }

    // ------------------------------------------------------------------ helpers

    interface Cond {
        boolean get() throws Exception;
    }

    static void awaitTrue(String what, Cond c) throws InterruptedException {
        long end = System.currentTimeMillis() + WAIT_MS;
        while (true) {
            try {
                if (c.get()) {
                    return;
                }
            } catch (Exception e) {
                throw new AssertionError(what, e);
            }
            if (System.currentTimeMillis() > end) {
                throw new AssertionError("timed out: " + what);
            }
            Thread.sleep(5);
        }
    }

    /**
     * A loopback WebSocket server built from Netty 4.0.23's server codec (test class path only; it also refuses
     * unmasked client frames): answers the upgrade (or a status, or nothing), records what it gets.
     */
    static final class FakeServer {
        final NioEventLoopGroup group = new NioEventLoopGroup(1);
        final Channel channel;
        final AtomicInteger status = new AtomicInteger(101);
        final AtomicBoolean answer = new AtomicBoolean(true);
        final AtomicBoolean answerPings = new AtomicBoolean(true);
        final AtomicInteger connections = new AtomicInteger();
        final AtomicInteger pings = new AtomicInteger();
        final AtomicInteger pongs = new AtomicInteger();
        final AtomicReference<String> authorization = new AtomicReference<String>();
        final AtomicReference<String> host = new AtomicReference<String>();
        final AtomicReference<Channel> peer = new AtomicReference<Channel>();
        final BlockingQueue<String> texts = new LinkedBlockingQueue<String>();
        final BlockingQueue<Integer> closeReplies = new LinkedBlockingQueue<Integer>();

        FakeServer() throws InterruptedException {
            channel = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override
                        protected void initChannel(SocketChannel ch) {
                            connections.incrementAndGet();
                            ch.pipeline().addLast(new HttpServerCodec(), new HttpObjectAggregator(8192),
                                    new Handler());
                        }
                    })
                    .bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).sync().channel();
        }

        String url() {
            return "ws://127.0.0.1:" + ((InetSocketAddress) channel.localAddress()).getPort() + "/ws";
        }

        void send(WebSocketFrame f) throws InterruptedException {
            awaitTrue("a peer connected", () -> peer.get() != null);
            peer.get().writeAndFlush(f);
        }

        void close() {
            group.shutdownGracefully(0, 1, TimeUnit.SECONDS);
        }

        final class Handler extends SimpleChannelInboundHandler<Object> {
            private WebSocketServerHandshaker hs;

            @Override
            protected void channelRead0(ChannelHandlerContext ctx, Object msg) {
                if (msg instanceof FullHttpRequest) {
                    FullHttpRequest req = (FullHttpRequest) msg;
                    authorization.set(req.headers().get("Authorization"));
                    host.set(req.headers().get("Host"));
                    if (!answer.get()) {
                        return;
                    }
                    if (status.get() != 101) {
                        FullHttpResponse res = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1,
                                HttpResponseStatus.valueOf(status.get()),
                                Unpooled.copiedBuffer("{\"error\":\"no\"}".getBytes()));
                        HttpHeaders.setContentLength(res, res.content().readableBytes());
                        ctx.writeAndFlush(res).addListener(ChannelFutureListener.CLOSE);
                        return;
                    }
                    hs = new WebSocketServerHandshakerFactory(url(), null, false).newHandshaker(req);
                    hs.handshake(ctx.channel(), req);
                    peer.set(ctx.channel());
                } else if (msg instanceof TextWebSocketFrame) {
                    texts.add(((TextWebSocketFrame) msg).text());
                } else if (msg instanceof PingWebSocketFrame) {
                    pings.incrementAndGet();
                    if (answerPings.get()) {
                        ctx.writeAndFlush(new PongWebSocketFrame(((PingWebSocketFrame) msg).content().retain()));
                    }
                } else if (msg instanceof PongWebSocketFrame) {
                    pongs.incrementAndGet();
                } else if (msg instanceof CloseWebSocketFrame) {
                    closeReplies.add(((CloseWebSocketFrame) msg).statusCode());
                    ctx.close();
                }
            }
        }
    }
}

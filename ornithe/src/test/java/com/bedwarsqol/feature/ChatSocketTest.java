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

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * {@link ChatSocket} on a real event loop against a loopback WebSocket server built from Netty's own server codec
 * (PLAN 2026-12-01 Amendments 5, 9 and 18): the pinned pipeline gets the close code (4009) to the socket, answers a
 * server ping with a pong, counts a pong as a read so it keeps the link alive, closes a silent link as dead, closes
 * while a recording plays, reports a refused upgrade's HTTP status, and ends every attempt (failed connect,
 * handshake that never answers, plain {@code ws} to a non-loopback host). The liveness clock is a fake one, so
 * nothing here waits for real minutes.
 */
public class ChatSocketTest {

    private static final long CHECK_MS = 20;
    private static final long WAIT_MS = 5_000;

    private NioEventLoopGroup clientGroup;
    private FakeServer server;
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final AtomicBoolean muted = new AtomicBoolean(false);
    private final Frames frames = new Frames();

    @Before
    public void start() throws Exception {
        clientGroup = new NioEventLoopGroup(1);
        server = new FakeServer();
    }

    @After
    public void stop() {
        server.close();
        clientGroup.shutdownGracefully(0, 1, TimeUnit.SECONDS);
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
        return ChatSocket.open(url, "T1", 7, muted::get, frames, clientGroup, clock::get, CHECK_MS);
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
    public void theProductionLoopIsOneDaemonThreadNamedCobblifyChat() throws Exception {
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
     * is still waiting, the lookup runs on the chat loop, and the upgrade still names the original host.
     */
    @Test
    public void aSlowHostLookupNeverBlocksTheCaller() throws Exception {
        SlowResolver dns = new SlowResolver();
        long t0 = System.nanoTime();
        ChatSocket s = ChatSocket.open("ws://localhost:" + serverPort() + "/ws", "T1", 7, muted::get, frames, clientGroup,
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
        ChatSocket s = ChatSocket.open("ws://localhost:" + serverPort() + "/ws", "T1", 7, muted::get, frames, clientGroup,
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
        ChatSocket s = ChatSocket.open("ws://localhost:" + serverPort() + "/ws", "T1", 7, muted::get, frames, clientGroup,
                clock::get, CHECK_MS, h -> {
                    throw new java.net.UnknownHostException(h);
                });
        awaitTrue("ended", s::ended);
        assertEquals(ChatSocket.ABNORMAL, s.closeCode());
        assertEquals(0, server.connections.get());
    }

    /** The wss engine, without network (the CHAT_TLS_PROBE test runs it against Cloudflare). */
    @Test
    public void theTlsEngineChecksTheHostNameSendsSniAndSpeaksTls12() {
        javax.net.ssl.SSLEngine e = ChatSocket.sslEngine("cobblify-chat.example.workers.dev", 443);
        assertTrue(e.getUseClientMode());
        javax.net.ssl.SSLParameters p = e.getSSLParameters();
        assertEquals("HTTPS", p.getEndpointIdentificationAlgorithm());
        assertEquals(java.util.Collections.<javax.net.ssl.SNIServerName>singletonList(
                new javax.net.ssl.SNIHostName("cobblify-chat.example.workers.dev")), p.getServerNames());
        assertEquals("cobblify-chat.example.workers.dev", e.getPeerHost());
        assertEquals(443, e.getPeerPort());
        assertEquals(java.util.Arrays.asList("TLSv1.2"), java.util.Arrays.asList(e.getEnabledProtocols()));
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

    /** A loopback WebSocket server: answers the upgrade (or a status, or nothing), records what it gets. */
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

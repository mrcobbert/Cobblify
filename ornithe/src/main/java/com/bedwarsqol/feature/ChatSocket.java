package com.bedwarsqol.feature;

import com.bedwarsqol.feature.chat.ChatLink;
import com.bedwarsqol.feature.chat.ChatUrl;
import com.bedwarsqol.stats.Tls;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.http.DefaultHttpHeaders;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketClientHandshaker13;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketVersion;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.concurrent.ScheduledFuture;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * One Cobblify Chat WebSocket on Minecraft's bundled Netty 4.0.23 (TASK C6; PLAN 2026-12-01 "ChatSocket",
 * Amendments 2, 5, 9 and 18). It never touches a Minecraft type.
 *
 * <ul>
 *   <li>One daemon event loop thread for every socket, named {@code cobblify-chat}. The host name lookup and the
 *       connect run there too, so {@link #open} never blocks its caller (the client thread).</li>
 *   <li>The pipeline is pinned: {@code [SslHandler (wss)] -> HttpClientCodec -> HttpObjectAggregator(8192) ->}
 *       a frame handler that drives a {@link WebSocketClientHandshaker13} itself (no
 *       {@code WebSocketClientProtocolHandler}, which hides close codes and pongs on this Netty, and no
 *       {@code IdleStateHandler}). The upgrade carries {@code Authorization: Bearer <ticket>}.</li>
 *   <li>{@code wss}: an engine from {@link Tls#sslContext()} (the bundled truststore) for the host and port, client
 *       mode, SNI and HTTPS endpoint identification, so a certificate for another name fails the handshake. Plain
 *       {@code ws} only to a loopback host (the local smoke relay).</li>
 *   <li>Text frames go to the {@link Listener} on the event loop. A ping is answered with a pong; every frame
 *       (pongs included) counts as a read. A close frame's code is recorded and answered with a close.</li>
 *   <li>Liveness: from the moment the channel exists, a check on the event loop every
 *       {@link ChatLink#CHECK_EVERY_MS} asks {@link ChatLink}: ping every 30 s, close as dead after 75 s without a
 *       read, close while a Rewind recording plays (and never connect while one does). An upgrade without an answer
 *       within {@link #HANDSHAKE_TIMEOUT_MS} closes too; the TCP connect has its own {@link #CONNECT_TIMEOUT_MS}.</li>
 *   <li>Every attempt ends exactly once ({@link #ended()}): with the HTTP status of a refused upgrade
 *       ({@link #refusedStatus()}), or with the close code it got, or {@link #ABNORMAL} (1006) when no close frame
 *       arrived or it never connected. The owner (ChatRelay) polls that from the client thread.</li>
 * </ul>
 * Nothing here logs the ticket or a frame's text.
 */
public final class ChatSocket {

    /** Close code when no close frame arrived (RFC 6455 1006). */
    public static final int ABNORMAL = 1006;
    /** Close frame without a status code (RFC 6455 1005). */
    public static final int NO_STATUS = 1005;
    public static final int CONNECT_TIMEOUT_MS = 10_000;
    public static final long HANDSHAKE_TIMEOUT_MS = 15_000L;
    /** Server frames are about 1 KB; anything larger is a protocol error. */
    static final int MAX_FRAME_PAYLOAD = 16 * 1024;
    private static final int MAX_HTTP_RESPONSE = 8192;
    /** See {@link #sslEngine}. */
    static final String TLS_PROTOCOL = "TLSv1.2";

    /** Text frames, on the socket's event loop. */
    public interface Listener {
        void onText(ChatSocket socket, String text);
    }

    /** A host name lookup. */
    interface Resolver {
        InetAddress resolve(String host) throws IOException;
    }

    /** The one daemon event loop, created on first use. */
    private static final class Loop {
        static final EventLoopGroup GROUP = new NioEventLoopGroup(1, r -> {
            Thread t = new Thread(r, "cobblify-chat");
            t.setDaemon(true);
            return t;
        });
    }

    private final int generation;
    private final BooleanSupplier muted;
    private final Listener listener;
    private final LongSupplier clock;

    private volatile Channel channel;
    private volatile boolean opened;
    private volatile boolean ended;
    private volatile int closeCode = ABNORMAL;
    private volatile int refusedStatus;
    private volatile boolean closedForPlayback;
    private volatile boolean closeRequested;
    private volatile int pongs;
    /** Set by the handler when a close frame arrived; read when the channel closes. */
    private volatile int receivedClose = -1;

    private ChatSocket(int generation, BooleanSupplier muted, Listener listener, LongSupplier clock) {
        this.generation = generation;
        this.muted = muted;
        this.listener = listener;
        this.clock = clock;
    }

    /**
     * Opens a socket to {@code wsUrl} ({@code wss://host/ws}, or {@code ws://} to a loopback host) with {@code ticket}
     * on the shared daemon loop. Never throws; a URL that cannot be used, or a recording playing, ends the attempt at
     * once.
     */
    public static ChatSocket open(String wsUrl, String ticket, int generation, BooleanSupplier muted,
                                  Listener listener) {
        return open(wsUrl, ticket, generation, muted, listener, null, ChatSocket::monotonicMs,
                ChatLink.CHECK_EVERY_MS, InetAddress::getByName);
    }

    /** With an event loop group, a clock and a check period (tests); a null group is the shared daemon loop. */
    static ChatSocket open(String wsUrl, String ticket, int generation, BooleanSupplier muted, Listener listener,
                           EventLoopGroup group, LongSupplier clock, long checkEveryMs) {
        return open(wsUrl, ticket, generation, muted, listener, group, clock, checkEveryMs,
                InetAddress::getByName);
    }

    /** With a host name lookup as well (tests). */
    static ChatSocket open(String wsUrl, String ticket, int generation, BooleanSupplier muted, Listener listener,
                           EventLoopGroup group, LongSupplier clock, long checkEveryMs, Resolver resolver) {
        ChatSocket s = new ChatSocket(generation, muted, listener, clock);
        if (muted.getAsBoolean()) {
            s.closedForPlayback = true;
            s.end(ABNORMAL);
            return s;
        }
        Target t = Target.of(wsUrl);
        if (t == null || ticket == null) {
            s.end(ABNORMAL);
            return s;
        }
        try {
            s.connect(t, ticket, group != null ? group : Loop.GROUP, checkEveryMs, resolver);
        } catch (RuntimeException e) { // the loop refused the task (shut down)
            DiagLog.log("chat: socket start failed " + e.getClass().getSimpleName());
            s.end(ABNORMAL);
        }
        return s;
    }

    /**
     * An attempt that has already ended, for {@code ChatRelayTest}: refused with HTTP {@code refusedStatus} when it
     * is above 0, else closed with {@code closeCode}. Set through the same {@link #refuse}/{@link #end} as a real one.
     */
    static ChatSocket endedForTest(int generation, int closeCode, int refusedStatus) {
        ChatSocket s = new ChatSocket(generation, () -> false, null, ChatSocket::monotonicMs);
        if (refusedStatus > 0) {
            s.refuse(refusedStatus);
        }
        s.end(closeCode);
        return s;
    }

    // ------------------------------------------------------------------ state (any thread)

    /** The lifecycle generation this socket was opened for. */
    public int generation() {
        return generation;
    }

    /** The upgrade completed (it may have ended since). */
    public boolean opened() {
        return opened;
    }

    /** Open now: upgraded, not ended, channel active. */
    public boolean isOpen() {
        Channel c = channel;
        return opened && !ended && c != null && c.isActive();
    }

    /** The attempt is over; {@link #refusedStatus()} or {@link #closeCode()} says how. */
    public boolean ended() {
        return ended;
    }

    /** The close code (valid once {@link #ended()} and not refused). */
    public int closeCode() {
        return closeCode;
    }

    /** The HTTP status of a refused upgrade, or 0. */
    public int refusedStatus() {
        return refusedStatus;
    }

    /** Closed (or never opened) because a Rewind recording plays. */
    public boolean closedForPlayback() {
        return closedForPlayback;
    }

    /** Sends a text frame; false when not open. */
    public boolean send(String text) {
        Channel c = channel;
        if (text == null || !isOpen() || c == null) {
            return false;
        }
        c.writeAndFlush(new TextWebSocketFrame(text));
        return true;
    }

    /** Closes the socket (a close frame 1000 first when open). The attempt then ends. */
    public void close() {
        closeRequested = true;
        Channel c = channel;
        if (c == null) {
            return;
        }
        if (isOpen()) {
            c.writeAndFlush(new CloseWebSocketFrame(1000, "")).addListener(ChannelFutureListener.CLOSE);
        } else {
            c.close();
        }
    }

    /** Sends a protocol ping now (the liveness check does this every 30 s); false when not open. */
    boolean sendPing() {
        Channel c = channel;
        if (!isOpen() || c == null) {
            return false;
        }
        c.writeAndFlush(new PingWebSocketFrame(Unpooled.EMPTY_BUFFER));
        return true;
    }

    /** Pongs received. */
    int pongs() {
        return pongs;
    }

    // ------------------------------------------------------------------ TLS

    /**
     * The client engine for {@code host}: the bundled truststore's context ({@link Tls#sslContext()}), the host and
     * port as the peer, SNI for the host, HTTPS endpoint identification, and TLS 1.2.
     *
     * <p>TLS 1.2 because the bundled Netty 4.0.23 {@code SslHandler} predates TLS 1.3: with a TLS 1.3 engine (Java 11
     * and later) its {@code decode} can stop unwrapping with bytes left in the batch ({@code assert
     * !buffer.hasRemaining() || engine.isInboundDone()} fails under {@code -ea}; without assertions those bytes are
     * skipped and the handshake stalls until it times out). Measured against {@code www.cloudflare.com} on Java 25:
     * TLS 1.3 handshakes stalled intermittently (every attempt through this socket's pipeline in one run of 15),
     * TLS 1.2 completed 10 of 10 with assertions on. Cloudflare serves TLS 1.2 with ECDHE and AES-GCM.
     */
    static SSLEngine sslEngine(String host, int port) {
        SSLContext ctx = Tls.sslContext();
        if (ctx == null) {
            throw new IllegalStateException("no TLS context");
        }
        SSLEngine engine = ctx.createSSLEngine(host, port);
        engine.setUseClientMode(true);
        for (String p : engine.getSupportedProtocols()) {
            if (TLS_PROTOCOL.equals(p)) {
                engine.setEnabledProtocols(new String[]{TLS_PROTOCOL});
                break;
            }
        }
        SSLParameters p = engine.getSSLParameters();
        p.setEndpointIdentificationAlgorithm("HTTPS");
        p.setServerNames(Collections.<SNIServerName>singletonList(new SNIHostName(host)));
        engine.setSSLParameters(p);
        return engine;
    }

    // ------------------------------------------------------------------ connect

    /** The parts of a usable socket URL. */
    static final class Target {
        final URI uri;
        final String host;
        final int port;
        final boolean tls;

        private Target(URI uri, String host, int port, boolean tls) {
            this.uri = uri;
            this.host = host;
            this.port = port;
            this.tls = tls;
        }

        /** {@code wss://host[:port]/path}, or {@code ws://} to a loopback host; otherwise null. */
        static Target of(String url) {
            if (url == null) {
                return null;
            }
            URI u;
            try {
                u = new URI(url.trim());
            } catch (Exception e) {
                return null;
            }
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            String host = u.getHost();
            if (host == null || host.isEmpty() || u.getRawUserInfo() != null) {
                return null;
            }
            boolean tls = scheme.equals("wss");
            if (!tls && !(scheme.equals("ws") && ChatUrl.isLoopback(host))) {
                return null;
            }
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            int port = u.getPort() >= 0 ? u.getPort() : tls ? 443 : 80;
            return new Target(u, host, port, tls);
        }
    }

    /**
     * Starts the attempt on the event loop and returns at once: the host name lookup blocks (Netty 4.0 has no
     * resolver of its own, and {@code Bootstrap.connect(host, port)} looks the name up on the calling thread), so it
     * must never run on the caller, which is the client thread. The lookup and the connect run as one task on the
     * chat loop; TLS (SNI, endpoint identification) and the upgrade's {@code Host} still use the URL's host name. A
     * {@link #close()} that arrives before the channel exists is seen before and after the lookup, and once the
     * channel is assigned.
     */
    private void connect(final Target t, final String ticket, EventLoopGroup group, final long checkEveryMs,
                         final Resolver resolver) {
        final EventLoop loop = group.next();
        loop.execute(new Runnable() {
            @Override
            public void run() {
                if (closeRequested) {
                    end(ABNORMAL);
                    return;
                }
                InetAddress address;
                try {
                    address = resolver.resolve(t.host);
                } catch (IOException | RuntimeException e) {
                    DiagLog.log("chat: lookup failed " + e.getClass().getSimpleName());
                    end(ABNORMAL);
                    return;
                }
                if (closeRequested || address == null) {
                    end(ABNORMAL);
                    return;
                }
                try {
                    start(t, ticket, loop, checkEveryMs, new InetSocketAddress(address, t.port));
                } catch (RuntimeException e) {
                    DiagLog.log("chat: socket start failed " + e.getClass().getSimpleName());
                    end(ABNORMAL);
                }
            }
        });
    }

    /** Event loop: the connect to the looked-up address. */
    private void start(final Target t, String ticket, EventLoop loop, final long checkEveryMs,
                       InetSocketAddress address) {
        HttpHeaders headers = new DefaultHttpHeaders();
        headers.add("Authorization", "Bearer " + ticket);
        final WebSocketClientHandshaker13 handshaker = new WebSocketClientHandshaker13(t.uri, WebSocketVersion.V13,
                null, false, headers, MAX_FRAME_PAYLOAD);
        Bootstrap b = new Bootstrap()
                .group(loop)
                .channel(NioSocketChannel.class)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MS)
                .option(ChannelOption.TCP_NODELAY, true)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        FrameHandler frames = new FrameHandler(handshaker, new ChatLink(clock.getAsLong()));
                        if (t.tls) {
                            ch.pipeline().addLast("ssl", new SslHandler(sslEngine(t.host, t.port)));
                        }
                        ch.pipeline().addLast("http", new HttpClientCodec());
                        ch.pipeline().addLast("aggregator", new HttpObjectAggregator(MAX_HTTP_RESPONSE));
                        ch.pipeline().addLast("chat", frames);
                        frames.startChecks(ch, checkEveryMs);
                    }
                });
        ChannelFuture f = b.connect(address);
        channel = f.channel();
        if (closeRequested) {
            f.channel().close(); // close() ran before the channel was assigned and found none
        }
        f.channel().closeFuture().addListener(new ChannelFutureListener() {
            @Override
            public void operationComplete(ChannelFuture future) {
                int code = receivedClose;
                end(code >= 0 ? code : ABNORMAL);
            }
        });
        f.addListener(new ChannelFutureListener() {
            @Override
            public void operationComplete(ChannelFuture future) {
                if (!future.isSuccess()) {
                    future.channel().close();
                    end(ABNORMAL);
                } else if (closeRequested) {
                    future.channel().close();
                }
            }
        });
    }

    /** Ends the attempt once; the first outcome wins. */
    private synchronized void end(int code) {
        if (ended) {
            return;
        }
        if (refusedStatus == 0) {
            closeCode = code;
        }
        ended = true;
    }

    private static long monotonicMs() {
        return System.nanoTime() / 1_000_000L;
    }

    // ------------------------------------------------------------------ the handler (event loop only)

    private final class FrameHandler extends SimpleChannelInboundHandler<Object> {
        private final WebSocketClientHandshaker13 handshaker;
        private final ChatLink link;
        private final long createdAt;
        private ScheduledFuture<?> checks;

        FrameHandler(WebSocketClientHandshaker13 handshaker, ChatLink link) {
            this.handshaker = handshaker;
            this.link = link;
            this.createdAt = clock.getAsLong();
        }

        /** Liveness from channel creation, on the channel's own loop. */
        void startChecks(final Channel ch, long everyMs) {
            checks = ch.eventLoop().scheduleAtFixedRate(new Runnable() {
                @Override
                public void run() {
                    check(ch);
                }
            }, everyMs, everyMs, TimeUnit.MILLISECONDS);
            ch.closeFuture().addListener(new ChannelFutureListener() {
                @Override
                public void operationComplete(ChannelFuture future) {
                    if (checks != null) {
                        checks.cancel(false);
                    }
                }
            });
        }

        private void check(Channel ch) {
            if (!ch.isOpen()) {
                return;
            }
            long now = clock.getAsLong();
            boolean isMuted;
            try {
                isMuted = muted.getAsBoolean();
            } catch (RuntimeException e) {
                isMuted = false;
            }
            if (!handshaker.isHandshakeComplete()) {
                if (isMuted) {
                    closedForPlayback = true;
                    ch.close();
                } else if (now - createdAt > HANDSHAKE_TIMEOUT_MS) {
                    DiagLog.log("chat: handshake timeout");
                    ch.close();
                }
                return;
            }
            switch (link.check(now, isMuted)) {
                case PING:
                    ch.writeAndFlush(new PingWebSocketFrame(Unpooled.EMPTY_BUFFER));
                    break;
                case DEAD:
                    DiagLog.log("chat: link dead");
                    ch.close();
                    break;
                case MUTED:
                    closedForPlayback = true;
                    ch.writeAndFlush(new CloseWebSocketFrame(1000, "")).addListener(ChannelFutureListener.CLOSE);
                    break;
                default:
                    break;
            }
        }

        @Override
        public void channelActive(ChannelHandlerContext ctx) throws Exception {
            handshaker.handshake(ctx.channel());
            super.channelActive(ctx);
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Object msg) {
            link.onRead(clock.getAsLong());
            if (!handshaker.isHandshakeComplete()) {
                if (!(msg instanceof FullHttpResponse)) {
                    ctx.close();
                    return;
                }
                FullHttpResponse res = (FullHttpResponse) msg;
                int status = res.getStatus().code();
                if (status != 101) {
                    refuse(status);
                    ctx.close();
                    return;
                }
                try {
                    handshaker.finishHandshake(ctx.channel(), res);
                } catch (RuntimeException e) {
                    DiagLog.log("chat: upgrade rejected " + e.getClass().getSimpleName());
                    ctx.close();
                    return;
                }
                opened = true;
                if (closeRequested) {
                    close();
                }
                return;
            }
            if (!(msg instanceof WebSocketFrame)) {
                return;
            }
            if (msg instanceof TextWebSocketFrame) {
                String text = ((TextWebSocketFrame) msg).text();
                try {
                    listener.onText(ChatSocket.this, text);
                } catch (RuntimeException e) {
                    DiagLog.log("chat: listener failed " + e.getClass().getSimpleName());
                }
            } else if (msg instanceof PingWebSocketFrame) {
                ctx.writeAndFlush(new PongWebSocketFrame(((PingWebSocketFrame) msg).content().retain()));
            } else if (msg instanceof PongWebSocketFrame) {
                pongs++;
            } else if (msg instanceof CloseWebSocketFrame) {
                int code = ((CloseWebSocketFrame) msg).statusCode();
                receivedClose = code > 0 ? code : NO_STATUS;
                CloseWebSocketFrame reply = code > 0 ? new CloseWebSocketFrame(code, "") : new CloseWebSocketFrame();
                ctx.writeAndFlush(reply).addListener(ChannelFutureListener.CLOSE);
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            DiagLog.log("chat: socket error " + cause.getClass().getSimpleName());
            ctx.close();
        }
    }

    private synchronized void refuse(int status) {
        if (!ended && refusedStatus == 0) {
            refusedStatus = status;
        }
    }
}

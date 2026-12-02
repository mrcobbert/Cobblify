package com.bedwarsqol.feature;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.ssl.SslHandler;
import com.bedwarsqol.stats.Tls;
import io.netty.util.concurrent.Future;
import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * {@link ChatSocket}'s TLS setup against a real Cloudflare edge (PLAN 2026-12-01 Amendment 2; O7). Runs only with
 * {@code CHAT_TLS_PROBE=1} (it needs outbound network), with {@code --rerun}:
 * <ul>
 *   <li>the engine from {@link ChatSocket#sslEngine} (the bundled truststore through {@code Tls.sslContext()}, client
 *       mode, SNI, HTTPS endpoint identification, TLS 1.2) completes handshakes with {@code www.cloudflare.com:443}
 *       (Gradle runs tests with assertions on, so Netty 4.0.23's TLS 1.3 unwrap assertion would fail this);</li>
 *   <li>the same setup expecting another host name fails the handshake on the certificate's name, against a server
 *       that presents its own valid certificate ({@code www.google.com}, which a control engine without the name
 *       check accepts);</li>
 *   <li>the whole socket reaches the edge over {@code wss} and gets an HTTP answer to its upgrade.</li>
 * </ul>
 */
public class ChatSocketTlsProbeTest {

    private static final String HOST = "www.cloudflare.com";
    /**
     * The spoofing server of the mismatch test: it answers an unknown SNI with its own valid certificate (Cloudflare
     * aborts such a handshake instead, which would prove nothing about the name check).
     */
    private static final String MISMATCH_HOST = "www.google.com";
    private static NioEventLoopGroup group;

    @BeforeClass
    public static void probe() {
        Assume.assumeTrue("CHAT_TLS_PROBE is not 1", "1".equals(System.getenv("CHAT_TLS_PROBE")));
        group = new NioEventLoopGroup(1);
    }

    @AfterClass
    public static void stop() {
        if (group != null) {
            group.shutdownGracefully(0, 1, TimeUnit.SECONDS);
        }
    }

    /** The first error the probe channel saw, for the failure message. */
    private static final AtomicReference<Throwable> ERROR = new AtomicReference<Throwable>();

    /** Connects to {@link #HOST}:443 with {@code engine} and returns the TLS handshake's outcome. */
    private static Future<Channel> handshake(final SSLEngine engine) throws InterruptedException {
        return handshake(HOST, engine);
    }

    /** Connects to {@code host}:443 with {@code engine} and returns the TLS handshake's outcome. */
    private static Future<Channel> handshake(String host, final SSLEngine engine) throws InterruptedException {
        ERROR.set(null);
        final SslHandler ssl = new SslHandler(engine);
        Channel ch = new Bootstrap().group(group).channel(NioSocketChannel.class)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel c) {
                        c.pipeline().addLast(ssl, new ChannelInboundHandlerAdapter() {
                            @Override
                            public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                                ERROR.compareAndSet(null, cause);
                                ctx.close();
                            }
                        });
                    }
                }).connect(host, 443).sync().channel();
        Future<Channel> f = ssl.handshakeFuture();
        assertTrue("handshake finished in time", f.await(20, TimeUnit.SECONDS));
        ch.close();
        return f;
    }

    @Test
    public void theEngineIsAClientWithSniAndHostnameVerification() {
        SSLEngine e = ChatSocket.sslEngine(HOST, 443);
        assertTrue(e.getUseClientMode());
        SSLParameters p = e.getSSLParameters();
        assertEquals("HTTPS", p.getEndpointIdentificationAlgorithm());
        List<SNIServerName> names = p.getServerNames();
        assertEquals(Collections.<SNIServerName>singletonList(new SNIHostName(HOST)), names);
        assertEquals(HOST, e.getPeerHost());
        assertEquals(443, e.getPeerPort());
        assertArrayEquals("TLS 1.2 only: the bundled Netty's SslHandler predates TLS 1.3",
                new String[]{ChatSocket.TLS_PROTOCOL}, e.getEnabledProtocols());
    }

    @Test
    public void handshakesWithCloudflareThroughTheBundledTruststore() throws Exception {
        // Several in a row: the TLS 1.3 stall this setup avoids was intermittent.
        for (int i = 0; i < 5; i++) {
            SSLEngine e = ChatSocket.sslEngine(HOST, 443);
            Future<Channel> f = handshake(e);
            assertTrue("handshake " + i + " failed: " + f.cause() + " / " + ERROR.get(), f.isSuccess());
            assertEquals("TLSv1.2", e.getSession().getProtocol());
        }
    }

    @Test
    public void aCertificateForAnotherNameFailsTheHandshake() throws Exception {
        // The DNS-spoof case: the server shows a valid certificate, but for another name than the one expected.
        String expected = "cobblify-chat.example.invalid";
        // Control: the same engine without the host name check (set up from scratch: the JDK keeps HTTPS once set).
        SSLEngine control = Tls.sslContext().createSSLEngine(expected, 443);
        control.setUseClientMode(true);
        control.setEnabledProtocols(new String[]{ChatSocket.TLS_PROTOCOL});
        Future<Channel> accepted = handshake(MISMATCH_HOST, control);
        assertTrue("control: without host name checks the other name's certificate is accepted: " + accepted.cause()
                + " / " + ERROR.get(), accepted.isSuccess());

        Future<Channel> f = handshake(MISMATCH_HOST, ChatSocket.sslEngine(expected, 443));
        assertFalse("a mismatched host name must fail", f.isSuccess());
        String chain = "";
        for (Throwable t = ERROR.get() != null ? ERROR.get() : f.cause(); t != null; t = t.getCause()) {
            chain += t + " | ";
        }
        assertTrue("it fails on the certificate's name: " + chain, chain.contains("No subject alternative"));
    }

    @Test
    public void theWholeSocketGetsAnHttpAnswerOverWss() throws Exception {
        ChatSocket s = ChatSocket.open("wss://" + HOST + "/ws", "probe", 1, () -> false, (sock, text) -> { });
        long end = System.currentTimeMillis() + 30_000;
        while (!s.ended() && System.currentTimeMillis() < end) {
            Thread.sleep(20);
        }
        assertTrue("ended", s.ended());
        assertTrue("an HTTP status came back through TLS (got close " + s.closeCode() + ")", s.refusedStatus() > 0);
    }
}

package com.bedwarsqol.feature;

import com.bedwarsqol.stats.Tls;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@link ChatSocket}'s TLS setup against a real Cloudflare edge (PLAN 2026-12-01 Amendment 2; O7; PLAN 2026-12-02
 * "ChatSocket on JDK sockets"). Runs only with {@code CHAT_TLS_PROBE=1} (it needs outbound network), with
 * {@code --rerun}:
 * <ul>
 *   <li>the socket from {@link ChatSocket#tlsSocket} (the bundled truststore through {@code Tls.sslContext()}, client
 *       mode, SNI, HTTPS endpoint identification, the JDK's default versions) completes handshakes with
 *       {@code www.cloudflare.com:443};</li>
 *   <li>the same setup expecting another host name fails the handshake on the certificate's name, against a server
 *       that presents its own valid certificate ({@code www.google.com}, which a control socket without the name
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
    private static final int TIMEOUT_MS = 20_000;

    @BeforeClass
    public static void probe() {
        Assume.assumeTrue("CHAT_TLS_PROBE is not 1", "1".equals(System.getenv("CHAT_TLS_PROBE")));
    }

    /** A TCP connection to {@code host}:443 with a read timeout. */
    private static Socket connect(String host) throws IOException {
        Socket raw = new Socket();
        raw.setSoTimeout(TIMEOUT_MS);
        raw.connect(new InetSocketAddress(host, 443), TIMEOUT_MS);
        return raw;
    }

    @Test
    public void handshakesWithCloudflareThroughTheBundledTruststoreWithSniAndHostnameVerification() throws Exception {
        for (int i = 0; i < 5; i++) {
            try (SSLSocket s = ChatSocket.tlsSocket(connect(HOST), HOST, 443)) {
                SSLParameters p = s.getSSLParameters();
                assertTrue(s.getUseClientMode());
                assertEquals("HTTPS", p.getEndpointIdentificationAlgorithm());
                assertEquals(Collections.<SNIServerName>singletonList(new SNIHostName(HOST)), p.getServerNames());
                s.startHandshake();
                String protocol = s.getSession().getProtocol();
                assertTrue("handshake " + i + " negotiated " + protocol,
                        protocol.equals("TLSv1.3") || protocol.equals("TLSv1.2"));
                System.out.println("probe handshake " + i + ": " + protocol + " " + s.getSession().getCipherSuite());
            }
        }
    }

    @Test
    public void aCertificateForAnotherNameFailsTheHandshake() throws Exception {
        // The DNS-spoof case: the server shows a valid certificate, but for another name than the one expected.
        String expected = "cobblify-chat.example.invalid";
        // Control: the same truststore and peer name without the host name check.
        try (SSLSocket control = (SSLSocket) Tls.sslContext().getSocketFactory()
                .createSocket(connect(MISMATCH_HOST), expected, 443, true)) {
            control.startHandshake();
        }

        try (SSLSocket s = ChatSocket.tlsSocket(connect(MISMATCH_HOST), expected, 443)) {
            s.startHandshake();
            fail("a mismatched host name must fail the handshake");
        } catch (IOException e) {
            String chain = "";
            for (Throwable t = e; t != null; t = t.getCause()) {
                chain += t + " | ";
            }
            assertTrue("it fails on the certificate's name: " + chain, chain.contains("No subject alternative"));
        }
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
        System.out.println("probe wss upgrade answered HTTP " + s.refusedStatus());
    }
}

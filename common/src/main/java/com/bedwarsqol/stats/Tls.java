package com.bedwarsqol.stats;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.security.KeyStore;
import java.security.NoSuchAlgorithmException;

/**
 * Backs the mod's outbound HTTPS calls with a bundled, up-to-date CA truststore.
 *
 * Some launchers (e.g. Mojang's bundled {@code jre-legacy}) ship a very old Java 8 whose
 * {@code cacerts} contains expired CA certificates, which makes the TLS handshake fail with
 * {@code CertificateExpiredException: NotAfter: ...} when contacting Cloudflare/Mojang/Hypixel.
 * Pointing our connections at a current CA set fixes that without the user touching their Java.
 *
 * This is full certificate validation against a real, current CA set — not a trust-all hack.
 * If the bundled store can't be loaded for any reason we silently fall back to the JVM default.
 */
public final class Tls {

    private static final String RESOURCE = "/bedwarsqol/cacerts";

    private static volatile SSLContext context;
    private static volatile SSLSocketFactory factory;
    private static volatile boolean failed;

    private Tls() {}

    /** Applies the bundled truststore to an HTTPS connection. No-op on plain HTTP or if unavailable. */
    public static void apply(HttpURLConnection conn) {
        if (!(conn instanceof HttpsURLConnection)) return;
        SSLSocketFactory f = socketFactory();
        if (f != null) ((HttpsURLConnection) conn).setSSLSocketFactory(f);
    }

    /**
     * The context {@link #apply} uses, for TLS outside {@code HttpURLConnection} (the chat WebSocket's
     * {@code SslHandler}): the bundled-truststore context, built once, or the JVM default context when the bundled
     * store cannot be loaded (the same fallback {@code apply} has).
     */
    public static SSLContext sslContext() {
        SSLContext c = bundled();
        return c != null ? c : jvmDefault();
    }

    /** The cached factory of the bundled context, or null when it could not be built. */
    static SSLSocketFactory socketFactory() {
        bundled();
        return factory;
    }

    /** The context built from {@code resource}, or the JVM default when that fails (tests of the fallback). */
    static SSLContext contextOrDefault(String resource) {
        try {
            return build(resource);
        } catch (Throwable t) {
            return jvmDefault();
        }
    }

    private static SSLContext bundled() {
        if (context != null || failed) return context;
        synchronized (Tls.class) {
            if (context != null || failed) return context;
            try {
                SSLContext c = build(RESOURCE);
                factory = c.getSocketFactory();
                context = c;
            } catch (Throwable t) {
                failed = true; // fall back to the JVM default truststore
            }
            return context;
        }
    }

    private static SSLContext jvmDefault() {
        try {
            return SSLContext.getDefault();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("no default SSLContext", e); // every JVM has one
        }
    }

    private static SSLContext build(String resource) throws Exception {
        KeyStore ks = load(resource);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, tmf.getTrustManagers(), null);
        return ctx;
    }

    private static KeyStore load(String resource) throws Exception {
        char[] pw = "changeit".toCharArray();
        Exception last = null;
        // The bundled file is JKS; PKCS12 is a fallback in case it is ever swapped out.
        for (String type : new String[] {"JKS", "PKCS12"}) {
            try (InputStream in = Tls.class.getResourceAsStream(resource)) {
                if (in == null) throw new Exception("bundled cacerts resource missing");
                KeyStore ks = KeyStore.getInstance(type);
                ks.load(in, pw);
                return ks;
            } catch (Exception e) {
                last = e;
            }
        }
        throw last != null ? last : new Exception("cannot load bundled truststore");
    }
}

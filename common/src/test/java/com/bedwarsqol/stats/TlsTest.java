package com.bedwarsqol.stats;

import org.junit.Test;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import java.net.URL;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;

/**
 * {@link Tls#sslContext()} (PLAN 2026-12-01 Amendments 2 and 28): the bundled-truststore context that {@code apply}
 * uses, built once, or the JVM default context when the bundle cannot be loaded.
 */
public class TlsTest {

    @Test
    public void theContextIsBuiltOnceFromTheBundledStore() throws Exception {
        SSLContext c = Tls.sslContext();
        assertNotNull(c);
        assertSame(c, Tls.sslContext());
        assertNotSame("the bundled store loads in tests", SSLContext.getDefault(), c);
    }

    @Test
    public void applyUsesTheSameContextsFactory() throws Exception {
        HttpsURLConnection a = (HttpsURLConnection) new URL("https://127.0.0.1:9/").openConnection();
        HttpsURLConnection b = (HttpsURLConnection) new URL("https://127.0.0.1:9/").openConnection();
        Tls.apply(a);
        Tls.apply(b);
        assertSame(a.getSSLSocketFactory(), b.getSSLSocketFactory());
        assertSame("the factory of the context sslContext() returns", Tls.socketFactory(), a.getSSLSocketFactory());
    }

    @Test
    public void aStoreThatCannotLoadFallsBackToTheJvmDefault() throws Exception {
        assertSame(SSLContext.getDefault(), Tls.contextOrDefault("/bedwarsqol/no-such-cacerts"));
        assertNotSame(SSLContext.getDefault(), Tls.contextOrDefault("/bedwarsqol/cacerts"));
    }
}

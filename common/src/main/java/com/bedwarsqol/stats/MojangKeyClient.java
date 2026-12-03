package com.bedwarsqol.stats;

import com.bedwarsqol.feature.chat.MojangKeys;
import com.bedwarsqol.feature.chat.PlayerKeys;
import com.bedwarsqol.rewind.watch.PlaybackGate;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.HttpRetryException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Mojang's two requests for the Cobblify Chat sign-in (TASK 2026-12-02 S2, S4; PLAN rev 2 Amendments 1, 2, 6, 7):
 * <ul>
 *   <li>{@code POST https://api.minecraftservices.com/player/certificates} with the player's access token as a
 *       bearer token: the player's chat key pair and Mojang's signature over it. The token is used nowhere else.</li>
 *   <li>{@code GET https://sessionserver.mojang.com/session/minecraft/profile/<uuid>?unsigned=false}: the signed
 *       {@code textures} property that names the account.</li>
 * </ul>
 * Both URLs are fixed constants; only tests reach other hosts, through the package-private constructor. Every
 * connection uses the bundled truststore ({@link Tls#apply}), refuses redirects, times out after 5 s, reads at most
 * 8 KB, and runs under the permit {@link ChatAuthClient} hands in: attached, and re-checked before the request starts.
 * This class never takes or ends a permit of its own, so Rewind entry aborts the one permit that covers the whole
 * sign-in. Certificate 401/403 is refused (the account cannot get chat keys); every other failure is unavailable.
 * Nothing here logs except {@link PlayerKeys}' self-check lines; each failure carries a short reason (which request,
 * its HTTP status or exception class, or {@code blank token} / {@code bad uuid}) that {@link ChatAuthClient.Result}
 * shows in the sign-in's one log line.
 */
public final class MojangKeyClient {

    static final String CERTIFICATES_URL = "https://api.minecraftservices.com/player/certificates";
    static final String PROFILE_URL = "https://sessionserver.mojang.com/session/minecraft/profile/";

    private static final int TIMEOUT_MS = 5000;
    private static final int MAX_BODY_CHARS = 8192;
    private static final Pattern UUID_HEX = Pattern.compile("[0-9a-f]{32}");

    private final String certificatesUrl;
    private final String profileUrl;

    public MojangKeyClient() {
        this(CERTIFICATES_URL, PROFILE_URL);
    }

    /** Local servers in tests. */
    MojangKeyClient(String certificatesUrl, String profileUrl) {
        this.certificatesUrl = certificatesUrl;
        this.profileUrl = profileUrl;
    }

    String certificatesUrl() {
        return certificatesUrl;
    }

    String profileUrl() {
        return profileUrl;
    }

    /**
     * The sign-in prover for the account {@code uuid}: a cached certificate while it is fresh, else one fetched with
     * {@code token} (read only then) and cached; the signed profile, fetched every time; then {@link PlayerKeys#proof}
     * with its self-check against {@code keys}, logged to {@code log}. {@code wallClock} is epoch ms (the certificate's
     * times are).
     */
    public ChatAuthClient.Prover prover(final String uuid, final Supplier<String> token, final PlayerKeys.Cache cache,
                                        final MojangKeys keys, final Consumer<String> log,
                                        final LongSupplier wallClock) {
        return (nonceHex, permit) -> {
            if (uuid == null || !UUID_HEX.matcher(uuid).matches()) {
                throw new ChatAuthClient.ProofException(true, "bad uuid");
            }
            PlayerKeys.Certificate cert = cache.get(uuid, wallClock.getAsLong());
            if (cert != null) {
                log.accept("chat: key cached");
            } else {
                cert = PlayerKeys.parse(certificate(token.get(), permit), log);
                if (cert == null) {
                    throw new ChatAuthClient.ProofException(false, "certificate malformed");
                }
                cache.put(uuid, cert);
            }
            return PlayerKeys.proof(cert, uuid, nonceHex, profile(uuid, permit), keys, log);
        };
    }

    /** The {@code /player/certificates} response body. */
    public String certificate(String token, PlaybackGate.Permit permit)
            throws ChatAuthClient.ProofException, PlaybackGate.PlaybackMutedException {
        if (token == null || token.trim().isEmpty()) {
            throw new ChatAuthClient.ProofException(true, "blank token");
        }
        return request("certificate", certificatesUrl, token, permit);
    }

    /** The session server's signed profile for {@code uuid} (32 lower-case hex). */
    public String profile(String uuid, PlaybackGate.Permit permit)
            throws ChatAuthClient.ProofException, PlaybackGate.PlaybackMutedException {
        if (uuid == null || !UUID_HEX.matcher(uuid).matches()) {
            throw new ChatAuthClient.ProofException(false, "bad uuid");
        }
        return request("profile", profileUrl + uuid + "?unsigned=false", null, permit);
    }

    /**
     * A POST with the bearer token when {@code token} is set, else a GET. 200 gives the body; anything else throws,
     * with a short reason for the sign-in's log line: {@code which} (certificate or profile), then the HTTP status or
     * the exception's class name. Never the URL, token or body.
     */
    private static String request(String which, String url, String token, PlaybackGate.Permit permit)
            throws ChatAuthClient.ProofException, PlaybackGate.PlaybackMutedException {
        HttpURLConnection conn = null;
        try {
            permit.check();
            conn = (HttpURLConnection) new URL(url).openConnection();
            permit.attach(conn);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "Cobblify");
            Tls.apply(conn);
            if (token != null) {
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Authorization", "Bearer " + token);
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(0);
            } else {
                conn.setRequestMethod("GET");
            }
            permit.check();
            if (token != null) {
                OutputStream os = conn.getOutputStream();
                os.close();
            }
            int status;
            try {
                status = conn.getResponseCode();
            } catch (HttpRetryException e) {
                status = e.responseCode();
            }
            if (status == 200) {
                String body = read(conn.getInputStream());
                if (body == null) {
                    throw new ChatAuthClient.ProofException(false, which + " body too large");
                }
                return body;
            }
            boolean refused = token != null && (status == 401 || status == 403);
            throw new ChatAuthClient.ProofException(refused, which + " HTTP " + status);
        } catch (IOException e) {
            IOException f = permit.failure(e);
            if (f instanceof PlaybackGate.PlaybackMutedException) {
                throw (PlaybackGate.PlaybackMutedException) f;
            }
            throw new ChatAuthClient.ProofException(false, which + " " + e.getClass().getSimpleName());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** At most {@link #MAX_BODY_CHARS}; a longer body is null. */
    private static String read(InputStream in) throws IOException {
        if (in == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(1024);
        Reader r = new InputStreamReader(in, StandardCharsets.UTF_8);
        try {
            char[] buf = new char[1024];
            int n;
            while ((n = r.read(buf)) != -1) {
                sb.append(buf, 0, n);
                if (sb.length() > MAX_BODY_CHARS) {
                    return null;
                }
            }
        } finally {
            r.close();
        }
        return sb.toString();
    }
}

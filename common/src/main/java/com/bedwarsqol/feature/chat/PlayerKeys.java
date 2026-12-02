package com.bedwarsqol.feature.chat;

import com.bedwarsqol.stats.ChatAuthClient;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The Cobblify Chat sign-in proof from the player's Mojang chat key (TASK 2026-12-02 S2, S3; PLAN rev 2 Amendments 3,
 * 5, 6). Pure Java: no network, no Minecraft.
 *
 * <ul>
 *   <li>{@link #parse} reads a {@code POST https://api.minecraftservices.com/player/certificates} response:
 *       {@code keyPair.privateKey} (PEM labelled "RSA PRIVATE KEY", PKCS#8 inside), {@code keyPair.publicKey} (PEM
 *       labelled "RSA PUBLIC KEY", X.509 inside), {@code publicKeySignatureV2}, ISO {@code expiresAt} and
 *       {@code refreshedAfter} (truncated to the millisecond, as Minecraft signs them).</li>
 *   <li>{@link #proof} signs {@code "cobblify-chat-auth:" + nonceHex + ":" + uuid} with SHA256withRSA and takes the
 *       signed {@code textures} property from the session server's profile, giving the {@code /auth/finish} fields.
 *       Before that it self-checks every stage against Mojang's keys and logs one {@code ok|failed} line per stage
 *       (keySig, local sign-then-verify, textures signature, profileId), then a summary, so the live test shows which
 *       stage a real account fails at. A failed self-check still sends: the relay decides.</li>
 * </ul>
 * The private key lives only in a {@link Certificate} in memory: never logged, persisted or sent. Log lines carry no
 * key material, name, UUID or nonce.
 */
public final class PlayerKeys {

    /** Domain separation for the proof signature (the relay's {@code CHALLENGE_PREFIX}). */
    public static final String CHALLENGE_PREFIX = "cobblify-chat-auth:";
    /** Without {@code refreshedAfter}, and at the latest, a certificate is replaced this long before it expires. */
    public static final long REFRESH_BEFORE_EXPIRY_MS = 3600_000L;

    private static final Pattern PEM = Pattern.compile("-----BEGIN [A-Z0-9 ]+-----(.*?)-----END [A-Z0-9 ]+-----",
            Pattern.DOTALL);
    private static final Pattern UUID_HEX = Pattern.compile("[0-9a-f]{32}");

    private PlayerKeys() {}

    /** A parsed player certificate. Its {@link #toString} shows no key material. */
    public static final class Certificate {
        private final PrivateKey privateKey;
        private final PublicKey publicKey;
        private final byte[] der;
        private final long expiresAt;
        private final long refreshedAfter;
        private final String keySig;

        Certificate(PrivateKey privateKey, PublicKey publicKey, byte[] der, long expiresAt, long refreshedAfter,
                    String keySig) {
            this.privateKey = privateKey;
            this.publicKey = publicKey;
            this.der = der;
            this.expiresAt = expiresAt;
            this.refreshedAfter = refreshedAfter;
            this.keySig = keySig;
        }

        /** {@code expiresAt}, epoch ms. */
        public long expiresAt() {
            return expiresAt;
        }

        /** {@code refreshedAfter}, epoch ms, or -1 when the response had none. */
        public long refreshedAfter() {
            return refreshedAfter;
        }

        /** Reused before this epoch ms: {@code refreshedAfter}, but never later than an hour before expiry. */
        public long reuseUntil() {
            long latest = expiresAt - REFRESH_BEFORE_EXPIRY_MS;
            return refreshedAfter > 0 ? Math.min(refreshedAfter, latest) : latest;
        }

        /** The public key as the relay gets it: standard base64 of the X.509 DER. */
        public String keyBase64() {
            return Base64.getEncoder().encodeToString(der);
        }

        /** Mojang's {@code publicKeySignatureV2}, canonical base64. */
        public String keySig() {
            return keySig;
        }

        @Override
        public String toString() {
            return "PlayerKeys.Certificate(expiresAt=" + expiresAt + ")";
        }
    }

    /**
     * Certificates by session UUID, reused until {@link Certificate#reuseUntil} (PLAN rev 2 Amendment 6). One per
     * account, so an in-game account switch never reuses another account's key. Thread-safe: the sign-in thread
     * fills it, the client thread drops it when the relay refuses the key.
     */
    public static final class Cache {
        private String uuid;
        private Certificate certificate;

        /** The cached certificate for {@code uuid} while {@code nowEpochMs} is before its reuse limit, else null. */
        public synchronized Certificate get(String uuid, long nowEpochMs) {
            if (certificate == null || uuid == null || !uuid.equals(this.uuid)) {
                return null;
            }
            return nowEpochMs < certificate.reuseUntil() ? certificate : null;
        }

        public synchronized void put(String uuid, Certificate c) {
            this.uuid = uuid;
            this.certificate = c;
        }

        /** Forget it (the relay refused the key with {@code key} or {@code key-expired}). */
        public synchronized void drop() {
            uuid = null;
            certificate = null;
        }
    }

    /** The certificate in a {@code /player/certificates} response, or null when anything is missing or malformed. */
    public static Certificate parse(String json, Consumer<String> log) {
        Certificate c = null;
        try {
            c = parseOrThrow(json);
        } catch (Exception e) {
            c = null;
        }
        log.accept("chat: key parse " + (c != null ? "ok" : "failed"));
        return c;
    }

    private static Certificate parseOrThrow(String json) throws Exception {
        JsonObject o = object(json);
        JsonObject pair = o == null ? null : obj(o, "keyPair");
        String priv = pair == null ? null : str(pair, "privateKey");
        String pub = pair == null ? null : str(pair, "publicKey");
        String sig = str(o, "publicKeySignatureV2");
        String expires = str(o, "expiresAt");
        if (priv == null || pub == null || sig == null || expires == null) {
            return null;
        }
        String refreshed = str(o, "refreshedAfter");
        KeyFactory rsa = KeyFactory.getInstance("RSA");
        PrivateKey privateKey = rsa.generatePrivate(new PKCS8EncodedKeySpec(pem(priv)));
        byte[] der = pem(pub);
        PublicKey publicKey = rsa.generatePublic(new X509EncodedKeySpec(der));
        long expiresAt = Instant.parse(expires).toEpochMilli();
        long refreshedAfter = refreshed == null ? -1L : Instant.parse(refreshed).toEpochMilli();
        return new Certificate(privateKey, publicKey, publicKey.getEncoded(), expiresAt, refreshedAfter,
                canonical(sig));
    }

    /** The challenge the certificate key signs. */
    public static String challenge(String nonceHex, String uuid) {
        return CHALLENGE_PREFIX + nonceHex + ":" + uuid;
    }

    /**
     * The proof for {@code nonceHex}, from {@code cert} and the session server's {@code profileJson} for
     * {@code uuid}, after the logged self-check against {@code keys}.
     *
     * @throws ChatAuthClient.ProofException (unavailable) with no certificate, no usable {@code textures} property, or
     *                                       when signing fails
     */
    public static ChatAuthClient.Proof proof(Certificate cert, String uuid, String nonceHex, String profileJson,
                                             MojangKeys keys, Consumer<String> log)
            throws ChatAuthClient.ProofException {
        if (cert == null) {
            throw new ChatAuthClient.ProofException(false, "no certificate");
        }
        boolean keySigOk = keySigValid(uuid, cert.expiresAt, cert.der, cert.keySig, keys.certificate());
        log.accept("chat: key check keySig " + (keySigOk ? "ok" : "failed"));

        String sig;
        boolean signOk;
        try {
            byte[] challenge = challenge(nonceHex, uuid).getBytes(StandardCharsets.UTF_8);
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(cert.privateKey);
            s.update(challenge);
            byte[] raw = s.sign();
            sig = Base64.getEncoder().encodeToString(raw);
            Signature v = Signature.getInstance("SHA256withRSA");
            v.initVerify(cert.publicKey);
            v.update(challenge);
            signOk = v.verify(raw);
        } catch (Exception e) {
            log.accept("chat: key check sign failed");
            log.accept("chat: key check failed");
            throw new ChatAuthClient.ProofException(false, "sign");
        }
        log.accept("chat: key check sign " + (signOk ? "ok" : "failed"));

        String[] textures = textures(profileJson);
        if (textures == null) {
            log.accept("chat: key check textures failed");
            log.accept("chat: key check failed");
            throw new ChatAuthClient.ProofException(false, "no textures");
        }
        boolean texturesOk = texturesValid(textures[0], textures[1], keys.profile());
        log.accept("chat: key check textures " + (texturesOk ? "ok" : "failed"));
        boolean profileOk = uuid != null && uuid.equals(profileId(textures[0]));
        log.accept("chat: key check profileId " + (profileOk ? "ok" : "failed"));
        log.accept("chat: key check " + (keySigOk && signOk && texturesOk && profileOk ? "ok" : "failed"));

        return new ChatAuthClient.Proof(uuid, cert.keyBase64(), cert.expiresAt, cert.keySig, sig, textures[0],
                canonical(textures[1]));
    }

    /**
     * True when {@code keySigB64} is a SHA1withRSA signature by one of {@code keys} over uuid msb (8 bytes BE),
     * uuid lsb (8), {@code expiresAt} epoch ms (8 BE) and the X.509 {@code der} (Mojang's v2 certificate payload;
     * Velocity {@code IdentifiedKeyImpl.validateData}).
     */
    static boolean keySigValid(String uuid, long expiresAt, byte[] der, String keySigB64, List<PublicKey> keys) {
        if (uuid == null || !UUID_HEX.matcher(uuid).matches()) {
            return false;
        }
        ByteBuffer payload = ByteBuffer.allocate(24 + der.length);
        payload.putLong(Long.parseUnsignedLong(uuid.substring(0, 16), 16));
        payload.putLong(Long.parseUnsignedLong(uuid.substring(16), 16));
        payload.putLong(expiresAt);
        payload.put(der);
        return verifyAny("SHA1withRSA", keys, keySigB64, payload.array());
    }

    /** True when {@code sigB64} is a SHA1withRSA signature by one of {@code keys} over the UTF-8 bytes of value. */
    public static boolean texturesValid(String value, String sigB64, List<PublicKey> keys) {
        return value != null && verifyAny("SHA1withRSA", keys, sigB64, value.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean verifyAny(String alg, List<PublicKey> keys, String sigB64, byte[] data) {
        byte[] sig;
        try {
            sig = Base64.getDecoder().decode(strip(sigB64));
        } catch (RuntimeException e) {
            return false;
        }
        for (PublicKey k : keys) {
            try {
                Signature s = Signature.getInstance(alg);
                s.initVerify(k);
                s.update(data);
                if (s.verify(sig)) {
                    return true;
                }
            } catch (Exception e) {
                // not this key
            }
        }
        return false;
    }

    /** {value, signature} of the {@code textures} property, or null. */
    private static String[] textures(String profileJson) {
        JsonObject o = object(profileJson);
        JsonElement props = o == null ? null : o.get("properties");
        if (props == null || !props.isJsonArray()) {
            return null;
        }
        JsonArray arr = props.getAsJsonArray();
        for (JsonElement e : arr) {
            if (!e.isJsonObject()) {
                continue;
            }
            JsonObject p = e.getAsJsonObject();
            if ("textures".equals(str(p, "name"))) {
                String value = str(p, "value");
                String signature = str(p, "signature");
                return value == null || signature == null || value.isEmpty() ? null : new String[]{value, signature};
            }
        }
        return null;
    }

    /** The normalized {@code profileId} inside a textures value, or null. */
    private static String profileId(String value) {
        try {
            JsonObject t = object(new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8));
            return t == null ? null : ChatProtocol.normalizeUuid(str(t, "profileId"));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static byte[] pem(String text) {
        Matcher m = PEM.matcher(text);
        if (!m.find()) {
            throw new IllegalArgumentException("no PEM block");
        }
        return Base64.getDecoder().decode(strip(m.group(1)));
    }

    private static String canonical(String b64) {
        return Base64.getEncoder().encodeToString(Base64.getDecoder().decode(strip(b64)));
    }

    private static String strip(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c)) {
                b.append(c);
            }
        }
        return b.toString();
    }

    private static JsonObject object(String json) {
        if (json == null) {
            return null;
        }
        try {
            JsonElement e = new JsonParser().parse(json);
            return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        } catch (StackOverflowError e) {
            return null;
        }
    }

    private static JsonObject obj(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static String str(JsonObject o, String key) {
        if (o == null) {
            return null;
        }
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }
}

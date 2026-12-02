package com.bedwarsqol.feature.chat;

import com.bedwarsqol.stats.ChatAuthClient;
import com.google.gson.JsonObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@link PlayerKeys} against the shared fixture (TASK 2026-12-02 S2, S3; PLAN rev 2 Amendments 3, 5, 6): it parses a
 * Mojang-shaped {@code /player/certificates} response (PEM labels "RSA PRIVATE KEY"/"RSA PUBLIC KEY" around PKCS#8
 * and X.509, ISO instants with sub-millisecond digits), signs the challenge to the fixture's exact {@code sig}, builds
 * the fixture's {@code /auth/finish} body byte for byte (the Worker's route accepts that exact body), logs one
 * {@code ok|failed} line per self-check stage with no key material, and caches a certificate until
 * {@code refreshedAfter}.
 */
public class PlayerKeysTest {

    private static final JsonObject AUTH = ChatFixture.object("auth");
    private static final String UUID = AUTH.get("uuid").getAsString();
    private static final String NONCE_HEX = AUTH.get("nonceHex").getAsString();
    private static final MojangKeys TEST_KEYS = MojangKeys.of(MojangKeysTest.testKeys(), MojangKeysTest.testKeys());
    private static final Pattern LOG_LINE = Pattern.compile(
            "chat: key (check (keySig|sign|textures|profileId) (ok|failed)|check (ok|failed)|parse (ok|failed)|cached)");

    private final List<String> logs = new ArrayList<String>();

    /** A deep copy (Gson 2.2.4, Minecraft's, has no public deepCopy). */
    private static JsonObject copy(JsonObject o) {
        return ChatFixture.json(o.toString()).getAsJsonObject();
    }

    private static String certJson() {
        return AUTH.get("certificateResponse").toString();
    }

    private static String profileJson() {
        return AUTH.get("profileResponse").toString();
    }

    private PlayerKeys.Certificate cert() {
        PlayerKeys.Certificate c = PlayerKeys.parse(certJson(), logs::add);
        assertNotNull(c);
        return c;
    }

    @Test
    public void parsesAMojangShapedCertificateResponse() {
        PlayerKeys.Certificate c = cert();
        assertEquals("expiresAt, truncated to the millisecond as Minecraft signs it",
                AUTH.get("keyExpires").getAsLong(), c.expiresAt());
        assertEquals(AUTH.get("refreshedAfterMillis").getAsLong(), c.refreshedAfter());
        JsonObject body = ChatFixture.json(AUTH.get("finishBody").getAsString()).getAsJsonObject();
        assertEquals(body.get("key").getAsString(), c.keyBase64());
        assertEquals(body.get("keySig").getAsString(), c.keySig());
        assertEquals(Arrays.asList("chat: key parse ok"), logs);
    }

    @Test
    public void theChallengeIsTheFixturesString() {
        assertEquals("cobblify-chat-auth:", PlayerKeys.CHALLENGE_PREFIX);
        assertEquals(AUTH.get("challenge").getAsString(), PlayerKeys.challenge(NONCE_HEX, UUID));
    }

    @Test
    public void theProofIsTheFixturesBytes() throws Exception {
        ChatAuthClient.Proof p = PlayerKeys.proof(cert(), UUID, NONCE_HEX, profileJson(), TEST_KEYS, logs::add);
        assertEquals(AUTH.get("sig").getAsString(), p.sig);
        assertEquals("byte for byte the body the Worker's route test accepts", AUTH.get("finishBody").getAsString(),
                ChatAuthClient.finishBody(AUTH.get("nonce").getAsString(), p));
    }

    @Test
    public void everySelfCheckStageLogsOkWithTheTestMojangKey() throws Exception {
        PlayerKeys.proof(cert(), UUID, NONCE_HEX, profileJson(), TEST_KEYS, logs::add);
        assertEquals(Arrays.asList("chat: key parse ok", "chat: key check keySig ok", "chat: key check sign ok",
                "chat: key check textures ok", "chat: key check profileId ok", "chat: key check ok"), logs);
    }

    @Test
    public void aFailedSelfCheckIsLoggedPerStageAndTheProofIsStillSent() throws Exception {
        // The fixture's certificate and textures are signed by the test key, not Mojang's: both checks fail.
        ChatAuthClient.Proof p = PlayerKeys.proof(cert(), UUID, NONCE_HEX, profileJson(), MojangKeys.baked(), logs::add);
        assertNotNull("the Worker decides", p);
        assertEquals(Arrays.asList("chat: key parse ok", "chat: key check keySig failed", "chat: key check sign ok",
                "chat: key check textures failed", "chat: key check profileId ok", "chat: key check failed"), logs);
    }

    @Test
    public void aProfileForAnotherAccountFailsTheProfileIdStage() throws Exception {
        String other = "9f0e1d2c3b4a59687766554433221100";
        PlayerKeys.proof(cert(), other, NONCE_HEX, profileJson(), TEST_KEYS, logs::add);
        assertTrue(logs.toString(), logs.contains("chat: key check keySig failed")); // signed for UUID, not other
        assertTrue(logs.contains("chat: key check profileId failed"));
        assertTrue(logs.contains("chat: key check failed"));
    }

    @Test
    public void aCertificateWhosePrivateKeyDoesNotMatchFailsTheSignStage() throws Exception {
        JsonObject a = copy(AUTH.getAsJsonObject("certificateResponse"));
        // the private key of a different pair: the fixture's own public key stays, so sign-then-verify fails
        String otherPrivate = otherPrivatePem();
        a.getAsJsonObject("keyPair").addProperty("privateKey", otherPrivate);
        PlayerKeys.Certificate c = PlayerKeys.parse(a.toString(), logs::add);
        assertNotNull(c);
        PlayerKeys.proof(c, UUID, NONCE_HEX, profileJson(), TEST_KEYS, logs::add);
        assertTrue(logs.toString(), logs.contains("chat: key check sign failed"));
        assertTrue(logs.contains("chat: key check failed"));
    }

    private static String otherPrivatePem() throws Exception {
        java.security.KeyPairGenerator g = java.security.KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        byte[] der = g.generateKeyPair().getPrivate().getEncoded();
        return "-----BEGIN RSA PRIVATE KEY-----\n" + java.util.Base64.getEncoder().encodeToString(der)
                + "\n-----END RSA PRIVATE KEY-----\n";
    }

    @Test
    public void noLogLineCarriesKeyMaterialOrIdentity() throws Exception {
        PlayerKeys.proof(cert(), UUID, NONCE_HEX, profileJson(), TEST_KEYS, logs::add);
        PlayerKeys.proof(cert(), UUID, NONCE_HEX, profileJson(), MojangKeys.baked(), logs::add);
        PlayerKeys.parse("{}", logs::add);
        for (String l : logs) {
            assertTrue(l, LOG_LINE.matcher(l).matches());
        }
        PlayerKeys.Certificate c = cert();
        String s = c.toString();
        assertFalse(s, s.contains(c.keyBase64().substring(0, 40)));
        assertFalse(s.contains("MII"));
        ChatAuthClient.Proof p = PlayerKeys.proof(c, UUID, NONCE_HEX, profileJson(), TEST_KEYS, logs::add);
        assertFalse(p.toString(), p.toString().contains(UUID) || p.toString().contains(p.sig.substring(0, 20)));
    }

    @Test
    public void pemVariantsParse() {
        JsonObject a = AUTH.getAsJsonObject("certificateResponse");
        String priv = a.getAsJsonObject("keyPair").get("privateKey").getAsString();
        String pub = a.getAsJsonObject("keyPair").get("publicKey").getAsString();
        for (String[] variant : new String[][]{
                {wrap(priv, "\n"), wrap(pub, "\n")},
                {wrap(priv, "\r\n"), wrap(pub, "\r\n")},
                {priv.trim(), pub.trim()},
        }) {
            JsonObject v = copy(a);
            v.getAsJsonObject("keyPair").addProperty("privateKey", variant[0]);
            v.getAsJsonObject("keyPair").addProperty("publicKey", variant[1]);
            PlayerKeys.Certificate c = PlayerKeys.parse(v.toString(), logs::add);
            assertNotNull(variant[0].substring(0, 40), c);
            assertEquals(cert().keyBase64(), c.keyBase64());
        }
    }

    /** The PEM body wrapped at 64 columns with {@code eol}. */
    private static String wrap(String pem, String eol) {
        String[] lines = pem.trim().split("\n");
        StringBuilder b = new StringBuilder(lines[0]).append(eol);
        String body = lines[1];
        for (int i = 0; i < body.length(); i += 64) {
            b.append(body, i, Math.min(body.length(), i + 64)).append(eol);
        }
        return b.append(lines[2]).append(eol).toString();
    }

    @Test
    public void malformedCertificatesAreNullAndLoggedAsFailed() {
        JsonObject a = AUTH.getAsJsonObject("certificateResponse");
        List<String> bad = new ArrayList<String>(Arrays.asList(null, "", "not json", "[]", "{}"));
        for (String field : new String[]{"publicKeySignatureV2", "expiresAt"}) {
            JsonObject v = copy(a);
            v.remove(field);
            bad.add(v.toString());
        }
        JsonObject noPair = copy(a);
        noPair.remove("keyPair");
        bad.add(noPair.toString());
        JsonObject badDate = copy(a);
        badDate.addProperty("expiresAt", "tomorrow");
        bad.add(badDate.toString());
        JsonObject badKey = copy(a);
        badKey.getAsJsonObject("keyPair").addProperty("privateKey", "-----BEGIN RSA PRIVATE KEY-----\nAAAA\n-----END RSA PRIVATE KEY-----\n");
        bad.add(badKey.toString());
        JsonObject badPub = copy(a);
        badPub.getAsJsonObject("keyPair").addProperty("publicKey", "no pem here");
        bad.add(badPub.toString());
        for (String json : bad) {
            logs.clear();
            assertNull(json, PlayerKeys.parse(json, logs::add));
            assertEquals(json, Arrays.asList("chat: key parse failed"), logs);
        }
        JsonObject noRefresh = copy(a);
        noRefresh.remove("refreshedAfter");
        PlayerKeys.Certificate c = PlayerKeys.parse(noRefresh.toString(), logs::add);
        assertNotNull("refreshedAfter is optional", c);
        assertEquals(-1L, c.refreshedAfter());
    }

    @Test
    public void aProfileWithoutUsableTexturesCannotBeProven() {
        String[] profiles = {
                null, "", "not json", "{}", "{\"properties\":[]}",
                "{\"properties\":[{\"name\":\"other\",\"value\":\"AAAA\",\"signature\":\"AAAA\"}]}",
                "{\"properties\":[{\"name\":\"textures\",\"value\":\"AAAA\"}]}",
                "{\"properties\":[{\"name\":\"textures\",\"value\":5,\"signature\":\"AAAA\"}]}",
        };
        for (String profile : profiles) {
            logs.clear();
            try {
                PlayerKeys.proof(cert(), UUID, NONCE_HEX, profile, TEST_KEYS, logs::add);
                fail("proved with " + profile);
            } catch (ChatAuthClient.ProofException e) {
                assertFalse("unavailable, not refused: " + profile, e.refused);
            }
            assertTrue(logs.toString(), logs.contains("chat: key check textures failed"));
        }
    }

    @Test
    public void noCertificateCannotBeProven() {
        try {
            PlayerKeys.proof(null, UUID, NONCE_HEX, profileJson(), TEST_KEYS, logs::add);
            fail();
        } catch (ChatAuthClient.ProofException e) {
            assertFalse(e.refused);
        }
    }

    // ------------------------------------------------------------------ the cache (Amendment 6)

    @Test
    public void theCacheReusesACertificateUntilRefreshedAfterForTheSameAccountOnly() {
        PlayerKeys.Cache cache = new PlayerKeys.Cache();
        PlayerKeys.Certificate c = cert();
        long refresh = AUTH.get("refreshedAfterMillis").getAsLong();
        assertNull(cache.get(UUID, refresh - 10));
        cache.put(UUID, c);
        assertSame(c, cache.get(UUID, refresh - 1));
        assertNull("another account (an in-game account switch)", cache.get("9f0e1d2c3b4a59687766554433221100",
                refresh - 1));
        assertNull("from refreshedAfter on, a new certificate", cache.get(UUID, refresh));
        cache.put(UUID, c);
        cache.drop();
        assertNull("dropped after a key refusal", cache.get(UUID, refresh - 1));
    }

    @Test
    public void withoutRefreshedAfterTheCacheEndsAnHourBeforeExpiry() {
        JsonObject v = copy(AUTH.getAsJsonObject("certificateResponse"));
        v.remove("refreshedAfter");
        PlayerKeys.Certificate c = PlayerKeys.parse(v.toString(), logs::add);
        PlayerKeys.Cache cache = new PlayerKeys.Cache();
        cache.put(UUID, c);
        long exp = AUTH.get("keyExpires").getAsLong();
        assertSame(c, cache.get(UUID, exp - 3600_000L - 1));
        assertNull(cache.get(UUID, exp - 3600_000L));
    }

    @Test
    public void aRefreshedAfterLaterThanAnHourBeforeExpiryIsCappedThere() {
        JsonObject v = copy(AUTH.getAsJsonObject("certificateResponse"));
        v.addProperty("refreshedAfter", v.get("expiresAt").getAsString());
        PlayerKeys.Certificate c = PlayerKeys.parse(v.toString(), logs::add);
        long exp = AUTH.get("keyExpires").getAsLong();
        assertEquals(exp - 3600_000L, c.reuseUntil());
        assertArrayEquals(new long[]{exp}, new long[]{c.expiresAt()});
    }
}

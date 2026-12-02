package com.bedwarsqol.feature.chat;

import com.google.gson.JsonObject;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The client's baked copy of Mojang's public keys (PLAN 2026-12-02 rev 2, Amendment 3): it is exactly the Worker's
 * {@code server/chat-worker/src/mojang-keys.js}, every entry is an RSA public key, and a real captured Mojang
 * {@code textures} property verifies against it (a tampered one does not).
 */
public class MojangKeysTest {

    private static List<String> jsList(String js, String name) {
        Matcher block = Pattern.compile("export const " + name + " = Object\\.freeze\\(\\[(.*?)\\]\\);", Pattern.DOTALL)
                .matcher(js);
        assertTrue(name + " in mojang-keys.js", block.find());
        List<String> out = new ArrayList<String>();
        Matcher entry = Pattern.compile("\"([A-Za-z0-9+/=]+)\"").matcher(block.group(1));
        while (entry.find()) {
            out.add(entry.group(1));
        }
        return out;
    }

    @Test
    public void theBakedKeysAreExactlyTheWorkers() throws IOException {
        String js = new String(Files.readAllBytes(ChatFixture.repoFile("server/chat-worker/src/mojang-keys.js").toPath()),
                StandardCharsets.UTF_8);
        assertEquals(jsList(js, "PLAYER_CERTIFICATE_KEYS"), MojangKeys.PLAYER_CERTIFICATE_KEYS);
        assertEquals(jsList(js, "PROFILE_PROPERTY_KEYS"), MojangKeys.PROFILE_PROPERTY_KEYS);
        assertEquals(2, MojangKeys.PLAYER_CERTIFICATE_KEYS.size());
        assertEquals(2, MojangKeys.PROFILE_PROPERTY_KEYS.size());
    }

    @Test
    public void everyBakedKeyIsAnRsaPublicKey() {
        MojangKeys k = MojangKeys.baked();
        assertEquals(2, k.certificate().size());
        assertEquals(2, k.profile().size());
        List<PublicKey> all = new ArrayList<PublicKey>(k.certificate());
        all.addAll(k.profile());
        for (PublicKey p : all) {
            assertTrue(p instanceof RSAPublicKey);
            assertEquals(4096, ((RSAPublicKey) p).getModulus().bitLength());
        }
    }

    @Test
    public void aRealMojangTexturesPropertyVerifiesAgainstTheBakedProfileKeys() {
        JsonObject real = ChatFixture.object("auth").getAsJsonObject("realTextures");
        String value = real.get("value").getAsString();
        String sig = real.get("signature").getAsString();
        assertTrue(PlayerKeys.texturesValid(value, sig, MojangKeys.baked().profile()));
        String decoded = new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
        String tampered = Base64.getEncoder().encodeToString(decoded.replace(real.get("profileName").getAsString(),
                "Mallory").getBytes(StandardCharsets.UTF_8));
        assertFalse(PlayerKeys.texturesValid(tampered, sig, MojangKeys.baked().profile()));
        assertFalse("not with the fixture's test key", PlayerKeys.texturesValid(value, sig,
                MojangKeys.of(testKeys(), testKeys()).profile()));
    }

    static List<String> testKeys() {
        List<String> out = new ArrayList<String>();
        for (com.google.gson.JsonElement e : ChatFixture.object("auth").getAsJsonArray("mojangTestPublicKeys")) {
            out.add(e.getAsString());
        }
        return out;
    }
}

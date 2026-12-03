package com.bedwarsqol.feature.chat;

import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

/**
 * Mojang's public verification keys, baked in (PLAN 2026-12-02 rev 2, Amendment 3): base64 X.509
 * SubjectPublicKeyInfo DER, RSA-4096, from {@code GET https://api.minecraftservices.com/publickeys}, fetched
 * 2026-12-02. Entry 0 of both lists is the classic Yggdrasil session key. The relay has the same lists in
 * {@code server/chat-worker/src/mojang-keys.js}; {@code MojangKeysTest} pins the two equal, so refresh both together
 * if Mojang rotates them.
 *
 * <p>The client uses them only for {@link PlayerKeys}' diagnostic self-check; the relay decides.
 */
public final class MojangKeys {

    /** Keys that sign player certificates ({@code publicKeySignatureV2}). */
    public static final List<String> PLAYER_CERTIFICATE_KEYS = Collections.unmodifiableList(Arrays.asList(
            "MIICIjANBgkqhkiG9w0BAQEFAAOCAg8AMIICCgKCAgEAylB4B6m5lz7jwrcFz6Fd/fnfUhcvlxsTSn5kIK/2aGG1C3kMy4Vjhwlx"
                    + "F6BFUSnfxhNswPjh3ZitkBxEAFY25uzkJFRwHwVA9mdwjashXILtR6OqdLXXFVyUPIURLOSWqGNBtb08EN5fMnG8iFLgEJIBMxs9"
                    + "BvF3s3/FhuHyPKiVTZmXY0WY4ZyYqvoKR+XjaTRPPvBsDa4WI2u1zxXMeHlodT3lnCzVvyOYBLXL6CJgByuOxccJ8hnXfF9yY4F0"
                    + "aeL080Jz/3+EBNG8RO4ByhtBf4Ny8NQ6stWsjfeUIvH7bU/4zCYcYOq4WrInXHqS8qruDmIl7P5XXGcabuzQstPf/h2CRAUpP/Pl"
                    + "HXcMlvewjmGU6MfDK+lifScNYwjPxRo4nKTGFZf/0aqHCh/EAsQyLKrOIYRE0lDG3bzBh8ogIMLAugsAfBb6M3mqCqKaTMAf/VAj"
                    + "h5FFJnjS+7bE+bZEV0qwax1CEoPPJL1fIQjOS8zj086gjpGRCtSy9+bTPTfTR/SJ+VUB5G2IeCItkNHpJX2ygojFZ9n5Fnj7R9Zn"
                    + "OM+L8nyIjPu3aePvtcrXlyLhH/hvOfIOjPxOlqW+O5QwSFP4OEcyLAUgDdUgyW36Z5mB285uKW/ighzZsOTevVUG2QwDItObIV6i"
                    + "8RCxFbN2oDHyPaO5j1tTaBNyVt8CAwEAAQ==",
            "MIICIjANBgkqhkiG9w0BAQEFAAOCAg8AMIICCgKCAgEAt4t9NPuu7cktclnaH7eZj0omkLcJHeLz5MKsyJEntHZ0INtuBjSSul3P"
                    + "p3pBeJN8k3ADdcdBLUN90bcAi7WsQqTx3Ft363q3W7TbM8j2iTEdp/0uVspoRt/DP1tkaWFs/w2WwUv9jbVoBUzfUc4pSTIxRwdj"
                    + "mqjZQfvjwKNDbOx3IhP2H0WXodbISejPi1wBZqNW4m1rnZAXp/EpUguxA8mobCa4vUCBkyFDyXdl69/wUSJHyCPmgcMJ364OlAhI"
                    + "qtwVPShBZObvrK/f0BYk6ShJD3N7TFDatSYsIIdcTKRknaIm91s+EsMrdB9U4Yw+ZJ/pyCB4S3vk8zfDCnb0DWIxYH3/EMzaxl77"
                    + "djmTmMzi/JDITup5z3jfWtRZmrAhU2/+W5IO5hEpo3/bCS9PXIY5xb41Lmp2ZO8dXKtyD66Chchy0W129n8vPl2GIruOdrxsjZAH"
                    + "nneyAb9jm0uaGaphwnEnuecX/qgHY6ZMtayvLLsPst8PO6R1vufMy8WqjK+j7LnC1krL7CPDg0NEhyQTmw5l+NCNjSlvB1juM9V4"
                    + "PARg0bYCOkGXm7ydRCjSSH8CJXZpwnd5cBB5WKAX3KPzutRgMi/LFwNSMZzFuUyXaYOZPpD259yqph1LmGqegEdDriACVU+dVEON"
                    + "FMm8eIuBofe7ljmsAFKW9BINwK0CAwEAAQ=="));

    /** Keys that sign profile properties (the {@code textures} property). */
    public static final List<String> PROFILE_PROPERTY_KEYS = Collections.unmodifiableList(Arrays.asList(
            "MIICIjANBgkqhkiG9w0BAQEFAAOCAg8AMIICCgKCAgEAylB4B6m5lz7jwrcFz6Fd/fnfUhcvlxsTSn5kIK/2aGG1C3kMy4Vjhwlx"
                    + "F6BFUSnfxhNswPjh3ZitkBxEAFY25uzkJFRwHwVA9mdwjashXILtR6OqdLXXFVyUPIURLOSWqGNBtb08EN5fMnG8iFLgEJIBMxs9"
                    + "BvF3s3/FhuHyPKiVTZmXY0WY4ZyYqvoKR+XjaTRPPvBsDa4WI2u1zxXMeHlodT3lnCzVvyOYBLXL6CJgByuOxccJ8hnXfF9yY4F0"
                    + "aeL080Jz/3+EBNG8RO4ByhtBf4Ny8NQ6stWsjfeUIvH7bU/4zCYcYOq4WrInXHqS8qruDmIl7P5XXGcabuzQstPf/h2CRAUpP/Pl"
                    + "HXcMlvewjmGU6MfDK+lifScNYwjPxRo4nKTGFZf/0aqHCh/EAsQyLKrOIYRE0lDG3bzBh8ogIMLAugsAfBb6M3mqCqKaTMAf/VAj"
                    + "h5FFJnjS+7bE+bZEV0qwax1CEoPPJL1fIQjOS8zj086gjpGRCtSy9+bTPTfTR/SJ+VUB5G2IeCItkNHpJX2ygojFZ9n5Fnj7R9Zn"
                    + "OM+L8nyIjPu3aePvtcrXlyLhH/hvOfIOjPxOlqW+O5QwSFP4OEcyLAUgDdUgyW36Z5mB285uKW/ighzZsOTevVUG2QwDItObIV6i"
                    + "8RCxFbN2oDHyPaO5j1tTaBNyVt8CAwEAAQ==",
            "MIICIjANBgkqhkiG9w0BAQEFAAOCAg8AMIICCgKCAgEAra4Y2wu3rWEW7cDTDRRd4IvUD140Y12SaG3k4V3UwT/pDnnX5itOcYiZ"
                    + "A0qf4VCpJDp2PifOL+Pr/ph/G9/6ZoIxkBeGENo+S7i9BqizJy9cmZocpyx+RkZaw9+frCGNLuYLrxziNWiXFACJSg2mHACR7+6N"
                    + "kGN8d/16/3PxMnvGSyLT7JKGUgqj1Q3oW7k+NLXR9sw6oRELOcnUvZVa2bcglv8vlcyPqqnBhydLfHI85Z5WnIYZviZ3Bb4dv5Fm"
                    + "e726BGOtEY7kz40RfiwjT3xYKYKPJUS3/crPX6eugmWyrWdddKaePrW88bp17Z5NIStlJ5KJJk4coha8O+P7onDqmbHwLqPTeR51"
                    + "njkgZ+DJWT6fz8ku9OWQn6I/FxqN14iYIghDJijmKvEwsI7FJ5X2ttPXEvBYLmpj2j0lQQcUIqH7hkiZ+mCW0GYawJgbAeNAraM9"
                    + "sP+76MyAGITtAsXv1IQmah+7OeDJOToG2Kb1Dl0Va+HiP9MPpcnO7kbn6dqAyhNvRNmHnsUOiEcLhW9Rk7xz87IBV/cGKbUDgxu8"
                    + "cYY0P512DWt5+Jmr8W10FDFdLmkJt1taWxNxApM2CiFPCimk02koyLZDW9nqpWNw6qS/TOYPdz438qEuamtYUJ+u6WhBjK8xAJEA"
                    + "t5k3gDKX+nlTiG3N6se09D62fS8CAwEAAQ=="));

    private static volatile MojangKeys baked;

    private final List<PublicKey> certificate;
    private final List<PublicKey> profile;

    private MojangKeys(List<PublicKey> certificate, List<PublicKey> profile) {
        this.certificate = certificate;
        this.profile = profile;
    }

    /** The baked keys, decoded once. */
    public static MojangKeys baked() {
        MojangKeys k = baked;
        if (k == null) {
            k = of(PLAYER_CERTIFICATE_KEYS, PROFILE_PROPERTY_KEYS);
            baked = k;
        }
        return k;
    }

    /** Other keys (tests, the smoke's test "Mojang" key). An entry that does not decode is skipped. */
    public static MojangKeys of(List<String> certificateKeys, List<String> profileKeys) {
        return new MojangKeys(decode(certificateKeys), decode(profileKeys));
    }

    public List<PublicKey> certificate() {
        return certificate;
    }

    public List<PublicKey> profile() {
        return profile;
    }

    private static List<PublicKey> decode(List<String> keys) {
        List<PublicKey> out = new ArrayList<PublicKey>();
        for (String b64 : keys) {
            try {
                out.add(KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(b64))));
            } catch (Exception e) {
                // skipped: a key that does not decode verifies nothing
            }
        }
        return Collections.unmodifiableList(out);
    }
}

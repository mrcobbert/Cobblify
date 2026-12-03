// A throwaway stand-in for Mojang's signing, for tests and the local smoke only. It makes a test "Mojang" key pair
// and, with it, signs player certificates and textures properties exactly as Mojang does, so the relay can be
// driven end to end without Mojang. The relay trusts its public key only through MOJANG_TEST_KEYS, which the
// relay honours only for a loopback request host (src/auth.js mojangKeys).
//
//   certificate payload  uuid msb (8 bytes BE) || uuid lsb (8) || expiresAt epoch ms (8 BE) || X.509 DER, SHA1withRSA
//   textures signature   SHA1withRSA over the UTF-8 bytes of the base64 value
//   proof signature      SHA256withRSA by the player key over "cobblify-chat-auth:" + nonceHex + ":" + uuid

import { createPrivateKey, createPublicKey, createSign, generateKeyPairSync } from "node:crypto";

export const CHALLENGE_PREFIX = "cobblify-chat-auth:";

const b64 = (buf) => Buffer.from(buf).toString("base64");
const pem = (label, der) => `-----BEGIN ${label}-----\n${b64(der)}\n-----END ${label}-----\n`;

export function signWith(alg, privateKey, data) {
  return createSign(alg).update(data).sign(privateKey).toString("base64");
}

/** The bytes Mojang's publicKeySignatureV2 covers. */
export function certificatePayload(uuid, keyExpires, der) {
  const out = Buffer.alloc(24 + der.length);
  out.write(uuid.slice(0, 16), 0, "hex");
  out.write(uuid.slice(16, 32), 8, "hex");
  out.writeBigInt64BE(BigInt(keyExpires), 16);
  Buffer.from(der).copy(out, 24);
  return out;
}

export function challenge(nonceHex, uuid) {
  return CHALLENGE_PREFIX + nonceHex + ":" + uuid;
}

/** privateKeyPem: reuse a key (the smoke's --mint, from .wrangler/smoke-relay.json) instead of making one. */
export function createFakeMojang({ bits = 2048, privateKeyPem = null } = {}) {
  let pair;
  if (privateKeyPem) {
    const privateKey = createPrivateKey(privateKeyPem);
    pair = { privateKey, publicKey: createPublicKey(privateKey) };
  } else {
    pair = generateKeyPairSync("rsa", { modulusLength: bits });
  }
  const publicKeyB64 = b64(pair.publicKey.export({ type: "spki", format: "der" }));
  const privateKeyPemOut = pair.privateKey.export({ type: "pkcs8", format: "pem" });

  /** A player certificate for uuid, as POST /player/certificates returns it, plus its parts. */
  function issueCertificate(uuid, { keyExpires, signer = pair.privateKey, signedUuid = uuid, signedExpires = keyExpires } = {}) {
    const player = generateKeyPairSync("rsa", { modulusLength: 2048 });
    const der = player.publicKey.export({ type: "spki", format: "der" });
    const keySig = signWith("RSA-SHA1", signer, certificatePayload(signedUuid, signedExpires, der));
    const iso = (ms) => new Date(ms).toISOString().replace("Z", "000Z");
    return {
      privateKey: player.privateKey,
      keyB64: b64(der),
      keyExpires,
      keySig,
      response: {
        keyPair: {
          privateKey: pem("RSA PRIVATE KEY", player.privateKey.export({ type: "pkcs8", format: "der" })),
          publicKey: pem("RSA PUBLIC KEY", der),
        },
        publicKeySignature: keySig,
        publicKeySignatureV2: keySig,
        expiresAt: iso(keyExpires),
        refreshedAfter: iso(keyExpires - 8 * 3600_000),
      },
    };
  }

  /** A signed textures property naming profileId/profileName at timestamp. */
  function signTextures({ profileId, profileName, timestamp, signer = pair.privateKey, raw = null }) {
    const json = raw ?? JSON.stringify({ timestamp, profileId, profileName, signatureRequired: true, textures: {} }, null, 2);
    const value = b64(Buffer.from(json, "utf8"));
    return { value, signature: signWith("RSA-SHA1", signer, Buffer.from(value, "utf8")) };
  }

  /** The profile response sessionserver gives for ?unsigned=false. */
  function profileResponse(uuid, name, timestamp) {
    return { id: uuid, name, properties: [{ name: "textures", ...signTextures({ profileId: uuid, profileName: name, timestamp }) }], profileActions: [] };
  }

  /**
   * A complete /auth/finish body for nonce (the full "hex.exp.sig" string). Overrides replace any field; pass
   * cert to reuse a certificate.
   */
  function proof({ nonce, uuid, name, now, cert = null, keyExpires = now + 47 * 3600_000, textures = null, sig = null }) {
    const c = cert ?? issueCertificate(uuid, { keyExpires });
    const nonceHex = nonce.split(".")[0];
    return {
      nonce,
      uuid,
      key: c.keyB64,
      keyExpires: c.keyExpires,
      keySig: c.keySig,
      sig: sig ?? signWith("RSA-SHA256", c.privateKey, Buffer.from(challenge(nonceHex, uuid), "utf8")),
      textures: textures ?? signTextures({ profileId: uuid, profileName: name, timestamp: now - 1000 }),
    };
  }

  return { publicKeyB64, privateKey: pair.privateKey, privateKeyPem: privateKeyPemOut, issueCertificate, signTextures, profileResponse, proof };
}

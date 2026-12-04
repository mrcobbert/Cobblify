// Identity: a stateless signed nonce, a proof the client signs with its Mojang player key, and a signed ticket
// (12 h at most, never past the player certificate). WebCrypto only, so the same code runs in workerd and in
// node --test. The proof is checked with Mojang's baked public keys (src/mojang-keys.js): no request to Mojang.
//
// The proof (POST /auth/finish body):
//   {nonce, uuid, key, keyExpires, keySig, sig, textures: {value, signature}}
//   key       base64 X.509 DER of the player's certificate public key (POST api.minecraftservices.com/player/certificates)
//   keySig    Mojang's publicKeySignatureV2: SHA1withRSA over uuid msb (8 bytes BE) || uuid lsb (8) ||
//             keyExpires epoch ms (8 BE) || key DER, by a playerCertificateKeys entry (Velocity IdentifiedKeyImpl v2)
//   sig       SHA256withRSA by the player key over UTF-8 "cobblify-chat-auth:" + nonceHex + ":" + uuid
//   textures  the signed textures property from sessionserver (?unsigned=false): SHA1withRSA over the UTF-8 bytes
//             of the base64 value, by a profilePropertyKeys entry; the decoded value names profileId/profileName
//
// Keys: TOKEN_KEY (secret, at least 32 characters) signs everything new. TOKEN_KEY_OLD (optional)
// is still accepted while a rotation settles. A key's id ("kid") is the first 8 hex characters of
// SHA-256("cobblify-chat-kid:" + key), so it never has to be configured.

import { normalizeUuid, validName } from "./protocol.js";
import { PLAYER_CERTIFICATE_KEYS, PROFILE_PROPERTY_KEYS } from "./mojang-keys.js";

export const NONCE_TTL_MS = 60_000;
export const TICKET_TTL_MS = 12 * 3600 * 1000;
export const CHALLENGE_PREFIX = "cobblify-chat-auth:";
/** A textures property is accepted at most this old, and at most TEXTURES_AHEAD_MS in the future. */
export const TEXTURES_MAX_AGE_MS = 3600 * 1000;
export const TEXTURES_AHEAD_MS = 5 * 60 * 1000;
const MIN_KEY_CHARS = 32;
const MAX_TICKET_CHARS = 1024;
const MOJANG_TIMEOUT_MS = 5000;
const MAX_B64_CHARS = 1024;
const MAX_TEXTURES_CHARS = 4096;

const enc = new TextEncoder();
const dec = new TextDecoder();

function hex(buf) {
  return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function b64urlEncode(bytes) {
  let bin = "";
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function b64urlDecode(s) {
  if (!/^[A-Za-z0-9_-]*$/.test(s)) return null;
  try {
    const bin = atob(s.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (s.length % 4)) % 4));
    return Uint8Array.from(bin, (c) => c.charCodeAt(0));
  } catch {
    return null;
  }
}

const keyCache = new Map(); // key string -> { kid, cryptoKey }

async function loadKey(secret) {
  let k = keyCache.get(secret);
  if (!k) {
    const kid = hex(await crypto.subtle.digest("SHA-256", enc.encode("cobblify-chat-kid:" + secret))).slice(0, 8);
    const cryptoKey = await crypto.subtle.importKey("raw", enc.encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign", "verify"]);
    k = { kid, cryptoKey };
    if (keyCache.size > 8) keyCache.clear();
    keyCache.set(secret, k);
  }
  return k;
}

const usable = (s) => typeof s === "string" && s.length >= MIN_KEY_CHARS;

/** The configured keys, current first. Empty when TOKEN_KEY is missing or too short (fail closed). */
export async function signingKeys(env) {
  if (!usable(env?.TOKEN_KEY)) return [];
  const keys = [await loadKey(env.TOKEN_KEY)];
  if (usable(env.TOKEN_KEY_OLD) && env.TOKEN_KEY_OLD !== env.TOKEN_KEY) keys.push(await loadKey(env.TOKEN_KEY_OLD));
  return keys;
}

async function sign(key, text) {
  return b64urlEncode(new Uint8Array(await crypto.subtle.sign("HMAC", key.cryptoKey, enc.encode(text))));
}

async function verifySig(key, text, sig) {
  const bytes = b64urlDecode(sig);
  if (!bytes || bytes.length !== 32) return false;
  return crypto.subtle.verify("HMAC", key.cryptoKey, bytes, enc.encode(text)); // constant time
}

const NONCE_RE = /^([0-9a-f]{40})\.(\d{1,15})\.([A-Za-z0-9_-]{43})$/;

/** {nonce, exp}: 20 random bytes as 40 hex, then ".exp.sig". Throws when no key is configured. */
export async function issueNonce(env, now) {
  const [key] = await signingKeys(env);
  if (!key) throw new Error("TOKEN_KEY missing");
  const nonceHex = hex(crypto.getRandomValues(new Uint8Array(20)));
  const exp = now + NONCE_TTL_MS;
  const sig = await sign(key, `nonce.${nonceHex}.${exp}`);
  return { nonce: `${nonceHex}.${exp}.${sig}`, exp };
}

/** The nonce's 40-hex part when the signature is good and it has not expired, otherwise null. */
export async function verifyNonce(env, nonce, now) {
  if (typeof nonce !== "string") return null;
  const m = NONCE_RE.exec(nonce);
  if (!m) return null;
  const [, nonceHex, expText, sig] = m;
  const exp = Number(expText);
  if (now > exp || exp - now > NONCE_TTL_MS) return null;
  for (const key of await signingKeys(env)) {
    if (await verifySig(key, `nonce.${nonceHex}.${exp}`, sig)) return nonceHex;
  }
  return null;
}

/**
 * {ticket, exp}: base64url(JSON {v,kid,uuid,name,iat,exp}) + "." + base64url(HMAC("ticket." + payload)).
 * exp = min(now + 12 h, notAfter): a ticket never outlives the player certificate it was proven with.
 */
export async function issueTicket(env, { uuid, name }, now, notAfter = Infinity) {
  if (normalizeUuid(uuid) !== uuid || !validName(name)) throw new Error("bad identity");
  const [key] = await signingKeys(env);
  if (!key) throw new Error("TOKEN_KEY missing");
  const exp = Math.min(now + TICKET_TTL_MS, notAfter);
  const payload = b64urlEncode(enc.encode(JSON.stringify({ v: 1, kid: key.kid, uuid, name, iat: now, exp })));
  return { ticket: `${payload}.${await sign(key, "ticket." + payload)}`, exp };
}

/** {uuid, name, exp} for a good, unexpired ticket, otherwise null. */
export async function verifyTicket(env, ticket, now) {
  if (typeof ticket !== "string" || ticket.length > MAX_TICKET_CHARS) return null;
  const parts = ticket.split(".");
  if (parts.length !== 2 || !parts[0] || !parts[1]) return null;
  const [payload, sig] = parts;
  const raw = b64urlDecode(payload);
  if (!raw) return null;
  let body;
  try {
    body = JSON.parse(dec.decode(raw));
  } catch {
    return null;
  }
  if (body === null || typeof body !== "object" || body.v !== 1) return null;
  const key = (await signingKeys(env)).find((k) => k.kid === body.kid);
  if (!key || !(await verifySig(key, "ticket." + payload, sig))) return null;
  if (normalizeUuid(body.uuid) !== body.uuid || !validName(body.name)) return null;
  if (!Number.isSafeInteger(body.exp) || now >= body.exp) return null;
  return { uuid: body.uuid, name: body.name, exp: body.exp };
}

const trimBase = (base) => String(base).replace(/\/+$/, "");

/** Mojang name lookup (owner bans of offline players). null when no such player; throws otherwise. */
export async function lookupProfile({ base, name, fetchImpl = fetch }) {
  const res = await fetchImpl(`${trimBase(base)}/users/profiles/minecraft/${encodeURIComponent(name)}`, {
    signal: timeoutSignal(MOJANG_TIMEOUT_MS),
  });
  if (res.status === 204 || res.status === 404) return null;
  if (res.status !== 200) throw new Error(`profile lookup ${res.status}`);
  const body = await res.json();
  const uuid = normalizeUuid(body?.id);
  if (!uuid || !validName(body?.name)) return null;
  return { uuid, name: body.name };
}

function timeoutSignal(ms) {
  return typeof AbortSignal !== "undefined" && typeof AbortSignal.timeout === "function" ? AbortSignal.timeout(ms) : undefined;
}

// ---------------------------------------------------------------- the proof

const B64_RE = /^[A-Za-z0-9+/]+={0,2}$/;
const UUID_RE = /^[0-9a-f]{32}$/;
const LOOPBACK_HOSTS = new Set(["127.0.0.1", "localhost", "[::1]"]);

const isObject = (v) => v !== null && typeof v === "object" && !Array.isArray(v);
const b64 = (v, max) => typeof v === "string" && v.length > 0 && v.length <= max && v.length % 4 === 0 && B64_RE.test(v);

function b64Decode(s) {
  const bin = atob(s);
  return Uint8Array.from(bin, (c) => c.charCodeAt(0));
}

/**
 * The /auth/finish body when it has the proof's shape and fits its caps (key, keySig, sig, textures.signature at
 * most 1024 base64 characters; textures.value at most 4096), otherwise null (400). Unknown fields are dropped.
 */
export function parseProof(body) {
  if (!isObject(body)) return null;
  const { nonce, uuid, key, keyExpires, keySig, sig, textures } = body;
  if (typeof nonce !== "string" || nonce.length > 256) return null;
  if (typeof uuid !== "string" || !UUID_RE.test(uuid)) return null;
  if (!b64(key, MAX_B64_CHARS) || !b64(keySig, MAX_B64_CHARS) || !b64(sig, MAX_B64_CHARS)) return null;
  if (!Number.isSafeInteger(keyExpires) || keyExpires <= 0) return null;
  if (!isObject(textures) || !b64(textures.value, MAX_TEXTURES_CHARS) || !b64(textures.signature, MAX_B64_CHARS)) return null;
  return { nonce, uuid, key, keyExpires, keySig, sig, textures: { value: textures.value, signature: textures.signature } };
}

/**
 * Mojang's verification keys: the baked ones, or MOJANG_TEST_KEYS (a comma list of base64 SPKI keys that replaces
 * both lists) when it is set AND the request came to a loopback host. Only local `wrangler dev` sees a loopback
 * host, so a stray production setting is never honoured.
 */
export function mojangKeys(env, requestUrl) {
  const raw = typeof env?.MOJANG_TEST_KEYS === "string" ? env.MOJANG_TEST_KEYS.trim() : "";
  let host = "";
  try {
    host = new URL(requestUrl).hostname;
  } catch {
    host = "";
  }
  if (raw && LOOPBACK_HOSTS.has(host)) {
    const list = raw.split(",").map((k) => k.trim()).filter(Boolean);
    return { certificate: list, profile: list };
  }
  return { certificate: PLAYER_CERTIFICATE_KEYS, profile: PROFILE_PROPERTY_KEYS };
}

const importCache = new Map(); // hash + spki -> CryptoKey | null

async function importSpki(spkiB64, hash) {
  const id = hash + ":" + spkiB64;
  if (importCache.has(id)) return importCache.get(id);
  let key = null;
  try {
    key = await crypto.subtle.importKey("spki", b64Decode(spkiB64), { name: "RSASSA-PKCS1-v1_5", hash }, false, ["verify"]);
  } catch {
    key = null;
  }
  if (importCache.size > 64) importCache.clear();
  importCache.set(id, key);
  return key;
}

async function verifyRsa(spkiB64, hash, signatureB64, data) {
  const key = await importSpki(spkiB64, hash);
  if (!key) return false;
  try {
    return await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, b64Decode(signatureB64), data);
  } catch {
    return false;
  }
}

async function verifyAny(keys, hash, signatureB64, data) {
  for (const k of keys) {
    if (await verifyRsa(k, hash, signatureB64, data)) return true;
  }
  return false;
}

/** The bytes Mojang's publicKeySignatureV2 covers: uuid msb, uuid lsb, expiry epoch ms (all big-endian), key DER. */
export function certificatePayload(uuid, keyExpires, der) {
  const out = new Uint8Array(24 + der.length);
  for (let i = 0; i < 16; i++) out[i] = parseInt(uuid.slice(2 * i, 2 * i + 2), 16);
  new DataView(out.buffer).setBigInt64(16, BigInt(keyExpires), false);
  out.set(der, 24);
  return out;
}

/** True when signatureB64 is a profile-property key's SHA1withRSA over the UTF-8 bytes of value. */
export async function verifyTextures(value, signatureB64, profileKeys) {
  return verifyAny(profileKeys, "SHA-1", signatureB64, enc.encode(value));
}

/**
 * Checks a parsed proof against the verified nonce's hex, in order: the certificate has not expired ("key-expired"),
 * Mojang signed it for this uuid ("key"), its key signed our challenge ("sig"), Mojang signed the textures, they name
 * this uuid and a valid name, and they are fresh ("profile"). {ok:true, uuid, name} or {code}.
 */
export async function verifyProof(proof, nonceHex, now, keys) {
  if (proof.keyExpires <= now) return { code: "key-expired" };
  const der = b64Decode(proof.key);
  if (!(await verifyAny(keys.certificate, "SHA-1", proof.keySig, certificatePayload(proof.uuid, proof.keyExpires, der)))) {
    return { code: "key" };
  }
  const challenge = enc.encode(CHALLENGE_PREFIX + nonceHex + ":" + proof.uuid);
  if (!(await verifyRsa(proof.key, "SHA-256", proof.sig, challenge))) return { code: "sig" };
  if (!(await verifyTextures(proof.textures.value, proof.textures.signature, keys.profile))) return { code: "profile" };
  let t;
  try {
    t = JSON.parse(dec.decode(b64Decode(proof.textures.value)));
  } catch {
    return { code: "profile" };
  }
  if (!isObject(t) || normalizeUuid(t.profileId) !== proof.uuid || !validName(t.profileName)) return { code: "profile" };
  if (!Number.isSafeInteger(t.timestamp) || now - t.timestamp > TEXTURES_MAX_AGE_MS || t.timestamp - now > TEXTURES_AHEAD_MS) {
    return { code: "profile" };
  }
  return { ok: true, uuid: proof.uuid, name: t.profileName };
}

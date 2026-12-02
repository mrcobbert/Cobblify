// Identity: a stateless signed nonce, Mojang's hasJoined check on a salted serverId, and a signed
// 12 h ticket. WebCrypto only, so the same code runs in workerd and in node --test.
//
// Keys: TOKEN_KEY (secret, at least 32 characters) signs everything new. TOKEN_KEY_OLD (optional)
// is still accepted while a rotation settles. A key's id ("kid") is the first 8 hex characters of
// SHA-256("cobblify-chat-kid:" + key), so it never has to be configured.

import { normalizeUuid, validName } from "./protocol.js";

export const NONCE_TTL_MS = 60_000;
export const TICKET_TTL_MS = 12 * 3600 * 1000;
export const SERVER_ID_PREFIX = "cobblify-chat:";
const MIN_KEY_CHARS = 32;
const MAX_TICKET_CHARS = 1024;
const MOJANG_TIMEOUT_MS = 5000;
const MOJANG_RETRY_MS = 250;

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

/** serverId = lowercase hex SHA-1("cobblify-chat:" + nonceHex + ":" + salt). */
export async function deriveServerId(nonceHex, salt) {
  return hex(await crypto.subtle.digest("SHA-1", enc.encode(SERVER_ID_PREFIX + nonceHex + ":" + salt)));
}

/** {ticket, exp}: base64url(JSON {v,kid,uuid,name,iat,exp}) + "." + base64url(HMAC("ticket." + payload)). */
export async function issueTicket(env, { uuid, name }, now) {
  if (normalizeUuid(uuid) !== uuid || !validName(name)) throw new Error("bad identity");
  const [key] = await signingKeys(env);
  if (!key) throw new Error("TOKEN_KEY missing");
  const exp = now + TICKET_TTL_MS;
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

/**
 * Mojang's server-side join check. No `ip` parameter. A network error (or timeout) retries once
 * after 250 ms. Returns {status:"ok", uuid, name} from Mojang's answer, {status:"refused"} for
 * anything but a well-formed 200, or {status:"unreachable"}.
 */
export async function hasJoined({ base, name, serverId, fetchImpl = fetch, sleep = defaultSleep }) {
  const url = `${trimBase(base)}/session/minecraft/hasJoined?username=${encodeURIComponent(name)}&serverId=${encodeURIComponent(serverId)}`;
  let res = null;
  for (let attempt = 0; attempt < 2 && res === null; attempt++) {
    if (attempt > 0) await sleep(MOJANG_RETRY_MS);
    try {
      res = await fetchImpl(url, { signal: timeoutSignal(MOJANG_TIMEOUT_MS) });
    } catch {
      res = null;
    }
  }
  if (res === null) return { status: "unreachable" };
  if (res.status !== 200) return { status: "refused", mojang: res.status };
  let body;
  try {
    body = await res.json();
  } catch {
    return { status: "refused" };
  }
  const uuid = normalizeUuid(body?.id);
  if (!uuid || !validName(body?.name)) return { status: "refused" };
  return { status: "ok", uuid, name: body.name };
}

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

function defaultSleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

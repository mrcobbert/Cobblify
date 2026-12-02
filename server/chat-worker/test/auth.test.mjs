/**
 * Auth primitives: the stateless signed nonce (60 s), the ticket with a key id for rotation (12 h at most, never
 * past the player certificate), and the proof check (TASK 2026-12-02 S1): a Mojang-signed player certificate, a
 * signature by its key over our nonce, and Mojang's signed textures for the name. Verified with baked keys and no
 * network: the fixture's vector, every refusal code, the real captured Mojang textures, and the test-key guard.
 */
import test from "node:test";
import assert from "node:assert/strict";
import { createHash, createHmac } from "node:crypto";
import { readFileSync } from "node:fs";
import {
  issueNonce, verifyNonce, issueTicket, verifyTicket, lookupProfile, parseProof, verifyProof, verifyTextures,
  certificatePayload, mojangKeys, NONCE_TTL_MS, TICKET_TTL_MS, CHALLENGE_PREFIX, signingKeys,
} from "../src/auth.js";
import { PLAYER_CERTIFICATE_KEYS, PROFILE_PROPERTY_KEYS } from "../src/mojang-keys.js";
import { createFakeMojang, certificatePayload as fakePayload } from "../scripts/fake-mojang.mjs";

const FIXTURE = JSON.parse(readFileSync(new URL("./fixtures/frames.json", import.meta.url), "utf8"));
const AUTH = FIXTURE.auth;

const KEY = "dev-only-test-key-0123456789abcdef0123456789abcdef";
const KEY2 = "second-dev-only-key-fedcba9876543210fedcba98765432";
const env = { TOKEN_KEY: KEY };
const T = 1_764_633_600_000;
const ALICE = "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d";

const b64url = (s) => Buffer.from(s).toString("base64url");
const unb64url = (s) => Buffer.from(s, "base64url").toString("utf8");

test("TTLs: nonce 60 s, ticket 12 h", () => {
  assert.equal(NONCE_TTL_MS, 60_000);
  assert.equal(TICKET_TTL_MS, 12 * 3600 * 1000);
});

test("signingKeys: needs a TOKEN_KEY of at least 32 characters; TOKEN_KEY_OLD is optional", async () => {
  assert.deepEqual(await signingKeys({}), []);
  assert.deepEqual(await signingKeys({ TOKEN_KEY: "short" }), []);
  const one = await signingKeys(env);
  assert.equal(one.length, 1);
  assert.match(one[0].kid, /^[0-9a-f]{8}$/);
  const two = await signingKeys({ TOKEN_KEY: KEY2, TOKEN_KEY_OLD: KEY });
  assert.equal(two.length, 2);
  assert.equal(two[1].kid, one[0].kid, "a key keeps its kid when it becomes the old key");
  assert.notEqual(two[0].kid, two[1].kid);
});

test("nonce: 40 hex + expiry + signature, valid for 60 s", async () => {
  const { nonce, exp } = await issueNonce(env, T);
  assert.equal(exp, T + 60_000);
  assert.match(nonce, /^[0-9a-f]{40}\.\d+\.[A-Za-z0-9_-]{43}$/);
  const [hex, e] = nonce.split(".");
  assert.equal(Number(e), exp);
  assert.equal(await verifyNonce(env, nonce, T), hex);
  assert.equal(await verifyNonce(env, nonce, T + 60_000), hex);
  assert.equal(await verifyNonce(env, nonce, T + 60_001), null, "expired");
  const other = await issueNonce(env, T);
  assert.notEqual(other.nonce.split(".")[0], hex, "random per call");
});

test("nonce: tampering, a foreign key, and junk are refused", async () => {
  const { nonce } = await issueNonce(env, T);
  const [hex, e, sig] = nonce.split(".");
  const flip = (s) => (s[0] === "0" ? "1" : "0") + s.slice(1);
  assert.equal(await verifyNonce(env, `${flip(hex)}.${e}.${sig}`, T), null);
  assert.equal(await verifyNonce(env, `${hex}.${Number(e) + 1000}.${sig}`, T), null);
  assert.equal(await verifyNonce(env, `${hex}.${e}.${flip(sig)}`, T), null);
  assert.equal(await verifyNonce({ TOKEN_KEY: KEY2 }, nonce, T), null);
  for (const junk of ["", "abc", null, 5, `${hex}.${e}`, `${hex}.${e}.${sig}.x`, `${hex.toUpperCase()}.${e}.${sig}`]) {
    assert.equal(await verifyNonce(env, junk, T), null, String(junk));
  }
});

test("nonce: still accepted from the old key during rotation", async () => {
  const { nonce } = await issueNonce({ TOKEN_KEY: KEY }, T);
  assert.notEqual(await verifyNonce({ TOKEN_KEY: KEY2, TOKEN_KEY_OLD: KEY }, nonce, T), null);
});

test("ticket: names the uuid and name, expires in 12 h", async () => {
  const { ticket, exp } = await issueTicket(env, { uuid: ALICE, name: "Alice" }, T);
  assert.equal(exp, T + TICKET_TTL_MS);
  const [payload, sig] = ticket.split(".");
  assert.match(sig, /^[A-Za-z0-9_-]{43}$/);
  const body = JSON.parse(unb64url(payload));
  assert.equal(body.v, 1);
  assert.equal(body.uuid, ALICE);
  assert.equal(body.name, "Alice");
  assert.equal(body.iat, T);
  assert.equal(body.exp, exp);
  assert.match(body.kid, /^[0-9a-f]{8}$/);
  assert.deepEqual(await verifyTicket(env, ticket, T), { uuid: ALICE, name: "Alice", exp });
  assert.deepEqual(await verifyTicket(env, ticket, exp - 1), { uuid: ALICE, name: "Alice", exp });
  assert.equal(await verifyTicket(env, ticket, exp), null, "expired");
});

test("ticket: a forged payload, a bad signature, an unknown kid and junk are refused", async () => {
  const { ticket } = await issueTicket(env, { uuid: ALICE, name: "Alice" }, T);
  const [payload, sig] = ticket.split(".");
  const body = JSON.parse(unb64url(payload));
  const forged = b64url(JSON.stringify({ ...body, name: "Notch" }));
  assert.equal(await verifyTicket(env, `${forged}.${sig}`, T), null);
  assert.equal(await verifyTicket(env, `${payload}.${sig.slice(0, -1)}A`, T), null);
  assert.equal(await verifyTicket({ TOKEN_KEY: KEY2 }, ticket, T), null, "key changed, old not configured");
  for (const junk of ["", ".", "a.b", null, 7, `${payload}`, `${payload}.${sig}.x`, "x".repeat(2000)]) {
    assert.equal(await verifyTicket(env, junk, T), null, String(junk).slice(0, 20));
  }
});

test("ticket: a ticket from the old key verifies during rotation, and a nonce signature is never a ticket", async () => {
  const { ticket } = await issueTicket({ TOKEN_KEY: KEY }, { uuid: ALICE, name: "Alice" }, T);
  assert.notEqual(await verifyTicket({ TOKEN_KEY: KEY2, TOKEN_KEY_OLD: KEY }, ticket, T), null);
  // A nonce's signature over its own fields must not validate as a ticket signature.
  const { nonce } = await issueNonce(env, T);
  const [, , nsig] = nonce.split(".");
  const [payload] = ticket.split(".");
  assert.equal(await verifyTicket(env, `${payload}.${nsig}`, T), null);
});

// The signing format, reproduced independently with node:crypto: kid = first 8 hex of
// SHA-256("cobblify-chat-kid:" + key); sig = base64url(HMAC-SHA256(key, "ticket." + payload)).
function signTicket(key, body) {
  const payload = b64url(JSON.stringify(body));
  const sig = createHmac("sha256", key).update("ticket." + payload).digest("base64url");
  return `${payload}.${sig}`;
}
const kidOf = (key) => createHash("sha256").update("cobblify-chat-kid:" + key).digest("hex").slice(0, 8);

test("ticket: the signing format is reproducible, and a signed payload with bad fields is still refused", async () => {
  const good = { v: 1, kid: kidOf(KEY), uuid: ALICE, name: "Alice", iat: T, exp: T + 1000 };
  assert.deepEqual(await verifyTicket(env, signTicket(KEY, good), T), { uuid: ALICE, name: "Alice", exp: T + 1000 });
  for (const bad of [
    { ...good, uuid: "not-a-uuid" },
    { ...good, uuid: "6b8a5e1c-2d3f-4a5b-9c8d-7e6f5a4b3c2d" },
    { ...good, name: "bad name" },
    { ...good, v: 2 },
    { ...good, exp: "later" },
    { ...good, kid: "00000000" },
  ]) assert.equal(await verifyTicket(env, signTicket(KEY, bad), T), null, JSON.stringify(bad));
  await assert.rejects(issueTicket(env, { uuid: "not-a-uuid", name: "Alice" }, T));
  await assert.rejects(issueTicket(env, { uuid: ALICE, name: "bad name" }, T));
});

function fakeFetch(handler) {
  const calls = [];
  const f = async (url, init) => {
    calls.push(String(url));
    return handler(String(url), init, calls.length);
  };
  f.calls = calls;
  return f;
}

test("ticket: never outlives the player certificate (min(12 h, notAfter))", async () => {
  const early = await issueTicket(env, { uuid: ALICE, name: "Alice" }, T, T + 3600_000);
  assert.equal(early.exp, T + 3600_000);
  const late = await issueTicket(env, { uuid: ALICE, name: "Alice" }, T, T + 47 * 3600_000);
  assert.equal(late.exp, T + TICKET_TTL_MS);
  assert.deepEqual(await verifyTicket(env, early.ticket, T), { uuid: ALICE, name: "Alice", exp: T + 3600_000 });
});

// ---------------------------------------------------------------- the proof (S1)

const MOJANG = createFakeMojang();
const TEST_KEYS = { certificate: [MOJANG.publicKeyB64], profile: [MOJANG.publicKeyB64] };
const NONCE_HEX = "ab".repeat(20);
const NONCE = `${NONCE_HEX}.${T + 60_000}.sig`;

test("the challenge prefix is domain-separated", () => {
  assert.equal(CHALLENGE_PREFIX, "cobblify-chat-auth:");
});

test("certificatePayload: uuid msb, uuid lsb, expiry ms (big-endian), then the X.509 DER (Velocity's v2 layout)", () => {
  const der = Uint8Array.from([0x30, 0x82, 0x01, 0x22]);
  const p = certificatePayload("0102030405060708090a0b0c0d0e0f10", 0x0000018c_00000001, der);
  assert.equal(Buffer.from(p).toString("hex"),
    "0102030405060708" + "090a0b0c0d0e0f10" + "0000018c00000001" + "30820122");
  assert.deepEqual(Buffer.from(p), fakePayload("0102030405060708090a0b0c0d0e0f10", 0x0000018c_00000001, der));
});

test("proof: the shared fixture's /auth/finish body verifies with the fixture's test Mojang key", async () => {
  const body = parseProof(JSON.parse(AUTH.finishBody));
  assert.ok(body, "the fixture body is well-formed");
  const keys = { certificate: AUTH.mojangTestPublicKeys, profile: AUTH.mojangTestPublicKeys };
  assert.deepEqual(await verifyProof(body, AUTH.nonceHex, AUTH.now, keys), { ok: true, uuid: AUTH.uuid, name: AUTH.name });
  assert.equal(body.keyExpires, AUTH.keyExpires);
  // The same body against the real (baked) keys: the test certificate is not Mojang's.
  assert.deepEqual(await verifyProof(body, AUTH.nonceHex, AUTH.now, mojangKeys({}, "https://chat.test/")), { code: "key" });
});

test("proof: a good proof made by the fake Mojang verifies; the name comes from the signed textures", async () => {
  const body = parseProof(MOJANG.proof({ nonce: NONCE, uuid: ALICE, name: "Alice", now: T }));
  assert.deepEqual(await verifyProof(body, NONCE_HEX, T, TEST_KEYS), { ok: true, uuid: ALICE, name: "Alice" });
});

test("proof: every failure is refused with its code, checked in order", async () => {
  const other = createFakeMojang();
  const BOB = "9f0e1d2c3b4a59687766554433221100";
  const cert = MOJANG.issueCertificate(ALICE, { keyExpires: T + 47 * 3600_000 });
  const base = { nonce: NONCE, uuid: ALICE, name: "Alice", now: T, cert };
  const cases = [
    ["key-expired", MOJANG.proof({ ...base, cert: MOJANG.issueCertificate(ALICE, { keyExpires: T }) })],
    ["key-expired", MOJANG.proof({ ...base, cert: MOJANG.issueCertificate(ALICE, { keyExpires: T - 1 }) })],
    ["key", MOJANG.proof({ ...base, cert: other.issueCertificate(ALICE, { keyExpires: T + 3600_000 }) })],
    ["key", MOJANG.proof({ ...base, cert: MOJANG.issueCertificate(ALICE, { keyExpires: T + 3600_000, signedUuid: BOB }) })],
    ["key", MOJANG.proof({ ...base, cert: MOJANG.issueCertificate(ALICE, { keyExpires: T + 3600_000, signedExpires: T + 7200_000 }) })],
    ["key", { ...MOJANG.proof(base), keyExpires: cert.keyExpires + 1 }],
    ["key", { ...MOJANG.proof(base), key: MOJANG.issueCertificate(ALICE, { keyExpires: T + 1 }).keyB64 }],
    ["key", { ...MOJANG.proof(base), uuid: BOB }],
    ["sig", MOJANG.proof({ ...base, sig: Buffer.from(createHash("sha256").update("x").digest()).toString("base64") })],
    ["sig", MOJANG.proof({ ...base, nonce: `${"cd".repeat(20)}.1.sig` })],
    ["sig", { ...MOJANG.proof({ ...base, nonce: `${"cd".repeat(20)}.1.sig` }), nonce: NONCE }],
    ["sig", MOJANG.proof({ ...base, sig: MOJANG.proof({ ...base, cert: MOJANG.issueCertificate(ALICE, { keyExpires: T + 1 }) }).sig })],
    ["profile", MOJANG.proof({ ...base, textures: other.signTextures({ profileId: ALICE, profileName: "Alice", timestamp: T }) })],
    ["profile", MOJANG.proof({ ...base, textures: MOJANG.signTextures({ profileId: BOB, profileName: "Alice", timestamp: T }) })],
    ["profile", MOJANG.proof({ ...base, textures: MOJANG.signTextures({ profileId: ALICE, profileName: "bad name!", timestamp: T }) })],
    ["profile", MOJANG.proof({ ...base, textures: MOJANG.signTextures({ profileId: ALICE, profileName: "Alice", timestamp: T - 3600_000 - 1 }) })],
    ["profile", MOJANG.proof({ ...base, textures: MOJANG.signTextures({ profileId: ALICE, profileName: "Alice", timestamp: T + 300_001 }) })],
    ["profile", MOJANG.proof({ ...base, textures: MOJANG.signTextures({ profileId: ALICE, profileName: "Alice", timestamp: "now" }) })],
    ["profile", MOJANG.proof({ ...base, textures: MOJANG.signTextures({ raw: "not json" }) })],
    ["profile", MOJANG.proof({ ...base, textures: { ...MOJANG.signTextures({ profileId: ALICE, profileName: "Alice", timestamp: T }), value: MOJANG.signTextures({ profileId: ALICE, profileName: "Mallory", timestamp: T }).value } })],
  ];
  for (const [code, raw] of cases) {
    const body = parseProof(raw);
    assert.ok(body, `well-formed: ${code}`);
    assert.deepEqual(await verifyProof(body, NONCE_HEX, T, TEST_KEYS), { code }, JSON.stringify(raw).slice(0, 80));
  }
  // The edges that still pass: textures exactly 1 h old or 5 min ahead; a dashed profileId.
  for (const textures of [
    MOJANG.signTextures({ profileId: ALICE, profileName: "Alice", timestamp: T - 3600_000 }),
    MOJANG.signTextures({ profileId: ALICE, profileName: "Alice", timestamp: T + 300_000 }),
    MOJANG.signTextures({ profileId: "6b8a5e1c-2d3f-4a5b-9c8d-7e6f5a4b3c2d", profileName: "Alice", timestamp: T }),
  ]) {
    assert.deepEqual(await verifyProof(parseProof(MOJANG.proof({ ...base, textures })), NONCE_HEX, T, TEST_KEYS),
      { ok: true, uuid: ALICE, name: "Alice" });
  }
});

test("parseProof: shape and caps; anything else is null (400)", () => {
  const good = MOJANG.proof({ nonce: NONCE, uuid: ALICE, name: "Alice", now: T });
  assert.ok(parseProof(good));
  const big = (n) => "A".repeat(n);
  for (const bad of [
    null, [], "x", 5,
    { ...good, nonce: undefined }, { ...good, nonce: 5 },
    { ...good, uuid: "6b8a5e1c-2d3f-4a5b-9c8d-7e6f5a4b3c2d" }, { ...good, uuid: ALICE.toUpperCase() }, { ...good, uuid: undefined },
    { ...good, key: undefined }, { ...good, key: "not base64!" }, { ...good, key: big(1028) }, { ...good, key: "" },
    { ...good, keyExpires: "1" }, { ...good, keyExpires: 1.5 }, { ...good, keyExpires: -1 }, { ...good, keyExpires: 2 ** 60 },
    { ...good, keySig: undefined }, { ...good, keySig: big(1028) },
    { ...good, sig: undefined }, { ...good, sig: big(1028) },
    { ...good, textures: undefined }, { ...good, textures: [] }, { ...good, textures: "x" },
    { ...good, textures: { ...good.textures, value: undefined } }, { ...good, textures: { ...good.textures, value: big(4100) } },
    { ...good, textures: { ...good.textures, signature: big(1028) } }, { ...good, textures: { value: good.textures.value } },
  ]) assert.equal(parseProof(bad), null, JSON.stringify(bad)?.slice(0, 60));
});

test("real Mojang textures (captured) verify against the baked profile keys; a tampered value does not", async () => {
  const r = AUTH.realTextures;
  const baked = mojangKeys({}, "https://chat.test/");
  assert.equal(await verifyTextures(r.value, r.signature, baked.profile), true);
  const decoded = JSON.parse(Buffer.from(r.value, "base64").toString("utf8"));
  assert.equal(decoded.profileId, r.uuid);
  assert.equal(decoded.profileName, r.profileName);
  const tampered = Buffer.from(JSON.stringify({ ...decoded, profileName: "Mallory" })).toString("base64");
  assert.equal(await verifyTextures(tampered, r.signature, baked.profile), false);
  assert.equal(await verifyTextures(r.value, r.signature, [MOJANG.publicKeyB64]), false, "not with a foreign key");
});

test("the baked Mojang keys: two of each, RSA SPKI; entry 0 is shared by both lists", () => {
  assert.equal(PLAYER_CERTIFICATE_KEYS.length, 2);
  assert.equal(PROFILE_PROPERTY_KEYS.length, 2);
  for (const k of [...PLAYER_CERTIFICATE_KEYS, ...PROFILE_PROPERTY_KEYS]) {
    assert.equal(Buffer.from(k, "base64").length, 550);
  }
  assert.equal(PLAYER_CERTIFICATE_KEYS[0], PROFILE_PROPERTY_KEYS[0]);
  assert.deepEqual(mojangKeys({}, "https://cobblify-chat.example.workers.dev/auth/finish"),
    { certificate: PLAYER_CERTIFICATE_KEYS, profile: PROFILE_PROPERTY_KEYS });
});

test("MOJANG_TEST_KEYS replaces the baked keys only for a loopback request host", () => {
  const env = { MOJANG_TEST_KEYS: `${MOJANG.publicKeyB64}, ${AUTH.mojangTestPublicKeys[0]}` };
  const test = { certificate: [MOJANG.publicKeyB64, AUTH.mojangTestPublicKeys[0]], profile: [MOJANG.publicKeyB64, AUTH.mojangTestPublicKeys[0]] };
  for (const url of ["http://127.0.0.1:8787/auth/finish", "http://localhost:1/auth/finish", "http://[::1]:9/auth/finish"]) {
    assert.deepEqual(mojangKeys(env, url), test, url);
  }
  const baked = { certificate: PLAYER_CERTIFICATE_KEYS, profile: PROFILE_PROPERTY_KEYS };
  for (const url of ["https://cobblify-chat.example.workers.dev/auth/finish", "http://127.0.0.1.example.com/x",
    "http://localhost.example/x", "http://10.0.0.1/x", "http://127.0.0.2/x"]) {
    assert.deepEqual(mojangKeys(env, url), baked, url);
  }
  assert.deepEqual(mojangKeys({}, "http://127.0.0.1/x"), baked, "unset: baked");
  assert.deepEqual(mojangKeys({ MOJANG_TEST_KEYS: "" }, "http://127.0.0.1/x"), baked, "empty: baked");
});

test("wrangler.toml never defines MOJANG_TEST_KEYS (it exists only in the smoke's .dev.vars)", () => {
  const toml = readFileSync(new URL("../wrangler.toml", import.meta.url), "utf8");
  const config = toml.split("\n").filter((l) => !l.trim().startsWith("#")).join("\n");
  assert.ok(!config.includes("MOJANG_TEST_KEYS"), "no MOJANG_TEST_KEYS outside comments");
  assert.ok(!/^\s*\[vars\]/m.test(config) || !/MOJANG/.test(config.slice(config.indexOf("[vars]"))), "no Mojang var");
});

test("lookupProfile: Mojang name lookup for owner bans", async () => {
  const ok = fakeFetch(() => Response.json({ id: ALICE, name: "Alice" }));
  assert.deepEqual(await lookupProfile({ base: "https://api.mojang.com", name: "alice", fetchImpl: ok }), { uuid: ALICE, name: "Alice" });
  assert.equal(ok.calls[0], "https://api.mojang.com/users/profiles/minecraft/alice");
  assert.equal(await lookupProfile({ base: "https://api.mojang.com", name: "ghost", fetchImpl: fakeFetch(() => new Response(null, { status: 204 })) }), null);
  assert.equal(await lookupProfile({ base: "https://api.mojang.com", name: "ghost", fetchImpl: fakeFetch(() => new Response("", { status: 404 })) }), null);
  await assert.rejects(lookupProfile({ base: "https://api.mojang.com", name: "x", fetchImpl: fakeFetch(() => new Response("", { status: 500 })) }));
  await assert.rejects(lookupProfile({ base: "https://api.mojang.com", name: "x", fetchImpl: fakeFetch(() => { throw new TypeError("net"); }) }));
});

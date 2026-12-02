/**
 * Auth primitives (C1): the stateless signed nonce (60 s), the 12 h ticket with a key id for
 * rotation, the salted serverId, and the Mojang hasJoined call (one retry after 250 ms on a network
 * error, the identity taken from Mojang's answer, never from the request).
 */
import test from "node:test";
import assert from "node:assert/strict";
import { createHash, createHmac } from "node:crypto";
import {
  issueNonce, verifyNonce, issueTicket, verifyTicket, deriveServerId, hasJoined, lookupProfile,
  NONCE_TTL_MS, TICKET_TTL_MS, signingKeys,
} from "../src/auth.js";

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

test("deriveServerId hashes the prefix, nonce hex and salt", async () => {
  const id = await deriveServerId("a".repeat(40), "b".repeat(32));
  assert.equal(id, "33ad50dcb2b1eded2b00550537e0092866c120b5");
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

test("hasJoined: exact URL with username and serverId, no ip; identity from Mojang's answer", async () => {
  const fetchImpl = fakeFetch(() => Response.json({ id: ALICE, name: "Alice", properties: [] }));
  const r = await hasJoined({ base: "https://sessionserver.mojang.com", name: "alice", serverId: "ab".repeat(20), fetchImpl, sleep: async () => {} });
  assert.deepEqual(r, { status: "ok", uuid: ALICE, name: "Alice" });
  assert.deepEqual(fetchImpl.calls, [
    `https://sessionserver.mojang.com/session/minecraft/hasJoined?username=alice&serverId=${"ab".repeat(20)}`,
  ]);
  assert.ok(!fetchImpl.calls[0].includes("ip="));
});

test("hasJoined: a dashed Mojang id is normalized; a trailing slash on the base is tolerated", async () => {
  const fetchImpl = fakeFetch(() => Response.json({ id: "6b8a5e1c-2d3f-4a5b-9c8d-7e6f5a4b3c2d", name: "Alice" }));
  const r = await hasJoined({ base: "http://127.0.0.1:9/", name: "Alice", serverId: "c".repeat(40), fetchImpl, sleep: async () => {} });
  assert.equal(r.uuid, ALICE);
  assert.equal(fetchImpl.calls[0], `http://127.0.0.1:9/session/minecraft/hasJoined?username=Alice&serverId=${"c".repeat(40)}`);
});

test("hasJoined: 204, other statuses and a malformed body are refusals", async () => {
  for (const res of [
    () => new Response(null, { status: 204 }),
    () => new Response("no", { status: 403 }),
    () => new Response("busy", { status: 503 }),
    () => new Response("not json", { status: 200 }),
    () => Response.json({ id: "nope", name: "Alice" }),
    () => Response.json({ id: ALICE, name: "bad name!" }),
  ]) {
    const r = await hasJoined({ base: "https://x", name: "Alice", serverId: "c".repeat(40), fetchImpl: fakeFetch(res), sleep: async () => {} });
    assert.equal(r.status, "refused");
    assert.ok(!("uuid" in r) && !("name" in r));
  }
  const r = await hasJoined({ base: "https://x", name: "Alice", serverId: "c".repeat(40), fetchImpl: fakeFetch(() => new Response("no", { status: 403 })), sleep: async () => {} });
  assert.equal(r.mojang, 403, "a refused answer carries Mojang's status for the live-tail log");
});

test("hasJoined: a network error retries once after 250 ms; two errors mean unreachable", async () => {
  const sleeps = [];
  const sleep = async (ms) => { sleeps.push(ms); };
  const flaky = fakeFetch((url, init, n) => {
    if (n === 1) throw new TypeError("network");
    return Response.json({ id: ALICE, name: "Alice" });
  });
  assert.equal((await hasJoined({ base: "https://x", name: "Alice", serverId: "c".repeat(40), fetchImpl: flaky, sleep })).status, "ok");
  assert.deepEqual(sleeps, [250]);
  assert.equal(flaky.calls.length, 2);

  const down = fakeFetch(() => { throw new TypeError("network"); });
  assert.deepEqual(await hasJoined({ base: "https://x", name: "Alice", serverId: "c".repeat(40), fetchImpl: down, sleep }), { status: "unreachable" });
  assert.equal(down.calls.length, 2);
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

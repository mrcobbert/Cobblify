/**
 * The Worker router (C1, Amendments 12, 17, 19; TASK 2026-12-02 S1), driven in-process with an injected env: a HUB
 * namespace stub records every call, so "refused before the Durable Object" is asserted directly. /auth/finish
 * verifies a Mojang-signed proof with baked keys (a test "Mojang" key through MOJANG_TEST_KEYS on a loopback host)
 * and makes no outbound request: both deps.fetch and globalThis.fetch are spies that must stay unused.
 * Statuses: /auth/finish 400/401 {code}/403/503, /ws 401/403/426/429.
 */
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { route } from "../src/router.js";
import { createUpgradeLimiter } from "../src/limits.js";
import { issueTicket, verifyTicket } from "../src/auth.js";
import { createFakeMojang } from "../scripts/fake-mojang.mjs";

const KEY = "dev-only-test-key-0123456789abcdef0123456789abcdef";
const T = 1_764_633_600_000;
const ALICE = "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d";
const BOB = "9f0e1d2c3b4a59687766554433221100";
const LOCAL = "http://127.0.0.1:8787";
const AUTH = JSON.parse(readFileSync(new URL("./fixtures/frames.json", import.meta.url), "utf8")).auth;
const MOJANG = createFakeMojang();

function makeHub({ banned = [], wsResponse = null, banThrows = false } = {}) {
  const calls = { idFromName: [], get: [], fetch: [], isBanned: [], isBannedNames: [] };
  const stub = {
    async isBanned(uuid, name) {
      calls.isBanned.push(uuid);
      calls.isBannedNames.push(name);
      if (banThrows) throw new Error("hub down");
      return banned.includes(uuid);
    },
    async fetch(req) {
      calls.fetch.push(req);
      return wsResponse ? wsResponse() : new Response("hub-accepted", { status: 200 });
    },
  };
  const ns = {
    idFromName(name) { calls.idFromName.push(name); return { name }; },
    get(id, opts) { calls.get.push({ id, opts }); return stub; },
  };
  return { ns, calls };
}

/** A fetch that must never be called: the sign-in makes no outbound request. */
function forbiddenFetch() {
  const calls = [];
  const f = async (url) => { calls.push(String(url)); throw new Error("outbound fetch during sign-in: " + url); };
  f.calls = calls;
  return f;
}

test("/auth/finish stops reading a body that is too large", async () => {
  const { call, hub } = setup();
  let pulled = 0;
  const body = new ReadableStream({
    pull(c) { if (++pulled > 1000) c.close(); else c.enqueue(new Uint8Array(1024).fill(32)); },
  });
  const res = await call("/auth/finish", { method: "POST", body, duplex: "half" });
  assert.equal(res.status, 400);
  assert.ok(pulled < 20, `read ${pulled} KB of an endless body`);
  assert.equal(hub.calls.isBanned.length, 0);
});

function setup({ hub = makeHub(), env: extra = {}, now = T, origin = LOCAL } = {}) {
  const clock = { t: now };
  const fetch = forbiddenFetch();
  const deps = { now: () => clock.t, fetch, upgrades: createUpgradeLimiter() };
  const env = { TOKEN_KEY: KEY, HUB: hub.ns, MOJANG_TEST_KEYS: MOJANG.publicKeyB64, ...extra };
  const call = (path, init = {}) => route(new Request(origin + path, init), env, deps);
  return { hub, fetch, deps, env, clock, call };
}

/** Runs fn with globalThis.fetch and console.log replaced; returns the log lines. fn must leave fetch unused. */
async function guarded(fn) {
  const realFetch = globalThis.fetch;
  const realLog = console.log;
  const global = forbiddenFetch();
  const logs = [];
  globalThis.fetch = global;
  console.log = (...parts) => { logs.push(parts.join(" ")); };
  try {
    await fn();
  } finally {
    globalThis.fetch = realFetch;
    console.log = realLog;
  }
  assert.deepEqual(global.calls, [], "globalThis.fetch was never called");
  return logs;
}

const post = (body) => ({ method: "POST", headers: { "content-type": "application/json" }, body: typeof body === "string" ? body : JSON.stringify(body) });

async function startNonce(s) {
  const r = await s.call("/auth/start", { method: "POST" });
  assert.equal(r.status, 200);
  return r.json();
}

test("GET /health answers {ok:true} without touching the hub", async () => {
  const s = setup();
  const r = await s.call("/health");
  assert.equal(r.status, 200);
  assert.deepEqual(await r.json(), { ok: true });
  assert.equal(s.hub.calls.get.length, 0);
});

test("unknown paths are 404; wrong methods are 405", async () => {
  const s = setup();
  assert.equal((await s.call("/nope")).status, 404);
  assert.equal((await s.call("/")).status, 404);
  assert.equal((await s.call("/auth/start")).status, 405);
  assert.equal((await s.call("/auth/finish")).status, 405);
  assert.equal((await s.call("/health", { method: "POST" })).status, 405);
  assert.equal((await s.call("/ws", { method: "POST" })).status, 405);
});

test("POST /auth/start returns a signed nonce valid 60 s", async () => {
  const s = setup();
  const { nonce, exp } = await startNonce(s);
  assert.equal(exp, T + 60_000);
  assert.match(nonce, /^[0-9a-f]{40}\.\d+\.[A-Za-z0-9_-]{43}$/);
});

async function proofFor(s, { uuid = ALICE, name = "Alice", ...rest } = {}) {
  const { nonce } = await startNonce(s);
  return MOJANG.proof({ nonce, uuid, name, now: s.clock.t, ...rest });
}

test("POST /auth/finish: a Mojang-signed proof gets a ticket for the certificate's UUID and the textures' name, with no outbound request", async () => {
  let s;
  const logs = await guarded(async () => {
    s = setup();
    const r = await s.call("/auth/finish", post(await proofFor(s)));
    assert.equal(r.status, 200);
    const body = await r.json();
    assert.deepEqual(Object.keys(body), ["ticket", "uuid", "name", "exp", "ttl"]);
    assert.equal(body.uuid, ALICE);
    assert.equal(body.name, "Alice");
    assert.equal(body.exp, T + 12 * 3600 * 1000);
    assert.equal(body.ttl, 12 * 3600 * 1000);
    assert.deepEqual(await verifyTicket(s.env, body.ticket, T), { uuid: ALICE, name: "Alice", exp: body.exp });
  });
  assert.deepEqual(s.fetch.calls, [], "deps.fetch was never called");
  assert.deepEqual(s.hub.calls.isBanned, [ALICE], "one ban RPC");
  assert.deepEqual(s.hub.calls.idFromName, ["hub"]);
  assert.deepEqual(logs, []);
});

test("POST /auth/finish: the shared fixture's body (the Java client's exact bytes) gets the fixture's ticket identity", async () => {
  await guarded(async () => {
    const s = setup({ now: AUTH.now, env: { TOKEN_KEY: AUTH.tokenKey, MOJANG_TEST_KEYS: AUTH.mojangTestPublicKeys.join(",") } });
    const r = await s.call("/auth/finish", post(AUTH.finishBody));
    assert.equal(r.status, 200);
    const body = await r.json();
    assert.deepEqual({ uuid: body.uuid, name: body.name, exp: body.exp, ttl: body.ttl }, AUTH.ticket);
    assert.deepEqual(s.fetch.calls, []);
  });
});

test("POST /auth/finish: the ticket never outlives the certificate; ttl says how long it has left", async () => {
  const s = setup();
  const cert = MOJANG.issueCertificate(ALICE, { keyExpires: T + 5 * 3600_000 });
  const r = await s.call("/auth/finish", post(await proofFor(s, { cert })));
  assert.equal(r.status, 200);
  const body = await r.json();
  assert.equal(body.exp, T + 5 * 3600_000);
  assert.equal(body.ttl, 5 * 3600_000);
});

test("POST /auth/finish: test keys are ignored on a non-loopback host, so a test-signed proof is refused (key)", async () => {
  await guarded(async () => {
    const s = setup({ origin: "https://chat.test" });
    const r = await s.call("/auth/finish", post(await proofFor(s)));
    assert.equal(r.status, 401);
    assert.deepEqual(await r.json(), { code: "key" });
    assert.equal(s.hub.calls.isBanned.length, 0);
  });
});

test("POST /auth/finish: each refusal is 401 with its code, logged as {auth:code} with no identity, before the hub", async () => {
  const other = createFakeMojang();
  const make = {
    nonce: async (s) => ({ ...(await proofFor(s)), nonce: "00".repeat(20) + ".1.x" }),
    "key-expired": (s) => proofFor(s, { cert: MOJANG.issueCertificate(ALICE, { keyExpires: T }) }),
    key: (s) => proofFor(s, { cert: other.issueCertificate(ALICE, { keyExpires: T + 3600_000 }) }),
    sig: async (s) => {
      const p = await proofFor(s);
      return { ...p, sig: (await proofFor(s)).sig };
    },
    profile: (s) => proofFor(s, { textures: MOJANG.signTextures({ profileId: BOB, profileName: "Alice", timestamp: T }) }),
  };
  for (const [code, build] of Object.entries(make)) {
    let s;
    const logs = await guarded(async () => {
      s = setup();
      const r = await s.call("/auth/finish", post(await build(s)));
      assert.equal(r.status, 401, code);
      assert.deepEqual(await r.json(), { code });
    });
    assert.deepEqual(logs, [JSON.stringify({ auth: code })], code);
    assert.deepEqual(s.fetch.calls, []);
    assert.equal(s.hub.calls.get.length, 0, "the hub is not touched");
    for (const l of logs) assert.ok(!l.includes(ALICE) && !l.includes("Alice"), "no identity in the log");
  }
});

test("POST /auth/finish: an expired nonce is 401 nonce", async () => {
  const s = setup();
  const p = await proofFor(s);
  s.clock.t = T + 60_001;
  const r = await s.call("/auth/finish", post(p));
  assert.equal(r.status, 401);
  assert.deepEqual(await r.json(), { code: "nonce" });
});

test("POST /auth/finish: malformed requests are 400 and never reach the hub", async () => {
  const s = setup();
  const good = await proofFor(s);
  for (const body of [
    "not json", "[]", "null",
    { ...good, nonce: undefined },
    { ...good, uuid: "short" },
    { ...good, key: "%%%" },
    { ...good, keyExpires: "soon" },
    { ...good, sig: undefined },
    { ...good, textures: null },
    { name: "Alice", nonce: good.nonce, salt: "0123456789abcdef0123456789abcdef" },
    JSON.stringify({ ...good, pad: "x".repeat(8200) }),
  ]) {
    const r = await s.call("/auth/finish", post(body));
    assert.equal(r.status, 400, JSON.stringify(body).slice(0, 60));
  }
  assert.equal(s.hub.calls.get.length, 0);
});

test("POST /auth/finish: a banned UUID is 403 {code:'banned'}", async () => {
  const s = setup({ hub: makeHub({ banned: [ALICE] }) });
  const r = await s.call("/auth/finish", post(await proofFor(s, { name: "Alice_Renamed" })));
  assert.equal(r.status, 403);
  assert.deepEqual(await r.json(), { code: "banned" });
  // code-1 O1: the hub gets the name Mojang signed, so a renamed player's ban row can follow them for unban.
  assert.deepEqual(s.hub.calls.isBannedNames, ["Alice_Renamed"], "the ban RPC carries the signed current name");
});

test("POST /auth/finish: an unreachable hub fails closed with 503", async () => {
  const s = setup({ hub: makeHub({ banThrows: true }) });
  assert.equal((await s.call("/auth/finish", post(await proofFor(s)))).status, 503);
});

test("no TOKEN_KEY (or a short one): auth and /ws answer 503, health still works", async () => {
  for (const TOKEN_KEY of [undefined, "", "short"]) {
    const s = setup({ env: { TOKEN_KEY } });
    assert.equal((await s.call("/auth/start", { method: "POST" })).status, 503);
    assert.equal((await s.call("/auth/finish", post({ nonce: "x" }))).status, 503);
    assert.equal((await s.call("/ws", { headers: { upgrade: "websocket", authorization: "Bearer x" } })).status, 503);
    assert.equal((await s.call("/health")).status, 200);
    assert.equal(s.hub.calls.get.length, 0);
  }
});

async function ticketFor(env, uuid, name, now = T) {
  return (await issueTicket(env, { uuid, name }, now)).ticket;
}

test("GET /ws without an upgrade header is 426", async () => {
  const s = setup();
  const t = await ticketFor(s.env, ALICE, "Alice");
  assert.equal((await s.call("/ws", { headers: { authorization: `Bearer ${t}` } })).status, 426);
  assert.equal(s.hub.calls.get.length, 0);
});

test("GET /ws without a valid ticket is 401 before the Durable Object is called", async () => {
  const s = setup();
  const expired = await ticketFor(s.env, ALICE, "Alice", T - 13 * 3600 * 1000);
  const foreign = await ticketFor({ TOKEN_KEY: "another-dev-only-key-000000000000000000000" }, ALICE, "Alice");
  for (const auth of [undefined, "", "Bearer", "Bearer ", "Basic abc", "Bearer junk", `Bearer ${expired}`, `Bearer ${foreign}`]) {
    const headers = { upgrade: "websocket" };
    if (auth !== undefined) headers.authorization = auth;
    const r = await s.call("/ws", { headers });
    assert.equal(r.status, 401, String(auth));
  }
  assert.equal(s.hub.calls.get.length, 0);
  assert.equal(s.hub.calls.fetch.length, 0);
});

test("GET /ws with a valid ticket forwards to the one hub with identity headers set by the Worker", async () => {
  const s = setup();
  const t = await ticketFor(s.env, ALICE, "Alice");
  const r = await s.call("/ws", {
    headers: {
      upgrade: "websocket",
      authorization: `Bearer ${t}`,
      "x-uuid": BOB, "x-name": "Bob", "x-exp": "99999999999999",
    },
  });
  assert.equal(r.status, 200);
  assert.equal(await r.text(), "hub-accepted");
  assert.deepEqual(s.hub.calls.idFromName, ["hub"]);
  assert.deepEqual(s.hub.calls.get[0].opts, { locationHint: "enam" });
  const fwd = s.hub.calls.fetch[0];
  assert.equal(fwd.headers.get("x-uuid"), ALICE);
  assert.equal(fwd.headers.get("x-name"), "Alice");
  assert.equal(fwd.headers.get("x-exp"), String(T + 12 * 3600 * 1000));
  assert.equal(fwd.headers.get("authorization"), null, "the ticket does not travel to the hub");
  assert.equal(fwd.headers.get("upgrade"), "websocket");
});

test("GET /ws passes the hub's refusal through (403 banned or kill)", async () => {
  const s = setup({ hub: makeHub({ wsResponse: () => Response.json({ code: "kill" }, { status: 403 }) }) });
  const t = await ticketFor(s.env, ALICE, "Alice");
  const r = await s.call("/ws", { headers: { upgrade: "websocket", authorization: `Bearer ${t}` } });
  assert.equal(r.status, 403);
  assert.deepEqual(await r.json(), { code: "kill" });
});

test("GET /ws: more than 6 upgrades a minute for one UUID is 429 without calling the hub", async () => {
  const s = setup();
  const ta = await ticketFor(s.env, ALICE, "Alice");
  const tb = await ticketFor(s.env, BOB, "Bob");
  const up = (t) => s.call("/ws", { headers: { upgrade: "websocket", authorization: `Bearer ${t}` } });
  for (let i = 0; i < 6; i++) assert.equal((await up(ta)).status, 200);
  assert.equal((await up(ta)).status, 429);
  assert.equal(s.hub.calls.fetch.length, 6);
  assert.equal((await up(tb)).status, 200, "another UUID is unaffected");
  s.clock.t = T + 60_001;
  assert.equal((await up(ta)).status, 200, "the window slides");
});

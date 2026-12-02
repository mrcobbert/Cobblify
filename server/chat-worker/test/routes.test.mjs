/**
 * The Worker router (C1, Amendments 12, 17, 19), driven in-process with an injected env: a HUB
 * namespace stub records every call, so "refused before the Durable Object" is asserted directly.
 * Mojang is a stubbed fetch. Statuses: /auth/finish 400/401/403/502, /ws 401/403/426/429.
 */
import test from "node:test";
import assert from "node:assert/strict";
import { route } from "../src/router.js";
import { createUpgradeLimiter } from "../src/limits.js";
import { deriveServerId, issueTicket, verifyTicket } from "../src/auth.js";

const KEY = "dev-only-test-key-0123456789abcdef0123456789abcdef";
const T = 1_764_633_600_000;
const ALICE = "6b8a5e1c2d3f4a5b9c8d7e6f5a4b3c2d";
const BOB = "9f0e1d2c3b4a59687766554433221100";
const SALT = "0123456789abcdef0123456789abcdef";
const BASE = "http://mojang.test";

function makeHub({ banned = [], wsResponse = null, banThrows = false } = {}) {
  const calls = { idFromName: [], get: [], fetch: [], isBanned: [] };
  const stub = {
    async isBanned(uuid) {
      calls.isBanned.push(uuid);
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

function mojang(handler) {
  const calls = [];
  const f = async (url, init) => { calls.push(String(url)); return handler(new URL(String(url)), calls.length); };
  f.calls = calls;
  return f;
}

const joinedAs = (id, name) => mojang(() => Response.json({ id, name }));

function setup({ hub = makeHub(), fetch = joinedAs(ALICE, "Alice"), env: extra = {}, now = T } = {}) {
  const clock = { t: now };
  const sleeps = [];
  const deps = {
    now: () => clock.t,
    fetch,
    sleep: async (ms) => { sleeps.push(ms); },
    upgrades: createUpgradeLimiter(),
  };
  const env = { TOKEN_KEY: KEY, HUB: hub.ns, MOJANG_SESSION_URL: BASE, ...extra };
  const call = (path, init = {}) => route(new Request("https://chat.test" + path, init), env, deps);
  return { hub, fetch, deps, env, clock, sleeps, call };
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

test("POST /auth/finish: salted serverId to hasJoined, identity from Mojang, a 12 h ticket", async () => {
  const s = setup();
  const { nonce } = await startNonce(s);
  const r = await s.call("/auth/finish", post({ name: "alice", nonce, salt: SALT }));
  assert.equal(r.status, 200);
  const body = await r.json();
  assert.equal(body.uuid, ALICE);
  assert.equal(body.name, "Alice", "Mojang's spelling, not the request's");
  assert.equal(body.exp, T + 12 * 3600 * 1000);
  assert.deepEqual(await verifyTicket(s.env, body.ticket, T), { uuid: ALICE, name: "Alice", exp: body.exp });
  const sid = await deriveServerId(nonce.split(".")[0], SALT);
  assert.deepEqual(s.fetch.calls, [`${BASE}/session/minecraft/hasJoined?username=alice&serverId=${sid}`]);
  assert.notEqual(sid, nonce.split(".")[0], "the raw nonce is never the serverId");
  assert.deepEqual(s.hub.calls.isBanned, [ALICE], "one ban RPC");
  assert.deepEqual(s.hub.calls.idFromName, ["hub"]);
});

test("POST /auth/finish defaults to Mojang's real session server", async () => {
  const s = setup({ env: { MOJANG_SESSION_URL: undefined } });
  const { nonce } = await startNonce(s);
  assert.equal((await s.call("/auth/finish", post({ name: "Alice", nonce, salt: SALT }))).status, 200);
  assert.ok(s.fetch.calls[0].startsWith("https://sessionserver.mojang.com/session/minecraft/hasJoined?"));
});

test("POST /auth/finish: malformed requests are 400 and never reach Mojang", async () => {
  const s = setup();
  const { nonce } = await startNonce(s);
  for (const body of [
    "not json", "[]", "null",
    { nonce, salt: SALT },
    { name: "Alice", salt: SALT },
    { name: "Alice", nonce },
    { name: "Alice", nonce, salt: "short" },
    { name: "Alice", nonce, salt: SALT.toUpperCase() },
    { name: "bad name!", nonce, salt: SALT },
    { name: "x".repeat(17), nonce, salt: SALT },
    { name: "Alice", nonce: 5, salt: SALT },
    JSON.stringify({ name: "Alice", nonce, salt: SALT, pad: "x".repeat(1100) }),
  ]) {
    const r = await s.call("/auth/finish", post(body));
    assert.equal(r.status, 400, JSON.stringify(body).slice(0, 60));
  }
  assert.equal(s.fetch.calls.length, 0);
});

test("POST /auth/finish: a bad or expired nonce is 401 and never reaches Mojang", async () => {
  const s = setup();
  const { nonce } = await startNonce(s);
  const [hex, e, sig] = nonce.split(".");
  const tampered = `${hex.slice(0, -1)}${hex.endsWith("0") ? "1" : "0"}.${e}.${sig}`;
  assert.equal((await s.call("/auth/finish", post({ name: "Alice", nonce: tampered, salt: SALT }))).status, 401);
  s.clock.t = T + 60_001;
  assert.equal((await s.call("/auth/finish", post({ name: "Alice", nonce, salt: SALT }))).status, 401);
  assert.equal(s.fetch.calls.length, 0);
});

test("POST /auth/finish: hasJoined not 200 is 401", async () => {
  for (const res of [() => new Response(null, { status: 204 }), () => new Response("x", { status: 403 })]) {
    const s = setup({ fetch: mojang(res) });
    const { nonce } = await startNonce(s);
    assert.equal((await s.call("/auth/finish", post({ name: "Alice", nonce, salt: SALT }))).status, 401);
    assert.equal(s.hub.calls.isBanned.length, 0);
  }
});

test("POST /auth/finish: Mojang unreachable twice is 502, after one retry 250 ms later", async () => {
  const s = setup({ fetch: mojang(() => { throw new TypeError("network"); }) });
  const { nonce } = await startNonce(s);
  const r = await s.call("/auth/finish", post({ name: "Alice", nonce, salt: SALT }));
  assert.equal(r.status, 502);
  assert.equal(s.fetch.calls.length, 2);
  assert.deepEqual(s.sleeps, [250]);
});

test("POST /auth/finish: a banned UUID is 403 {code:'banned'}", async () => {
  const s = setup({ hub: makeHub({ banned: [ALICE] }) });
  const { nonce } = await startNonce(s);
  const r = await s.call("/auth/finish", post({ name: "Alice", nonce, salt: SALT }));
  assert.equal(r.status, 403);
  assert.deepEqual(await r.json(), { code: "banned" });
});

test("POST /auth/finish: an unreachable hub fails closed with 503", async () => {
  const s = setup({ hub: makeHub({ banThrows: true }) });
  const { nonce } = await startNonce(s);
  assert.equal((await s.call("/auth/finish", post({ name: "Alice", nonce, salt: SALT }))).status, 503);
});

test("no TOKEN_KEY (or a short one): auth and /ws answer 503, health still works", async () => {
  for (const TOKEN_KEY of [undefined, "", "short"]) {
    const s = setup({ env: { TOKEN_KEY } });
    assert.equal((await s.call("/auth/start", { method: "POST" })).status, 503);
    assert.equal((await s.call("/auth/finish", post({ name: "Alice", nonce: "x", salt: SALT }))).status, 503);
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

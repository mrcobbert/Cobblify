/**
 * What one caller may cost everybody else. Every player's build carries the same token, so these run
 * the real worker.fetch as "a player": the non-owner token plus the address Cloudflare reports.
 */
import test from "node:test";
import assert from "node:assert/strict";
import worker from "../src/worker.js";
import { clientKey, overLimit } from "../src/limits.js";

const OWNER = "Owner_limits_0123456789";
const ctx = { waitUntil(p) { Promise.resolve(p).catch(() => {}); } };

function makeKv() {
  const store = new Map();
  return {
    store,
    async get(k, type) { const v = store.get(k); return v == null ? null : type === "json" ? JSON.parse(v) : v; },
    async put(k, v) { store.set(k, v); },
    async delete(k) { store.delete(k); },
  };
}

/** A rate-limit binding that allows `max` calls per key. */
function limiter(max) {
  const used = new Map();
  return { used, async limit({ key }) { used.set(key, (used.get(key) ?? 0) + 1); return { success: used.get(key) <= max }; } };
}

let tokenN = 0;
/** A Worker with its own fresh player token, so no isolate state carries over between tests. */
function setup(extra = {}) {
  const token = `Player_limits_${String(++tokenN).padStart(8, "0")}`;
  const env = { STATS_TOKEN: `${OWNER},${token}`, STATS_KV: makeKv(), URCHIN_KEY: "owner-key-0123456789", ...extra };
  const call = (path, init = {}, ip = "203.0.113.7") => worker.fetch(new Request("https://x" + path, {
    ...init, headers: { "X-BedwarsQol-Token": token, "X-BWQOL-Urchin": "1", "CF-Connecting-IP": ip },
  }), env, ctx);
  return { env, call };
}

let asked; // uuids per provider call
test.beforeEach(() => {
  asked = [];
  globalThis.caches = { default: {
    async match(req) {
      return /\/bedwars\//.test(req.url) ? Response.json({ success: true, state: "OK", displayName: "x" }) : undefined;
    },
    async put() {},
  } };
  globalThis.fetch = async (url, init) => {
    assert.match(String(url), /\/v3\/players$/, "only the tag provider may be called here");
    const { uuids } = JSON.parse(init.body);
    asked.push(uuids.length);
    return Response.json({ players: Object.fromEntries(uuids.map((u) => [u, []])) });
  };
});

const uuid = (i) => i.toString(16).padStart(32, "0");

test("clientKey: an IPv4 address, or the /48 an IPv6 caller may own", () => {
  const key = (ip) => clientKey(new Request("https://x", { headers: ip ? { "CF-Connecting-IP": ip } : {} }));
  assert.equal(key("203.0.113.7"), "203.0.113.7");
  assert.equal(key("2001:db8:1:2:aaaa:bbbb:cccc:dddd"), "2001:db8:1");
  assert.equal(key("2001:DB8:1:ff02::9"), "2001:db8:1", "another network of the same connection");
  assert.equal(key("2001:db8:2::9"), "2001:db8:2");
  assert.equal(key("2001:db8::1"), "2001:db8:0");
  assert.equal(key("::1"), "0:0:0");
  assert.equal(key(null), "");
});

test("overLimit: no binding, no address or a failing binding never blocks a caller", async () => {
  assert.equal(await overLimit(undefined, "a"), false);
  assert.equal(await overLimit(limiter(0), ""), false);
  assert.equal(await overLimit({ async limit() { throw new Error("down"); } }, "a"), false);
  assert.equal(await overLimit(limiter(0), "a"), true);
});

test("lookups past the limit answer 429, for that address only", async () => {
  const { call } = setup({ LOOKUP_LIMIT: limiter(2) });
  for (const path of ["/bedwars/One", "/bedwars/batch?names=One"]) assert.equal((await call(path)).status, 200);
  for (const path of ["/bedwars/One", "/bedwars/batch?names=One", "/duels/One", "/urchin/One", "/test/One", "/health"]) {
    const res = await call(path);
    assert.equal(res.status, 429, path);
    assert.equal((await res.json()).error, "rate_limited");
  }
  assert.equal((await call("/bedwars/One", {}, "203.0.113.8")).status, 200, "another address is unaffected");
});

test("update events past the limit are not stored", async () => {
  let rows = 0;
  const UPDATE_EVENTS = { prepare: () => ({ bind: () => ({ run: async () => { rows++; } }) }) };
  const { call } = setup({ EVENT_LIMIT: limiter(3), UPDATE_EVENTS });
  const body = JSON.stringify({ event: "check_ok", currentVersion: "0.19.0", platform: "darwin", arch: "aarch64" });
  const codes = [];
  for (let i = 0; i < 5; i++) codes.push((await call("/launcher/update-event", { method: "POST", body })).status);
  assert.deepEqual(codes, [204, 204, 204, 429, 429]);
  assert.equal(rows, 3);
});

test("provider calls past the limit are skipped: stats still answer, the player stays retryable", async () => {
  const { call } = setup({ PROVIDER_LIMIT: limiter(1) });
  const first = await (await call(`/bedwars/One?uuid=${uuid(1)}`)).json();
  assert.equal(first.urchinChecked, true);
  const second = await (await call(`/bedwars/Two?uuid=${uuid(2)}`)).json();
  assert.equal(second.success, true);
  assert.equal(second.urchinChecked, undefined, "not concluded");
  assert.equal(second.urchinUnavailable, undefined, "and not given up on");
  assert.equal(asked.length, 1);
  const other = await (await call(`/bedwars/Three?uuid=${uuid(3)}`, {}, "203.0.113.8")).json();
  assert.equal(other.urchinChecked, true, "another address is unaffected");
});

test("a batch looks up tags only for the names it serves", async () => {
  const { call } = setup();
  const ids = Array.from({ length: 200 }, (_, i) => uuid(1000 + i));
  const names = ids.map((_, i) => `Many${i}`);
  const text = await (await call(`/bedwars/batch?names=${names}&uuids=${ids}`)).text();
  assert.equal(new Set(text.trim().split("\n").map((l) => JSON.parse(l).name)).size, 24);
  assert.deepEqual(asked, [24]);
});

test("a served name with two different uuids still resolves neither, wherever the second one sits", async () => {
  const { call } = setup();
  const names = ["Twin", ...Array.from({ length: 40 }, (_, i) => `Fill${i}`), "tWIN"];
  const ids = names.map((_, i) => uuid(2000 + i));
  await (await call(`/bedwars/batch?names=${names}&uuids=${ids}`)).text();
  assert.deepEqual(asked, [23]);
});

test("the key routes stop reading a body that is too large", async () => {
  for (const path of ["/urchin/key", "/seraph/key"]) {
    const { call } = setup({ URCHIN_KEY: undefined });
    let pulled = 0;
    const body = new ReadableStream({
      pull(c) { if (++pulled > 1000) c.close(); else c.enqueue(new Uint8Array(1024).fill(32)); },
    });
    const res = await call(path, { method: "POST", body, duplex: "half" });
    assert.equal(res.status, 400, path);
    assert.ok(pulled < 10, `${path} read ${pulled} KB of an endless body`);
  }
});

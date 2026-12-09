/**
 * `/duels/<name>` and `/duels/batch` against the real Worker under miniflare-in-wrangler
 * (unstable_dev), with a local server standing in for hypixel.net (HYPIXEL_BASE) and shmeado
 * (SHMEADO_BASE). The origin serves trimmed copies of real player pages (test/fixtures/duels-*).
 *
 * Pins (TASK A1, A3): the Duels body shape and states, the same auth / name validation / fresh /
 * Urchin / retired-Seraph handling as /bedwars, Bed Wars and Duels lookups of one player cached
 * and single-flighted apart, and no fallback source for Duels while the origin breaker is set.
 *
 * The tail of the file checks the cache keys in-process (stubbed caches + KV): Duels uses its own
 * L1 path and KV prefix, Bed Wars keeps `cache/bedwars/v2/` and `bw:v2:`.
 *
 * ORDER MATTERS: the breaker test trips the blocked flag for this Worker instance, so it runs last
 * among the Worker tests.
 */
import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import os from "node:os";
import { once } from "node:events";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { readCached, writeCached, CACHE_TTL_SEC } from "../src/cache.js";
import { BEDWARS, DUELS, GAMES } from "../src/games.js";

// workerd (wrangler local dev) cannot connect back to loopback on this platform, so the
// origin fixture binds 0.0.0.0 and the Worker reaches it via the machine's LAN address.
function lanAddress() {
  for (const ifaces of Object.values(os.networkInterfaces())) {
    for (const i of ifaces || []) {
      if (i.family === "IPv4" && !i.internal) return i.address;
    }
  }
  return null;
}

const TOKEN = "test-token_0123456789";
const UUID = "069a79f444e94726a5befca90e38aaf5";
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const fixture = (name) =>
  readFileSync(fileURLToPath(new URL(`./fixtures/${name}`, import.meta.url)), "utf8");

const OK_HTML = fixture("duels-ok-gamerboy80.html");
const NEVER_HTML = fixture("duels-never-notch.html");
// The Bed Wars block without the Duels block: a short read or drift, never a nick.
const BW_ONLY_HTML = OK_HTML.slice(0, OK_HTML.indexOf('<div id="stats-content-duels"')) + "</div></body></html>";
const NICKED_HTML = "<html><body><h1>Some profile without stats</h1></body></html>";
const NOT_FOUND_HTML =
  '<html data-template="error"><head><title>Oops! We ran into some problems. | Hypixel Forums' +
  "</title></head><body><!--" + "p".repeat(42_000) + "--></body></html>";
const CHALLENGE_HTML = "<html><head><title>Just a moment...</title></head><body></body></html>";
const SHMEADO_HTML =
  "<html><body><script>window.player={name:`PlayerB`,rank:{rank:`None`},stats:{bedwars:" +
  "{wins_bedwars:3,losses_bedwars:1,kills_bedwars:5,deaths_bedwars:2,final_kills_bedwars:4," +
  "final_deaths_bedwars:1}},achievements:{bedwars_level:12}}</script></body></html>";

const hits = new Map();
const hitCount = (name) => hits.get(name) || 0;
const shmeadoHits = new Map();
const shmeadoHitCount = (name) => shmeadoHits.get(name) || 0;

const origin = http.createServer(async (req, res) => {
  res.setHeader("content-type", "text/html; charset=utf-8");
  const path = new URL(req.url, "http://x").pathname;
  const sm = path.match(/^\/player\/stats\/([^/]+)\/$/);
  if (sm) {
    const name = decodeURIComponent(sm[1]);
    shmeadoHits.set(name, shmeadoHitCount(name) + 1);
    res.end(SHMEADO_HTML);
    return;
  }
  const m = path.match(/^\/player\/([^/]+)$/);
  if (!m) { res.end("<html><body>nothing here</body></html>"); return; }
  const name = decodeURIComponent(m[1]);
  hits.set(name, hitCount(name) + 1);
  if (name === "Notch") { res.end(NEVER_HTML); return; }
  if (name === "Nick404Guy") { res.statusCode = 404; res.end(NOT_FOUND_HTML); return; }
  if (name === "BwOnlyGuy") { res.end(BW_ONLY_HTML); return; }
  if (name === "PlayerA") { res.end(CHALLENGE_HTML); return; }
  if (name === "RaceGuy") await sleep(300);
  if (["gamerboy80", "CacheGuy", "RaceGuy", "FreshGuy", "ProviderGuy", "BatchGuy"].includes(name)) {
    res.end(OK_HTML);
    return;
  }
  res.end(NICKED_HTML);
});

let worker;
let base;

test.before(async () => {
  origin.listen(0, "0.0.0.0");
  await once(origin, "listening");
  const lan = lanAddress();
  if (!lan) throw new Error("No LAN IPv4 address available for the origin fixture");
  const { unstable_dev } = await import("wrangler");
  worker = await unstable_dev("src/worker.js", {
    experimental: { disableExperimentalWarning: true },
    vars: {
      STATS_TOKEN: TOKEN,
      HYPIXEL_BASE: `http://${lan}:${origin.address().port}`,
      SHMEADO_BASE: `http://${lan}:${origin.address().port}`,
    },
    // No KV binding: L1 caching only, and Urchin resolves "unavailable" without any Coral call.
    local: true,
    persist: false,
  });
  base = `http://${worker.address}:${worker.port}`;
});

test.after(async () => {
  if (worker) await worker.stop();
  origin.close();
});

function req(path, { token = true, headers = {} } = {}) {
  const h = { ...headers };
  if (token) h["X-BedwarsQol-Token"] = TOKEN;
  return fetch(base + path, { headers: h });
}
const json = async (path, opts) => (await req(path, opts)).json();
async function lines(path, opts) {
  const text = await (await req(path, opts)).text();
  return text.split("\n").filter(Boolean).map((l) => JSON.parse(l));
}

const MODE_KEYS = [
  "uhc", "skywars", "sumo", "megaWalls", "blitz", "bow", "bridge", "op", "classic",
  "noDebuff", "combo", "tntGames", "parkour", "arena", "boxing", "bedwars", "spleef", "quakecraft",
];

test("/duels/<name> answers the page's Duels numbers with the account header", async () => {
  const b = await json("/duels/gamerboy80");
  assert.equal(b.success, true);
  assert.equal(b.state, "OK");
  assert.equal(b.displayName, "gamerboy80");
  assert.equal(b.rank, "youtuber", "the guild badge is not the rank");
  assert.deepEqual(
    { wins: b.wins, losses: b.losses, kills: b.kills, deaths: b.deaths },
    { wins: 1397, losses: 509, kills: 1147, deaths: 925 });
  assert.deepEqual(b.overall, { wins: 1397, losses: 509, kills: 1147, deaths: 925 });
  assert.deepEqual(Object.keys(b.modes), MODE_KEYS);
  assert.deepEqual(b.modes.uhc, { wins: 518, bestWinstreak: 26 });
  assert.deepEqual(b.modes.bridge, { wins: 85, bestWinstreak: 47 });
  assert.equal(b.finalKills, undefined, "no Bed Wars field in a Duels body");
  assert.equal(hitCount("gamerboy80"), 1);
});

test("/duels/<name> for a never-played account is NEVER_PLAYED", async () => {
  const b = await json("/duels/Notch");
  assert.equal(b.success, true);
  assert.equal(b.state, "NEVER_PLAYED");
  assert.equal(b.displayName, "Notch");
  assert.equal(b.rank, null);
  assert.equal(b.wins, 0);
});

test("a forum 404 is NICKED for Duels and caches like Bed Wars", async () => {
  const b1 = await json("/duels/Nick404Guy");
  assert.equal(b1.success, false);
  assert.equal(b1.state, "NICKED");
  assert.equal(b1.error, undefined);
  await sleep(200);
  const b2 = await json("/duels/Nick404Guy");
  assert.equal(b2.state, "NICKED");
  assert.equal(b2.cached, true);
  assert.equal(hitCount("Nick404Guy"), 1);
});

test("a page with the Bed Wars block but no Duels block is ERROR parse_failed", async () => {
  const b = await json("/duels/BwOnlyGuy");
  assert.equal(b.success, false);
  assert.equal(b.state, "ERROR");
  assert.equal(b.error, "parse_failed");
  assert.equal(b.wins, undefined, "never zeros");
});

test("/duels/batch streams one line per valid player", async () => {
  const got = await lines("/duels/batch?names=BatchGuy,Notch,Nick404Guy,bad-name");
  const byName = Object.fromEntries(got.map((l) => [l.name, l]));
  assert.deepEqual(Object.keys(byName).sort(), ["BatchGuy", "Nick404Guy", "Notch"]);
  assert.equal(byName.BatchGuy.state, "OK");
  assert.deepEqual(byName.BatchGuy.modes.sumo, { wins: 298, bestWinstreak: 17 });
  assert.equal(byName.Notch.state, "NEVER_PLAYED");
  assert.equal(byName.Nick404Guy.state, "NICKED");
});

test("Duels routes keep the Bed Wars auth and validation", async () => {
  assert.equal((await req("/duels/gamerboy80", { token: false })).status, 401);
  assert.equal((await req("/duels/batch?names=gamerboy80", { token: false })).status, 401);
  const bad = await req("/duels/bad%21name");
  assert.equal(bad.status, 400);
  assert.equal((await bad.json()).error, "invalid_player_name");
  const malformed = await req("/duels/%zz");
  assert.equal(malformed.status, 400);
  const none = await req("/duels/batch?names=");
  assert.equal(none.status, 400);
  assert.equal((await none.json()).error, "no_names");
});

test("Bed Wars and Duels lookups of one player are cached apart (A3)", async () => {
  const bw1 = await json("/bedwars/CacheGuy");
  const du1 = await json("/duels/CacheGuy");
  assert.equal(bw1.state, "OK");
  assert.equal(typeof bw1.finalKills, "number");
  assert.equal(bw1.modes && bw1.modes.uhc, undefined);
  assert.equal(du1.state, "OK");
  assert.deepEqual(du1.modes.uhc, { wins: 518, bestWinstreak: 26 });
  assert.equal(du1.finalKills, undefined);
  assert.equal(hitCount("CacheGuy"), 2, "a Bed Wars cache entry never answers a Duels lookup");
  await sleep(200);
  const bw2 = await json("/bedwars/CacheGuy");
  const du2 = await json("/duels/CacheGuy");
  assert.equal(bw2.cached, true);
  assert.equal(du2.cached, true);
  assert.deepEqual({ ...bw2, cached: undefined }, { ...bw1, cached: undefined });
  assert.deepEqual({ ...du2, cached: undefined }, { ...du1, cached: undefined });
  assert.equal(hitCount("CacheGuy"), 2);
});

test("concurrent Bed Wars and Duels lookups of one player do not share an in-flight scrape", async () => {
  const [bw, du] = await Promise.all([json("/bedwars/RaceGuy"), json("/duels/RaceGuy")]);
  assert.equal(typeof bw.finalKills, "number");
  assert.equal(bw.modes && bw.modes.uhc, undefined);
  assert.deepEqual(du.modes.uhc, { wins: 518, bestWinstreak: 26 });
  assert.equal(hitCount("RaceGuy"), 2);
});

test("fresh=1 re-reads the page for Duels", async () => {
  await json("/duels/FreshGuy");
  await sleep(200);
  const cached = await json("/duels/FreshGuy");
  assert.equal(cached.cached, true);
  const fresh = await json("/duels/FreshGuy?fresh=1&prio=1");
  assert.equal(fresh.cached, undefined);
  assert.equal(fresh.state, "OK");
  assert.equal(hitCount("FreshGuy"), 2);
});

test("Urchin and retired-Seraph answers ride Duels lookups as they do Bed Wars", async () => {
  const headers = { "X-BWQOL-Urchin": "1", "X-BWQOL-Seraph": "1" };
  const single = await json(`/duels/ProviderGuy?uuid=${UUID}`, { headers });
  assert.equal(single.state, "OK");
  assert.equal(single.urchinUnavailable, true, "no KV binding: resolved unavailable, no Coral call");
  assert.equal(single.seraphUuid, UUID);
  assert.equal(single.seraphUnavailable, true);
  const [line] = await lines(`/duels/batch?names=ProviderGuy&uuids=${UUID}`, { headers });
  assert.equal(line.name, "ProviderGuy");
  assert.equal(line.urchinUnavailable, true);
  assert.equal(line.seraphUnavailable, true);
  const plain = await json("/duels/ProviderGuy");
  assert.equal(plain.urchinUnavailable, undefined, "no opt-in, no provider fields");
  assert.equal(plain.seraphUnavailable, undefined);
});

// LAST Worker test: trips the global blocked flag for this Worker instance.
test("with the origin breaker set, Duels answers origin_blocked: no fallback, no origin request, not cached", async () => {
  const bA = await json("/bedwars/PlayerA");
  assert.equal(bA.error, "blocked_by_cloudflare");
  await sleep(200); // let the blocked-flag write commit

  const before = hitCount("gamerboy80");
  const cached = await json("/duels/gamerboy80");
  assert.equal(cached.state, "OK", "a cached Duels result is still served");
  assert.equal(cached.cached, true);
  assert.equal(hitCount("gamerboy80"), before);

  const b1 = await json("/duels/BlockedGuy");
  assert.equal(b1.success, false);
  assert.equal(b1.state, "ERROR");
  assert.equal(b1.error, "origin_blocked");
  assert.equal(b1.displayName, "BlockedGuy");
  await sleep(200);
  const b2 = await json("/duels/BlockedGuy");
  assert.equal(b2.error, "origin_blocked");
  assert.equal(b2.cached, undefined, "a transient block is not cached");
  const [line] = await lines("/duels/batch?names=BlockedGuy2");
  assert.equal(line.name, "BlockedGuy2");
  assert.equal(line.error, "origin_blocked");
  assert.equal(hitCount("BlockedGuy") + hitCount("BlockedGuy2"), 0, "no hypixel request");
  assert.equal(shmeadoHitCount("BlockedGuy") + shmeadoHitCount("BlockedGuy2"), 0, "no fallback request");

  // Bed Wars keeps its shmeado fallback.
  const bB = await json("/bedwars/PlayerB");
  assert.equal(bB.state, "OK");
  assert.equal(shmeadoHitCount("PlayerB"), 1);
  assert.equal(hitCount("PlayerB"), 0);
});

// ---- cache keys, in-process --------------------------------------------------

function stubCaches() {
  const store = new Map();
  globalThis.caches = {
    default: {
      async match(r) { const v = store.get(r.url); return v ? new Response(v) : undefined; },
      async put(r, res) { store.set(r.url, await res.text()); },
    },
  };
  return store;
}
function stubKv() {
  const store = new Map();
  return {
    store,
    async get(k, type) { const v = store.get(k); return v == null ? null : type === "json" ? JSON.parse(v) : v; },
    async put(k, v) { store.set(k, v); },
  };
}
function makeCtx() {
  const pending = [];
  return {
    ctx: { waitUntil(p) { pending.push(Promise.resolve(p).catch(() => {})); } },
    async settle() { while (pending.length) await Promise.all(pending.splice(0)); },
  };
}

test("game descriptors: Bed Wars keeps today's constants, Duels has its own", () => {
  assert.deepEqual(Object.keys(GAMES), ["bedwars", "duels"]);
  assert.equal(GAMES.bedwars, BEDWARS);
  assert.equal(GAMES.duels, DUELS);
  assert.deepEqual(
    [BEDWARS.id, BEDWARS.needle, BEDWARS.cushion, BEDWARS.maxPrefixBytes, BEDWARS.l1Prefix, BEDWARS.l2Prefix, BEDWARS.fallback],
    ["bedwars", "stats-content-bedwars", 22_000, 90_000, "cache/bedwars/v2/", "bw:v2:", "shmeado"]);
  assert.deepEqual(
    [DUELS.id, DUELS.needle, DUELS.cushion, DUELS.maxPrefixBytes, DUELS.l1Prefix, DUELS.l2Prefix, DUELS.fallback],
    ["duels", "stats-content-duels", 26_000, 200_000, "cache/duels/v1/", "du:v1:", null]);
});

test("Duels results use their own L1 path and KV prefix; Bed Wars keys are unchanged (A3)", async () => {
  const l1 = stubCaches();
  const kv = stubKv();
  const env = { STATS_KV: kv };
  const w = makeCtx();
  writeCached("SameGuy", { state: "OK", game: "bedwars" }, env, w.ctx);
  writeCached("SameGuy", { state: "OK", game: "duels" }, env, w.ctx, CACHE_TTL_SEC, DUELS);
  await w.settle();
  assert.deepEqual([...kv.store.keys()].sort(), ["bw:v2:sameguy", "du:v1:sameguy"]);
  assert.deepEqual([...l1.keys()].sort(), [
    "https://bedwarsqol.internal/cache/bedwars/v2/sameguy",
    "https://bedwarsqol.internal/cache/duels/v1/sameguy",
  ]);
  assert.equal((await readCached("SameGuy", env, w.ctx)).game, "bedwars");
  assert.equal((await readCached("SameGuy", env, w.ctx, BEDWARS)).game, "bedwars");
  assert.equal((await readCached("SameGuy", env, w.ctx, DUELS)).game, "duels");

  // KV alone (a cold colo): each game reads only its own record.
  l1.clear();
  assert.equal((await readCached("SameGuy", env, w.ctx, DUELS)).game, "duels");
  l1.clear();
  kv.store.delete("du:v1:sameguy");
  assert.equal(await readCached("SameGuy", env, w.ctx, DUELS), null);
  assert.equal((await readCached("SameGuy", env, w.ctx)).game, "bedwars");
  await w.settle();
});

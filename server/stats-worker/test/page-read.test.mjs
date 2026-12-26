/**
 * How much of a player page each route reads (TASK A2). A full-size fake page (~265 KB, the size
 * of a real one) is built from the trimmed gamerboy80 fixture by padding it so its markers sit where
 * the live page has them: the Bed Wars block at ~33.5 KB, the Duels block at ~121 KB.
 *
 * Two measurements:
 *  1. Through the real Worker (unstable_dev): the origin writes the page in small paced chunks and
 *     records how many bytes it had written when the Worker closed the connection. Bytes still in
 *     socket buffers count as "written", so this over-counts what the Worker read - safe for the
 *     upper bound on /bedwars.
 *  2. In-process, exact: scrapePlayerHtml reads a streaming Response whose pulls are counted.
 *
 * /bedwars must stop right after the Bed Wars block (under 100,000 bytes, as today); /duels must
 * read through the Duels block and still stop well before the end of the page.
 */
import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import os from "node:os";
import { once } from "node:events";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { scrapePlayerHtml } from "../src/scrape.js";
import { BEDWARS, DUELS } from "../src/games.js";

function lanAddress() {
  for (const ifaces of Object.values(os.networkInterfaces())) {
    for (const i of ifaces || []) {
      if (i.family === "IPv4" && !i.internal) return i.address;
    }
  }
  return null;
}

const TOKEN = "test-token_0123456789";
const CHUNK = 4096;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const bytes = (s) => Buffer.byteLength(s, "utf8");

const TRIMMED = readFileSync(
  fileURLToPath(new URL("./fixtures/duels-ok-gamerboy80.html", import.meta.url)), "utf8");

const pad = (n) => "<!--" + "x".repeat(Math.max(0, n - 8)) + "-->\n";

/** The trimmed page padded to the live layout. */
function fullPage() {
  const h1 = TRIMMED.indexOf("<h1");
  const bw = TRIMMED.indexOf('<div id="stats-content-bedwars"');
  const du = TRIMMED.indexOf('<div id="stats-content-duels"');
  const tail = TRIMMED.lastIndexOf("</div>\n</body>");
  let page = TRIMMED.slice(0, h1) + pad(27_400 - bytes(TRIMMED.slice(0, h1))) + TRIMMED.slice(h1, bw);
  page += pad(33_450 - bytes(page)) + TRIMMED.slice(bw, du);
  page += pad(121_250 - bytes(page)) + TRIMMED.slice(du, tail);
  page += pad(264_600 - bytes(page) - bytes(TRIMMED.slice(tail))) + TRIMMED.slice(tail);
  return page;
}

const PAGE = fullPage();
const PAGE_BYTES = bytes(PAGE);
const offsetOf = (needle, from = 0) => bytes(PAGE.slice(0, PAGE.indexOf(needle, from)));
const BW_AT = offsetOf("stats-content-bedwars");
const DU_AT = offsetOf("stats-content-duels");
// End of the Duels block: the summary card's own "View All Stats" marker.
const DU_END = offsetOf("stats-content-duels", PAGE.indexOf("stats-content-duels") + 20);

test("the fake page has the live page's size and layout", () => {
  assert.ok(PAGE_BYTES > 250_000 && PAGE_BYTES < 280_000, `page is ${PAGE_BYTES} bytes`);
  assert.ok(Math.abs(BW_AT - 33_500) < 1_500, `Bed Wars marker at ${BW_AT}`);
  assert.ok(Math.abs(DU_AT - 121_300) < 1_500, `Duels marker at ${DU_AT}`);
  assert.ok(DU_END - DU_AT > 23_000 && DU_END - DU_AT < 24_500, `Duels block ${DU_END - DU_AT} bytes`);
});

// ---- 1. through the Worker ---------------------------------------------------

const served = new Map(); // player -> promise of bytes written when the connection closed

const origin = http.createServer((req, res) => {
  const m = new URL(req.url, "http://x").pathname.match(/^\/player\/([^/]+)$/);
  if (!m) { res.end("<html></html>"); return; }
  const buf = Buffer.from(PAGE, "utf8");
  let written = 0;
  let closed = false;
  const done = new Promise((resolve) => {
    res.on("close", () => { closed = true; resolve(written); });
  });
  served.set(decodeURIComponent(m[1]), done);
  res.setHeader("content-type", "text/html; charset=utf-8");
  res.setHeader("content-length", String(buf.length));
  (async () => {
    while (!closed && written < buf.length) {
      const part = buf.subarray(written, Math.min(buf.length, written + CHUNK));
      written += part.length;
      if (!res.write(part)) await Promise.race([once(res, "drain"), done]);
      await sleep(3);
    }
    if (!closed) res.end();
  })().catch(() => {});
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
    vars: { STATS_TOKEN: TOKEN, HYPIXEL_BASE: `http://${lan}:${origin.address().port}` },
    local: true,
    persist: false,
  });
  base = `http://${worker.address}:${worker.port}`;
});

test.after(async () => {
  if (worker) await worker.stop();
  origin.close();
});

async function lookup(route, player) {
  const r = await fetch(`${base}/${route}/${player}`, { headers: { "X-BedwarsQol-Token": TOKEN } });
  const body = await r.json();
  assert.ok(served.has(player), `the origin was asked for ${player}`);
  const written = await Promise.race([served.get(player), sleep(10_000).then(() => -1)]);
  assert.notEqual(written, -1, "the Worker closed the origin connection");
  return { body, written };
}

test("/bedwars stops reading right after the Bed Wars block (through the Worker)", async () => {
  const { body, written } = await lookup("bedwars", "ReadBw");
  console.log(`page-read: /bedwars origin wrote ${written} of ${PAGE_BYTES} bytes`);
  assert.equal(body.state, "OK");
  assert.ok(written < 100_000, `origin wrote ${written} bytes before the Worker closed`);
  assert.ok(written < PAGE_BYTES / 2, "less than half of the page");
});

test("/duels reads through the Duels block and stops before the end (through the Worker)", async () => {
  const { body, written } = await lookup("duels", "ReadDu");
  console.log(`page-read: /duels origin wrote ${written} of ${PAGE_BYTES} bytes (block ${DU_AT}-${DU_END})`);
  assert.equal(body.state, "OK");
  assert.equal(body.wins, 1397);
  assert.deepEqual(body.modes.quakecraft, { wins: 0, bestWinstreak: 0 }, "the last mode row was read");
  assert.ok(written >= DU_END, `origin wrote ${written} bytes, the block ends at ${DU_END}`);
  assert.ok(written < PAGE_BYTES - 50_000, `origin wrote ${written} of ${PAGE_BYTES} bytes`);
});

// ---- 2. in-process, exact ----------------------------------------------------

const realFetch = globalThis.fetch;
test.afterEach(() => { globalThis.fetch = realFetch; });

/** A fetch stub serving `page` as a stream of CHUNK-sized pulls; returns the pulled-bytes counter. */
function streamingFetch(page = PAGE) {
  const counter = { pulled: 0 };
  globalThis.fetch = async () => {
    const buf = new TextEncoder().encode(page);
    const body = new ReadableStream({
      pull(controller) {
        if (counter.pulled >= buf.length) { controller.close(); return; }
        const part = buf.subarray(counter.pulled, Math.min(buf.length, counter.pulled + CHUNK));
        counter.pulled += part.length;
        controller.enqueue(part);
      },
    }, { highWaterMark: 0 });
    return new Response(body, { status: 200, headers: { "content-type": "text/html" } });
  };
  return counter;
}

test("the Bed Wars read pulls the Bed Wars marker plus its cushion, no more (exact)", async () => {
  const counter = streamingFetch();
  const r = await scrapePlayerHtml("ReadBw", {}, BEDWARS);
  assert.equal(r.ok, true);
  assert.ok(counter.pulled >= BW_AT + BEDWARS.cushion);
  assert.ok(counter.pulled < BW_AT + BEDWARS.cushion + 2 * CHUNK, `pulled ${counter.pulled}`);
  assert.ok(counter.pulled < 100_000);
});

test("the default read is the Bed Wars read (existing two-argument callers)", async () => {
  const counter = streamingFetch();
  await scrapePlayerHtml("ReadBw", {});
  assert.ok(counter.pulled < BW_AT + BEDWARS.cushion + 2 * CHUNK, `pulled ${counter.pulled}`);
});

test("the Duels read pulls the Duels marker plus its cushion, which covers the block (exact)", async () => {
  const counter = streamingFetch();
  const r = await scrapePlayerHtml("ReadDu", {}, DUELS);
  assert.equal(r.ok, true);
  assert.ok(DU_AT + DUELS.cushion > DU_END, "the cushion covers the whole Duels block");
  assert.ok(counter.pulled >= DU_AT + DUELS.cushion);
  assert.ok(counter.pulled < DU_AT + DUELS.cushion + 2 * CHUNK, `pulled ${counter.pulled}`);
  assert.ok(r.html.includes('data-content="#stats-content-duels"'));
});

test("a page without the Duels marker stops at the Duels hard limit", async () => {
  // Marker renamed in place (same length, so the layout holds).
  const counter = streamingFetch(PAGE.replaceAll("stats-content-duels", "stats-content-dueLS"));
  const r = await scrapePlayerHtml("ReadDu", {}, DUELS);
  assert.equal(r.ok, true);
  assert.ok(counter.pulled >= DUELS.maxPrefixBytes && counter.pulled < DUELS.maxPrefixBytes + 2 * CHUNK,
    `pulled ${counter.pulled}`);
});

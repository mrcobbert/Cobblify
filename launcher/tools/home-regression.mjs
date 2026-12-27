/** The home window in a real browser, from `dist` (run `npm run build` first), with the browser preview's made-up data.
 *   node tools/home-regression.mjs [type|sizes|idle|use ...]    no name: all of them, side by side
 *   type   every text at 1x, 1.25x, 1.5x and 2x: only ink, ground and shadow, and no stroke thinner than its neighbours
 *   sizes  from 512 x 480 up, wide and tall: nothing overlaps, everything grows without a jump
 *   idle   a window nobody touches draws nothing and writes nothing for 10 s
 *   use    accounts and settings by mouse and keyboard, 40 accounts, odd names, a held key, less motion, the system's own colours
 * Requires Playwright and Chrome, see tools/native-preview/README.md. OUT=<folder> keeps the pictures.
 */
import assert from "node:assert/strict";
import fs from "node:fs";
import http from "node:http";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE ? pathToFileURL(process.env.PLAYWRIGHT_MODULE).href : "playwright");
const DIST = fileURLToPath(new URL("../dist/", import.meta.url));
const OUT = process.env.OUT;
if (OUT) fs.mkdirSync(OUT, { recursive: true });

const KINDS = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css", ".woff2": "font/woff2", ".otf": "font/otf", ".png": "image/png" };
const server = http.createServer((q, r) => {
  const file = path.join(DIST, path.normalize(new URL(q.url, "http://x").pathname).replace(/^\/$/, "/index.html"));
  if (!fs.existsSync(file)) return r.writeHead(404).end();
  r.writeHead(200, { "content-type": KINDS[path.extname(file)] ?? "application/octet-stream" });
  r.end(fs.readFileSync(file));
});
await new Promise((r) => server.listen(0, "127.0.0.1", r));
const SITE = `http://127.0.0.1:${server.address().port}/`;

let failures = 0;
const fail = (what) => { failures++; if (failures < 40) console.log("FAIL", what); };
const wait = (ms) => new Promise((r) => setTimeout(r, ms));

/** A browser that really runs at `scale`, not one that pretends to: text is drawn differently in the two. */
async function browserAt(scale, use) {
  const browser = await chromium.launch({
    headless: true,
    ...(process.env.PLAYWRIGHT_CHROMIUM ? { executablePath: process.env.PLAYWRIGHT_CHROMIUM } : { channel: "chrome" }),
    args: [`--force-device-scale-factor=${scale}`, "--use-angle=metal", "--enable-gpu", "--ignore-gpu-blocklist"],
  });
  try { return await use(browser); } finally { await browser.close(); }
}
async function open(browser, query, { w = 846, h = 491, mac = true, setup } = {}) {
  const page = await browser.newPage({ viewport: null });
  page.on("pageerror", (e) => fail(`${query}: ${e.message.slice(0, 200)}`));
  const cdp = await page.context().newCDPSession(page);
  // deviceScaleFactor 0 keeps the browser's own
  page.resize = (width, height) => cdp.send("Emulation.setDeviceMetricsOverride", { width, height, deviceScaleFactor: 0, mobile: false });
  await page.resize(w, h);
  // the Mac window's title bar; there is no <html> yet when this runs
  if (mac) await page.addInitScript(() => document.addEventListener("DOMContentLoaded", () => document.documentElement.style.setProperty("--window-top-inset", "32px")));
  if (setup) await page.addInitScript(setup);
  await page.goto(SITE + "?" + query);
  await page.waitForFunction(() => document.querySelector("#go .hero") && !/Checking/.test(document.querySelector("#go").textContent));
  await wait(2600); // the opening
  return page;
}
const shot = async (page, name) => {
  const png = await page.screenshot(OUT ? { path: path.join(OUT, name + ".png") } : {});
  return png.toString("base64");
};

/* ---- type ---- */
/** In the page: every text in view, and where it is drawn, in device px. */
function textsInView() {
  const d = devicePixelRatio, su = parseFloat(getComputedStyle(document.querySelector("#app")).getPropertyValue("--su")) * d;
  return [...document.querySelectorAll(".t")].flatMap((e) => {
    const q = e.getBoundingClientRect(), x = q.left + q.width / 2, y = q.top + q.height / 2, svg = e.querySelector("svg");
    if (!q.width || x <= 0 || y <= 0 || x >= innerWidth || y >= innerHeight || getComputedStyle(e).visibility !== "visible") return [];
    if (!document.elementsFromPoint(x, y).some((o) => o === e || o === e.parentElement)) return []; // under something
    const v = svg?.getBoundingClientRect();
    return [{ text: e.firstChild.data, drawn: v ? { x: v.left * d, line: v.bottom * d } : null, s: su, width: q.width * d }];
  });
}
/** In the page: the picture itself, text by text. Answers what is wrong with it. */
async function judge([png, texts]) {
  const img = new Image();
  img.src = "data:image/png;base64," + png;
  await img.decode();
  const c = Object.assign(document.createElement("canvas"), { width: img.width, height: img.height }), g = c.getContext("2d", { willReadFrequently: true });
  g.drawImage(img, 0, 0);
  const bad = [];
  for (const { text, drawn, s, width } of texts) {
    if (!drawn) { bad.push(`${text}: not lettered`); continue; }
    const n = Math.max(1, Math.round(s)), x0 = Math.round(drawn.x), y1 = Math.round(drawn.line), y0 = y1 - Math.round(7 * s), w = Math.round(width - s / 2) + 2, h = y1 - y0;
    if (x0 < 0 || y0 < 0 || x0 + w > c.width || y1 > c.height) continue;
    const { data } = g.getImageData(x0, y0, w, h), at = (x, y) => (data[(y * w + x) * 4] << 16) | (data[(y * w + x) * 4 + 1] << 8) | data[(y * w + x) * 4 + 2], count = new Map();
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) count.set(at(x, y), (count.get(at(x, y)) ?? 0) + 1);
    const sum = (k) => (k >> 16) + ((k >> 8) & 255) + (k & 255), order = [...count].sort((a, b) => b[1] - a[1]).map(([k]) => k);
    const ink = order.reduce((a, b) => (Math.abs(sum(b) - sum(order[0])) > Math.abs(sum(a) - sum(order[0])) ? b : a));
    // ink, ground, shadow; and a key's lit edge or the bar's fill where the text runs over it
    if (order.length > 4) bad.push(`${text}: ${order.length} colours`);
    const is = (x, y) => x >= 0 && x < w && y >= 0 && y < h && at(x, y) === ink;
    let thin = 0;
    for (let y = 0; y < h; y++) for (let x = 0, run = 0; x <= w; x++) {
      if (is(x, y)) { run++; continue; }
      if (run && run < n) {
        // a lone pixel of a slanted stroke may be 1 narrower; an upright stroke may not
        const alone = (r) => is(x - 1, r) && !is(x, r) && !is(x - run - 1, r);
        let a = y, b = y;
        while (alone(a - 1)) a--;
        while (alone(b + 1)) b++;
        if (b - a + 1 >= 1.6 * n) thin++;
      }
      run = 0;
    }
    if (thin) bad.push(`${text}: ${thin} thin strokes`);
  }
  return bad;
}
async function type() {
  const seen = await Promise.all([1, 1.25, 1.5, 2].map((scale) => browserAt(scale, async (browser) => {
    let n = 0;
    await Promise.all([[640, 480], [846, 491], [962, 559], [560, 800]].map(async ([w, h]) => {
      const page = await open(browser, "state=prismReady&accounts=3", { w, h });
      assert.equal(await page.evaluate(() => devicePixelRatio), scale);
      for (const [name, act] of [["home", null], ["settings", "#gear"], ["accounts", ".who"]]) {
        if (act === ".who") await page.click("#gear", { force: true });
        if (act) { await wait(300); await page.click(act); await page.mouse.move(1, h - 1); await wait(400); }
        const texts = await page.evaluate(textsInView), bad = await page.evaluate(judge, [await shot(page, `type-${scale}-${w}-${name}`), texts]);
        n += texts.length;
        for (const b of bad) fail(`type ${scale}x ${w}x${h} ${name}: ${b}`);
      }
      await page.close();
    }));
    return n;
  })));
  console.log("type:", seen.reduce((a, b) => a + b), "texts at four scales");
}

/* ---- sizes ---- */
/** In the page: the boxes that must stay clear of each other, in CSS px. */
function boxes() {
  const box = (s) => {
    const e = document.querySelector(s), r = e?.getBoundingClientRect();
    return r?.width && getComputedStyle(e).visibility === "visible" ? [r.left, r.top, r.right, r.bottom] : null;
  };
  const out = Object.fromEntries(Object.entries({ launch: "#go .hero", face: ".who", gear: "#gear", mark: ".wm svg", tag: "#pv", update: "#upd", why: "#why .ntag", list: ".alist" }).map(([k, s]) => [k, box(s)]));
  const sheet = document.querySelector("#sheet"), isle = document.querySelector(".isl3d canvas")?.getBoundingClientRect();
  return { ...out, sheet: sheet.classList.contains("open") ? box("#sheet") : null, isle: isle && isle.height, su: parseFloat(getComputedStyle(document.querySelector("#app")).getPropertyValue("--su")), tall: document.querySelector("#app").classList.contains("tall") };
}
/** In the page: resolves when settings has stopped sliding, the same place for 6 frames; wherever that is. */
const atRest = () => new Promise((done, stuck) => {
  let last = null, same = 0, n = 0;
  const look = () => {
    const x = document.querySelector("#sheet").getBoundingClientRect().left;
    same = x === last ? same + 1 : 0;
    last = x;
    if (same >= 6) done(); else if (++n > 600) stuck(new Error("settings never stops sliding")); else requestAnimationFrame(look);
  };
  look();
});
async function sizes() {
  const wide = Array.from({ length: 41 }, (_, i) => [640 + i * 32, Math.round((640 + i * 32) * 0.58)]), tall = Array.from({ length: 31 }, (_, i) => [512 + i * 12, 720 + i * 16]), odd = [[512, 480], [512, 560], [639, 480], [640, 480], [700, 640], [1600, 480], [2560, 1300], [520, 1400]];
  let n = 0;
  await browserAt(2, (browser) => Promise.all([["wide", wide], ["tall", tall], ["odd", odd]].map(async ([name, list]) => {
    const page = await open(browser, "state=prismReady&accounts=3&update=updateReady&outcome=crashed");
    await page.click("#go .hero");
    await page.waitForSelector("#why .ntag", { timeout: 9000 });
    let last = null;
    for (const [w, h] of list) {
      await page.resize(w, Math.max(480, h));
      await wait(60);
      for (const state of ["home", "settings", "list"]) {
        if (state === "settings") { await page.evaluate(() => document.querySelector("#gear").click()); await page.evaluate(atRest); }
        if (state === "list") { await page.evaluate(() => { document.querySelector("#gear").click(); }); await wait(30); await page.evaluate(() => document.querySelector(".who").click()); await wait(30); }
        const b = await page.evaluate(boxes), where = `sizes ${w}x${h} ${state}`, all = Object.entries(b).filter(([, r]) => Array.isArray(r));
        n++;
        for (const [k, r] of all) if (r[0] < -0.5 || r[1] < -0.5 || r[2] > w + 0.5 || r[3] > Math.max(480, h) + 0.5) fail(`${where}: ${k} leaves the window`);
        for (let i = 0; i < all.length; i++) for (let j = i + 1; j < all.length; j++) {
          const [[a, p], [c, q]] = [all[i], all[j]], x = Math.min(p[2], q[2]) - Math.max(p[0], q[0]), y = Math.min(p[3], q[3]) - Math.max(p[1], q[1]);
          if (x > (a === "launch" && c === "face" ? b.su + 0.5 : 0.5) && y > 0.5) fail(`${where}: ${a} and ${c} overlap by ${x.toFixed(1)} x ${y.toFixed(1)}`); // Launch and the face key share a border
        }
        if (state === "home") {
          // everything keeps its size against the window: no step where the last size had none
          if (last && last.b.tall === b.tall && name !== "odd" && last.b.su > 2 && Math.abs(b.isle / b.su - last.b.isle / last.b.su) > 0.02 * (b.isle / b.su)) fail(`${where}: the island jumped`);
          last = { b };
        }
        if (state === "list") await page.evaluate(() => document.querySelector(".who").click());
      }
    }
  })));
  console.log("sizes:", n, "layouts");
}

/* ---- idle ---- */
async function idle() {
  const watch = () => {
    const seen = (window.__seen = { frames: 0, draws: 0, writes: 0 }), raf = window.requestAnimationFrame.bind(window);
    window.requestAnimationFrame = (f) => raf((t) => { seen.frames++; f(t); });
    for (const k of ["drawElements", "drawArrays"]) { const was = WebGL2RenderingContext.prototype[k]; WebGL2RenderingContext.prototype[k] = function (...a) { seen.draws++; return was.apply(this, a); }; }
    document.addEventListener("DOMContentLoaded", () => new MutationObserver((l) => (seen.writes += l.length)).observe(document.querySelector("#app"), { subtree: true, childList: true, attributes: true, characterData: true }));
  };
  await browserAt(1.25, (browser) => Promise.all([["home", null], ["settings", "#gear"], ["the list", ".who"]].map(async ([name, act]) => {
    const page = await open(browser, "state=prismReady&accounts=3", { setup: watch });
    if (act) await page.click(act);
    await wait(1200);
    const before = await page.evaluate(() => ({ ...window.__seen }));
    assert.ok(before.draws > 0, "the island was drawn");
    await wait(10_000);
    assert.deepEqual(await page.evaluate(() => window.__seen), before, `${name}: idle for 10 s`);
  })));
  console.log("idle: 3 windows, 10 s");
}

/* ---- use ---- */
async function use() {
  const words = (page) => page.evaluate(() => document.querySelector("[data-gb].t").firstChild.data);
  const name = (page) => page.evaluate(() => document.querySelector(".who").getAttribute("aria-label"));
  await browserAt(2, (browser) => Promise.all([
    (async () => { // memory with the mouse: drag, drag out of the window, the mark
      const page = await open(browser, "state=prismReady&accounts=2");
      await page.click("#gear");
      await wait(250);
      const track = await page.locator(".strack").boundingBox(), knob = await page.locator(".sknob").boundingBox();
      await page.mouse.move(knob.x + 5, knob.y + 5);
      await page.mouse.down();
      await page.mouse.move(track.x + track.width / 2, track.y, { steps: 6 });
      assert.equal(await words(page), "5 GB of 16 GB", "it follows the hand");
      await page.mouse.move(track.x + track.width + 400, track.y + 200, { steps: 4 });
      await page.mouse.up();
      assert.equal(await words(page), "8 GB of 16 GB");
      await page.click(".smark");
      assert.equal(await words(page), "4 GB of 16 GB");
      await page.click('[data-key="full"]');
      assert.equal(await page.getAttribute('[data-key="full"]', "aria-checked"), "true");
      await page.keyboard.press("Escape");
      await wait(250);
      assert.equal(await page.evaluate(() => document.activeElement.id), "gear");
      await page.close();
    })(),
    (async () => { // the keyboard alone: Launch, then the face, then the gear
      const page = await open(browser, "state=prismReady&accounts=3"), order = [];
      for (let i = 0; i < 3; i++) { await page.keyboard.press("Tab"); order.push(await page.evaluate(() => document.activeElement.dataset.act)); }
      assert.deepEqual(order, ["play", "choose", "settings"]);
      await page.keyboard.press("Shift+Tab");
      await page.keyboard.press("Enter");
      await page.keyboard.press("ArrowDown");
      await page.keyboard.press("Enter");
      assert.match(await name(page), /bed_defender/);
      assert.equal(await page.evaluate(() => document.activeElement.classList.contains("who")), true, "back on the face key");
      await page.evaluate(() => document.activeElement.blur());
      await page.keyboard.press("ArrowRight");
      assert.match(await name(page), /Pickaxe/, "an arrow on home takes the next account");
      await page.close();
    })(),
    (async () => { // a long press and letting go somewhere else picks nobody
      const page = await open(browser, "state=prismReady&accounts=3");
      await page.click(".who");
      const row = await page.locator(".arow").nth(1).boundingBox();
      await page.mouse.move(row.x + 30, row.y + 10);
      await page.mouse.down();
      await wait(900);
      await page.mouse.move(700, 100);
      await page.mouse.up();
      assert.match(await name(page), /WoolBridger/);
      await page.mouse.click(700, 80);
      assert.equal(await page.locator(".alist").count(), 0, "a click beside the list closes it");
      await page.close();
    })(),
    ...[[846, 491], [560, 800], [512, 480]].map(async ([w, h]) => { // 40 accounts
      const page = await open(browser, "state=prismReady&accounts=40", { w, h });
      await page.click(".who");
      await wait(100);
      const list = await page.locator(".alist").boundingBox();
      assert.ok(list.y >= 0 && list.y + list.height <= h, `${w}x${h}: the list stays in the window`);
      assert.equal(await page.locator(".arow").count(), 41);
      const add = await page.locator(".arow.add").boundingBox();
      assert.ok(add && add.y + add.height <= h, "Add account is in reach without scrolling");
      await page.keyboard.press("ArrowUp");
      await page.keyboard.press("ArrowUp");
      assert.equal(await page.evaluate(() => { const e = document.activeElement, r = e.getBoundingClientRect(), b = e.closest(".ascroll")?.getBoundingClientRect(); return !!b && r.top >= b.top - 1 && r.bottom <= b.bottom + 1; }), true, "the row under the keyboard is in view");
      await shot(page, `use-40-${w}`);
      await page.close();
    }),
    ...[[846, 491], [512, 480]].map(async ([w, h]) => { // names the font lacks, and one that is too long
      const page = await open(browser, "state=prismReady&accounts=odd", { w, h });
      await page.click(".who");
      await wait(200);
      const rows = await page.evaluate(() => [...document.querySelectorAll(".arow:not(.add)")].map((r) => {
        const a = r.getBoundingClientRect(), t = r.querySelector(".t").getBoundingClientRect();
        return { text: r.textContent.trim(), high: a.height, right: t.right - a.right, up: a.top - t.top, down: t.bottom - a.bottom };
      }));
      await shot(page, `use-odd-${w}`);
      assert.equal(rows.length, 4);
      for (const r of rows) {
        assert.ok(Math.abs(r.high - rows[0].high) < 0.6, `${r.text}: every row is as high as the others`);
        assert.ok(r.right <= 0.5 && r.up <= 0.5 && r.down <= 0.5, `the name stays in its row: ${JSON.stringify(r)}`);
      }
      assert.equal(rows[3].text, "<b>bold</b>");
      await page.close();
    }),
    (async () => { // a key held down: its words go down with it, and come back when the hand leaves it first
      const page = await open(browser, "state=prismReady&accounts=2"), at = () => page.evaluate(() => document.querySelector("#go .hero .t svg").getBoundingClientRect().bottom);
      const up = await at(), key = await page.locator("#go .hero").boundingBox();
      await page.mouse.move(key.x + 60, key.y + 12);
      await page.mouse.down();
      await wait(150);
      assert.ok((await at()) > up + 1, "the words sink with the key");
      await page.mouse.move(700, 60);
      await page.mouse.up();
      await wait(150);
      assert.equal(await at(), up);
      assert.equal(await page.locator("#go .hero.prog").count(), 0, "let go beside it: nothing starts");
      await page.close();
    })(),
    (async () => { // less motion: no opening, and settings does not slide
      const page = await browser.newPage({ viewport: null });
      await page.emulateMedia({ reducedMotion: "reduce" });
      await page.goto(SITE + "?state=prismReady&accounts=2");
      await page.waitForSelector(".who");
      await page.click("#gear");
      assert.equal(await page.evaluate(() => getComputedStyle(document.querySelector("#sheet")).transform), "none");
      await page.close();
    })(),
    (async () => { // the system's own colours: every word is still there
      const page = await open(browser, "state=prismReady&accounts=2");
      await page.emulateMedia({ forcedColors: "active" });
      await page.click("#gear");
      await wait(400);
      await shot(page, "use-forced");
      const ink = await page.evaluate(() => [...document.querySelectorAll("#sheet .t>svg path:last-child")].map((p) => getComputedStyle(p).fill));
      assert.ok(ink.length > 5 && ink.every((f) => !/rgba\(.*, 0\)|none/.test(f)), "the letters have a colour");
      await page.close();
    })(),
  ]));
  console.log("use: mouse, keyboard, 40 accounts, odd names, a held key, less motion, forced colours");
}

const CHECKS = { type, sizes, idle, use }, names = process.argv.slice(2);
const run = names.length ? names : Object.keys(CHECKS);
const results = await Promise.allSettled(run.map((n) => CHECKS[n]()));
results.forEach((r, i) => { if (r.status === "rejected") fail(`${run[i]}: ${String(r.reason?.message ?? r.reason).slice(0, 500)}`); });
server.close();
console.log(failures ? `${failures} FAILED` : "home: all good");
process.exitCode = failures ? 1 : 0;

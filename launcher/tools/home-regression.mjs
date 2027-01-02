/** The home window in a real browser, from `dist` (run `npm run build` first), with the browser preview's made-up data.
 *   node tools/home-regression.mjs [type|sizes|share|idle|mouse|use ...]    no name: all of them, side by side
 *   type   every text at 1x, 1.25x, 1.5x and 2x: only ink, ground and shadow, and no stroke thinner than its neighbours
 *   sizes  from 512 x 480 up, wide and tall: nothing overlaps, everything grows without a jump
 *   share  every window is the usual one made larger: each part and each word keeps its place and size in it
 *   idle   a window nobody touches draws nothing and writes nothing for 10 s
 *   mouse  the pointer is the plain arrow over everything, always; only the island itself turns under a drag
 *   use    accounts and settings by mouse and keyboard, 40 accounts, odd names, a held key, less motion, the system's own colours
 * Requires Playwright and Chrome, see tools/native-preview/README.md. OUT=<folder> keeps the pictures.
 * Windows, in the engine the launcher uses there and without a desktop: PLAYWRIGHT_CHROMIUM=<msedge.exe>.
 * The Mac's own engine: tools/type-check/webkit.mjs.
 */
import assert from "node:assert/strict";
import fs from "node:fs";
import http from "node:http";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { judge, textsInView } from "./type-check/judge.mjs";

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE ? pathToFileURL(process.env.PLAYWRIGHT_MODULE).href : "playwright");
const DIST = fileURLToPath(new URL("../dist/", import.meta.url));
const OUT = process.env.OUT;
if (OUT) fs.mkdirSync(OUT, { recursive: true });

const KINDS = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css", ".woff2": "font/woff2", ".otf": "font/otf", ".png": "image/png" };
const server = http.createServer((q, r) => {
  const { pathname } = new URL(q.url, "http://x");
  const file = path.join(DIST, pathname === "/" ? "index.html" : path.normalize(pathname));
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
    args: [`--force-device-scale-factor=${scale}`, ...(process.platform === "darwin" ? ["--use-angle=metal", "--enable-gpu", "--ignore-gpu-blocklist"] : ["--use-angle=swiftshader", "--enable-unsafe-swiftshader"])],
  });
  try { return await use(browser); } finally { await browser.close(); }
}
async function open(browser, query, { w = 846, h = 491, mac = true, board = false, setup } = {}) {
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
  if (!board) await page.waitForFunction(() => document.querySelector("#go .hero") && !/Checking/.test(document.querySelector("#go").textContent));
  await wait(2600); // the opening
  return page;
}
const shot = async (page, name) => {
  const png = await page.screenshot(OUT ? { path: path.join(OUT, name + ".png") } : {});
  return png.toString("base64");
};

/* ---- type ---- */
async function type() {
  const seen = await Promise.all([1, 1.25, 1.5, 2].map((scale) => browserAt(scale, async (browser) => {
    let n = 0;
    await Promise.all([[640, 480], [846, 491], [962, 559], [560, 800]].map(async ([w, h]) => {
      const page = await open(browser, "state=prismReady&accounts=3", { w, h });
      assert.equal(await page.evaluate(() => devicePixelRatio), scale);
      for (const [name, act] of [["home", null], ["settings", "#gear"], ["accounts", ".who"]]) {
        if (act === ".who") await page.click("#gear", { force: true });
        if (act) { await wait(300); await page.click(act); await page.mouse.move(1, h - 1); await wait(400); await page.evaluate(atRest); } // never a picture of a sheet still sliding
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
  const out = Object.fromEntries(Object.entries({ launch: "#go .hero", face: ".who", gear: "#gear", mark: ".wm svg", tag: "#pv", why: "#why .ntag", list: ".alist" }).map(([k, s]) => [k, box(s)]));
  // a press in the middle of a key reaches that key: on the Mac the strip that moves the window lies over the top
  const deaf = ["launch", "face", "gear"].filter((k) => out[k]).filter((k) => { const [l, t, r, b] = out[k], e = document.querySelector({ launch: "#go", face: ".who", gear: "#gear" }[k]); const top = document.elementFromPoint((l + r) / 2, (t + b) / 2); return !e.contains(top) && !top?.closest("#sheet"); }); // settings may still be on its way out
  const sheet = document.querySelector("#sheet"), isle = document.querySelector(".isl3d canvas")?.getBoundingClientRect();
  const dot = document.querySelector(".gdot").getBoundingClientRect();
  return { ...out, dot: { left: dot.left, top: dot.top, right: dot.right }, restart: sheet.querySelector('[data-act="update"]')?.textContent, deaf: deaf.join(), sheet: sheet.classList.contains("open") ? box("#sheet") : null, isle: isle && isle.height, su: parseFloat(getComputedStyle(document.querySelector("#app")).getPropertyValue("--su")), tall: document.querySelector("#app").classList.contains("tall") };
}
/** In the page: resolves when settings, the keys and the island have stopped, the same places for 6 frames; wherever those are. */
const atRest = () => new Promise((done, stuck) => {
  let last = null, same = 0, n = 0;
  const look = () => {
    const x = ["#sheet", "#go", "#gear", ".isl3d"].map((s) => { const r = document.querySelector(s).getBoundingClientRect(); return [r.left, r.top]; }).join();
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
      // until the page has its new size and has drawn with it: a set wait is too short on a busy PC
      await page.waitForFunction((w) => innerWidth === w, w);
      await page.evaluate(() => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r))));
      for (const state of ["home", "settings", "both", "list"]) {
        if (state === "settings") { await page.evaluate(() => document.querySelector("#gear").click()); await page.evaluate(atRest); }
        if (state === "both") { await page.evaluate(() => document.querySelector(".who").click()); await wait(30); } // the accounts beside settings: the face key was dead there in 0.21.0
        if (state === "list") { await page.evaluate(() => { document.querySelector("#gear").click(); }); await wait(30); await page.evaluate(() => document.querySelector(".who").click()); await wait(30); }
        const b = await page.evaluate(boxes), where = `sizes ${w}x${h} ${state}`, all = Object.entries(b).filter(([, r]) => Array.isArray(r));
        n++;
        for (const [k, r] of all) if (r[0] < -0.5 || r[1] < -0.5 || r[2] > w + 0.5 || r[3] > Math.max(480, h) + 0.5) fail(`${where}: ${k} leaves the window`);
        for (let i = 0; i < all.length; i++) for (let j = i + 1; j < all.length; j++) {
          const [[a, p], [c, q]] = [all[i], all[j]], x = Math.min(p[2], q[2]) - Math.max(p[0], q[0]), y = Math.min(p[3], q[3]) - Math.max(p[1], q[1]);
          if (x > (a === "launch" && c === "face" ? b.su + 0.5 : 0.5) && y > 0.5) fail(`${where}: ${a} and ${c} overlap by ${x.toFixed(1)} x ${y.toFixed(1)}`); // Launch and the face key share a border
        }
        // an update waiting is a dot on the gear's corner, and Restart in Settings: no key of its own (the user, 2026-12-29)
        if (b.gear && !(b.dot.left > b.gear[0] && b.dot.left < b.gear[2] && b.dot.top < b.gear[1] && b.dot.right > b.gear[2] && b.dot.right < b.gear[2] + 3 * b.su)) fail(`${where}: the update dot is not on the gear's corner: ${JSON.stringify(b.dot)}`);
        if (state === "settings" && b.restart !== "Restart") fail(`${where}: Settings does not offer Restart: ${b.restart}`);
        if (state === "settings") { // home stands whole beside it, Launch with the face in the middle (the user, 2026-12-29)
          for (const k of ["launch", "face", "gear", "mark", "tag"]) if (b[k] && b[k][2] > b.sheet[0] - 3) fail(`${where}: settings covers ${k}`);
          if (Math.abs((b.launch[0] + b.face[2]) / 2 - b.sheet[0] / 2) > 1) fail(`${where}: Launch is not in the middle under the island`);
        }
        if (state === "both" && !(b.list && b.list[2] <= b.sheet[0] - 3 && b.list[3] <= b.launch[1])) fail(`${where}: the accounts do not open over Launch, clear of settings: ${b.list}`);
        if (state === "both" && name === "odd") {
          const left = async () => { await page.keyboard.press("Escape"); await wait(30); return page.evaluate(() => [!!document.querySelector(".alist"), !!document.querySelector("#sheet.open")].join()); };
          const once = await left(); if (once !== "false,true") fail(`${where}: Esc closes the accounts first, and settings stays: ${once}`);
        }
        if (b.deaf) fail(`${where}: a press does not reach ${b.deaf}`);
        if (b.mark[0] < 78) fail(`${where}: the name is beside the Mac's window buttons`);
        // the name keeps its size and its height in the window like everything else: in the usual window it is on the buttons' bar (the user, 2027-01-02)
        if (Math.abs((b.mark[2] - b.mark[0]) / b.su - 48) > 0.6 || Math.abs((b.mark[1] + b.mark[3]) / 2 / b.su - 8.375) > 0.4) fail(`${where}: the name has lost its share of the window: ${b.mark.map((n) => (n / b.su).toFixed(1))} su`);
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

/* ---- share: every window is the usual one made larger (the user, 2027-01-02): all that is drawn has the same place and size in it, to a pixel or two ---- */
async function share() {
  const parts = () => {
    const out = {}, put = (k, r) => { if (r?.width && r.left < innerWidth) out[k] = [r.left, r.top, r.right, r.bottom]; }; // settings waits outside the window while it is closed
    for (const [k, s] of Object.entries({ name: "#home .wm svg", launch: "#go", face: ".who", gear: "#gear", dot: ".gdot", sheet: "#sheet", legal: "#sheet .disclaim", slider: "#sheet .slider", island: ".isl3d" })) put(k, document.querySelector(s)?.getBoundingClientRect());
    for (const r of document.querySelectorAll("#sheet .srow")) { put(`row ${r.dataset.row}`, r.getBoundingClientRect()); r.querySelectorAll(".key,.tog").forEach((e, i) => put(`${r.dataset.row} ${i}`, e.getBoundingClientRect())); }
    /* the letters as they are drawn, not the boxes they are in */
    document.querySelectorAll("#go .t>svg,#sheet .t>svg").forEach((e) => { const q = e.lastElementChild.getBoundingClientRect(); put(`"${e.parentElement.firstChild.data}"`, q); });
    return out;
  };
  let n = 0;
  await browserAt(2, async (browser) => {
    const page = await open(browser, "state=prismReady&accounts=3&update=updateReady");
    await page.evaluate(() => { document.documentElement.style.setProperty("--window-top-inset", "0px"); document.dispatchEvent(new CustomEvent("cobblify:window-chrome")); });
    const best = {};
    for (const f of [1, 1.06, 1.13, 1.21, 1.34, 1.42, 1.51, 1.63, 1.787, 1.9, 2.04, 2.27]) for (const state of ["home", "settings"]) {
      const w = Math.round(846 * f), h = Math.round(491 * f);
      if (state === "home") { await page.resize(w, h); await page.waitForFunction((w) => innerWidth === w, w); }
      else await page.evaluate(() => document.querySelector("#gear").click());
      await page.evaluate(atRest);
      const got = await page.evaluate(parts), was = (best[state] ??= got);
      for (const k of Object.keys(was)) { n++; if (!got[k]) fail(`share: ${w}x${h} ${state}: ${k} is gone`); else for (let i = 0; i < 4; i++) { const off = got[k][i] - was[k][i] * f; if (Math.abs(off) > 1.5 + 0.004 * w) fail(`share: ${w}x${h} ${state}: ${k} is ${off.toFixed(1)} px from its place (${["left", "top", "right", "bottom"][i]})`); } }
      if (state === "settings") await page.evaluate(() => document.querySelector("#gear").click());
    }
  });
  console.log("share:", n, "parts");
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
async function mouse() {
  const pointers = (page) => page.evaluate(() => [...new Set([...document.querySelectorAll("*")].flatMap((e) => [null, "::before", "::after"].map((part) => getComputedStyle(e, part).cursor)))].join());
  const states = [
    ["home", "state=prismReady&accounts=3"], ["settings", "state=prismReady&accounts=3", "#gear"], ["accounts", "state=prismReady&accounts=3", ".who"],
    ["a launch", "state=prismReady&accounts=3", ".hero.play"], ["a set up", "state=prismSetup"], ["an update", "state=prismReady&accounts=3&update=updateReady"], ["What's New", "state=prismReady&open=updated&version=0.21.0&previous=0.20.0"],
    ["the board", "state=prismReady&ctx=gameFours"], ["the board, no stats", "state=prismReady&ctx=unsupported"],
  ];
  await browserAt(2, async (browser) => {
    await Promise.all(states.map(async ([name, query, press]) => {
      const page = await open(browser, query, { board: /ctx=/.test(query) });
      if (press) { await page.click(press); await wait(350); }
      const seen = await pointers(page);
      if (seen !== "default") fail(`mouse: ${name}: pointers ${seen}`);
      if (name === "What's New") {
        const got = await page.evaluate(() => ({ top: document.querySelector(".modal").getBoundingClientRect().top, line: getComputedStyle(document.activeElement).outlineStyle }));
        if (got.top < 32 || got.line !== "none") fail(`mouse: What's New: ${JSON.stringify(got)}`);
        await page.keyboard.press("Tab");
        if ((await page.evaluate(() => getComputedStyle(document.activeElement).outlineStyle)) !== "none") fail("mouse: What's New: a white frame round a key after Tab"); // never one, the user, twice
      }
      await page.close();
    }));
    await Promise.all([[846, 491], [738, 922]].map(async ([w, h]) => {
      const page = await open(browser, "state=prismReady&accounts=3", { w, h }), clip = await page.locator(".isl3d").boundingBox();
      const look = async () => (await page.screenshot({ clip })).toString("base64"), still = await look();
      const drag = async (x, y) => {
        await page.mouse.move(x, y); await page.mouse.down(); await page.mouse.move(x + 30, y); await page.mouse.move(x + 60, y + 4); await wait(80);
        const turned = (await look()) !== still, seen = await pointers(page);
        await page.mouse.up(); await wait(450);
        if (seen !== "default") fail(`mouse: ${w}x${h}: pointers ${seen} during a drag`);
        return turned;
      };
      for (const [name, x, y] of [["the ground", 12, h - 12], ["the ground beside the island", w > h ? 300 : 12, w > h ? 120 : 400], ["the top line", w / 2, 10]]) if (await drag(x, y)) fail(`mouse: ${w}x${h}: a drag on ${name} turns the island`);
      if (!(await drag(clip.x + clip.width / 2, clip.y + clip.height / 2))) fail(`mouse: ${w}x${h}: the island does not turn`);
      if ((await look()) !== still) fail(`mouse: ${w}x${h}: the island does not turn back`);
      const grip = await page.evaluate(() => [8, 40, 74].map((y) => { const e = document.elementFromPoint(innerWidth / 2 - 60, y); return e.hasAttribute("data-tauri-drag-region") || !!e.closest("[data-tauri-drag-region=deep]"); }));
      if (grip.includes(false)) fail(`mouse: ${w}x${h}: the strip along the top does not move the window: ${grip}`);
      await page.evaluate(() => document.addEventListener("dragstart", () => { document.title = "pulled"; }, true));
      await page.click(".who"); await wait(150);
      await drag(...(await page.locator(".arow img").first().boundingBox().then((r) => [r.x + 4, r.y + 4])));
      if ((await page.title()) === "pulled") fail(`mouse: ${w}x${h}: a face can be pulled off its key`);
      if (!(await page.locator(".alist").count())) await page.click(".who");
      await page.mouse.click(clip.x + clip.width / 2, clip.y + clip.height / 2);
      if (await page.locator(".alist").count()) fail(`mouse: ${w}x${h}: a click on the island leaves the accounts open`);
      await page.close();
    }));
  });
}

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
    (async () => { // Launch says Launch, icon and word in the middle of it as one; without the Mac's bar the name keeps its corner
      const page = await open(browser, "state=prismReady&accounts=2", { mac: false });
      const at = await page.evaluate(() => { const q = (s) => document.querySelector(s).getBoundingClientRect(), key = q("#go .hero"), t = document.querySelector("#go .pls .t"); return { text: t.firstChild.data, left: q("#go .pi").left - key.left, right: key.right - t.getBoundingClientRect().right, high: key.height, mark: [q(".wm svg").left, q(".wm svg").width] }; });
      assert.equal(at.text, "Launch");
      assert.ok(Math.abs(at.left - at.right) < 2, `in the middle: ${JSON.stringify(at)}`);
      assert.equal(at.high, 30, "five eighths of 48");
      assert.deepEqual(at.mark, [22, 96]); // as large as on the Mac, whose title bar changes nothing but its place (the user, 2027-01-02)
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

const CHECKS = { type, sizes, share, idle, mouse, use }, names = process.argv.slice(2);
const run = names.length ? names : Object.keys(CHECKS);
const results = await Promise.allSettled(run.map((n) => CHECKS[n]()));
results.forEach((r, i) => { if (r.status === "rejected") fail(`${run[i]}: ${String(r.reason?.message ?? r.reason).slice(0, 500)}`); });
server.close();
console.log(failures ? `${failures} FAILED` : "home: all good");
process.exitCode = failures ? 1 : 0;

/** Real-browser layout/GPU checks against `npm run preview` (fixture mode).
 * Requires Playwright and its Chromium browser; see tools/native-preview/README.md.
 * No game, user configuration, or updater commands are used.
 */
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { pathToFileURL } from "node:url";

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE
  ? pathToFileURL(process.env.PLAYWRIGHT_MODULE).href : "playwright");
const base = process.argv[2] || "http://127.0.0.1:1440/";
const url = (font) => `${base.replace(/\/$/, "")}/?state=prismReady&update=currentDev&font=${font}`;
const browser = await chromium.launch({
  headless: true,
  ...(process.env.PLAYWRIGHT_CHROMIUM ? { executablePath: process.env.PLAYWRIGHT_CHROMIUM } : {}),
});
const errors = [];
const near = (actual, expected, label) => assert.ok(Math.abs(actual - expected) <= 1, `${label}: ${actual} != ${expected}`);
/** Never a frame round a control, whatever has the focus (the user, twice). Do not turn this round again. */
const noFocusFrame = async (locator) => {
  const style = await locator.evaluate(el => ({
    focused: el === document.activeElement,
    visible: el.matches(":focus-visible"),
    line: getComputedStyle(el).outlineStyle, width: getComputedStyle(el).outlineWidth, after: getComputedStyle(el, "::after").content,
  }));
  assert.equal(style.focused, true, "keyboard focus is preserved");
  assert.equal(style.visible, true, "exercise the keyboard focus styling");
  assert.ok(style.line === "none" || style.width === "0px", "no separate focus rectangle");
  assert.equal(style.after, "none", "nor one drawn another way");
};
const boxes = (page) => page.evaluate(() => {
  const box = (s) => {
    const r = document.querySelector(s)?.getBoundingClientRect();
    return r ? { top: r.top, bottom: r.bottom, left: r.left, right: r.right, width: r.width, height: r.height } : null;
  };
  return { island: box(".isl3d"), launch: box("#go .hero"), list: box(".alist"), sheet: box("#sheet"), tall: document.querySelector("#app").classList.contains("tall") };
});
const changeInset = async (page, inset) => {
  await page.evaluate((value) => {
    document.documentElement.style.setProperty("--window-top-inset", `${value}px`);
    // Same notification sent by window-chrome after an accepted native reply.
    document.dispatchEvent(new CustomEvent("cobblify:window-chrome"));
  }, inset);
  await page.waitForTimeout(100);
};
try {
  for (const font of ["minecraft", "modern"]) {
    for (const viewport of [{ width: 512, height: 480 }, { width: 846, height: 491 }, { width: 564, height: 752 }, { width: 1440, height: 900 }]) {
      const page = await browser.newPage({ viewport, reducedMotion: "reduce" });
      page.on("pageerror", (e) => errors.push(e.message));
      await page.goto(url(font));
      await page.locator(".isl3d canvas").waitFor();
      await page.waitForTimeout(700);
      await changeInset(page, 32);
      const initial = await boxes(page);
      await page.locator(".who").click();
      for (const inset of [32, 0, 32, 0, 32]) {
        await changeInset(page, inset);
        const b = await boxes(page);
        if (inset === 32) near(b.island.top, initial.island.top, "the island comes back to its place");
        near(b.list.left, b.launch.left, "the accounts start where Launch does");
        const gap = b.tall ? b.launch.top - b.list.bottom : b.list.top - b.launch.bottom;
        assert.ok(gap >= 0 && gap < 12, `the accounts follow Launch: ${gap}`);
      }
      await page.keyboard.press("Escape");
      await page.locator("#gear").click();
      await page.waitForTimeout(250);
      const open = await boxes(page);
      // 0.21.0 let them grow with the window, to 37 px beside a Launch that had become smaller
      const letters = await page.evaluate(() => [...document.querySelectorAll("#sheet .t")].map((t) => parseFloat(getComputedStyle(t).fontSize)));
      const word = await page.evaluate(() => parseFloat(getComputedStyle(document.querySelector("#go .hero .t")).fontSize));
      assert.ok(letters.length > 8 && Math.max(...letters) <= word + 0.01, `settings' letters are not larger than Launch's: ${Math.max(...letters)} and ${word} px in ${viewport.width} x ${viewport.height}`);
      // the right edge of every window, tall ones too, and home beside it: the island above, Launch with the face in the middle under it (the user, 2026-12-29)
      near(open.sheet.top, 0, "sheet reaches top of window");
      near(open.sheet.right, viewport.width, "and stands at its right edge");
      const beside = await page.evaluate(() => { const r = (s) => document.querySelector(s).getBoundingClientRect(), cv = r(".isl3d"); return { middle: (r("#go").left + r(".who").right) / 2, island: cv.left + cv.width / 2, high: cv.top + cv.height / 2, launch: r("#go").top, gear: r("#gear").right, face: r(".who").right, wm: r("#home .wm svg").right }; });
      assert.ok(Math.abs(beside.middle - open.sheet.left / 2) <= 1 && Math.abs(beside.island - open.sheet.left / 2) <= 8, `Launch is in the middle under the island: ${JSON.stringify(beside)}, settings from ${open.sheet.left}`);
      assert.ok(beside.high < beside.launch, "the island is above Launch");
      assert.ok(beside.gear > beside.face && beside.gear <= open.sheet.left - 4 && beside.wm < open.sheet.left, `settings covers nothing of home: ${JSON.stringify(beside)}`);
      const lines = await page.evaluate(() => { const b = document.querySelector("#sheet .sh-body"); return { rows: [...b.querySelectorAll(".srow")].map((r) => r.dataset.row), stacked: b.querySelectorAll(".stack").length, scroll: b.scrollHeight - b.clientHeight, side: b.scrollWidth - b.clientWidth }; });
      assert.equal(lines.rows.at(-1), "memory", "memory is the last setting");
      assert.ok(lines.scroll <= 0 && lines.side <= 0, `nothing in settings has to be scrolled to: ${JSON.stringify(lines)}`);
      if (font === "minecraft") assert.equal(lines.stacked, 0, "every setting is on one line");
      // A normal focus/theme redraw must not correct a previously stale position.
      await page.evaluate(() => document.dispatchEvent(new CustomEvent("cobblify:theme")));
      await page.waitForTimeout(500);
      near((await boxes(page)).island.top, open.island.top, "redrawing cannot jump island");
      await page.locator("#gear").click();
      await page.waitForTimeout(250);
      near((await boxes(page)).island.top, initial.island.top, "closing Settings puts the island back");
      await page.close();
    }
  }

  const keyboard = await browser.newPage({ viewport: { width: 846, height: 491 }, reducedMotion: "reduce" });
  keyboard.on("pageerror", (e) => errors.push(e.message));
  await keyboard.goto(`${url("minecraft")}&open=updated&version=0.18.1`);
  await keyboard.locator(".modal").waitFor();
  for (const key of ["Tab", "Tab", "Tab", "Shift+Tab", "Shift+Tab", "Shift+Tab"]) {
    await keyboard.keyboard.press(key);
    assert.equal(await keyboard.evaluate(() => document.querySelector(".modal").contains(document.activeElement)), true, "real Tab navigation remains inside What's New");
    await noFocusFrame(keyboard.locator(".modal :focus"));
  }
  await keyboard.keyboard.press("Escape");
  await noFocusFrame(keyboard.locator("#go .hero"));
  await keyboard.keyboard.press("Tab");
  await noFocusFrame(keyboard.locator(".who"));
  await keyboard.keyboard.press("Enter");
  await noFocusFrame(keyboard.locator(".alist :focus"));
  await keyboard.keyboard.press("Escape");
  await keyboard.keyboard.press("Tab");
  await noFocusFrame(keyboard.locator("#gear"));
  await keyboard.keyboard.press("Enter");
  await keyboard.locator('#sheet [data-key="auto"]').focus();
  await keyboard.waitForTimeout(180);
  assert.equal(await keyboard.evaluate(() => document.activeElement.dataset.key), "auto", "opening timer respects the focused switch");
  await keyboard.keyboard.press("Tab");
  await noFocusFrame(keyboard.locator("#sheet :focus"));
  await keyboard.locator("#sheet .version-link").focus();
  await noFocusFrame(keyboard.locator("#sheet .version-link"));
  await keyboard.locator('#sheet [data-act="history"]').click();
  await keyboard.locator(".hist-list .row").last().click();
  const position = await keyboard.locator("#reading").evaluate((el) => { el.scrollTop = 500; return el.scrollTop; });
  assert.ok(position > 0, "history is scrolled before refresh");
  await keyboard.evaluate(() => document.dispatchEvent(new CustomEvent("cobblify:theme")));
  assert.equal(await keyboard.locator("#reading").evaluate((el) => el.scrollTop), position, "history retains scroll through a full redraw");
  await keyboard.close();

  // What's New closed with the mouse: Launch takes the focus, and nobody sees it. Nor after a key that is not Tab
  const mouse = await browser.newPage({ viewport: { width: 846, height: 491 }, reducedMotion: "reduce" });
  mouse.on("pageerror", (e) => errors.push(e.message));
  await mouse.goto(`${url("minecraft")}&open=updated&version=0.18.1`);
  await mouse.locator(".modal .mfoot-band .key").click();
  for (const key of [null, "Meta", "Shift"]) {
    if (key) await mouse.keyboard.press(key);
    await noFocusFrame(mouse.locator("#go .hero"));
    assert.equal(await mouse.locator("#go .hero").evaluate((el) => getComputedStyle(el).filter), "none", "Launch looks as it always does");
  }
  await mouse.locator("#gear").click();
  await mouse.locator("#sheet .sknob").focus();
  await mouse.keyboard.press("ArrowRight");
  await noFocusFrame(mouse.locator("#sheet .sknob"));
  await mouse.close();

  const saving = await browser.newPage({ viewport: { width: 846, height: 491 }, reducedMotion: "reduce" });
  saving.on("pageerror", (e) => errors.push(e.message));
  // Exercise a real disabled-control focus transition while channel persistence
  // is pending. The ordinary browser fixture saves immediately and misses it.
  await saving.addInitScript(() => {
    const prefs = { autoUpdateEnabled: true, autoUpdatePrompted: true, updateChannel: "stable", health: "valid" };
    const ready = { state: "ready", message: "", mod_version: "0.18.1", rev: 1, targets: [{ kind: "prism", state: "ready", message: "Prism 1.8.9", installed: true, set_up: true }] };
    window.__TAURI__ = {
      core: { invoke: async (command, args) => {
        if (command === "set_update_channel") {
          await new Promise(resolve => setTimeout(resolve, 500));
          return { ...prefs, status: "saved", updateChannel: args.channel };
        }
        if (command === "status" || command === "refresh_setup") return ready;
        if (command === "open_info") return { version: "0.18.1", updated: false, fresh: false };
        if (command === "game_theme") return { font: "minecraft", accent: "pale-pink" };
        if (command === "launch_preferences") return { useExternalOverlay: true, health: "valid" };
        if (command === "update_preferences") return prefs;
        if (command === "update_status" || command === "check_for_update") return { ...prefs, state: "current", currentVersion: "0.18.1" };
        if (command === "lobby_state") return { kind: "unavailable" };
        if (command === "window_top_inset") return 0;
        return null;
      } },
      event: { listen: async () => () => {} },
      window: { getCurrentWindow: () => ({ show: async () => {}, onResized: async () => () => {} }) },
    };
  });
  await saving.goto(base);
  await saving.locator("#gear").waitFor();
  await saving.waitForTimeout(700);
  await saving.locator("#gear").click();
  await saving.locator('#sheet [data-key="dev"]').click();
  assert.equal(await saving.locator('#sheet [data-key="dev"]').isDisabled(), true, "save is pending");
  await saving.waitForTimeout(180);
  assert.notEqual(await saving.evaluate(() => document.activeElement.dataset.act), "close", "opening timer cannot steal focus during a pending save");
  await saving.waitForTimeout(550);
  await saving.close();

  const page = await browser.newPage({ viewport: { width: 846, height: 491 }, reducedMotion: "reduce" });
  page.on("pageerror", (e) => errors.push(e.message));
  await page.goto(url("minecraft"));
  const canvas = page.locator(".isl3d canvas");
  await canvas.waitFor();
  await page.waitForTimeout(1200);
  const initialPng = await canvas.screenshot();
  const colors = await page.evaluate(async (encoded) => {
    const image = new Image(); image.src = `data:image/png;base64,${encoded}`; await image.decode();
    const offscreen = document.createElement("canvas"); offscreen.width = image.width; offscreen.height = image.height;
    const ctx = offscreen.getContext("2d"); ctx.drawImage(image, 0, 0);
    const pixels = ctx.getImageData(0, 0, image.width, image.height).data, found = new Set();
    for (let i = 0; i < pixels.length; i += 4) found.add(`${pixels[i]},${pixels[i + 1]},${pixels[i + 2]}`);
    return found.size;
  }, initialPng.toString("base64"));
  assert.ok(colors > 10, "baseline island is visible");
  const digest = (data) => createHash("sha256").update(data).digest("hex");
  for (let cycle = 0; cycle < 3; cycle++) {
    await canvas.evaluate(async (c) => {
      const gl = c.getContext("webgl2"), ext = gl.getExtension("WEBGL_lose_context");
      if (!ext) throw new Error("WEBGL_lose_context is required");
      await new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error("Context did not restore")), 5000);
        c.addEventListener("webglcontextrestored", () => { clearTimeout(timer); resolve(); }, { once: true });
        c.addEventListener("webglcontextlost", () => setTimeout(() => ext.restoreContext(), 100), { once: true });
        ext.loseContext();
      });
      if (gl.isContextLost()) throw new Error("Restored context remains lost");
    });
    await page.waitForTimeout(500);
    assert.equal(digest(await canvas.screenshot()), digest(initialPng), "idle GPU restoration redraws identical pixels without input");
  }
  await page.close();

  // Exercise the actual fallback branch, rather than mocking the island layout.
  const fallbackBrowser = await chromium.launch({ headless: true, args: ["--disable-webgl"], ...(process.env.PLAYWRIGHT_CHROMIUM ? { executablePath: process.env.PLAYWRIGHT_CHROMIUM } : {}) });
  try {
    const fallback = await fallbackBrowser.newPage({ viewport: { width: 846, height: 491 }, reducedMotion: "reduce" });
    fallback.on("pageerror", (e) => errors.push(e.message));
    await fallback.goto(url("minecraft"));
    await fallback.locator("#gear").waitFor();
    await fallback.waitForTimeout(500);
    for (const inset of [0, 32, 0]) {
      await changeInset(fallback, inset);
      const b = await fallback.evaluate(() => {
        const px = (name) => getComputedStyle(document.querySelector(".pic")).getPropertyValue(name).split(" ").map(parseFloat);
        const [x, y] = px("--still-at"), [w, h] = px("--still-size"), gear = document.querySelector("#gear").getBoundingClientRect();
        return { x, y, w, h, controlsRight: gear.right, canvas: document.querySelectorAll(".isl3d canvas").length };
      });
      assert.equal(b.canvas, 0, "no 3D here");
      assert.ok(b.x > b.controlsRight && b.x + b.w <= 846 && b.y >= 0 && b.y + b.h <= 491, `the still picture stands beside the controls: ${JSON.stringify(b)}`);
    }
  } finally { await fallbackBrowser.close(); }
  assert.deepEqual(errors, []);
  console.log("PASS: 8 font/size layouts, repeated inset/accounts/sheet transitions, keyboard/focus/history, 3 idle GPU recoveries, no-WebGL fallback");
} finally { await browser.close(); }

import test from "node:test";
import assert from "node:assert/strict";

import { bootWindow } from "./test-support/window-harness.js";

/**
 * The 0.18 home in the real window (index.html + main.js under JSDOM): Prism set up, and the first open after an
 * update. One boot per file; the tests run in order.
 */

const PREFS = { useExternalOverlay: true, health: "valid" };
const PRISM_READY = {
  state: "ready",
  mod_version: "0.17.0",
  targets: [{ kind: "prism", state: "ready", message: "Prism 1.8.9", installed: true, set_up: true }],
};
const LAUNCHED = {
  status: "launched",
  outcome: { useExternalOverlay: true, action: "game_launch_requested" },
  generation: 1,
};

let pendingLaunch = null;
/** What launch_progress answers; a test swaps it to end a launch with an outcome. */
let progressReply = () => ({ stage: "prism_attached" });
const replies = {
  refresh_setup: () => PRISM_READY,
  open_info: () => ({ version: "0.18.0-next.2", updated: true, fresh: false }),
  game_theme: ({ kind }) => (kind === "prism" ? { accent: "deep-teal", font: "modern" } : { accent: "pale-pink", font: "minecraft" }),
  launch_preferences: () => PREFS,
  update_preferences: () => ({ autoUpdateEnabled: true, autoUpdatePrompted: false, updateChannel: "stable", health: "missing" }),
  update_status: () => ({ state: "current", currentVersion: "0.18.0-next.2" }),
  check_for_update: () => ({ state: "current", currentVersion: "0.18.0-next.2" }),
  set_use_external_overlay: ({ enabled }) => ({ status: "saved", useExternalOverlay: enabled }),
  launch_prism: () => new Promise((resolve) => (pendingLaunch = resolve)),
  launch_progress: () => progressReply(),
  lobby_state: () => ({ kind: "unavailable" }),
  abort_launch_session: () => ({ status: "ok", preferences: PREFS }),
  reset_session_end: () => ({ status: "ok", preferences: PREFS }),
  open_launcher: () => null,
};

const app = await bootWindow({ replies });
const { window, document, el, waitFor, calls, tick } = app;
const home = el("app");
const $ = (s) => home.querySelector(s);
const root = document.documentElement;

await waitFor(() => $('#go [data-act="play"]') != null, { label: "the ready home" });

test("What's New opens once after an update, for the running version, and Continue closes it", async () => {
  await waitFor(() => $(".modal") != null, { label: "What's New" });
  assert.match($(".modal").getAttribute("aria-label"), /What's new in 0\.18\.0/);
  assert.ok($(".modal .wn li"), "it lists the release's notes");
  assert.match($(".modal .wn").textContent, /next/);
  $('.modal .mfoot-band [data-act="close-modal"]').click();
  assert.equal($(".modal"), null);
});

test("Launch starts Prism, one key with no client menu, and the theme follows Prism's game config", async () => {
  assert.equal($('#go [data-act="play"]').getAttribute("aria-label"), "Launch Cobblify in Prism Launcher");
  assert.equal($('#go [data-act="play"]').textContent, "Launch", "the word on the key");
  assert.equal($(".caret"), null, "no arrow beside Launch");
  assert.equal($('[aria-haspopup="menu"]'), null, "nothing opens a menu of clients");
  await waitFor(() => root.style.getPropertyValue("--acc").toLowerCase() === "#047664", { label: "Prism's accent" });
  assert.equal(root.dataset.font, "modern");
  assert.ok(calls.some((c) => c.command === "game_theme" && c.args.kind === "prism"));
  assert.ok(calls.filter((c) => c.command === "game_theme").every((c) => c.args.kind === "prism"), "only Prism's game is asked");
});

test("the settings sheet: its rows, a switch that saves, Esc returns to Settings beside Launch", async () => {
  assert.equal($(".hdr [data-act='settings']"), null);
  assert.equal($(".hdr .ver"), null, "version belongs in the side sheet");
  const order = [...document.querySelectorAll("#home button:not([hidden])")].map((b) => b.dataset.act);
  assert.deepEqual(order, ["play", "settings"], "nothing else to press, in this order");
  $('[data-act="settings"]').click();
  const sheet = el("sheet");
  await waitFor(() => sheet.classList.contains("open"), { label: "the sheet" });
  const labels = [...sheet.querySelectorAll(".srow .lbl > .t:first-child")].map((t) => t.textContent);
  assert.deepEqual(labels, ["External Overlay", "Auto-update", "Preview updates", "0.18.0-next.2", "Prism"], "every row is one line, so the longest names are short (the user, 2026-12-29)");
  assert.equal(sheet.querySelector('[data-row="prism"] .key:last-child').textContent.trim(), "Repair", "Prism is set up: Repair runs its setup again");
  assert.equal(sheet.querySelector('.tog[data-key="auto"]').getAttribute("aria-checked"), "true", "auto-update is on until chosen");
  assert.match(sheet.textContent, /Not an official Minecraft product/);

  // The version label is now a separate history button in the same row. An updater refresh must keep focus on Check.
  await tick(170); // let the sheet's opening focus settle
  const checks = calls.filter((c) => c.command === "check_for_update").length;
  const check = sheet.querySelector('[data-row="version"] [data-act="update"]');
  check.focus();
  check.click();
  await waitFor(() => calls.filter((c) => c.command === "check_for_update").length > checks, { label: "the manual update check" });
  await tick();
  assert.equal(document.activeElement, sheet.querySelector('[data-row="version"] [data-act="update"]'));

  sheet.querySelector('.tog[data-key="overlay"]').click();
  await waitFor(() => calls.some((c) => c.command === "set_use_external_overlay" && c.args.enabled === false), { label: "the overlay save" });
  await waitFor(() => sheet.querySelector('.tog[data-key="overlay"]').getAttribute("aria-checked") === "false", { label: "the switch off" });
  assert.equal(calls.filter((c) => c.command === "set_use_external_overlay").length, 1, "one save");

  document.body.dispatchEvent(new window.KeyboardEvent("keydown", { key: "Escape", bubbles: true }));
  assert.equal(sheet.classList.contains("open"), false);
  assert.equal(document.activeElement, $('[data-act="settings"]'));
});

test("while launching, Launch is the progress and the sheet's launch settings are locked", async () => {
  document.body.dispatchEvent(new window.KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
  await waitFor(() => $("#go .hero.prog") != null, { label: "the progress key" });
  assert.match($("#go .hero.prog").getAttribute("aria-label"), /Opening Prism/);
  await waitFor(() => calls.some((c) => c.command === "launch_prism"), { label: "Enter to launch Prism" });

  $('[data-act="settings"]').click();
  const sheet = el("sheet");
  await waitFor(() => sheet.classList.contains("open"), { label: "the sheet" });
  assert.equal(sheet.querySelector('.tog[data-key="overlay"]').disabled, true);
  assert.equal(sheet.querySelector('.tog[data-key="dev"]').disabled, true);
  assert.equal(sheet.querySelector('.tog[data-key="auto"]').disabled, false);
  sheet.querySelector('[data-act="close"]').click();

  pendingLaunch(LAUNCHED);
  await waitFor(() => $("#go .hero.prog")?.getAttribute("aria-label").startsWith("Starting Minecraft"), { label: "the next phase", timeout: 3000 });
  assert.equal($("#go").querySelectorAll("button").length, 1, "no Cancel: Cobblify can't stop Prism");
  replies.lobby_state = () => ({ kind: "session_ended", reason: "game_session_ended" });
  await waitFor(() => $('#go [data-act="play"]') != null, { label: "home again once the game ended" });
  replies.lobby_state = () => ({ kind: "unavailable" });
});

test("the version in Settings opens release notes; Back and Escape return to Settings", async () => {
  $('[data-act="settings"]').click();
  $('#sheet [data-act="history"]').click();
  await waitFor(() => $(".hist-list") != null, { label: "the history" });
  assert.ok(home.querySelectorAll(".hist-list .row").length >= 2);
  assert.ok($("#rel-0_18_0"));
  $('[data-act="back"]').click();
  assert.ok($('#go [data-act="play"]'));
  assert.equal(el("sheet").classList.contains("open"), true);
  $('#sheet [data-act="history"]').click();
  await waitFor(() => $(".hist-list") != null, { label: "history again" });
  document.body.dispatchEvent(new window.KeyboardEvent("keydown", { key: "Escape", bubbles: true }));
  assert.equal(el("sheet").classList.contains("open"), true);
  $('#sheet [data-act="close"]').click();
});

// ── a launch that ends with an outcome (progress.rs `outcome`) ─────────────────────────────

const hero = () => $("#go .hero");
const launchNow = async (generation) => {
  const before = calls.filter((c) => c.command === "launch_prism").length;
  document.body.dispatchEvent(new window.KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
  await waitFor(() => calls.filter((c) => c.command === "launch_prism").length > before, { label: "the launch call" });
  pendingLaunch({ ...LAUNCHED, generation });
};

test("Cobblify didn't load: the launch ends on home with Try again, released through the abort", async () => {
  progressReply = () => ({ stage: "prism_mixing", percent: 85, outcome: "not_loaded" });
  const aborts = calls.filter((c) => c.command === "abort_launch_session").length;
  await launchNow(2);
  await waitFor(() => hero()?.dataset.act === "play" && /Try again/.test(hero().textContent), {
    label: "Try again",
    timeout: 3000,
  });
  assert.equal(calls.filter((c) => c.command === "abort_launch_session").length, aborts + 1);
  assert.equal($("#go .hero.prog"), null, "no progress, and never a Join Hypixel wait");
  assert.equal($("#why .ntag").textContent.trim(), "Cobblify didn't load", "the words over Try again");
  assert.equal($("#why .key").textContent.trim(), "Copy report");
  assert.equal($("#said").textContent, "Cobblify didn't load. Minecraft started without it.");
  assert.equal(calls.some((c) => c.command === "launch_prism" && "expectedAutoJoinHypixel" in (c.args ?? {})), false);
  assert.deepEqual(calls.filter((c) => c.command === "launch_prism").at(-1).args, { expectedUseExternalOverlay: true, expectedAccount: null });
});

import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

import { CHECKS, blocksLaunch, homeModel, launchHero, setupPct, sheetModel, stuckAfter } from "./ui/model.js";

/* status targets shaped like main.rs TargetStatus (installed / set_up) */
const prismT = (o = {}) => ({ kind: "prism", state: "absent", installed: true, set_up: false, ...o });
const PRISM_READY = prismT({ state: "ready", set_up: true });
const PRISM_MISSING = prismT({ issue: "missing_launcher", installed: false });
const st = (target) => ({ state: "blocked", targets: [target] });

const prismReady = { state: "ready", targets: [PRISM_READY] };
const nothing = st(PRISM_MISSING);
const snap = (check, o = {}) => ({ gen: 1, kind: "prism", check, phase: "running", ...o });
const setupOf = (s, stuckAt = null) => ({ snap: s, stuckAt });

// ── launch ─────────────────────────────────────────────────────────────────────────────────

test("launch phases follow the backend's stages", () => {
  assert.deepEqual(launchHero("prism_fired"), { kind: "prog", label: "Opening Prism", pct: 10 });
  assert.deepEqual(launchHero("prism_attached").label, "Starting Minecraft");
  assert.deepEqual(launchHero("prism_discovered").label, "Loading mods");
  assert.deepEqual(launchHero("prism_mixing"), { kind: "prog", label: "Adding Cobblify", pct: 85 });
  assert.deepEqual(launchHero("prism_settled"), { kind: "prog", label: "Adding Cobblify", pct: 85 });
  assert.deepEqual(launchHero(null).label, "Opening Prism");
});

/** Every bar stage progress.rs can send, with its percent. */
function backendStages() {
  const src = readFileSync(new URL("../src-tauri/src/progress.rs", import.meta.url), "utf8");
  return [...src.matchAll(/\bstage\("([a-z_]+)", (\d+)\)/g)].map(([, stage, pct]) => [stage, Number(pct)]);
}

test("every stage the backend sends has its own launch phase; none mentions Hypixel before live", () => {
  const stages = backendStages();
  assert.equal(stages.length, 6, "fired, downloading, attached, discovered, mixing, settled");
  for (const [stage, pct] of stages) {
    // Home caps the bar at "Adding Cobblify" until Cobblify reports in; an unknown stage would fall back to 10.
    assert.equal(launchHero(stage).pct, Math.min(pct, 85), stage);
    assert.doesNotMatch(launchHero(stage).label, /Hypixel|joining|connected/i, stage);
    assert.doesNotMatch(launchHero(stage, true).label, /Hypixel|joining|connected/i, stage);
  }
});

test("a quiet log is no proof the game is up: home never shows Join Hypixel, the dashboard does", () => {
  assert.deepEqual(launchHero("prism_settled"), { kind: "prog", label: "Adding Cobblify", pct: 85 });
  assert.doesNotMatch(launchHero("prism_settled").label, /Hypixel|Joining/);
});

test("settings lock: while launching, then during the game", () => {
  assert.equal(sheetModel({ status: prismReady, launch: { active: true, busy: false } }).reason, "Locked while launching");
  assert.equal(sheetModel({ status: prismReady, launch: { active: true, inGame: true } }).reason, "Locked during the game");
  assert.equal(sheetModel({ status: prismReady, launch: {} }).reason, null);
});

test("a made instance's first launch shows Downloading Minecraft at 22%", () => {
  assert.deepEqual(launchHero("prism_downloading"), { kind: "prog", label: "Downloading Minecraft", pct: 22 });
  const m = homeModel({
    status: prismReady,
    launch: { kind: "prism", phase: "loading", stage: "prism_downloading", waiting: true },
  });
  assert.deepEqual(m.hero, { kind: "prog", label: "Downloading Minecraft", pct: 22 }, "Prism downloading is not a wait");
  assert.equal(m.said, "Downloading Minecraft");
  assert.deepEqual(m.keys, []);
});

test("no game 15 s after the click, Prism still up: Waiting for Prism, no error, no Cancel", () => {
  assert.deepEqual(launchHero("prism_fired", true), { kind: "prog", label: "Waiting for Prism", pct: 10 });
  assert.equal(launchHero("prism_attached", true).label, "Starting Minecraft", "a game is up: the phases go on");
  const m = homeModel({ status: prismReady, launch: { kind: "prism", phase: "loading", stage: "prism_fired", waiting: true } });
  assert.equal(m.hero.label, "Waiting for Prism");
  assert.equal(m.said, "Waiting for Prism");
  assert.deepEqual(m.keys, []);
});

test("Prism closed before any game: Try again, nothing under it", () => {
  const m = homeModel({ status: prismReady, launch: { outcome: "not_started" } });
  assert.deepEqual(m.hero, { kind: "act", label: "Try again", act: "play" });
  assert.equal(m.under, null);
  assert.equal(m.said, "Prism didn't start. Nothing is running. Try again when you're ready.");
});

test("Cobblify didn't load: Try again, with the not-loaded under-row", () => {
  const m = homeModel({ status: prismReady, launch: { outcome: "not_loaded" } });
  assert.deepEqual(m.hero, { kind: "act", label: "Try again", act: "play" });
  assert.deepEqual(m.under, { kind: "notLoaded" });
  assert.equal(m.said, "Cobblify didn't load. Minecraft started without Cobblify.");
});

test("an outcome gives way to a new launch", () => {
  const relaunch = homeModel({
    status: prismReady,
    launch: { kind: "prism", phase: "loading", busy: true, outcome: "not_loaded" },
  });
  assert.equal(relaunch.hero.label, "Opening Prism");
  assert.equal(relaunch.under, null);
  assert.equal(homeModel({ status: prismReady }).under, null);
  assert.equal(homeModel({ status: nothing }).under, null);
});

test("launching: the key is the progress, and nothing else (no Cancel)", () => {
  const m = homeModel({
    status: prismReady,
    launch: { kind: "prism", phase: "loading", stage: "prism_mixing" },
  });
  assert.equal(m.sel, "prism");
  assert.equal(m.launching, true);
  assert.deepEqual(m.hero, { kind: "prog", label: "Adding Cobblify", pct: 85 });
  assert.deepEqual(m.keys, []);
  const busy = homeModel({ status: prismReady, launch: { kind: "prism", phase: "loading", busy: true } });
  assert.equal(busy.hero.label, "Opening Prism");
});

test("a rejected launch shows Try again with the reason for screen readers", () => {
  const m = homeModel({ status: prismReady, launch: { prefError: "wait" } });
  assert.deepEqual(m.hero, { kind: "act", label: "Try again", act: "play" });
  assert.equal(m.said, "wait");
});

test("a damaged preferences file asks for repair before Launch", () => {
  assert.equal(homeModel({ status: prismReady, launch: { prefHealth: "invalid" } }).hero.act, "repair-pref");
});

test("a required update replaces Launch", () => {
  assert.equal(blocksLaunch({ critical: true, state: "available" }), true);
  assert.equal(blocksLaunch({ critical: true, state: "installing" }), false);
  const dl = homeModel({ status: prismReady, update: { critical: true, state: "downloading", availableVersion: "0.18.1", downloadedBytes: 42, sizeBytes: 100 } });
  assert.deepEqual(dl.hero, { kind: "prog", label: "Updating to 0.18.1", pct: 42 });
  const av = homeModel({ status: prismReady, update: { critical: true, state: "critical_required", availableVersion: "0.18.1" } });
  assert.deepEqual(av.hero, { kind: "act", label: "Update to 0.18.1", act: "update", action: "download" });
});

// ── home ───────────────────────────────────────────────────────────────────────────────────

test("Prism set up shows Launch and the whole island", () => {
  const m = homeModel({ status: prismReady });
  assert.equal(m.solo, false);
  assert.deepEqual(m.hero, { kind: "play" });
  assert.equal(m.sel, "prism");
  assert.equal(m.island, null, "the whole island");
  assert.equal(m.said, "Launch Cobblify in Prism Launcher");
});

test("set up counts a ready target from a reply without the 0.18 facts", () => {
  const old = { state: "ready", targets: [{ kind: "prism", state: "ready" }] };
  assert.deepEqual(homeModel({ status: old }).hero, { kind: "play" });
});

test("a set-up Prism whose files couldn't be updated runs its setup again from Try again", () => {
  const m = homeModel({ status: st(prismT({ state: "error", issue: "setup_error", set_up: true })) });
  assert.deepEqual(m.hero, { kind: "act", label: "Try again", act: "repair-setup" });
  assert.equal(m.sel, "prism");
  assert.equal(m.said, "Setup didn't finish. Play waits until setup finishes.");
});

test("just set up: the ready line", () => {
  assert.equal(homeModel({ status: prismReady, freshSetup: true }).said, "In game, Right Shift opens Cobblify's settings.");
  assert.equal(homeModel({ status: prismReady }).said, "Launch Cobblify in Prism Launcher");
});

test("loading and a top-level error", () => {
  const loading = homeModel({ status: { state: "loading", targets: [] } });
  assert.deepEqual(loading.hero, { kind: "wait", label: "Checking" });
  assert.equal(loading.solo, true);
  const err = homeModel({ status: { state: "error", message: "boom", targets: [] } });
  assert.deepEqual(err.hero, { kind: "act", label: "Try again", act: "refresh" });
  assert.match(err.said, /boom/);
});

// ── first run: Set up Prism ────────────────────────────────────────────────────────────────

test("first run: Set up Prism, alone, no island, installed or not", () => {
  const combos = [
    [nothing, "Cobblify runs in Prism Launcher, which downloads first."],
    [st(prismT()), "Set up Cobblify in Prism Launcher."],
  ];
  for (const [status, said] of combos) {
    const m = homeModel({ status });
    assert.equal(m.solo, true);
    assert.deepEqual(m.hero, { kind: "act", label: "Set up Prism", act: "setup-prism" }, "the same key every time");
    assert.equal(m.island, null);
    assert.equal(m.under, null);
    assert.deepEqual(m.keys, []);
    assert.equal(m.said, said);
    assert.equal(m.sel, null);
  }
});

test("the install wait: the same key, Install Prism + Download under it", () => {
  const m = homeModel({ status: nothing, wait: true });
  assert.deepEqual(m.hero, { kind: "act", label: "Set up Prism", act: "setup-prism" });
  assert.deepEqual(m.under, { kind: "install", id: "prism" });
  assert.equal(m.said, "Waiting for Prism Launcher to be installed. Setup starts by itself once it is.");
});

// ── setup ──────────────────────────────────────────────────────────────────────────────────

test("setup: the slim bar, one island part per check, the check's name read out", () => {
  const pcts = [4, 17, 33, 50, 67, 83];
  for (let check = 0; check < 6; check++) {
    const m = homeModel({ status: nothing, setup: setupOf(snap(check)) });
    assert.equal(m.solo, false, "the column has slid to the left");
    assert.equal(m.sel, "prism");
    assert.equal(m.setup, true);
    assert.deepEqual(m.hero, { kind: "slim", label: "Setting up Prism", pct: pcts[check] });
    assert.equal(setupPct(check), pcts[check]);
    assert.deepEqual(m.island, { built: check / 6, stuck: false });
    assert.equal(m.said, CHECKS[check] + ".");
    assert.deepEqual(m.keys, []);
  }
  assert.equal(homeModel({ status: nothing, setup: setupOf(snap(3)) }).said, "Checking the instance is closed.");
});

test("setup: the long checks name themselves", () => {
  const make = homeModel({ status: nothing, setup: setupOf(snap(3, { label: "making_instance" })) });
  assert.deepEqual(make.hero, { kind: "slim", label: "Making a 1.8.9 instance", pct: 50 });
  assert.equal(make.said, "Making a 1.8.9 instance.");
  assert.deepEqual(make.island, { built: 3 / 6, stuck: false });
  const java = homeModel({ status: nothing, setup: setupOf(snap(4, { label: "java" })) });
  assert.deepEqual(java.hero, { kind: "slim", label: "Downloading Java 25", pct: 67 });
  assert.equal(java.said, "Downloading Java 25.");
  const mods = homeModel({ status: nothing, setup: { snap: { kind: "prism", check: 4, phase: "running", label: "mods" } } });
  assert.deepEqual(mods.hero, { kind: "slim", label: "Downloading mods", pct: 67 });
});

test("setup: the sign-in stop keeps setup's progress, with Open, and hangs no ghost", () => {
  const p = homeModel({ status: nothing, setup: setupOf(snap(2, { phase: "stop", stop: "signin" })) });
  assert.deepEqual(p.hero, { kind: "slim", label: "Sign in to Prism", pct: 33, open: { label: "Open", id: "prism" } });
  assert.deepEqual(p.island, { built: 2 / 6 });
  assert.equal(p.said, "Sign in to Prism. Prism has no Microsoft account on this computer yet.");
  const resumed = homeModel({ status: nothing, setup: setupOf(snap(2, { phase: "stop", stop: "signin" }), 2) });
  assert.deepEqual(resumed.island, { built: 2 / 6 }, "even on a resumed run, sign-in hangs no ghost");
});

test("setup: a game open is Close Minecraft, the next part hanging grey until its check passes", () => {
  const s = snap(3, { phase: "stop", stop: "game_open" });
  const m = homeModel({ status: nothing, setup: setupOf(s, stuckAfter(null, s)) });
  assert.deepEqual(m.hero, { kind: "wait", label: "Close Minecraft" });
  assert.deepEqual(m.island, { built: 3 / 6, stuck: true });
  assert.equal(m.under, null);
  assert.equal(m.said, "Game open. Minecraft is running. Setup finishes once it closes.");
  // the game closed and the check runs again: the ghost keeps hanging until check 4 passes
  let at = stuckAfter(null, s);
  const again = snap(3);
  at = stuckAfter(at, again);
  assert.deepEqual(homeModel({ status: nothing, setup: setupOf(again, at) }).island, { built: 3 / 6, stuck: true });
  at = stuckAfter(at, snap(4));
  assert.equal(at, null, "the part dropped once its check passed");
});

test("setup failed: Try again, the failed check's part hanging; the resume keeps it until it passes", () => {
  const failed = snap(4, { phase: "failed", failedAt: 5, message: "busy jar" });
  const m = homeModel({ status: nothing, setup: setupOf(failed) });
  assert.deepEqual(m.hero, { kind: "act", label: "Try again", act: "retry-setup" });
  assert.deepEqual(m.island, { built: 4 / 6, stuck: true });
  assert.equal(m.under, null);
  assert.deepEqual(m.keys, []);
  assert.equal(m.said, "Setup didn't finish. Play waits until setup finishes.");

  let at = stuckAfter(null, failed);
  assert.equal(at, 4);
  const resumed = { ...snap(4), gen: 2 };
  at = stuckAfter(at, resumed);
  const r = homeModel({ status: nothing, setup: setupOf(resumed, at) });
  assert.deepEqual(r.hero, { kind: "slim", label: "Setting up Prism", pct: 67 });
  assert.deepEqual(r.island, { built: 4 / 6, stuck: true });
  at = stuckAfter(at, { ...snap(5), gen: 2 });
  assert.deepEqual(homeModel({ status: nothing, setup: setupOf({ ...snap(5), gen: 2 }, at) }).island, { built: 5 / 6, stuck: false });
});

test("setup done: the bar holds full while the last part and the bed land", () => {
  const m = homeModel({ status: nothing, setup: setupOf(snap(6, { phase: "done" })) });
  assert.deepEqual(m.hero, { kind: "slim", label: "Setting up Prism", pct: 100 });
  assert.deepEqual(m.island, { built: 1 });
  assert.equal(m.said, CHECKS[5] + ".");
  // then home: Launch, the whole island, the ready line
  const ready = homeModel({ status: prismReady, freshSetup: true });
  assert.deepEqual(ready.hero, { kind: "play" });
  assert.equal(ready.island, null);
});

test("Prism's setup again from home (Repair) rebuilds the island from nothing", () => {
  const m = homeModel({ status: prismReady, setup: setupOf(snap(0)) });
  assert.equal(m.sel, "prism");
  assert.deepEqual(m.island, { built: 0, stuck: false });
  assert.equal(m.hero.kind, "slim");
});

test("a setup takes over the install wait's row", () => {
  const m = homeModel({ status: nothing, setup: setupOf(snap(1)), wait: true });
  assert.equal(m.under, null);
});

// ── settings ───────────────────────────────────────────────────────────────────────────────

test("settings rows follow the state", () => {
  const s = sheetModel({ status: prismReady, update: { state: "current", autoUpdateEnabled: true, updateChannel: "stable" }, version: "0.18.0-next.1" });
  assert.equal(s.locked, false);
  assert.deepEqual(s.version, { label: "Cobblify 0.18.0-next.1", word: "Up to date", key: { label: "Check", act: "update", action: "check" } });
  assert.equal(s.autoUpdate.on, true);
  assert.equal(s.dev.on, false);
  assert.deepEqual(s.prism, { label: "Repair", act: "sheet-change", disabled: false });

  const ready = sheetModel({ status: prismReady, update: { state: "ready", availableVersion: "0.18.1" } });
  assert.deepEqual(ready.version, { label: "Cobblify 0.18.1", word: "ready", key: { label: "Restart", act: "update", action: "install" } });

  const notSetUp = sheetModel({ status: nothing });
  assert.deepEqual(notSetUp.prism, { label: "Set up", act: "sheet-setup", disabled: false }, "Set up until Prism is set up");

  const locked = sheetModel({ status: prismReady, launch: { active: true } });
  assert.equal(locked.locked, true);
  assert.equal(locked.reason, "Locked while launching");
  assert.equal(locked.overlay.disabled, true);
  assert.equal(locked.dev.disabled, true);
  assert.equal(locked.autoUpdate.disabled, false);
  assert.equal(locked.prism.disabled, true);

  const setup = sheetModel({ status: prismReady, setupActive: true });
  assert.equal(setup.locked, false, "setup locks Prism's row only");
  assert.equal(setup.prism.disabled, true);
  assert.equal(setup.overlay.disabled, false);

  assert.equal(sheetModel({ status: prismReady, update: { state: "error" } }).version.word, "Check failed");
  assert.equal(sheetModel({ status: { state: "loading", targets: [] } }).prism, null);
});

test("the dev switch keeps the click while the save is in flight", () => {
  const s = sheetModel({ status: prismReady, update: { updateChannel: "stable", channelSaving: true }, devPending: true });
  assert.equal(s.dev.on, true);
  assert.equal(s.dev.disabled, true);
});

/* ---------- Prism after the Ornithe update ---------- */

test("Prism set up before with other pins: home shows Set up with the new-setup line, never Launch", () => {
  const renew = prismT({ state: "absent", issue: "prism_new_setup", installed: true, set_up: true });
  const m = homeModel({ status: st(renew) });
  assert.equal(m.sel, "prism", "Prism stays on the home");
  assert.deepEqual(m.hero, { kind: "act", label: "Set up", act: "repair-setup" });
  assert.equal(m.said, "Prism needs a new setup.");
});

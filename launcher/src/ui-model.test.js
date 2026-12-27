import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

import { CHECKS, blocksLaunch, homeModel, launchHero, setupPct, sheetModel } from "./ui/model.js";
import { FAILS } from "./ui/launch.js";

/* status targets shaped like main.rs TargetStatus (installed / set_up) */
const prismT = (o = {}) => ({ kind: "prism", state: "absent", installed: true, set_up: false, ...o });
const PRISM_READY = prismT({ state: "ready", set_up: true });
const PRISM_MISSING = prismT({ issue: "missing_launcher", installed: false });
const st = (target) => ({ state: "blocked", targets: [target] });

const prismReady = { state: "ready", targets: [PRISM_READY] };
const nothing = st(PRISM_MISSING);
const snap = (check, o = {}) => ({ gen: 1, kind: "prism", check, phase: "running", ...o });
const setupOf = (s) => ({ snap: s });

// ── launch ─────────────────────────────────────────────────────────────────────────────────

test("launch phases follow the backend's stages", () => {
  assert.deepEqual(launchHero("prism_fired"), { kind: "prog", step: 1, label: "Opening Prism", pct: 10 });
  assert.deepEqual(launchHero("prism_attached").label, "Starting Minecraft");
  assert.deepEqual(launchHero("prism_discovered").label, "Loading mods");
  assert.deepEqual(launchHero("prism_mixing"), { kind: "prog", step: 4, label: "Adding Cobblify", pct: 85 });
  assert.deepEqual(launchHero("prism_settled"), { kind: "prog", step: 4, label: "Adding Cobblify", pct: 85 });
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
  assert.deepEqual(launchHero("prism_settled"), { kind: "prog", step: 4, label: "Adding Cobblify", pct: 85 });
  assert.doesNotMatch(launchHero("prism_settled").label, /Hypixel|Joining/);
});

test("once Cobblify reported in, the bar is full", () => {
  assert.deepEqual(launchHero("prism_mixing", false, true), { kind: "prog", step: 5, label: "Join Hypixel", pct: 100 });
});

test("a made instance's first launch shows Downloading Minecraft at 22%", () => {
  assert.deepEqual(launchHero("prism_downloading"), { kind: "prog", step: 1, label: "Downloading Minecraft", pct: 22, hold: true });
  const m = homeModel({
    status: prismReady,
    launch: { kind: "prism", phase: "loading", stage: "prism_downloading", waiting: true },
  });
  assert.deepEqual(m.hero, { kind: "prog", step: 1, label: "Downloading Minecraft", pct: 22, hold: true }, "Prism downloading is not a wait");
  assert.equal(m.said, "Downloading Minecraft");
});

test("no game 15 s after the click, Prism still up: Waiting for Prism, no error, no Cancel", () => {
  assert.deepEqual(launchHero("prism_fired", true), { kind: "prog", step: 1, label: "Waiting for Prism", pct: 10, hold: true });
  assert.equal(launchHero("prism_attached", true).label, "Starting Minecraft", "a game is up: the phases go on");
  const m = homeModel({ status: prismReady, launch: { kind: "prism", phase: "loading", stage: "prism_fired", waiting: true } });
  assert.equal(m.hero.label, "Waiting for Prism");
  assert.equal(m.said, "Waiting for Prism");
});

test("how a launch ended: Try again, and home knows which words belong over it", () => {
  const said = {
    not_started: "Minecraft didn't start. Nothing is running.",
    not_loaded: "Cobblify didn't load. Minecraft started without it.",
    crashed: "Minecraft crashed.",
  };
  for (const [outcome, text] of Object.entries(said)) {
    const m = homeModel({ status: prismReady, launch: { outcome } });
    assert.deepEqual(m.hero, { kind: "act", label: "Try again", act: "play" }, outcome);
    assert.equal(m.failed, outcome);
    assert.equal(m.said, text);
    assert.equal(text.startsWith(FAILS[outcome].text), true, "the words over the key say the same");
  }
  assert.deepEqual(Object.keys(FAILS).filter((k) => FAILS[k].report), ["not_loaded", "crashed"], "a report only where there is something to report");
  assert.equal(homeModel({ status: prismReady, launch: { outcome: "loaded" } }).failed, null);
});

test("an outcome gives way to a new launch", () => {
  const relaunch = homeModel({
    status: prismReady,
    launch: { kind: "prism", phase: "loading", busy: true, outcome: "not_loaded" },
  });
  assert.equal(relaunch.hero.label, "Opening Prism");
  assert.equal(relaunch.failed, null);
});

// ── who plays ──────────────────────────────────────────────────────────────────────────────

test("the picked account is gone from Prism: Pick account, whatever the last launch did", () => {
  const people = { state: "gone", accounts: [], me: null };
  for (const launch of [{}, { outcome: "crashed" }, { prefError: "account_gone", refusal: "account_gone" }]) {
    assert.deepEqual(homeModel({ status: prismReady, people, launch }).hero, { kind: "act", label: "Pick account", act: "choose" });
  }
  assert.equal(homeModel({ status: nothing, people }).hero.act, "setup-prism", "first Prism has to be set up");
  const running = homeModel({ status: prismReady, people, launch: { kind: "prism", phase: "loading" } });
  assert.equal(running.hero.kind, "prog");
});

test("accounts that cannot be read: said over Try again, which launches and so reads them afresh", () => {
  const m = homeModel({ status: prismReady, people: { state: "unreadable", accounts: [], me: null } });
  assert.deepEqual(m.reason, { text: "Accounts can't be read" });
  assert.deepEqual(m.hero, { kind: "act", label: "Try again", act: "play" });
});

test("nobody signed in, or nobody known yet: Launch, and Prism asks", () => {
  for (const people of [null, { state: "none", accounts: [], me: null }]) assert.deepEqual(homeModel({ status: prismReady, people }).hero, { kind: "play" });
});

test("a refused launch says why where the player can act on it", () => {
  const over = (refusal) => homeModel({ status: prismReady, launch: { prefError: "x", refusal } }).reason?.text;
  assert.equal(over("accounts_unreadable"), "Accounts can't be read");
  assert.equal(over("account_changed"), "Account changed in Prism");
  assert.equal(over("settings_not_written"), "Memory couldn't be set");
  assert.equal(over("native_launch_error"), undefined);
});

test("launching: the key is the progress, and nothing else (no Cancel)", () => {
  const m = homeModel({
    status: prismReady,
    launch: { kind: "prism", phase: "loading", stage: "prism_mixing" },
  });
  assert.equal(m.launching, true);
  assert.deepEqual(m.hero, { kind: "prog", step: 4, label: "Adding Cobblify", pct: 85 });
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
  assert.deepEqual(av.hero, { kind: "act", label: "Update to play", act: "update", action: "download" });
});

// ── home ───────────────────────────────────────────────────────────────────────────────────

test("Prism set up shows Launch and the whole island", () => {
  const m = homeModel({ status: prismReady });
  assert.deepEqual(m.hero, { kind: "play" });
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
  assert.deepEqual(m.reason, { text: "Setup didn't finish" });
  assert.equal(m.island.bed, false, "no bed while Launch cannot run");
  assert.equal(m.said, "Setup didn't finish. Launch waits until setup finishes.");
});

test("just set up: the ready line", () => {
  assert.equal(homeModel({ status: prismReady, freshSetup: true }).said, "In game, Right Shift opens Cobblify's settings.");
  assert.equal(homeModel({ status: prismReady }).said, "Launch Cobblify in Prism Launcher");
});

test("loading and a top-level error", () => {
  const loading = homeModel({ status: { state: "loading", targets: [] } });
  assert.deepEqual(loading.hero, { kind: "wait", label: "Checking" });
  assert.equal(loading.loading, true);
  const err = homeModel({ status: { state: "error", message: "boom", targets: [] } });
  assert.deepEqual(err.hero, { kind: "act", label: "Try again", act: "refresh" });
  assert.match(err.said, /boom/);
  assert.deepEqual(err.reason, { text: "Setup files are missing" });
});

// ── first run: Set up Prism ────────────────────────────────────────────────────────────────

test("first run: one key alone, no island: Get Prism, or Set up Prism once it is there", () => {
  const combos = [
    [nothing, "Get Prism", "Cobblify runs in Prism Launcher, which downloads first."],
    [st(prismT()), "Set up Prism", "Set up Cobblify in Prism Launcher."],
  ];
  for (const [status, label, said] of combos) {
    const m = homeModel({ status });
    assert.deepEqual(m.hero, { kind: "act", label, act: "setup-prism" });
    assert.deepEqual(m.island, { built: 0, ghost: false, bed: false, solo: true });
    assert.equal(m.reason, null);
    assert.equal(m.said, said);
  }
});

test("the install wait: Install Prism over the same key", () => {
  const m = homeModel({ status: nothing, wait: true });
  assert.deepEqual(m.hero, { kind: "act", label: "Get Prism", act: "setup-prism" });
  assert.deepEqual(m.reason, { text: "Install Prism" });
  assert.equal(m.said, "Waiting for Prism Launcher to be installed. Setup starts by itself once it is.");
});

// ── setup ──────────────────────────────────────────────────────────────────────────────────

test("setup: the key as a bar, one island part per check, the check's name read out", () => {
  const pcts = [4, 17, 33, 50, 67, 83];
  for (let check = 0; check < 6; check++) {
    const m = homeModel({ status: nothing, setup: setupOf(snap(check)) });
    assert.equal(m.setup, true);
    assert.deepEqual(m.hero, { kind: "prog", label: "Setting up Prism", pct: pcts[check] });
    assert.equal(setupPct(check), pcts[check]);
    assert.deepEqual(m.island, { built: check, ghost: false, bed: false });
    assert.equal(m.said, CHECKS[check] + ".");
  }
  assert.equal(homeModel({ status: nothing, setup: setupOf(snap(3)) }).said, "Checking the instance is closed.");
});

test("setup: the long checks name themselves", () => {
  for (const [check, label, text, pct] of [[3, "making_instance", "Making a 1.8.9 instance", 50], [4, "java", "Downloading Java 25", 67], [4, "mods", "Downloading mods", 67]]) {
    const m = homeModel({ status: nothing, setup: setupOf(snap(check, { label })) });
    assert.deepEqual(m.hero, { kind: "prog", label: text, pct });
    assert.equal(m.said, text + ".");
  }
});

test("setup's stops: a key that opens Prism, a game to close, the part it waits for hanging grey", () => {
  const signin = homeModel({ status: nothing, setup: setupOf(snap(2, { phase: "stop", stop: "signin" })) });
  assert.deepEqual(signin.hero, { kind: "act", label: "Open Prism", act: "open-prism" });
  assert.deepEqual(signin.reason, { text: "Sign in to Prism" });
  assert.equal(signin.said, "Sign in to Prism. Prism has no Microsoft account on this computer yet.");
  assert.deepEqual(signin.island, { built: 2, ghost: true, bed: false });
  const game = homeModel({ status: nothing, setup: setupOf(snap(3, { phase: "stop", stop: "game_open" })) });
  assert.deepEqual(game.hero, { kind: "wait", label: "Close Minecraft" });
  assert.deepEqual(game.island, { built: 3, ghost: true, bed: false });
  assert.equal(game.said, "Game open. Minecraft is running. Setup finishes once it closes.");
});

test("setup failed: said over Try again, which goes on at the failed check", () => {
  const m = homeModel({ status: nothing, setup: setupOf(snap(4, { phase: "failed", failedAt: 5, message: "busy jar" })) });
  assert.deepEqual(m.hero, { kind: "act", label: "Try again", act: "retry-setup" });
  assert.deepEqual(m.reason, { text: "Setup didn't finish" });
  assert.deepEqual(m.island, { built: 4, ghost: true, bed: false });
  assert.doesNotMatch(JSON.stringify(m), /busy jar/);
});

test("setup done: the bar holds full while the last part and the bed land", () => {
  const m = homeModel({ status: nothing, setup: setupOf(snap(6, { phase: "done" })) });
  assert.deepEqual(m.hero, { kind: "prog", label: "Setting up Prism", pct: 100 });
  assert.deepEqual(m.island, { built: 6, ghost: false, bed: true });
  assert.equal(m.said, CHECKS[5] + ".");
  // then home: Launch, the whole island, the ready line
  const ready = homeModel({ status: prismReady, freshSetup: true });
  assert.deepEqual(ready.hero, { kind: "play" });
  assert.equal(ready.island, null);
});

test("Prism's setup again from home (Repair) rebuilds the island from nothing", () => {
  const m = homeModel({ status: prismReady, setup: setupOf(snap(0)) });
  assert.deepEqual(m.island, { built: 0, ghost: false, bed: false });
  assert.equal(m.hero.kind, "prog");
});

test("a setup takes over from the install wait", () => {
  assert.equal(homeModel({ status: nothing, setup: setupOf(snap(1)), wait: true }).reason, null);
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

test("Prism set up before with other pins: home shows Set up Prism, never Launch", () => {
  const renew = prismT({ state: "absent", issue: "prism_new_setup", installed: true, set_up: true });
  const m = homeModel({ status: st(renew) });
  assert.deepEqual(m.hero, { kind: "act", label: "Set up Prism", act: "repair-setup" });
  assert.equal(m.said, "Prism needs a new setup.");
});

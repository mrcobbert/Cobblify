import test from "node:test";
import assert from "node:assert/strict";
import { register } from "node:module";
import { readFileSync } from "node:fs";

import { JSDOM, VirtualConsole } from "jsdom";

import { CHECKS, homeModel, sheetModel, stuckAfter } from "./ui/model.js";
import { CONNECTION_COPY, manualRouteSubtitleFor } from "./connection-view.js";

/**
 * One client (acceptance A7): Cobblify runs in Prism only. Every home, setup, settings and error state the window
 * can reach is built from the models and drawn by the real home component; none of them offers a client chooser
 * (no Choose Your Setup, no client menu, no Add) or names any client but Prism. A status carrying a target of
 * another kind (the backend may still report one) changes nothing.
 *
 * "Names no other client" is checked by shape, not by spelling other clients' names here (this file would then
 * carry them itself): every capitalised word the window can draw is one of UI_WORDS, the only "<name> Launcher" or
 * "<name> Client" is Prism's, and the mod loader's word never reaches the copy. The repository's word check (the
 * phase's grep over launcher/src, then A2) covers the names themselves, in the release notes too.
 */

/** The mod loader's name, which is also the backend's wire kind for Prism: never copy the player reads. */
const LOADER_WORD = /forge/i;
const CHOOSER_WORDS = /choose|client|\badd\b/i;
/** Every capitalised word any reachable state draws (text, aria-label, title). A new one fails here on purpose. */
const UI_WORDS = new Set([
  "Adding", "Auto", "Check", "Checking", "Close", "Cobblify", "Could", "Download", "Downloading", "External", "Game",
  "In", "Install", "Java", "Launch", "Launcher", "Loading", "Locked", "Looking", "Making", "Microsoft", "Minecraft",
  "Mojang", "Not", "Nothing", "Open", "Opening", "Overlay", "Play", "Preview", "Prism", "Release", "Repair", "Restart",
  "Right", "Set", "Setting", "Settings", "Setup", "Shift", "Sign", "Starting", "The", "Try", "Up", "Update",
  "Updating", "Waiting",
]);
const capitalised = (text) => text.match(/\b[A-Z][A-Za-z0-9]*\b/g) ?? [];
/** "<name> Launcher" / "<name> Client" anywhere in `text` names Prism. */
function onlyPrismNamed(text, label) {
  for (const [, name] of text.matchAll(/\b(\w+) (?:Launcher|Client)\b/g)) assert.equal(name, "Prism", label);
}

const prism = (o = {}) => ({ kind: "forge", state: "absent", message: "", action: "none", candidates: [], has_setup_folder: false, installed: true, set_up: false, ...o });
/** A target of a kind the window does not know: whatever it says, the window ignores it. */
const other = (o = {}) => ({ kind: "other", state: "ready", message: "", action: "none", candidates: [], has_setup_folder: false, installed: true, set_up: true, ...o });
const ready = prism({ state: "ready", set_up: true, message: "Prism 1.8.9" });

const STATUSES = {
  loading: { state: "loading", targets: [] },
  bundleError: { state: "error", message: "Setup files are missing.", targets: [] },
  prismMissing: { state: "blocked", message: "", targets: [prism({ issue: "missing_launcher", installed: false })] },
  prismInstalled: { state: "blocked", message: "", targets: [prism()] },
  noPrismBuild: { state: "blocked", message: "", targets: [prism({ issue: "missing_bundled_forge_jar" })] },
  jarError: { state: "error", message: "Setup failed.", targets: [prism({ state: "error", issue: "setup_error" })] },
  newSetup: { state: "blocked", message: "", targets: [prism({ issue: "prism_new_setup", set_up: true })] },
  refreshFailed: { state: "error", message: "Setup failed.", targets: [prism({ state: "error", issue: "setup_error", set_up: true })] },
  ready: { state: "ready", message: "", targets: [ready] },
  readyBesideOther: { state: "ready", message: "", targets: [other(), ready] },
  otherReadyPrismNot: { state: "ready", message: "", targets: [other(), prism()] },
  otherBlockedPrismReady: { state: "blocked", message: "", targets: [other({ state: "blocked", issue: "not_current" }), ready] },
};

const LAUNCHES = [
  {},
  { kind: "forge", phase: "loading", busy: true },
  ...["forge_fired", "forge_downloading", "forge_attached", "forge_discovered", "forge_mixing", "forge_settled"].map((stage) => ({ kind: "forge", phase: "loading", stage })),
  { kind: "forge", phase: "loading", stage: "forge_fired", waiting: true },
  { kind: "forge", phase: "done", stage: "forge_settled", active: true, inGame: true },
  { outcome: "not_started" },
  { outcome: "not_loaded" },
  { prefError: "The previous launch may still be starting - try again in a moment." },
  { prefHealth: "invalid" },
  { prefUncertain: true, prefError: "Could not confirm the save. Try again." },
];

const UPDATES = [
  {},
  { state: "current", currentVersion: "0.19.0" },
  { state: "available", availableVersion: "0.19.1" },
  { critical: true, state: "critical_required", availableVersion: "0.19.1" },
  { critical: true, state: "downloading", availableVersion: "0.19.1", downloadedBytes: 1, sizeBytes: 4 },
  { state: "ready", availableVersion: "0.19.1" },
  { state: "error" },
];

const snap = (check, o = {}) => ({ gen: 1, kind: "forge", check, phase: "running", ...o });
const SETUPS = [
  ...[0, 1, 2, 3, 4, 5].map((c) => snap(c)),
  snap(3, { label: "making_instance" }),
  snap(4, { label: "java" }),
  snap(4, { label: "mods" }),
  snap(2, { phase: "stop", stop: "signin" }),
  snap(3, { phase: "stop", stop: "game_open" }),
  snap(4, { phase: "failed", failedAt: 5, message: "Cannot copy" }),
  snap(6, { phase: "done" }),
];

/** Every (home, sheet) pair the window can be handed: label -> models. */
function reachableStates() {
  const out = [];
  for (const [name, status] of Object.entries(STATUSES)) {
    for (const launch of LAUNCHES) {
      for (const update of UPDATES) {
        const label = `${name} ${JSON.stringify(launch)} ${JSON.stringify(update)}`;
        out.push([label, homeModel({ status, launch, update }), sheetModel({ status, launch, update, version: "0.19.0" })]);
      }
    }
    for (const wait of [true, false]) {
      out.push([`${name} wait=${wait}`, homeModel({ status, wait }), sheetModel({ status })]);
    }
    out.push([`${name} fresh`, homeModel({ status, freshSetup: true }), sheetModel({ status })]);
    for (const s of SETUPS) {
      const setup = { snap: s, stuckAt: stuckAfter(null, s) };
      out.push([`${name} setup ${JSON.stringify(s)}`, homeModel({ status, setup }), sheetModel({ status, setupActive: true })]);
    }
  }
  return out;
}

test("no home or settings model offers a client chooser or names another client", () => {
  const states = reachableStates();
  assert.ok(states.length > 900, `${states.length} states`);
  for (const [label, home, sheet] of states) {
    assert.notEqual(home.hero.kind, "setup", `${label}: no Choose Your Setup key`);
    // No list of clients, no menu of them, nothing to add, no instance pick: the home carries exactly these.
    assert.deepEqual(Object.keys(home).sort(), ["hero", "island", "keys", "launching", "said", "sel", "setup", "solo", "under", "updReady"], label);
    assert.ok(home.sel == null || home.sel === "prism", `${label}: sel ${home.sel}`);
    for (const id of [home.under?.id, home.hero.open?.id]) assert.ok(id == null || id === "prism", `${label}: ${id}`);
    // Settings: the overlay, updates, the version and Prism's row; no second client row, no per-client switch.
    assert.deepEqual(Object.keys(sheet).sort(), ["autoUpdate", "dev", "locked", "overlay", "prism", "reason", "version"], label);
    for (const m of [home, sheet]) {
      const json = JSON.stringify(m);
      assert.doesNotMatch(json, LOADER_WORD, label);
      assert.doesNotMatch(json, CHOOSER_WORDS, label);
      onlyPrismNamed(json, label);
      for (const w of capitalised(json)) assert.ok(UI_WORDS.has(w), `${label}: "${w}"`);
    }
  }
});

test("a target of any other kind changes nothing: the window follows Prism alone", () => {
  const strip = (status) => ({ ...status, targets: status.targets.filter((t) => t.kind === "forge") });
  for (const name of ["readyBesideOther", "otherReadyPrismNot", "otherBlockedPrismReady"]) {
    const status = STATUSES[name];
    for (const launch of LAUNCHES) {
      assert.deepEqual(homeModel({ status, launch }), homeModel({ status: strip(status), launch }), `${name} ${JSON.stringify(launch)}`);
      assert.deepEqual(sheetModel({ status, launch }), sheetModel({ status: strip(status), launch }), name);
    }
  }
  assert.equal(homeModel({ status: STATUSES.otherReadyPrismNot }).hero.act, "setup-prism", "Prism not set up: its setup, whatever else is ready");
});

test("the setup checks read out name only Prism and its instance", () => {
  assert.equal(CHECKS.length, 6);
  for (const name of CHECKS) {
    assert.deepEqual(capitalised(name).filter((w) => !["Checking", "Looking", "Adding", "Cobblify", "Prism"].includes(w)), [], name);
  }
});

test("the connection screens' copy names only Prism", () => {
  const copy = [
    ...Object.values(CONNECTION_COPY).flatMap((c) => [c.title, c.subtitle]),
    ...["launcher_opened", "launch_unconfirmed", "game_launch_requested", undefined].map((a) => manualRouteSubtitleFor(a)),
  ];
  const words = new Set([
    "Already", "Cancelled", "Changed", "Close", "Cobblify", "Connected", "Ended", "Game", "Hypixel", "Join", "Launch",
    "Minecraft", "Prism", "Quit", "Ready", "Returning", "Running", "Session",
  ]);
  for (const text of copy) {
    assert.doesNotMatch(text, LOADER_WORD, text);
    for (const w of capitalised(text)) assert.ok(words.has(w), `${text}: "${w}"`);
  }
});

test("What's New and the release history never name the mod loader", () => {
  const notes = JSON.parse(readFileSync(new URL("./release-notes.json", import.meta.url), "utf8"));
  for (const n of notes) {
    const text = n.sections.flatMap(([h, items]) => [h, ...items]).join("\n");
    // Lower-case "forge" is Bed Wars' resource generator ("over your forge"); the mod loader is always capitalised.
    assert.doesNotMatch(text, /Forge/, n.version);
    onlyPrismNamed(text, n.version);
  }
});

// ── the drawn window: the real home component, every state above, Settings open ────────────

register(new URL("./test-support/css-stub-loader.mjs", import.meta.url));

const dom = new JSDOM(`<!doctype html><html><body><div id="app"></div></body></html>`, {
  url: "http://localhost/",
  pretendToBeVisual: true,
  virtualConsole: new VirtualConsole(),
});
const { window } = dom;
const realSetTimeout = globalThis.setTimeout;
for (const [key, value] of Object.entries({
  window,
  document: window.document,
  location: window.location,
  HTMLElement: window.HTMLElement,
  requestAnimationFrame: (cb) => {
    const t = realSetTimeout(() => cb(Date.now()), 16);
    t.unref?.();
    return t;
  },
})) {
  Object.defineProperty(globalThis, key, { value, configurable: true, writable: true });
}
const { createApp } = await import("./ui/app.js");

test("every reachable state draws no chooser and no other client, with Settings open", () => {
  const app = window.document.getElementById("app");
  const ui = createApp(app, new Proxy({}, { get: () => () => {} }));
  /** What the player can read or hear: every text node, every aria-label and title. */
  const drawn = () => {
    const texts = [];
    const walk = window.document.createTreeWalker(app, window.NodeFilter.SHOW_TEXT);
    while (walk.nextNode()) texts.push(walk.currentNode.nodeValue);
    const attrs = [...app.querySelectorAll("*")].flatMap((e) => ["aria-label", "title"].map((a) => e.getAttribute(a) ?? ""));
    return `${texts.join("\n")}\n${attrs.join("\n")}`;
  };
  let opened = false;
  for (const [label, home, sheet] of reachableStates()) {
    ui.update({ home, sheet, version: "0.19.0", dev: false });
    if (!opened) {
      app.querySelector('[data-act="settings"]').click();
      opened = true;
    }
    assert.ok(app.querySelector("#sheet").classList.contains("open"), `${label}: Settings stays open`);
    const text = drawn();
    assert.doesNotMatch(text, LOADER_WORD, label);
    assert.doesNotMatch(text, /Choose|Add\b/, label);
    onlyPrismNamed(text, label);
    for (const w of capitalised(text)) assert.ok(UI_WORDS.has(w), `${label}: "${w}" is not a word this window draws`);
    for (const e of app.querySelectorAll("[data-id]")) assert.equal(e.dataset.id, "prism", `${label}: data-id`);
    for (const sel of [".caret", ".menu", "#client-menu", '[aria-haspopup="menu"]', ".mrow", ".choices"]) {
      assert.equal(app.querySelector(sel), null, `${label}: ${sel}`);
    }
  }
});

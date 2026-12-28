import test from "node:test";
import assert from "node:assert/strict";

import { bootWindow } from "./test-support/window-harness.js";

/**
 * Setting Prism up from Settings, in the real window: Prism is installed and not set up, so Settings' Prism row says
 * Set up; it closes the sheet and runs Prism's setup at once (Cobblify makes its own instance: no pick), through a
 * made instance's long checks, to Launch. Then Repair runs Prism's setup again, the row locked meanwhile; and a
 * Prism that needs a new setup offers Set up on home. One boot per file; the tests run in order.
 */

const prismTarget = (o) => ({ kind: "prism", state: "absent", message: "Set up Prism.", installed: true, set_up: false, ...o });
const PREFS = { useExternalOverlay: true, health: "valid" };
const NOT_SET_UP = { state: "blocked", message: "", mod_version: "0.17.0", targets: [prismTarget()] };
const READY = { state: "ready", message: "", mod_version: "0.17.0", targets: [prismTarget({ state: "ready", message: "Prism 1.8.9", set_up: true })] };
const NEW_SETUP = { state: "blocked", message: "", mod_version: "0.17.0", targets: [prismTarget({ issue: "prism_new_setup", message: "Prism needs a new setup.", set_up: true })] };

let status = NOT_SET_UP;
let gen = 0;
const replies = {
  refresh_setup: () => status,
  status: () => status,
  setup_state: () => null,
  open_info: () => ({ version: "0.18.0-next.2", updated: false, fresh: false }),
  game_theme: () => ({}),
  launch_preferences: () => PREFS,
  update_preferences: () => ({ autoUpdateEnabled: true, autoUpdatePrompted: true, updateChannel: "stable", health: "valid" }),
  update_status: () => ({ state: "current", currentVersion: "0.18.0-next.2" }),
  check_for_update: () => ({ state: "current", currentVersion: "0.18.0-next.2" }),
  get_launcher: ({ kind }) => ({ installed: false, download_url: kind }),
  open_launcher: () => null,
  begin_setup: ({ kind }) => ({ gen: ++gen, kind, check: 0, phase: "running" }),
};

const app = await bootWindow({ replies });
const { el, waitFor, calls, emit } = app;
const home = el("app");
const sheet = el("sheet");
const $ = (s) => home.querySelector(s);
const hero = () => $("#go .hero");
/** The bar on the key: its label and percent, as read out. */
const bar = () => $("#go .hero.prog")?.getAttribute("aria-label") ?? "";
/** The words over the key. */
const why = () => $("#why .ntag")?.textContent.trim() ?? "";
const said = () => $("#said").textContent ?? "";
const callsOf = (cmd) => calls.filter((c) => c.command === cmd);
const progress = (s) => emit("setup://progress", { gen, kind: "prism", ...s });
const openSheet = async () => {
  $('[data-act="settings"]').click();
  await waitFor(() => sheet.classList.contains("open"), { label: "the sheet" });
};
const playKey = () => $('#go [data-act="play"]');

await waitFor(() => hero()?.dataset.act === "setup-prism", { label: "Set up Prism" });

test("Settings' Set up runs Prism's setup with no instance pick; the sheet closes first", async () => {
  assert.equal(said(), "Set up Cobblify in Prism Launcher.");
  await openSheet();
  const row = sheet.querySelector('[data-row="prism"] .key');
  assert.equal(row.textContent.trim(), "Set up");
  row.click();
  await waitFor(() => callsOf("begin_setup").length === 1, { label: "Prism's setup" });
  assert.deepEqual(callsOf("begin_setup")[0].args, { kind: "prism" });
  assert.equal(callsOf("get_launcher").length, 0, "Prism is installed: no download page");
  assert.equal(sheet.classList.contains("open"), false, "the sheet closes first");
  await waitFor(() => bar() === "Setting up Prism, 4 percent", { label: "Prism's bar" });
  assert.equal($('#main [role="radiogroup"]'), null, "no pick");
});

test("Prism's setup through a made instance's long checks, to Launch", async () => {
  progress({ check: 3, phase: "running", label: "making_instance" });
  await waitFor(() => bar().startsWith("Making a 1.8.9 instance, "), { label: "the long check" });
  assert.equal(said(), "Making a 1.8.9 instance.");
  progress({ check: 4, phase: "running", label: "java" });
  await waitFor(() => bar().startsWith("Downloading Java 25, "), { label: "Java" });
  progress({ check: 4, phase: "running", label: "mods" });
  await waitFor(() => bar().startsWith("Downloading mods, "), { label: "the mods" });
  status = READY;
  progress({ check: 6, phase: "done" });
  await waitFor(() => playKey()?.getAttribute("aria-label") === "Launch Cobblify in Prism Launcher", { label: "Launch in Prism" });
  assert.equal(said(), "In game, Right Shift opens Cobblify's settings.");
});

test("settings: Repair re-runs Prism's setup through the flow; the row locks meanwhile", async () => {
  await openSheet();
  assert.equal(sheet.querySelector('[data-row="prism"] .key:last-child').textContent.trim(), "Repair");
  sheet.querySelector('[data-row="prism"] .key:last-child').click();
  await waitFor(() => callsOf("begin_setup").length === 2, { label: "Prism's setup again" });
  assert.deepEqual(callsOf("begin_setup")[1].args, { kind: "prism" });
  assert.equal(sheet.classList.contains("open"), false, "the sheet closes first");
  await waitFor(() => bar() === "Setting up Prism, 4 percent", { label: "Prism's bar" });

  await openSheet();
  assert.equal(sheet.querySelector('[data-row="prism"] .key:last-child').disabled, true);
  sheet.querySelector('[data-act="close"]').click();

  // the run's last event can overtake begin_setup's own reply
  progress({ check: 6, phase: "done" });
  await waitFor(() => playKey()?.getAttribute("aria-label") === "Launch Cobblify in Prism Launcher", { label: "home again" });
});

test("Prism needing a new setup: Set up on home runs its setup, and nothing says setup failed", async () => {
  status = NEW_SETUP;
  app.window.dispatchEvent(new app.window.Event("blur"));
  app.window.dispatchEvent(new app.window.Event("focus"));
  await waitFor(() => hero()?.dataset.act === "repair-setup", { label: "the new-setup home", timeout: 3000 });
  assert.equal(hero().textContent.trim(), "Set up Prism");
  assert.equal(said(), "Prism needs a new setup.");
  assert.doesNotMatch(home.textContent, /didn't finish/);
  hero().click();
  await waitFor(() => callsOf("begin_setup").length === 3, { label: "Prism's new setup" });
  assert.deepEqual(callsOf("begin_setup")[2].args, { kind: "prism" });
});

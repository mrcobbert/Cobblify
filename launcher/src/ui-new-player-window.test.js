import test from "node:test";
import assert from "node:assert/strict";

import { bootWindow } from "./test-support/window-harness.js";

/**
 * A brand-new player in the real window: no Prism, nothing set up, a fresh install. Set up Prism, Prism's download
 * page and the install wait, then Prism's setup driven by scripted `setup://progress` events through the sign-in
 * stop, a long check, a game left open, a failure and Try again, to Launch. One boot per file; the tests run in
 * order.
 */

const forge = (o) => ({ kind: "forge", state: "absent", issue: "missing_launcher", message: "", action: "none", candidates: [], has_setup_folder: false, installed: false, set_up: false, ...o });
const NOTHING = { state: "blocked", message: "", mod_version: "0.17.0", targets: [forge()] };
const PRISM_INSTALLED = { ...NOTHING, targets: [forge({ issue: undefined, message: "Set up Prism.", installed: true })] };
const PRISM_SET_UP = { state: "ready", message: "", mod_version: "0.17.0", targets: [forge({ state: "ready", issue: undefined, installed: true, set_up: true })] };

let status = NOTHING;
let gen = 0;
const replies = {
  refresh_setup: () => status,
  status: () => status,
  setup_state: () => null,
  open_info: () => ({ version: "0.18.0-next.2", updated: false, fresh: true }),
  game_theme: () => ({}),
  launch_preferences: () => ({ useExternalOverlay: true, health: "missing" }),
  update_preferences: () => ({ autoUpdateEnabled: true, autoUpdatePrompted: false, updateChannel: "stable", health: "missing" }),
  update_status: () => ({ state: "current", currentVersion: "0.18.0-next.2" }),
  check_for_update: () => ({ state: "current", currentVersion: "0.18.0-next.2" }),
  get_launcher: ({ kind }) => ({ installed: false, download_url: kind }),
  open_launcher: () => null,
  begin_setup: ({ kind }) => ({ gen: ++gen, kind, check: 0, phase: "running" }),
  resume_setup: ({ kind }) => ({ gen: ++gen, kind, check: 5, phase: "running" }),
};

const app = await bootWindow({ replies });
const { el, waitFor, tick, calls, document, emit, windowShows } = app;
const home = el("app");
const $ = (s) => home.querySelector(s);
const hero = () => $("#main .heros .hero");
const under = () => $("#main .heros .under");
const said = () => $("#main .sr")?.textContent ?? "";
const callsOf = (cmd) => calls.filter((c) => c.command === cmd);
const progress = (s) => emit("setup://progress", { gen, kind: "forge", ...s });

await waitFor(() => hero()?.dataset.act === "setup-prism", { label: "Set up Prism" });

test("Set up Prism stands alone, with no island, no arrow, no menu and no What's New, and the window is shown", async () => {
  assert.ok($(".body.home.solo"), "the solo layout");
  assert.equal(hero().textContent.trim(), "Set up Prism");
  assert.equal(hero().hasAttribute("aria-haspopup"), false, "the key sets Prism up: no menu to choose from");
  assert.equal($(".caret"), null, "no arrow");
  assert.equal($("#isl").style.display, "none", "no island before Prism is set up");
  assert.equal(under(), null);
  assert.equal(said(), "Cobblify runs in Prism Launcher, which downloads first.");
  await waitFor(() => windowShows.count === 1, { label: "the hidden window shown" });
  await tick(50);
  assert.equal($(".modal"), null, "a fresh install opens without What's New");
});

test("the new-player theme: Pale Blue and the Minecraft font", () => {
  assert.equal(document.documentElement.style.getPropertyValue("--acc").toLowerCase(), "#c0dcff");
  assert.equal(document.documentElement.dataset.font, "minecraft");
});

test("Set up Prism without Prism opens its download page and waits: Install Prism + Download", async () => {
  hero().click();
  await waitFor(() => callsOf("get_launcher").length === 1, { label: "Prism's download page" });
  assert.deepEqual(callsOf("get_launcher")[0].args, { kind: "forge" });
  await waitFor(() => under()?.classList.contains("wait"), { label: "the install row" });
  assert.equal(hero().dataset.act, "setup-prism", "the same key stays");
  assert.equal(under().querySelector(".t").textContent, "Install Prism");
  assert.equal(said(), "Waiting for Prism Launcher to be installed. Setup starts by itself once it is.");
  under().querySelector('[data-act="download"]').click();
  await waitFor(() => callsOf("get_launcher").length === 2, { label: "the page again" });
  assert.deepEqual(callsOf("get_launcher")[1].args, { kind: "forge" });
  assert.equal(callsOf("begin_setup").length, 0);
});

test("once Prism is installed its setup starts by itself, and the column leaves the middle", async () => {
  status = PRISM_INSTALLED;
  await waitFor(() => callsOf("begin_setup").length === 1, { label: "setup to start", timeout: 4000 });
  assert.deepEqual(callsOf("begin_setup")[0].args, { kind: "forge" });
  await waitFor(() => $("#main .hero.slim") != null, { label: "the slim bar" });
  assert.equal($(".body.home.solo"), null);
  assert.equal($("#main .hero.slim").getAttribute("aria-label"), "Setting up Prism");
  assert.equal($("#main .hero.slim").dataset.pct, "4");
  assert.equal(under().textContent.trim(), "Setting up Prism");
  assert.equal(said(), "Checking Cobblify's own files.");
  assert.equal($(".caret"), null, "no menu during setup");
});

test("each check moves the bar; the check's name is read out", async () => {
  progress({ check: 1, phase: "running" });
  await waitFor(() => $("#main .hero.slim")?.dataset.pct === "17", { label: "check 2" });
  assert.equal(said(), "Looking for Prism.");
});

test("the sign-in stop: Sign in to Prism + Open at 33%; Open opens Prism", async () => {
  progress({ check: 2, phase: "stop", stop: "signin" });
  await waitFor(() => $("#main .hero.slim")?.getAttribute("aria-label") === "Sign in to Prism", { label: "the sign-in stop" });
  assert.equal($("#main .hero.slim").dataset.pct, "33");
  assert.equal(under().querySelector(".t").textContent, "Sign in to Prism");
  assert.equal(said(), "Sign in to Prism. Prism has no Microsoft account on this computer yet.");
  const open = under().querySelector('[data-act="open-client"]');
  assert.equal(open.textContent.trim(), "Open");
  assert.ok(!open.classList.contains("acc"), "a grey key");
  open.click();
  await waitFor(() => callsOf("open_launcher").length === 1, { label: "Prism opened" });
  assert.deepEqual(callsOf("open_launcher")[0].args, { kind: "forge" });
});

test("settings' Prism row is locked during setup", async () => {
  $('[data-act="settings"]').click();
  const sheet = el("sheet");
  await waitFor(() => sheet.classList.contains("open"), { label: "the sheet" });
  assert.equal(sheet.querySelector('[data-row="prism"] .key').textContent.trim(), "Set up", "Repair only once Prism is set up");
  assert.equal(sheet.querySelector('[data-row="prism"] .key').disabled, true);
  sheet.querySelector('[data-act="close"]').click();
});

test("signed in: a long check names itself at 50%", async () => {
  progress({ check: 3, phase: "running", label: "making_instance" });
  await waitFor(() => $("#main .hero.slim")?.getAttribute("aria-label") === "Making a 1.8.9 instance", { label: "the long check" });
  assert.equal($("#main .hero.slim").dataset.pct, "50");
  assert.equal(said(), "Making a 1.8.9 instance.");
  assert.equal(under().querySelector(".key"), null);
});

test("a game left open: Close Minecraft, a wait with nothing to press", async () => {
  progress({ check: 4, phase: "stop", stop: "game_open" });
  await waitFor(() => /Close Minecraft/.test(hero()?.textContent ?? ""), { label: "Close Minecraft" });
  assert.ok(hero().classList.contains("wait"));
  assert.equal(hero().getAttribute("aria-disabled"), "true");
  assert.equal(under(), null);
  assert.equal(said(), "Game open. Minecraft is running. Setup finishes once it closes.");
  progress({ check: 4, phase: "running" });
  await waitFor(() => $("#main .hero.slim")?.dataset.pct === "67", { label: "setup again" });
  assert.equal(said(), "Looking for old Cobblify files.");
});

test("a failure: Try again resumes the setup at the check it failed at", async () => {
  progress({ check: 5, phase: "failed", failedAt: 6, message: "Cannot copy" });
  await waitFor(() => hero()?.textContent.trim() === "Try again", { label: "Try again" });
  assert.equal(said(), "Setup didn't finish. Play waits until setup finishes.");
  assert.equal(under(), null);
  hero().click();
  await waitFor(() => callsOf("resume_setup").length === 1, { label: "the resume" });
  assert.deepEqual(callsOf("resume_setup")[0].args, { kind: "forge" });
  await waitFor(() => $("#main .hero.slim")?.dataset.pct === "83", { label: "the resumed check" });
  assert.equal(said(), "Adding Cobblify to the instance.");
  // an event of the failed run arriving late changes nothing
  emit("setup://progress", { gen: gen - 1, kind: "forge", check: 5, phase: "failed", failedAt: 6 });
  await tick(20);
  assert.ok($("#main .hero.slim"));
});

test("done: the bar holds full, then Launch arrives with the bed", async () => {
  status = PRISM_SET_UP;
  const refreshes = callsOf("refresh_setup").length;
  progress({ check: 6, phase: "done" });
  await waitFor(() => $('#main [data-act="play"]') != null, { label: "Launch" });
  assert.ok(callsOf("refresh_setup").length > refreshes, "the status is read again");
  assert.equal($('#main [data-act="play"]').getAttribute("aria-label"), "Launch Cobblify in Prism Launcher");
  assert.equal($(".caret"), null, "Launch alone: no client menu");
  assert.equal(said(), "In game, Right Shift opens Cobblify's settings.");
});

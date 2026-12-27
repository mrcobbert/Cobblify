import test from "node:test";
import assert from "node:assert/strict";

import { bootWindow } from "./test-support/window-harness.js";

/**
 * Who plays, how much memory the game gets, and what home says when a launch is refused or the game crashed, in the
 * real window. One boot per file; the tests run in order.
 */

const PREFS = { useExternalOverlay: true, health: "valid" };
const READY = { state: "ready", mod_version: "0.21.0", targets: [{ kind: "prism", state: "ready", message: "", installed: true, set_up: true }] };
const A = { id: "a", name: "WoolBridger" }, B = { id: "b", name: "\u{1F6CF} 床の守り手 <b>" }, C = { id: "c", name: "leafy" };

let people = { state: "ready", accounts: [A, B], me: "a" };
let game = { memory: { gb: 4, min: 2, max: 8, mark: 4, total: 16 }, fullScreen: false };
let launchReply = () => ({ status: "launched", outcome: { useExternalOverlay: true, action: "game_launch_requested" }, generation: 1 });
const replies = {
  refresh_setup: () => READY,
  open_info: () => ({ version: "0.21.0", updated: false, fresh: false }),
  game_theme: () => ({}),
  launch_preferences: () => PREFS,
  update_preferences: () => ({ autoUpdateEnabled: true, autoUpdatePrompted: true, updateChannel: "stable", health: "valid" }),
  update_status: () => ({ state: "current", currentVersion: "0.21.0" }),
  check_for_update: () => ({ state: "current", currentVersion: "0.21.0" }),
  accounts: () => people,
  pick_account: ({ id }) => (people = { ...people, state: "ready", me: id }),
  game_settings: () => game,
  set_memory: ({ gb }) => (game = { ...game, memory: { ...game.memory, gb } }),
  set_full_screen: ({ on }) => (game = { ...game, fullScreen: on }),
  open_launcher: () => null,
  copy_report: () => null,
  launch_prism: () => launchReply(),
  launch_progress: () => ({ stage: "prism_fired" }),
  lobby_state: () => ({ kind: "unavailable" }),
  abort_launch_session: () => ({ status: "ok", preferences: PREFS }),
  reset_session_end: () => ({ status: "ok", preferences: PREFS }),
};

const { window, document, el, waitFor, tick, calls } = await bootWindow({ replies });
const $ = (s) => el("app").querySelector(s);
const all = (s) => [...el("app").querySelectorAll(s)];
const of = (command) => calls.filter((c) => c.command === command);
const hero = () => $("#go .hero");
const why = () => $("#why .ntag")?.textContent.trim() ?? "";
const press = (key, on = document.activeElement ?? document.body) => on.dispatchEvent(new window.KeyboardEvent("keydown", { key, bubbles: true, cancelable: true }));
const refocus = () => {
  window.dispatchEvent(new window.Event("blur"));
  window.dispatchEvent(new window.Event("focus"));
};

await waitFor(() => $(".who") != null, { label: "the face key" });

test("home comes with your face on it, and Tab reaches it after Launch", () => {
  assert.equal($(".who").getAttribute("aria-label"), "Playing as WoolBridger, change");
  assert.ok($(".who .noface"), "no skin: the grey tile");
  assert.deepEqual(all("#home button:not([hidden])").map((b) => b.dataset.act), ["play", "choose", "settings"]);
});

test("the list: every account by name in Prism's order, then Add account; arrows walk it, Escape closes it", async () => {
  $(".who").focus();
  $(".who").click();
  const rows = all(".alist button");
  assert.deepEqual(rows.map((r) => r.textContent.trim()), [A.name, B.name, "Add account"], "names are text, whatever is in them");
  assert.equal($(".alist b"), null);
  assert.equal(rows[0].getAttribute("aria-current"), "true");
  assert.equal(document.activeElement, rows[0]);
  press("ArrowDown");
  assert.equal(document.activeElement, rows[1]);
  press("ArrowDown");
  press("ArrowDown");
  assert.equal(document.activeElement, rows[0], "round and round");
  press("Escape");
  assert.equal($(".alist"), null);
  assert.equal(document.activeElement, $(".who"));
});

test("a pick is shown at once and stored; the launch says who it is for", async () => {
  $(".who").click();
  $('.arow[data-id="b"]').click();
  assert.equal($(".who").getAttribute("aria-label"), `Playing as ${B.name}, change`);
  assert.equal($(".alist"), null);
  hero().click();
  await waitFor(() => of("launch_prism").length === 1, { label: "the launch" });
  assert.deepEqual(of("pick_account").at(-1).args, { id: "b" });
  assert.equal(of("launch_prism")[0].args.expectedAccount, "b");
  assert.equal($(".who"), null, "no face key while it starts");
  replies.launch_progress = () => ({ stage: "prism_mixing", outcome: "crashed" });
  await waitFor(() => why() === "Minecraft crashed", { label: "the crash", timeout: 5000 });
  assert.ok($(".who"), "and it is back");
});

test("Copy report says Copied, or that it was not", async () => {
  $('#why [data-act="copy"]').click();
  await waitFor(() => $("#why .key").textContent.trim() === "Copied", { label: "Copied" });
  assert.equal(of("copy_report").length, 1);
  replies.copy_report = () => Promise.reject("clipboard");
  $('#why [data-act="copy"]').click();
  await waitFor(() => $("#why .key").textContent.trim() === "Not copied", { label: "Not copied" });
});

test("Add account opens Prism, and the new account appears by itself", async () => {
  $(".who").click();
  $('[data-act="add"]').click();
  assert.equal(of("open_launcher").length, 1);
  assert.ok($(".alist"), "the list stays open");
  people = { ...people, accounts: [A, B, C] };
  await waitFor(() => all(".arow").length === 4, { label: "the new account", timeout: 3000 });
  press("Escape");
});

test("the picked account is gone from Prism: Pick account opens the list, and nothing starts", async () => {
  people = { state: "gone", accounts: [A, C], me: null };
  refocus();
  await waitFor(() => hero().textContent.trim() === "Pick account", { label: "Pick account" });
  assert.equal($(".who").getAttribute("aria-label"), "Choose account");
  const before = of("launch_prism").length;
  hero().click();
  assert.equal(all(".alist .arow").length, 3);
  assert.equal(of("launch_prism").length, before);
  $('.arow[data-id="c"]').click();
  await waitFor(() => /Launch|Try again/.test(hero().textContent), { label: "Launch again" });
});

test("a refused launch says why; picking another account clears it", async () => {
  launchReply = () => ({ status: "rejected", code: "accounts_unreadable" });
  hero().click();
  await waitFor(() => why() === "Accounts can't be read", { label: "the refusal", timeout: 3000 });
  assert.equal(hero().textContent.trim(), "Try again");
  launchReply = () => ({ status: "rejected", code: "settings_not_written" });
  hero().click();
  await waitFor(() => why() === "Memory couldn't be set", { label: "the other refusal", timeout: 3000 });
  $(".who").click();
  $('.arow[data-id="a"]').click();
  await waitFor(() => hero().dataset.act === "play" && why() === "", { label: "Launch" });
  assert.match(hero().textContent, /Launch/);
});

test("memory: the arrow keys and the mark, each stored once; a refused one goes back", async () => {
  $("#gear").click();
  const knob = () => $(".sknob"), words = () => $("[data-gb].t").textContent.trim();
  assert.equal(words(), "4 GB of 16 GB");
  knob().focus();
  press("ArrowRight");
  press("ArrowRight");
  assert.equal(words(), "6 GB of 16 GB");
  assert.equal(knob().getAttribute("aria-valuetext"), "6 GB");
  await waitFor(() => of("set_memory").length === 2, { label: "both stored" });
  assert.equal(document.activeElement, knob(), "the knob keeps the keyboard");
  press("End");
  await waitFor(() => game.memory.gb === 8, { label: "the most" });
  press("ArrowRight");
  await tick(20);
  assert.equal(of("set_memory").length, 3, "nothing above the range is asked for");
  $(".smark").click();
  await waitFor(() => game.memory.gb === 4, { label: "the recommended amount" });
  replies.set_memory = () => Promise.reject("busy");
  knob().focus();
  press("ArrowLeft");
  assert.equal(words(), "3 GB of 16 GB");
  await waitFor(() => words() === "4 GB of 16 GB", { label: "what is stored" });
});

test("full screen is a switch; it and memory are locked while a launch runs", async () => {
  const full = () => $('.tog[data-key="full"]');
  full().click();
  await waitFor(() => game.fullScreen === true, { label: "full screen" });
  launchReply = () => ({ status: "launched", outcome: { useExternalOverlay: true, action: "game_launch_requested" }, generation: 7 });
  replies.launch_progress = () => ({ stage: "prism_fired" });
  hero().click();
  await waitFor(() => full().disabled, { label: "the lock" });
  assert.ok($(".slider").hasAttribute("inert"));
});

test("nobody is said to be online: the server cannot tell yet", () => {
  assert.doesNotMatch(el("app").outerHTML, /online|friend/i);
});

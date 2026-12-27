import test from "node:test";
import assert from "node:assert/strict";

import { createLaunchChoices } from "./launch-choices.js";

const LIST = { state: "ready", me: "a", accounts: [{ id: "a", name: "One" }, { id: "b", name: "Two" }] };
const GAME = { memory: { gb: 4, min: 2, max: 8, mark: 4, total: 16 }, fullScreen: false };

/** Commands answered by hand: `calls[i].ok(value)` / `.no(error)`. */
function rig(opts = {}) {
  const calls = [];
  const invoke = (cmd, args) => new Promise((ok, no) => calls.push({ cmd, args, ok, no }));
  let changes = 0;
  const choices = createLaunchChoices(invoke, { onChange: () => (changes += 1), ...opts });
  return { calls, choices, changes: () => changes };
}
/** Saves wait for each other, so a command goes out a moment after the choice. */
const soon = () => new Promise((r) => setImmediate(r));
async function ready() {
  const r = rig();
  const reads = [r.choices.refreshAccounts(), r.choices.refreshGame()];
  r.calls[0].ok(LIST);
  r.calls[1].ok(GAME);
  await Promise.all(reads);
  r.calls.length = 0;
  return r;
}

test("nobody is named until the accounts are read", async () => {
  const { choices } = rig();
  assert.equal(choices.me(), null);
  assert.equal(await choices.pick("a"), false);
  assert.equal(await choices.setMemory(4), false);
  assert.equal((await ready()).choices.me(), "a");
});

test("a pick shows at once and stays when it is stored", async () => {
  const { choices, calls } = await ready();
  const done = choices.pick("b");
  await soon();
  assert.equal(choices.me(), "b");
  assert.deepEqual([calls[0].cmd, calls[0].args], ["pick_account", { id: "b" }]);
  calls[0].ok({ ...LIST, me: "b" });
  assert.equal(await done, true);
  assert.equal(choices.me(), "b");
  assert.equal(await choices.pick("b"), true);
  assert.equal(calls.length, 1, "already picked: nothing to store");
  assert.equal(await choices.pick("nobody"), false);
});

test("a pick that is not stored goes back, and a gone account reads the list again", async () => {
  const { choices, calls } = await ready();
  const done = choices.pick("b");
  await soon();
  calls[0].no("account_gone");
  assert.equal(await done, false);
  assert.equal(choices.me(), "a");
  assert.equal(choices.getState().error, "account_gone");
  assert.equal(calls[1].cmd, "accounts");
});

test("an answer from before a pick never undoes it", async () => {
  const { choices, calls } = await ready();
  const read = choices.refreshAccounts();
  const done = choices.pick("b");
  await soon();
  calls[0].ok(LIST);
  await read;
  assert.equal(choices.me(), "b");
  calls[1].ok({ ...LIST, me: "b" });
  await done;
  assert.equal(choices.me(), "b");
});

test("memory and full screen show at once, and go back when refused", async () => {
  const { choices, calls } = await ready();
  const six = choices.setMemory(6);
  await soon();
  assert.equal(choices.getState().game.memory.gb, 6);
  assert.deepEqual([calls[0].cmd, calls[0].args], ["set_memory", { gb: 6 }]);
  calls[0].ok({ ...GAME, memory: { ...GAME.memory, gb: 6 } });
  assert.equal(await six, true);
  const full = choices.setFullScreen(true);
  await soon();
  assert.equal(choices.getState().game.fullScreen, true);
  assert.deepEqual([calls[1].cmd, calls[1].args], ["set_full_screen", { on: true }]);
  calls[1].no("game_running");
  assert.equal(await full, false);
  assert.equal(choices.getState().game.fullScreen, false);
  assert.equal(choices.getState().game.memory.gb, 6);
});

test("the same list again draws nothing", async () => {
  const { choices, calls, changes } = await ready();
  const before = changes();
  const read = choices.refreshAccounts();
  calls[0].ok(structuredClone(LIST));
  await read;
  assert.equal(changes(), before);
});

test("after Add account the list is read every 2 s for 5 minutes, then never", () => {
  let time = 0;
  let next = null;
  const { choices, calls } = rig({
    now: () => time,
    setTimer: (run, ms) => ((next = { run, at: time + ms }), next),
    clearTimer: (t) => { if (next === t) next = null; },
  });
  assert.equal(next, null, "nothing polls before");
  choices.watchForNew();
  while (next) {
    const t = next;
    next = null;
    time = t.at;
    t.run();
  }
  assert.equal(calls.length, 149);
  assert.equal(time, 5 * 60 * 1000);
  choices.watchForNew();
  choices.stopWatching();
  assert.equal(next, null);
});

test("choices are stored one after the other, and a launch waits for them and for the first read", async () => {
  const { choices, calls } = rig();
  let free = false;
  const settled = choices.settled().then(() => (free = true));
  await soon();
  assert.deepEqual(calls.map((c) => c.cmd), ["accounts"], "a launch before anyone read the accounts reads them");
  assert.equal(free, false);
  calls[0].ok(LIST);
  await settled;

  const r = await ready();
  free = false;
  const six = r.choices.setMemory(6), pick = r.choices.pick("b"), again = r.choices.settled().then(() => (free = true));
  await soon();
  assert.deepEqual(r.calls.map((c) => c.cmd), ["set_memory"], "one at a time");
  r.calls[0].no("busy");
  assert.equal(await six, false);
  await soon();
  assert.equal(free, false);
  r.calls.find((c) => c.cmd === "pick_account").ok({ ...LIST, me: "b" });
  await Promise.all([pick, again]);
  assert.equal(r.choices.me(), "b", "the refused memory did not hold up the pick");
});

test("a refused choice goes back to what is stored", async () => {
  const { choices, calls } = await ready();
  const six = choices.setMemory(6), seven = choices.setMemory(7);
  await soon();
  calls[0].no("busy");
  await six;
  await soon();
  calls[1].no("busy");
  await seven;
  assert.equal(calls[2].cmd, "game_settings");
  calls[2].ok(GAME);
  await soon();
  assert.equal(choices.getState().game.memory.gb, 4);
});

test("a read that starts while a choice is being stored never hides what was stored", async () => {
  const { choices, calls } = await ready();
  const six = choices.setMemory(6);
  const read = choices.refreshGame();
  await soon();
  // The read was quicker than the save and still found the old amount.
  calls.find((c) => c.cmd === "game_settings")?.ok(GAME);
  calls.find((c) => c.cmd === "set_memory").ok({ ...GAME, memory: { ...GAME.memory, gb: 6 } });
  await Promise.all([six, read]);
  assert.equal(choices.getState().game.memory.gb, 6);

  const pick = choices.pick("b");
  const list = choices.refreshAccounts();
  await soon();
  calls.find((c) => c.cmd === "accounts")?.ok(LIST);
  calls.find((c) => c.cmd === "pick_account").ok({ ...LIST, me: "b" });
  await Promise.all([pick, list]);
  assert.equal(choices.me(), "b");
});

test("of two choices, a refused one never undoes the other, even if nothing can be read after", async () => {
  const { choices, calls } = await ready();
  const six = choices.setMemory(6), full = choices.setFullScreen(true);
  await soon();
  calls[0].no("busy");
  await six;
  await soon();
  assert.equal(choices.getState().game.fullScreen, true, "still being stored");
  calls[1].ok({ ...GAME, fullScreen: true });
  await full;
  assert.deepEqual([choices.getState().game.memory.gb, choices.getState().game.fullScreen], [4, true]);

  const seven = choices.setMemory(7), eight = choices.setMemory(8);
  await soon();
  calls[2].no("busy");
  await seven;
  await soon();
  calls[3].no("busy");
  await eight;
  calls[4].no("no answer");
  await soon();
  assert.equal(choices.getState().game.memory.gb, 4, "what is stored, not the refused 7");
});

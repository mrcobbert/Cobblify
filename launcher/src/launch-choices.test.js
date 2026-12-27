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
  assert.equal(choices.getState().game.memory.gb, 6);
  assert.deepEqual([calls[0].cmd, calls[0].args], ["set_memory", { gb: 6 }]);
  calls[0].ok({ ...GAME, memory: { ...GAME.memory, gb: 6 } });
  assert.equal(await six, true);
  const full = choices.setFullScreen(true);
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

import test from "node:test";
import assert from "node:assert/strict";

import { createLaunchController } from "./launch-controller.js";
import { CMD } from "./tauri-contract.js";
import { CONNECTION_COPY } from "./connection-view.js";

function fakeInvoke(handlers) {
  return (cmd, args) => {
    const fn = handlers[cmd];
    if (!fn) return Promise.reject(new Error(`unexpected ${cmd}`));
    return Promise.resolve(fn(args));
  };
}

const baseHandlers = {
  [CMD.launchPreferences]: () => ({
    useExternalOverlay: true,
    health: "valid",
  }),
  [CMD.launchProgress]: () => ({ stage: "prism_fired" }),
  [CMD.lobbyState]: () => ({ kind: "unavailable" }),
};

test("optimistic toggle rolls back on not_saved", async () => {
  const changes = [];
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.setUseExternalOverlay]: () => ({ status: "not_saved", diagnostic: "disk full" }),
  });
  const ctrl = createLaunchController(invoke, { onChange: () => changes.push(ctrl.getState()) });
  await ctrl.refreshPreferences();
  await ctrl.setOverlay(false);
  const st = ctrl.getState();
  assert.equal(st.optimisticOverlay, true);
  assert.equal(st.confirmedOverlay, true);
  assert.match(st.prefError, /disk full/);
});

test("reconciled reply updates confirmed value", async () => {
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.setUseExternalOverlay]: () => ({ status: "reconciled", useExternalOverlay: false }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.setOverlay(false);
  const st = ctrl.getState();
  assert.equal(st.optimisticOverlay, false);
  assert.equal(st.confirmedOverlay, false);
  assert.equal(st.prefUncertain, false);
});

test("indeterminate disables launch and keeps try-again guidance", async () => {
  let launches = 0;
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.setUseExternalOverlay]: () => ({ status: "indeterminate" }),
    [CMD.launchPrism]: () => {
      launches += 1;
      return { status: "rejected", code: "busy" };
    },
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.setOverlay(false);
  const st = ctrl.getState();
  assert.equal(st.prefUncertain, true);
  assert.match(st.prefError, /Try again/i);
  await ctrl.launch("prism", { onLaunchReply: () => assert.fail("no launch while uncertain"), onProgressStart() {} });
  assert.equal(launches, 0);
});

test("repair clears uncertain save path", async () => {
  let calls = 0;
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.setUseExternalOverlay]: () => {
      calls += 1;
      return calls === 1
        ? { status: "indeterminate" }
        : { status: "saved", useExternalOverlay: true };
    },
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.setOverlay(false);
  assert.equal(ctrl.getState().prefUncertain, true);
  await ctrl.setOverlay(true, { repair: true });
  const st = ctrl.getState();
  assert.equal(st.prefUncertain, false);
  assert.equal(st.confirmedOverlay, true);
});

test("stale async preference refresh is discarded", async () => {
  let resolveLate;
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.setUseExternalOverlay]: () => ({ status: "saved", useExternalOverlay: false }),
    [CMD.launchPreferences]: () =>
      new Promise((resolve) => {
        resolveLate = () => resolve({ useExternalOverlay: true, health: "valid" });
      }),
  });
  const ctrl = createLaunchController(invoke);
  const first = ctrl.refreshPreferences();
  await ctrl.setOverlay(false);
  resolveLate();
  await first;
  assert.equal(ctrl.getState().optimisticOverlay, false);
});

test("preexisting_game invokes hook without active outcome", async () => {
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.launchPrism]: () => ({
      status: "preexisting_game",
      preferences: { useExternalOverlay: true, health: "valid" },
    }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  let seen = null;
  await ctrl.launch("prism", {
    onLaunchReply: (reply) => {
      seen = reply;
    },
    onProgressStart: () => assert.fail("no progress for preexisting"),
  });
  assert.equal(seen?.status, "preexisting_game");
  assert.equal(ctrl.getState().activeOutcome, null);
});

test("launched records generation and active outcome", async () => {
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.launchPrism]: () => ({
      status: "launched",
      generation: 7,
      outcome: { useExternalOverlay: true, action: "game_launch_requested" },
    }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  let progressStarts = 0;
  await ctrl.launch("prism", {
    onLaunchReply: () => {},
    onProgressStart: () => {
      progressStarts += 1;
    },
  });
  const st = ctrl.getState();
  assert.equal(st.launchGen, 7);
  assert.equal(st.activeOutcome?.action, "game_launch_requested");
  assert.equal(progressStarts, 1);
  assert.equal(st.launchPhase, "loading");
});

test("launch blocked while preference invalid", async () => {
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.launchPreferences]: () => ({
      useExternalOverlay: true,
      health: "invalid",
      diagnostic: "bad json",
    }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", {
    onLaunchReply: () => assert.fail("should not launch"),
    onProgressStart: () => {},
  });
  assert.match(ctrl.getState().prefError, /Repair/i);
});

test("launch blocked while preference save is pending", async () => {
  let resolveSave;
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.setUseExternalOverlay]: () =>
      new Promise((resolve) => {
        resolveSave = () => resolve({ status: "not_saved", diagnostic: "disk full" });
      }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  const save = ctrl.setOverlay(false);
  assert.equal(ctrl.getState().prefSaving, true);
  await ctrl.launch("prism", {
    onLaunchReply: () => assert.fail("launch must not start during save"),
    onProgressStart: () => {},
  });
  assert.equal(ctrl.getState().prefSaving, true);
  resolveSave();
  await save;
  assert.equal(ctrl.getState().optimisticOverlay, true);
  assert.match(ctrl.getState().prefError, /disk full/);
});

test("active session blocks second launch invoke", async () => {
  let launchCalls = 0;
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.launchPrism]: () => {
      launchCalls += 1;
      return {
        status: "launched",
        generation: 3,
        outcome: { useExternalOverlay: true, action: "game_launch_requested" },
      };
    },
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", { onLaunchReply: () => {}, onProgressStart: () => {} });
  assert.equal(launchCalls, 1);
  const st = ctrl.getState();
  assert.equal(st.activeOutcome?.action, "game_launch_requested");
  await ctrl.launch("prism", { onLaunchReply: () => assert.fail("second launch"), onProgressStart: () => {} });
  assert.equal(launchCalls, 1);
});

test("an in-flight launch is in the loading phase, owned by its kind", async () => {
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.launchPreferences]: () => ({
      useExternalOverlay: true,
      health: "valid",
    }),
    [CMD.launchPrism]: () => ({
      status: "launched",
      generation: 3,
      outcome: { useExternalOverlay: true, action: "game_launch_requested" },
    }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", { onLaunchReply: () => {}, onProgressStart: () => {} });
  const st = ctrl.getState();
  assert.equal(st.launchPhase, "loading");
  assert.equal(st.launchKind, "prism");
});

test("the manual shell copy avoids Hypixel before live", () => {
  assert.doesNotMatch(CONNECTION_COPY.manual.subtitle, /Hypixel|joining|connected/i);
});

// ---- the launch owns the session -------------------------------------------------------------
// From the click to the reset the launch's kind owns the session: loading, then settled, and
// idle again once the session ends.

const launchedReply = (generation) => ({
  status: "launched",
  generation,
  outcome: { useExternalOverlay: true, action: "game_launch_requested" },
});
const noHooks = { onLaunchReply() {}, onProgressStart() {} };

test("a launch owns the session from the click to the reset", async () => {
  let release;
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.launchPrism]: () => new Promise((resolve) => (release = () => resolve(launchedReply(4)))),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  assert.equal(ctrl.getState().launchKind, null);

  // From the click, before the backend has even answered.
  const pending = ctrl.launch("prism", noHooks);
  let st = ctrl.getState();
  assert.equal(st.launchKind, "prism");
  assert.equal(st.launchPhase, "loading");
  assert.equal(st.launchBusy, true);

  await new Promise((r) => setImmediate(r)); // the command goes out once the account is known
  release();
  await pending;
  st = ctrl.getState();
  assert.equal(st.launchKind, "prism");
  assert.equal(st.launchPhase, "loading");
  assert.equal(st.launchBusy, false);

  // Settled in game: still the launch's, no longer loading.
  ctrl.settleLaunchPhase();
  st = ctrl.getState();
  assert.equal(st.launchKind, "prism");
  assert.equal(st.launchPhase, "done");

  // The session ends: idle, launchable again.
  ctrl.invalidateSession();
  ctrl.resetLaunchSession();
  st = ctrl.getState();
  assert.equal(st.launchKind, null);
  assert.equal(st.launchPhase, "idle");
  assert.equal(st.activeOutcome, null);
  assert.equal(st.launchBusy, false);
});

test("a launch that never dispatches gives the row back at once", async () => {
  const replies = {
    rejected: { status: "rejected", code: "launch_cooldown", message: "wait" },
    preexisting_game: { status: "preexisting_game" },
  };
  for (const [name, reply] of Object.entries(replies)) {
    const invoke = fakeInvoke({ ...baseHandlers, [CMD.launchPrism]: () => reply });
    const ctrl = createLaunchController(invoke);
    await ctrl.refreshPreferences();
    await ctrl.launch("prism", noHooks);
    assert.equal(ctrl.getState().launchKind, null, name);
    assert.equal(ctrl.getState().launchPhase, "idle", name);
  }
  // A thrown invoke is the same story.
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.launchPrism]: () => {
      throw new Error("ipc down");
    },
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", noHooks);
  assert.equal(ctrl.getState().launchKind, null);
  assert.equal(ctrl.getState().launchPhase, "idle");
});

test("settleLaunchPhase reaches done for a direct launch", async () => {
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.launchPrism]: () => ({
      status: "launched",
      generation: 9,
      outcome: {
        useExternalOverlay: true,
        action: "game_launch_requested",
      },
    }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", { onLaunchReply() {}, onProgressStart() {} });
  assert.equal(ctrl.getState().launchPhase, "loading");
  ctrl.settleLaunchPhase();
  assert.equal(ctrl.getState().launchPhase, "done");
});

test("busy launch rejection returns typed reply without active outcome", async () => {
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.launchPrism]: () => ({ status: "rejected", code: "busy", message: "busy" }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", {
    onLaunchReply: () => {},
    onProgressStart: () => {},
  });
  const st = ctrl.getState();
  assert.equal(st.activeOutcome, null);
  assert.equal(st.launchPhase, "idle");
  assert.match(st.prefError, /busy/i);
});
test("save completion survives rejected launch attempt", async () => {
  let resolveSave;
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.setUseExternalOverlay]: () =>
      new Promise((resolve) => {
        resolveSave = () => resolve({ status: "saved", useExternalOverlay: false });
      }),
    [CMD.launchPrism]: () => ({ status: "rejected", code: "busy", message: "busy" }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  const save = ctrl.setOverlay(false);
  await ctrl.launch("prism", {
    onLaunchReply: () => {},
    onProgressStart: () => {},
  });
  resolveSave();
  await save;
  assert.equal(ctrl.getState().confirmedOverlay, false);
  assert.equal(ctrl.getState().prefSaving, false);
});

// ── use_external_overlay preference, save gate, session reset ──────────────

const twoKeyHandlers = {
  ...baseHandlers,
  [CMD.launchPreferences]: () => ({
    useExternalOverlay: true,
    health: "valid",
  }),
};

test("overlay save resyncs from the reply", async () => {
  const invoke = fakeInvoke({
    ...twoKeyHandlers,
    [CMD.setUseExternalOverlay]: () => ({
      status: "saved",
      useExternalOverlay: false,
    }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.setOverlay(false);
  const st = ctrl.getState();
  assert.equal(st.optimisticOverlay, false);
  assert.equal(st.confirmedOverlay, false);
});

test("an uncertain overlay save is repaired only with the same value", async () => {
  let overlaySaves = 0;
  const invoke = fakeInvoke({
    ...twoKeyHandlers,
    [CMD.setUseExternalOverlay]: () => {
      overlaySaves += 1;
      return overlaySaves === 1
        ? { status: "indeterminate" }
        : { status: "saved", useExternalOverlay: false };
    },
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.setOverlay(false);
  assert.equal(ctrl.getState().prefUncertain, true);
  assert.equal(ctrl.getState().prefUncertainKey, "overlay");
  // A plain change to the other value is refused before any invoke.
  await ctrl.setOverlay(true);
  assert.equal(overlaySaves, 1);
  assert.equal(ctrl.getState().prefUncertain, true);
  // The repair goes through.
  await ctrl.setOverlay(false, { repair: true });
  const st = ctrl.getState();
  assert.equal(st.prefUncertain, false);
  assert.equal(st.confirmedOverlay, false);
});

test("the controller has no auto-join surface", () => {
  const ctrl = createLaunchController(fakeInvoke(baseHandlers));
  assert.deepEqual(Object.keys(ctrl).filter((k) => /^set[A-Z]/.test(k)), ["setOverlay"]);
  const st = ctrl.getState();
  for (const key of Object.keys(st)) assert.doesNotMatch(key, /auto.?join/i);
});

test("saves are rejected at the controller during launch and active session", async () => {
  let saves = 0;
  let resolveLaunch;
  const invoke = fakeInvoke({
    ...twoKeyHandlers,
    [CMD.setUseExternalOverlay]: () => {
      saves += 1;
      return { status: "saved", useExternalOverlay: false };
    },
    [CMD.launchPrism]: () =>
      new Promise((resolve) => {
        resolveLaunch = () =>
          resolve({
            status: "launched",
            generation: 3,
            outcome: {
              useExternalOverlay: true,
              action: "game_launch_requested",
            },
          });
      }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  const launching = ctrl.launch("prism", { onLaunchReply() {}, onProgressStart() {} });
  // Mid-launch: a programmatic/stale change event mutates nothing.
  await ctrl.setOverlay(false);
  assert.equal(saves, 0);
  resolveLaunch();
  await launching;
  // Active session: still rejected.
  await ctrl.setOverlay(false);
  assert.equal(saves, 0);
  assert.equal(ctrl.getState().optimisticOverlay, true);
});

test("launch_cooldown surfaces the backend message on the rejection surface", async () => {
  const withMessage = fakeInvoke({
    ...baseHandlers,
    [CMD.launchPrism]: () => ({
      status: "rejected",
      code: "launch_cooldown",
      message: "The previous launch may still be starting - try again in 24s.",
    }),
  });
  const ctrl = createLaunchController(withMessage);
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", { onLaunchReply() {}, onProgressStart() {} });
  const st = ctrl.getState();
  assert.equal(st.activeOutcome, null);
  assert.equal(st.launchPhase, "idle");
  assert.match(st.prefError, /try again in 24s/);
});

test("a message-less launch_cooldown falls back to honest copy, not the raw code", async () => {
  const bare = fakeInvoke({
    ...baseHandlers,
    [CMD.launchPrism]: () => ({ status: "rejected", code: "launch_cooldown" }),
  });
  const ctrl = createLaunchController(bare);
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", { onLaunchReply() {}, onProgressStart() {} });
  const { prefError } = ctrl.getState();
  assert.equal(
    prefError,
    "The previous launch may still be starting - try again in a moment.",
  );
  assert.doesNotMatch(prefError, /launch_cooldown/);
});

test("stale_preference resynchronizes the overlay choice", async () => {
  const invoke = fakeInvoke({
    ...twoKeyHandlers,
    [CMD.launchPrism]: () => ({
      status: "rejected",
      code: "stale_preference",
      preferences: { useExternalOverlay: false, health: "valid" },
    }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", { onLaunchReply() {}, onProgressStart() {} });
  const st = ctrl.getState();
  assert.equal(st.confirmedOverlay, false);
});

test("invalidateSession orphans stale callbacks and reset restores idle home", async () => {
  const invoke = fakeInvoke({
    ...twoKeyHandlers,
    [CMD.launchPrism]: () => ({
      status: "launched",
      generation: 5,
      outcome: {
        useExternalOverlay: true,
        action: "game_launch_requested",
      },
    }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", { onLaunchReply() {}, onProgressStart() {} });
  assert.equal(ctrl.getState().launchGen, 5);
  ctrl.invalidateSession();
  const st = ctrl.getState();
  assert.equal(st.launchGen, 0, "no backend generation can match again");
  assert.equal(st.pollGen, 0);
  ctrl.resetLaunchSession({
    useExternalOverlay: false,
    health: "valid",
  });
  const after = ctrl.getState();
  assert.equal(after.activeOutcome, null);
  assert.equal(after.launchPhase, "idle");
  assert.equal(after.confirmedOverlay, false);
});

test("a stale lobby poll callback after invalidateSession is dropped", async () => {
  let resolvePoll;
  const invoke = fakeInvoke({
    ...twoKeyHandlers,
    [CMD.launchPrism]: () => ({
      status: "launched",
      generation: 6,
      outcome: {
        useExternalOverlay: true,
        action: "game_launch_requested",
      },
    }),
    [CMD.lobbyState]: () =>
      new Promise((resolve) => {
        resolvePoll = () => resolve({ kind: "session_ended", reason: "game_session_ended" });
      }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", { onLaunchReply() {}, onProgressStart() {} });
  ctrl.bumpPollGen();
  let delivered = 0;
  const pending = ctrl.pollLobbyOnce({
    onPoll: () => {
      delivered += 1;
    },
  });
  // The reset invalidates while the poll response is in flight.
  ctrl.invalidateSession();
  resolvePoll();
  await pending;
  assert.equal(delivered, 0, "stale callback mutates nothing after invalidation");
});

test("a second launch after reset uses the fresh backend generation", async () => {
  let generation = 5;
  const invoke = fakeInvoke({
    ...twoKeyHandlers,
    [CMD.launchPrism]: () => ({
      status: "launched",
      generation,
      outcome: {
        useExternalOverlay: true,
        action: "game_launch_requested",
      },
    }),
  });
  const ctrl = createLaunchController(invoke);
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", { onLaunchReply() {}, onProgressStart() {} });
  assert.equal(ctrl.getState().launchGen, 5);
  ctrl.invalidateSession();
  ctrl.resetLaunchSession({ useExternalOverlay: true, health: "valid" });
  generation = 6;
  await ctrl.launch("prism", { onLaunchReply() {}, onProgressStart() {} });
  const st = ctrl.getState();
  assert.equal(st.launchGen, 6, "fresh generation adopted end to end");
  assert.equal(st.activeOutcome?.action, "game_launch_requested");
});

test("a launch names the account shown, and a refusal keeps its code until the next try", async () => {
  const sent = [];
  let reply = { status: "rejected", code: "account_gone", preferences: { useExternalOverlay: true, health: "valid" } };
  const invoke = fakeInvoke({
    ...baseHandlers,
    [CMD.launchPrism]: (args) => {
      sent.push(args?.expectedAccount);
      return reply;
    },
  });
  let me = "a1";
  const ctrl = createLaunchController(invoke, { account: () => me });
  await ctrl.refreshPreferences();
  await ctrl.launch("prism", { onLaunchReply() {}, onProgressStart() {} });
  assert.equal(ctrl.getState().refusal, "account_gone");
  assert.equal(ctrl.getState().launchPhase, "idle");
  me = null;
  reply = { status: "launched", generation: 1, outcome: { useExternalOverlay: true, action: "game_launch_requested" } };
  await ctrl.launch("prism", { onLaunchReply() {}, onProgressStart() {} });
  assert.equal(ctrl.getState().refusal, null);
  assert.deepEqual(sent, ["a1", null]);
});

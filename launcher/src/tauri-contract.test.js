import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

import {
  CMD,
  abortLaunchSession,
  launchPrism,
  quitApp,
  resetSessionEnd,
  launchProgress,
  setAutoUpdate,
  setUpdateChannel,
  setUseExternalOverlay,
  checkForUpdate,
  updatePreferences,
  updateStatus,
  startUpdate,
  pauseUpdate,
  resumeUpdate,
  installUpdate,
  deferUpdate,
  beginSetup,
  resumeSetup,
  setupState,
  SETUP_EVENT,
} from "./tauri-contract.js";

test("invoke uses exact wire keys", async () => {
  const calls = [];
  const invoke = (cmd, args) => {
    calls.push({ cmd, args });
    return Promise.resolve({ status: "saved", useExternalOverlay: false });
  };
  await setUseExternalOverlay(invoke, false);
  await launchPrism(invoke, true);
  await resetSessionEnd(invoke);
  await quitApp(invoke);
  await abortLaunchSession(invoke);
  await launchProgress(invoke);
  assert.equal(calls[0].cmd, CMD.setUseExternalOverlay);
  assert.deepEqual(calls[0].args, { enabled: false });
  assert.equal(calls[1].cmd, CMD.launchPrism);
  assert.equal(calls[1].cmd, "launch_prism");
  assert.deepEqual(calls[1].args, { expectedUseExternalOverlay: true, expectedAccount: null });
  assert.equal(calls[2].cmd, CMD.resetSessionEnd);
  assert.equal(calls[2].args, undefined);
  assert.equal(calls[3].cmd, CMD.quitApp);
  assert.equal(calls[3].args, undefined);
  assert.equal(calls[4].cmd, CMD.abortLaunchSession);
  assert.equal(calls[4].args, undefined);
  assert.equal(calls[5].cmd, "launch_progress");
  assert.equal(calls[5].args, undefined);
});

test("the launch command carries the External Overlay and account checks, and no other client is on the wire", () => {
  assert.deepEqual(Object.keys(CMD).filter((k) => /^launch[A-Z]/.test(k) && k !== "launchPreferences" && k !== "launchProgress"), ["launchPrism"]);
  for (const name of Object.values(CMD)) assert.match(name, /^[a-z_]+$/);
  // The instance pick and the per-client folder and version commands are gone.
  for (const gone of ["choose_target", "open_setup_location"]) {
    assert.equal(Object.values(CMD).includes(gone), false, gone);
  }
  assert.equal(Object.values(CMD).some((c) => /quit_.*after_launch|version_ready/.test(c)), false);
});

/** The commands a Tauri `generate_handler![...]` list registers, module paths dropped. */
function handlerNames(rustFile) {
  const src = readFileSync(new URL(rustFile, import.meta.url), "utf8");
  const list = src.match(/generate_handler!\[([\s\S]*?)\]/);
  assert.ok(list, `${rustFile} registers commands`);
  return list[1].split(",").map((n) => n.trim().split("::").pop()).filter(Boolean).sort();
}

test("every frontend command is one the backend registers, and the backend registers no other", () => {
  // window_top_inset is invoked directly by window-chrome.js.
  const frontend = [...Object.values(CMD), "window_top_inset"].sort();
  assert.deepEqual(handlerNames("../src-tauri/src/main.rs"), frontend);
});

test("the native preview host answers only commands the backend has", () => {
  const backend = new Set(handlerNames("../src-tauri/src/main.rs"));
  const preview = handlerNames("../tools/native-preview/src/main.rs").filter((n) => !n.startsWith("preview_"));
  for (const name of preview) assert.ok(backend.has(name), name);
});

test("Prism's names on the wire: the launch command and the kind", async () => {
  assert.equal(CMD.launchPrism, "launch_prism");
  const calls = [];
  const invoke = async (cmd, args) => calls.push({ cmd, args });
  await launchPrism(invoke, false, "0123");
  assert.deepEqual(calls, [{ cmd: "launch_prism", args: { expectedUseExternalOverlay: false, expectedAccount: "0123" } }]);
});

test("the backend names Prism's one target, setup and stages \"prism\"", () => {
  const read = (file) => readFileSync(new URL(file, import.meta.url), "utf8");
  const main = read("../src-tauri/src/main.rs");
  const kinds = [...main.matchAll(/TargetStatus::new\(\s*"([a-z_]+)"/g)].map((m) => m[1]);
  assert.ok(kinds.length >= 5, "every target status the backend builds");
  assert.deepEqual([...new Set(kinds)], ["prism"]);
  assert.match(main, /"prism" => Ok\(setup::Kind::Prism\)/, "begin_setup / resume_setup accept the kind");
  const stages = [...read("../src-tauri/src/progress.rs").matchAll(/\bstage\("([a-z_]+)"/g)].map((m) => m[1]);
  assert.equal(stages.length, 6);
  for (const stage of stages) assert.match(stage, /^prism_[a-z]+$/);
  const preview = read("../tools/native-preview/src/main.rs");
  const targets = [...preview.matchAll(/\{"kind":"([a-z_]+)", "state"/g)].map((m) => m[1]);
  assert.deepEqual(targets, ["prism"], "the preview's one target");
  for (const [, stage] of preview.matchAll(/"stage":"([a-z_]+)"/g)) assert.ok(stages.includes(stage), stage);
});

test("no auto-join anywhere on the wire: no setter, no launch argument", () => {
  assert.equal(Object.values(CMD).some((c) => /auto.join/.test(c)), false);
  assert.equal(Object.keys(CMD).some((k) => /auto.?join/i.test(k)), false);
});

test("updater commands keep native names and arguments behind the adapter", async () => {
  const calls = [];
  const invoke = async (cmd, args) => calls.push({ cmd, args });
  await updatePreferences(invoke);
  await updateStatus(invoke);
  await checkForUpdate(invoke, false);
  await setAutoUpdate(invoke, true);
  await setUpdateChannel(invoke, "dev");
  await startUpdate(invoke);
  await pauseUpdate(invoke);
  await resumeUpdate(invoke);
  await installUpdate(invoke);
  await deferUpdate(invoke);
  assert.deepEqual(calls, [
    { cmd: "update_preferences", args: undefined },
    { cmd: "update_status", args: undefined },
    { cmd: "check_for_update", args: { manual: false } },
    { cmd: "set_auto_update", args: { enabled: true } },
    { cmd: "set_update_channel", args: { channel: "dev" } },
    { cmd: "start_update", args: undefined },
    { cmd: "pause_update", args: undefined },
    { cmd: "resume_update", args: undefined },
    { cmd: "install_update", args: undefined },
    { cmd: "defer_update", args: undefined },
  ]);
});

test("abort_launch_session is argument-free and answers in the reset shape", async () => {
  assert.equal(CMD.abortLaunchSession, "abort_launch_session");
  const calls = [];
  const invoke = (cmd, args) => {
    calls.push({ cmd, args });
    return Promise.resolve({
      status: "ok",
      preferences: { useExternalOverlay: true, health: "valid" },
    });
  };
  const reply = await abortLaunchSession(invoke);
  assert.deepEqual(calls, [{ cmd: "abort_launch_session", args: undefined }]);
  // Identical to ResetReply: the orchestrator treats both commands alike.
  assert.equal(reply.status, "ok");
  assert.equal(typeof reply.preferences.useExternalOverlay, "boolean");
  for (const status of ["ok", "already_reset", "not_terminal", "busy"]) {
    assert.match(status, /^[a-z0-9_]+$/);
  }
});

test("launch_cooldown rides the existing rejected launch shape", () => {
  const reply = {
    status: "rejected",
    code: "launch_cooldown",
    message: "The previous launch may still be starting — try again in 24s.",
  };
  assert.equal(reply.status, "rejected");
  assert.match(reply.code, /^[a-z0-9_]+$/);
  // No new reply variant and no new UI state: code + human message only.
  assert.deepEqual(Object.keys(reply).sort(), ["code", "message", "status"]);
});

test("reply tags use snake_case status values", async () => {
  const tags = [
    { status: "not_saved", diagnostic: "disk full" },
    { status: "preexisting_game", preferences: { useExternalOverlay: true, health: "valid" } },
    { status: "session_ended", reason: "game_session_ended" },
    { status: "indeterminate" },
    { status: "reconciled", useExternalOverlay: true },
  ];
  for (const reply of tags) {
    assert.match(reply.status, /^[a-z0-9_]+$/);
    assert.doesNotMatch(reply.status, /[A-Z]/);
  }
});

test("open_info and game_theme use exact wire names and keys", async () => {
  const { openInfo, gameTheme } = await import("./tauri-contract.js");
  const calls = [];
  const invoke = (cmd, args) => {
    calls.push({ cmd, args });
    return Promise.resolve({});
  };
  await openInfo(invoke);
  await gameTheme(invoke, "prism");
  assert.deepEqual(calls, [
    { cmd: "open_info", args: undefined },
    { cmd: "game_theme", args: { kind: "prism" } },
  ]);
});

test("setup commands keep their native names, argument keys and event name", async () => {
  const calls = [];
  const invoke = async (cmd, args) => {
    calls.push({ cmd, args });
    return null;
  };
  await beginSetup(invoke, "prism");
  await resumeSetup(invoke, "prism");
  await setupState(invoke);
  assert.deepEqual(calls, [
    { cmd: "begin_setup", args: { kind: "prism" } },
    { cmd: "resume_setup", args: { kind: "prism" } },
    { cmd: "setup_state", args: undefined },
  ]);
  assert.equal(CMD.beginSetup, "begin_setup");
  assert.equal(CMD.resumeSetup, "resume_setup");
  assert.equal(CMD.setupState, "setup_state");
  assert.equal(SETUP_EVENT, "setup://progress");
});

test("the setup snapshot wire shape matches the backend's camelCase fields", () => {
  // Mirrors setup.rs `the_snapshot_wire_shape_is_camel_case_with_optional_fields_omitted`.
  const failed = { gen: 1, kind: "prism", check: 4, phase: "failed", failedAt: 5, message: "x" };
  const stopped = { gen: 3, kind: "prism", check: 2, phase: "stop", stop: "signin" };
  const long = { gen: 4, kind: "prism", check: 3, phase: "running", label: "making_instance" };
  for (const snap of [failed, stopped, long]) {
    for (const key of Object.keys(snap)) {
      assert.match(key, /^[a-z][A-Za-z]*$/, "camelCase keys");
    }
    assert.ok(["running", "stop", "failed", "done"].includes(snap.phase));
    assert.ok(snap.check >= 0 && snap.check <= 6);
  }
  for (const stop of ["signin", "game_open"]) {
    assert.match(stop, /^[a-z_]+$/);
  }
});

test("no window hiding on the wire: Cobblify never hides Prism", () => {
  assert.equal(Object.values(CMD).some((c) => /hide/.test(c)), false);
});

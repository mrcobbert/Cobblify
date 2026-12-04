/** Browser-preview fixtures: every shape here must match what the Rust backend emits. */

import { ISSUE } from "./setup-view.js";

/** A target as `main.rs` `TargetStatus` serializes it: `issue` and `detail` only when present. */
const tgt = (kind, state, message, extra = {}) =>
  Object.assign({ kind, state, message, installed: true, set_up: state === "ready" }, extra);

const FORGE_READY = tgt("forge", "ready", "Prism 1.8.9");
const FORGE_ERROR = tgt("forge", "error", "Setup failed.", {
  issue: ISSUE.SETUP_ERROR,
  detail: "Cannot create mods: permission denied.",
});
// Not set up: Prism is offered as is (Cobblify makes its own instance).
const FORGE_SETUP = tgt("forge", "absent", "Set up Prism.");
// Set up before with other pins: the visible new setup.
const FORGE_NEW_SETUP = tgt("forge", "absent", "Prism needs a new setup.", {
  issue: ISSUE.PRISM_NEW_SETUP,
  set_up: true,
});
const FORGE_NO_PRISM = tgt("forge", "absent", "Prism Launcher is not installed.", {
  issue: ISSUE.MISSING_LAUNCHER,
  installed: false,
});

export const PREVIEW_STATUS = {
  prismSetup: {
    state: "blocked",
    message: "Setup needed.",
    mod_version: "0.9.0",
    targets: [FORGE_SETUP],
  },
  prismNoInstances: {
    state: "blocked",
    message: "Install Prism Launcher to set up Prism.",
    mod_version: "0.9.0",
    targets: [FORGE_NO_PRISM],
  },
  prismNewSetup: {
    state: "blocked",
    message: "Prism needs a new setup.",
    mod_version: "0.9.0",
    targets: [FORGE_NEW_SETUP],
  },
  forgeReady: {
    state: "ready",
    message:
      "Cobblify v0.9.0 ready for Prism 1.8.9 - Right Shift for settings in game",
    mod_version: "0.9.0",
    targets: [FORGE_READY],
  },
  forgeError: {
    state: "error",
    message: "Setup failed.",
    mod_version: "0.9.0",
    targets: [FORGE_ERROR],
  },
  bundleError: {
    state: "error",
    message: "Setup files are missing.",
    mod_version: null,
    targets: [],
  },
};

export const PREVIEW_SETUP_KEYS = [
  "prismSetup",
  "prismNoInstances",
  "prismNewSetup",
  "forgeReady",
  "forgeError",
  "bundleError",
];

export const PREVIEW_SETUP_LABELS = {
  prismSetup: "Set up Prism",
  prismNoInstances: "No Prism",
  prismNewSetup: "Prism new setup",
  forgeReady: "Prism ready",
  forgeError: "Prism error",
  bundleError: "Bundle error",
};

export const PREVIEW_STATUS_ALIASES = {
  ready: "forgeReady",
  forge: "prismSetup",
  error: "bundleError",
  prismIncompatible: "prismNewSetup",
};

/** A key it doesn't know (an older preview link) opens the ready Prism home. */
export function resolvePreviewStatus(key) {
  const canonical = PREVIEW_STATUS_ALIASES[key] ?? key;
  return PREVIEW_STATUS[canonical] ?? PREVIEW_STATUS.forgeReady;
}

const TOP_LEVEL_STATES = new Set(["ready", "blocked", "error"]);
const TOP_LEVEL_KEYS = new Set(["state", "message", "mod_version", "targets", "rev"]);
const TARGET_KINDS = new Set(["forge"]);
const TARGET_STATES = new Set(["ready", "blocked", "absent", "error"]);
/** `TargetStatus`'s serialized fields; `issue` and `detail` are omitted when empty. */
const TARGET_KEYS = new Set(["kind", "state", "issue", "message", "detail", "installed", "set_up"]);
const ISSUE_CODES = new Set(Object.values(ISSUE));

export function assertBackendShapedStatus(status) {
  if (!status || typeof status !== "object") throw new Error("status must be an object");
  for (const key of Object.keys(status)) {
    if (!TOP_LEVEL_KEYS.has(key)) throw new Error(`status carries a field the backend never sends: ${key}`);
  }
  if (!TOP_LEVEL_STATES.has(status.state)) {
    throw new Error(`invalid top-level state: ${status.state}`);
  }
  if (typeof status.message !== "string") throw new Error("message must be a string");
  if (!("mod_version" in status)) throw new Error("mod_version is required");
  if (!Array.isArray(status.targets)) throw new Error("targets must be an array");

  for (const t of status.targets) {
    for (const key of Object.keys(t)) {
      if (!TARGET_KEYS.has(key)) throw new Error(`target carries a field the backend never sends: ${key}`);
    }
    if (!TARGET_KINDS.has(t.kind)) throw new Error(`invalid target kind: ${t.kind}`);
    if (!TARGET_STATES.has(t.state)) throw new Error(`invalid target state: ${t.state}`);
    if (typeof t.message !== "string") throw new Error("target.message must be a string");
    if ("issue" in t && !ISSUE_CODES.has(t.issue)) {
      throw new Error(`invalid target issue: ${t.issue}`);
    }
    if ("detail" in t && typeof t.detail !== "string") throw new Error("target.detail must be a string");
    if (typeof t.installed !== "boolean") throw new Error("target.installed must be a boolean");
    if (typeof t.set_up !== "boolean") throw new Error("target.set_up must be a boolean");
  }
}

/** `main.rs` `aggregate`: the overall status of Prism's one target. */
export function aggregateStatus(modVersion, targets) {
  const [target] = targets;
  const base = { mod_version: modVersion, targets };
  if (target?.state === "ready") {
    return {
      state: "ready",
      message: `Cobblify v${modVersion ?? ""} ready for ${target.message} - Right Shift for settings in game`,
      ...base,
    };
  }
  if (target?.state === "blocked" || target?.state === "error") {
    return { state: target.state, message: target.message, ...base };
  }
  let message = "Setup needed.";
  if (target?.issue === ISSUE.MISSING_LAUNCHER) message = "Install Prism Launcher to set up Prism.";
  else if (target?.issue === ISSUE.PRISM_NEW_SETUP) message = "Prism needs a new setup.";
  return { state: "blocked", message, ...base };
}

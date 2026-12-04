/** Browser-preview fixtures: every shape here must match what the Rust backend emits. */

import { ISSUE } from "./setup-view.js";

const tgt = (kind, state, message, extra = {}) =>
  Object.assign(
    {
      kind,
      state,
      issue: null,
      message,
      detail: null,
      action: "none",
      candidates: [],
      has_setup_folder: false,
    },
    extra,
  );

const FORGE_READY = tgt("forge", "ready", "Prism 1.8.9");
const FORGE_ERROR = tgt("forge", "error", "Setup failed.", {
  issue: ISSUE.SETUP_ERROR,
  detail: "Cannot create mods: permission denied.",
});
// Not set up: Prism is offered as is (Cobblify makes its own instance; no pick).
const FORGE_SETUP = tgt("forge", "absent", "Set up Prism.");
// Set up before with other pins: the visible new setup.
const FORGE_NEW_SETUP = tgt("forge", "absent", "Prism needs a new setup.", {
  issue: ISSUE.PRISM_NEW_SETUP,
  set_up: true,
});
const FORGE_NO_PRISM = tgt("forge", "absent", "Prism Launcher is not installed.", {
  issue: ISSUE.MISSING_LAUNCHER,
});
const FORGE_NO_JAR = tgt("forge", "absent", "This copy does not include Prism support.", {
  issue: ISSUE.MISSING_BUNDLED_FORGE,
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
  noPrismBuild: {
    state: "blocked",
    message: "This copy does not include Prism support.",
    mod_version: "0.8.0",
    targets: [FORGE_NO_JAR],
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
  "noPrismBuild",
  "bundleError",
];

export const PREVIEW_SETUP_LABELS = {
  prismSetup: "Set up Prism",
  prismNoInstances: "No Prism",
  prismNewSetup: "Prism new setup",
  forgeReady: "Prism ready",
  forgeError: "Prism error",
  noPrismBuild: "No Prism build",
  bundleError: "Bundle error",
};

export const PREVIEW_STATUS_ALIASES = {
  ready: "forgeReady",
  forge: "prismSetup",
  oldbundle: "noPrismBuild",
  error: "bundleError",
  prismIncompatible: "prismNewSetup",
};

/** A key it doesn't know (an older preview link) opens the ready Prism home. */
export function resolvePreviewStatus(key) {
  const canonical = PREVIEW_STATUS_ALIASES[key] ?? key;
  return PREVIEW_STATUS[canonical] ?? PREVIEW_STATUS.forgeReady;
}

const TOP_LEVEL_STATES = new Set(["ready", "blocked", "error"]);
const TARGET_KINDS = new Set(["forge"]);
const TARGET_STATES = new Set(["ready", "blocked", "absent", "error"]);
const TARGET_ACTIONS = new Set(["none", "choose"]);
const ISSUE_CODES = new Set(Object.values(ISSUE));

export function assertBackendShapedStatus(status) {
  if (!status || typeof status !== "object") throw new Error("status must be an object");
  if (!TOP_LEVEL_STATES.has(status.state)) {
    throw new Error(`invalid top-level state: ${status.state}`);
  }
  if (typeof status.message !== "string") throw new Error("message must be a string");
  if (!("mod_version" in status)) throw new Error("mod_version is required");
  if (!Array.isArray(status.targets)) throw new Error("targets must be an array");

  for (const t of status.targets) {
    if (!TARGET_KINDS.has(t.kind)) throw new Error(`invalid target kind: ${t.kind}`);
    if (!TARGET_STATES.has(t.state)) throw new Error(`invalid target state: ${t.state}`);
    if (typeof t.message !== "string") throw new Error("target.message must be a string");
    if (t.issue != null && !ISSUE_CODES.has(t.issue)) {
      throw new Error(`invalid target issue: ${t.issue}`);
    }
    if (!TARGET_ACTIONS.has(t.action)) throw new Error(`invalid target action: ${t.action}`);
    if (!Array.isArray(t.candidates)) throw new Error("target.candidates must be an array");
    if (typeof t.has_setup_folder !== "boolean") {
      throw new Error("target.has_setup_folder must be a boolean");
    }
    for (const c of t.candidates) assertPrismCandidate(c);
  }
}

export function assertPrismCandidate(c) {
  if (typeof c.id !== "string") throw new Error("candidate.id must be a string");
  if (typeof c.name !== "string") throw new Error("candidate.name must be a string");
  for (const key of Object.keys(c)) {
    if (key !== "id" && key !== "name") {
      throw new Error(`candidate must only expose id and name, found ${key}`);
    }
  }
}

export function collectPreviewCandidates() {
  const out = [];
  for (const status of Object.values(PREVIEW_STATUS)) {
    for (const t of status.targets ?? []) {
      out.push(...(t.candidates ?? []));
    }
  }
  return out;
}

export function aggregateStatus(modVersion, targets) {
  const ready = targets.filter((t) => t.state === "ready");

  if (ready.length > 0) {
    const names = ready.map((t) => t.message);
    const v = modVersion ?? "";
    return {
      state: "ready",
      message: `Cobblify v${v} ready for ${names.join(" and ")} - Right Shift for settings in game`,
      mod_version: modVersion,
      targets,
    };
  }

  const blocked = targets.find((t) => t.state === "blocked");
  if (blocked) {
    return {
      state: "blocked",
      message: blocked.message,
      mod_version: modVersion,
      targets,
    };
  }

  const err = targets.find((t) => t.state === "error");
  if (err) {
    return {
      state: "error",
      message: err.message,
      mod_version: modVersion,
      targets,
    };
  }

  const forge = targets.find((t) => t.kind === "forge");
  let message = "Setup needed.";
  if (forge?.issue === ISSUE.MISSING_LAUNCHER) message = "Install Prism Launcher to set up Prism.";
  else if (forge?.issue === ISSUE.PRISM_NEW_SETUP) message = "Prism needs a new setup.";
  else if (forge?.issue === ISSUE.MISSING_BUNDLED_FORGE) {
    message = "This copy does not include Prism support.";
  }

  return {
    state: "blocked",
    message,
    mod_version: modVersion,
    targets,
  };
}

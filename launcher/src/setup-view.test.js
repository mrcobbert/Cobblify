import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

import { PREVIEW_STATUS } from "./setup-fixtures.js";
import { ISSUE, targetOf } from "./setup-view.js";

test("targetOf finds the target of a kind, and nothing for a kind the status lacks", () => {
  const status = { targets: [{ kind: "other", state: "ready" }, { kind: "forge", state: "absent" }] };
  assert.equal(targetOf(status, "forge"), status.targets[1]);
  assert.equal(targetOf(status, "missing"), null);
  assert.equal(targetOf({}, "forge"), null);
  assert.equal(targetOf(PREVIEW_STATUS.bundleError, "forge"), null);
});

test("issue constants stay aligned with backend codes", () => {
  assert.equal(ISSUE.MISSING_LAUNCHER, "missing_launcher");
  assert.equal(ISSUE.PRISM_NEW_SETUP, "prism_new_setup");
  assert.equal(ISSUE.SETUP_ERROR, "setup_error");
});

test("the issue codes are exactly the backend's (main.rs `mod issue`)", () => {
  const main = readFileSync(new URL("../src-tauri/src/main.rs", import.meta.url), "utf8");
  const block = main.match(/\nmod issue \{([\s\S]*?)\n\}/);
  assert.ok(block, "main.rs declares mod issue");
  const backend = [...block[1].matchAll(/pub const \w+: &str = "([a-z_]+)";/g)].map((m) => m[1]).sort();
  assert.deepEqual(Object.values(ISSUE).sort(), backend);
});

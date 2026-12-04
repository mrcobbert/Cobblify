import test from "node:test";
import assert from "node:assert/strict";

import {
  PREVIEW_SETUP_KEYS,
  PREVIEW_SETUP_LABELS,
  PREVIEW_STATUS,
  PREVIEW_STATUS_ALIASES,
  aggregateStatus,
  assertBackendShapedStatus,
  resolvePreviewStatus,
} from "./setup-fixtures.js";
import { ISSUE } from "./setup-view.js";

test("every preview setup fixture matches the backend status shape", () => {
  for (const key of PREVIEW_SETUP_KEYS) {
    assertBackendShapedStatus(PREVIEW_STATUS[key]);
  }
});

test("preview aliases resolve to backend-shaped fixtures", () => {
  for (const [alias, canonical] of Object.entries(PREVIEW_STATUS_ALIASES)) {
    assert.equal(resolvePreviewStatus(alias), PREVIEW_STATUS[canonical]);
  }
});

test("the shape check refuses a field the backend never sends", () => {
  const ready = PREVIEW_STATUS.forgeReady;
  for (const extra of [{ candidates: [] }, { action: "none" }, { has_setup_folder: false }, { instances: [] }]) {
    const target = { ...ready.targets[0], ...extra };
    assert.throws(() => assertBackendShapedStatus({ ...ready, targets: [target] }), /never sends/);
  }
  assert.throws(() => assertBackendShapedStatus({ ...ready, extra: 1 }), /never sends/);
  assert.throws(() => assertBackendShapedStatus({ ...ready, targets: [{ ...ready.targets[0], kind: "other" }] }), /kind/);
  assert.throws(
    () => assertBackendShapedStatus({ ...ready, targets: [{ ...ready.targets[0], issue: "missing_bundled_forge_jar" }] }),
    /issue/,
  );
});

test("preview fixtures never reference removed launcher paths", () => {
  const blob = JSON.stringify(PREVIEW_STATUS);
  assert.doesNotMatch(blob, /CurseForge/i);
  assert.doesNotMatch(blob, /Chosen folder/i);
  assert.doesNotMatch(blob, /curseforge/i);
  assert.doesNotMatch(blob, /\/Users\//);
  assert.doesNotMatch(blob, /"path"/);
  assert.doesNotMatch(blob, /"compat"/);
  assert.doesNotMatch(blob, /incompatible/);
  assert.doesNotMatch(blob, /Unreadable-Pack/);
});

test("every preview-bar setup key has a human label", () => {
  for (const key of PREVIEW_SETUP_KEYS) {
    assert.ok(PREVIEW_SETUP_LABELS[key], `missing label for ${key}`);
  }
});

test("prism setup ships no instance pick: Cobblify makes its own instance", () => {
  const setup = PREVIEW_STATUS.prismSetup.targets.find((t) => t.kind === "forge");
  assert.equal("issue" in setup, false);
  assert.equal(setup.installed, true);
  assert.equal(setup.set_up, false);
});

test("prism missing vs needing a new setup use distinct issue codes", () => {
  const missing = PREVIEW_STATUS.prismNoInstances.targets.find((t) => t.kind === "forge");
  const renew = PREVIEW_STATUS.prismNewSetup.targets.find((t) => t.kind === "forge");
  assert.equal(missing.issue, ISSUE.MISSING_LAUNCHER);
  assert.equal(renew.issue, ISSUE.PRISM_NEW_SETUP);
  assert.equal(renew.set_up, true);
  assert.equal(renew.message, "Prism needs a new setup.");
  assert.equal(missing.installed, false);
});

test("no fixture speaks of Forge any more", () => {
  assert.doesNotMatch(JSON.stringify(PREVIEW_STATUS), /Forge/);
});

test("aggregated fixtures match backend aggregation semantics", () => {
  for (const key of PREVIEW_SETUP_KEYS) {
    if (key === "bundleError") continue;
    const fixture = PREVIEW_STATUS[key];
    const agg = aggregateStatus(fixture.mod_version, fixture.targets);
    assert.equal(fixture.state, agg.state, `${key}: state`);
    assert.equal(fixture.message, agg.message, `${key}: message`);
  }
});

test("every preview status is Prism's alone, and an unknown key opens the ready Prism home", () => {
  for (const key of PREVIEW_SETUP_KEYS) {
    for (const t of PREVIEW_STATUS[key].targets) assert.equal(t.kind, "forge", key);
  }
  assert.equal(resolvePreviewStatus("noSuchState"), PREVIEW_STATUS.forgeReady);
  assert.equal(resolvePreviewStatus(null), PREVIEW_STATUS.forgeReady);
});

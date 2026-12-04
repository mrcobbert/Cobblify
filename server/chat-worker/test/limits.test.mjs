/**
 * Token buckets (C3): party burst 8 refilling 4/s, global burst 5 refilling 1 per 2 s, other frames
 * burst 10 refilling 2/s; more than 20 rate errors inside 10 s is a flood; and the best-effort
 * per-isolate upgrade limiter (more than 6 per minute per UUID is refused).
 */
import test from "node:test";
import assert from "node:assert/strict";
import { BUCKETS, freshBuckets, take, noteRateError, FLOOD, createUpgradeLimiter } from "../src/limits.js";

test("bucket specs match the plan", () => {
  assert.deepEqual(BUCKETS.party, { cap: 8, perSec: 4 });
  assert.deepEqual(BUCKETS.global, { cap: 5, perSec: 0.5 });
  assert.deepEqual(BUCKETS.other, { cap: 10, perSec: 2 });
  assert.deepEqual(FLOOD, { maxErrors: 20, windowMs: 10_000 });
});

test("party: burst of 8, then 4 per second", () => {
  const b = freshBuckets(0);
  for (let i = 0; i < 8; i++) assert.equal(take(b.party, BUCKETS.party, 0), true, `burst ${i}`);
  assert.equal(take(b.party, BUCKETS.party, 0), false);
  assert.equal(take(b.party, BUCKETS.party, 249), false);
  assert.equal(take(b.party, BUCKETS.party, 250), true);
  assert.equal(take(b.party, BUCKETS.party, 250), false);
  // a long idle refills to the cap, never beyond
  let ok = 0;
  for (let i = 0; i < 20; i++) if (take(b.party, BUCKETS.party, 60_000)) ok++;
  assert.equal(ok, 8);
});

test("global: burst of 5, then one per 2 seconds", () => {
  const b = freshBuckets(1000);
  for (let i = 0; i < 5; i++) assert.equal(take(b.global, BUCKETS.global, 1000), true);
  assert.equal(take(b.global, BUCKETS.global, 1000), false);
  assert.equal(take(b.global, BUCKETS.global, 2999), false);
  assert.equal(take(b.global, BUCKETS.global, 3000), true);
  assert.equal(take(b.global, BUCKETS.global, 3000), false);
});

test("other frames: burst of 10, then 2 per second", () => {
  const b = freshBuckets(0);
  for (let i = 0; i < 10; i++) assert.equal(take(b.other, BUCKETS.other, 0), true);
  assert.equal(take(b.other, BUCKETS.other, 0), false);
  assert.equal(take(b.other, BUCKETS.other, 500), true);
});

test("buckets are plain JSON so they survive a hibernation attachment round trip", () => {
  const b = freshBuckets(5);
  take(b.party, BUCKETS.party, 5);
  const copy = JSON.parse(JSON.stringify(b));
  assert.deepEqual(copy, b);
  assert.equal(take(copy.party, BUCKETS.party, 5), true);
});

test("a clock going backwards never adds tokens", () => {
  const b = freshBuckets(10_000);
  for (let i = 0; i < 8; i++) take(b.party, BUCKETS.party, 10_000);
  assert.equal(take(b.party, BUCKETS.party, 0), false);
  assert.equal(take(b.party, BUCKETS.party, 10_000), false);
});

test("flood: the 21st rate error inside 10 s is a flood; older errors age out", () => {
  let list = [];
  for (let i = 0; i < 20; i++) {
    const r = noteRateError(list, i * 100);
    list = r.list;
    assert.equal(r.flood, false, `error ${i + 1}`);
  }
  assert.equal(noteRateError(list, 2000).flood, true);
  // the same 20 errors, but the next one comes after the window has passed
  assert.equal(noteRateError(list, 1900 + 10_001).flood, false);
  assert.ok(noteRateError(list, 2000).list.length <= FLOOD.maxErrors + 1);
});

test("upgrade limiter: 6 per minute per UUID, then refused; other UUIDs unaffected; window slides", () => {
  const lim = createUpgradeLimiter();
  const a = "a".repeat(32), b = "b".repeat(32);
  for (let i = 0; i < 6; i++) assert.equal(lim.allow(a, i * 1000), true);
  assert.equal(lim.allow(a, 6000), false);
  assert.equal(lim.allow(b, 6000), true);
  assert.equal(lim.allow(a, 60_001), true);
});

test("upgrade limiter stays bounded in memory", () => {
  const lim = createUpgradeLimiter({ maxKeys: 100 });
  for (let i = 0; i < 1000; i++) lim.allow(i.toString(16).padStart(32, "0"), i);
  assert.ok(lim.size() <= 100);
});

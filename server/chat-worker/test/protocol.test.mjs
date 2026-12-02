/**
 * The wire contract, pinned against the shared fixture (test/fixtures/frames.json) that Java's
 * ChatProtocolTest also reads: every canonical client frame parses to itself, every server frame the
 * encoders build equals its canonical form, dashed UUIDs normalize, malformed frames are refused, and
 * the salted serverId test vector holds.
 */
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createHash } from "node:crypto";
import {
  parseClient, encode, normalizeUuid, ERR_CODES, CLOSE, MAX_FRAME_BYTES, MAX_PARTY, MAX_TEXT_CHARS,
  MAX_BAN_HOURS, frameBytes,
} from "../src/protocol.js";
import { deriveServerId } from "../src/auth.js";

const fixture = JSON.parse(readFileSync(new URL("./fixtures/frames.json", import.meta.url), "utf8"));

test("every canonical client frame parses and re-encodes to equal JSON", () => {
  for (const [name, frame] of Object.entries(fixture.clientToServer)) {
    const parsed = parseClient(JSON.stringify(frame));
    assert.deepEqual(parsed, frame, name);
    assert.deepEqual(JSON.parse(JSON.stringify(parsed)), frame, name);
  }
});

test("the fixture covers every client frame type and admin op", () => {
  const types = new Set(Object.values(fixture.clientToServer).map((f) => f.t));
  assert.deepEqual([...types].sort(), ["admin", "global", "hello", "party", "say"]);
  const ops = new Set(Object.values(fixture.clientToServer).filter((f) => f.t === "admin").map((f) => f.op));
  assert.deepEqual([...ops].sort(), ["ban", "kill", "unban"]);
});

test("every canonical server frame equals what the encoders build", () => {
  const s = fixture.serverToClient;
  assert.deepEqual(encode.welcome(s.welcome.uuid, s.welcome.name), s.welcome);
  for (const m of [s.msgParty, s.msgGlobal]) {
    assert.deepEqual(encode.msg(m.ch, m.uuid, m.name, m.text, m.ts), m);
  }
  assert.deepEqual(encode.ack(s.ack.id, s.ack.n), s.ack);
  assert.deepEqual(encode.ack(s.ackNobody.id, s.ackNobody.n), s.ackNobody);
  assert.deepEqual(encode.err(s.errWithId.code, s.errWithId.id), s.errWithId);
  assert.deepEqual(encode.err(s.errNoId.code), s.errNoId);
  assert.deepEqual(encode.admin(s.adminReply.ok, s.adminReply.text), s.adminReply);
  assert.deepEqual(encode.admin(s.adminRefused.ok, s.adminRefused.text), s.adminRefused);
  const types = new Set(Object.values(s).map((f) => f.t));
  assert.deepEqual([...types].sort(), ["ack", "admin", "err", "msg", "welcome"]);
});

test("normalization cases parse to their canonical form", () => {
  for (const c of fixture.normalize) {
    assert.deepEqual(parseClient(JSON.stringify(c.input)), c.canonical, c.about);
  }
});

test("malformed client frames are refused (null), never thrown", () => {
  for (const f of fixture.rejectedClientToServer) {
    assert.equal(parseClient(JSON.stringify(f)), null, JSON.stringify(f));
  }
  for (const raw of ["", "not json", "{", "{\"t\":", undefined, null, 5, {}]) {
    assert.equal(parseClient(raw), null, String(raw));
  }
});

test("UUID normalization: 32 lowercase hex, dashes stripped, anything else null", () => {
  for (const { input, canonical } of fixture.uuid) assert.equal(normalizeUuid(input), canonical, input);
  assert.equal(normalizeUuid(null), null);
  assert.equal(normalizeUuid(42), null);
  assert.equal(normalizeUuid("6b8a5e1c-2d3f-4a5b-9c8d-7e6f5a4b3c2d-"), null);
});

test("party lists are capped at 20 after dropping invalid and duplicate entries", () => {
  const many = Array.from({ length: 30 }, (_, i) => i.toString(16).padStart(32, "0"));
  const f = parseClient(JSON.stringify({ t: "party", m: ["bad", many[0], ...many] }));
  assert.equal(f.m.length, MAX_PARTY);
  assert.deepEqual(f.m, many.slice(0, 20));
});

test("constants match the fixture", () => {
  assert.deepEqual([...ERR_CODES].sort(), [...fixture.errCodes].sort());
  assert.deepEqual(Object.values(CLOSE).map(String).sort(), Object.keys(fixture.closeCodes).sort());
  assert.equal(CLOSE.EXPIRED, 4001);
  assert.equal(CLOSE.REFUSED, 4003);
  assert.equal(CLOSE.REPLACED, 4009);
  assert.equal(CLOSE.FLOOD, 1008);
  assert.equal(CLOSE.TOO_BIG, 1009);
  assert.equal(MAX_FRAME_BYTES, fixture.limits.maxFrameBytes);
  assert.equal(MAX_PARTY, fixture.limits.maxPartyUuids);
  assert.equal(MAX_TEXT_CHARS, fixture.limits.maxTextChars);
  assert.equal(MAX_BAN_HOURS, fixture.limits.maxBanHours);
});

test("frameBytes counts UTF-8 bytes of text and the length of binary data", () => {
  assert.equal(frameBytes("abc"), 3);
  assert.equal(frameBytes("é"), 2);
  assert.equal(frameBytes("\u{1F600}"), 4);
  assert.equal(frameBytes(new ArrayBuffer(7)), 7);
  assert.equal(frameBytes(new Uint8Array(9)), 9);
});

test("salted serverId: the shared test vector (node:crypto and the Worker's WebCrypto agree)", async () => {
  const v = fixture.serverId;
  const independent = createHash("sha1").update(v.prefix + v.nonceHex + ":" + v.salt).digest("hex");
  assert.equal(independent, v.serverId);
  assert.equal(v.serverId, "e50c9aece1fbf29c1f6cb52c5f01a1e9ec80333c");
  assert.equal(await deriveServerId(v.nonceHex, v.salt), v.serverId);
  assert.notEqual(await deriveServerId(v.nonceHex, v.salt.replace(/^0/, "1")), v.serverId);
});

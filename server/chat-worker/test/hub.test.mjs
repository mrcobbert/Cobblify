/**
 * Hub routing and safety (C2, C3, C10) with fake sockets and a real SQLite database (node:sqlite
 * behind the same exec() surface as ctx.storage.sql): mutual party routing, one-sided refusal,
 * global on/off, ack counts, identity from the ticket, one socket per UUID (4009), expiry (4001),
 * frame size (1009), rate limits and flood (1008), bans and the kill switch (4003 and 403 on
 * connect), owner-only admin tools, and the in-memory index rebuilt after hibernation.
 */
import test from "node:test";
import assert from "node:assert/strict";
import { DatabaseSync } from "node:sqlite";
import { readFileSync } from "node:fs";
import { HubCore, SqlStore, parseOwners } from "../src/hub.js";

const CLEANING = JSON.parse(readFileSync(new URL("./fixtures/frames.json", import.meta.url), "utf8")).cleaning;
const T = 1_764_633_600_000;
const H12 = 12 * 3600 * 1000;
const A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
const B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
const C = "cccccccccccccccccccccccccccccccc";
const D = "dddddddddddddddddddddddddddddddd";
const O = "0000000000000000000000000000000f";

class FakeSocket {
  constructor() { this.sent = []; this.closed = null; this.readyState = 1; this.att = null; }
  send(s) {
    if (this.readyState !== 1) throw new Error("socket closed");
    if (this.failSend) throw new Error("send failed");
    this.sent.push(JSON.parse(s));
  }
  close(code, reason) { this.closed = { code, reason }; this.readyState = 2; }
  serializeAttachment(v) { this.att = JSON.stringify(v); }
  deserializeAttachment() { return this.att == null ? null : JSON.parse(this.att); }
  take() { const s = this.sent; this.sent = []; return s; }
}

function sqlOver(db) {
  return {
    exec(query, ...bindings) {
      const rows = db.prepare(query).all(...bindings);
      return { toArray: () => rows, one: () => rows[0] };
    },
  };
}

function makeHub({ owners = "", profiles = {}, lookupThrows = false, db = new DatabaseSync(":memory:"), list = [], clock = { t: T } } = {}) {
  const lookups = [];
  const core = new HubCore({
    sockets: () => list,
    store: new SqlStore(sqlOver(db)),
    owners: () => parseOwners(owners),
    now: () => clock.t,
    lookupProfile: async (name) => {
      lookups.push(name);
      if (lookupThrows) throw new Error("mojang down");
      return profiles[name.toLowerCase()] ?? null;
    },
  });
  const join = (uuid, name, { exp = clock.t + H12, hello } = {}) => {
    const ws = new FakeSocket();
    list.push(ws);
    core.connect(ws, { uuid, name, exp });
    if (hello) core.message(ws, JSON.stringify({ t: "hello", ...hello }));
    return ws;
  };
  return { core, list, db, clock, join, lookups, owners };
}

const say = (ws, core, ch, id, text) => core.message(ws, JSON.stringify({ t: "say", ch, id, text }));
const frames = (ws, t) => ws.sent.filter((f) => f.t === t);

test("connect: welcome with the ticket's uuid and name; attachment holds the session state", () => {
  const h = makeHub();
  const a = h.join(A, "Alice");
  assert.deepEqual(a.take(), [{ t: "welcome", uuid: A, name: "Alice" }]);
  const att = a.deserializeAttachment();
  assert.equal(att.uuid, A);
  assert.equal(att.name, "Alice");
  assert.equal(att.exp, T + H12);
  assert.deepEqual(att.party, []);
  assert.equal(att.global, false);
  assert.ok(att.buckets.party && att.buckets.global && att.buckets.other);
  assert.ok(a.att.length < 16 * 1024);
});

test("party: a mutual pair gets the message; the sender gets ack n=1 and no copy", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { hello: { party: [B] } });
  const b = h.join(B, "Bob", { hello: { party: [A] } });
  a.take(); b.take();
  await say(a, h.core, "p", 1, "hi team");
  assert.deepEqual(b.take(), [{ t: "msg", ch: "p", uuid: A, name: "Alice", text: "hi team", ts: T }]);
  assert.deepEqual(a.take(), [{ t: "ack", id: 1, n: 1 }]);
});

test("party: one-sided lists are not delivered, in either direction", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { hello: { party: [B] } });
  const b = h.join(B, "Bob", { hello: { party: [] } });
  a.take(); b.take();
  await say(a, h.core, "p", 1, "only I think we are partied");
  assert.deepEqual(b.take(), []);
  assert.deepEqual(a.take(), [{ t: "ack", id: 1, n: 0 }]);
  await say(b, h.core, "p", 2, "hello?");
  assert.deepEqual(a.take(), []);
  assert.deepEqual(b.take(), [{ t: "ack", id: 2, n: 0 }]);
});

test("party: ack counts each mutual recipient; outsiders and disconnected members get nothing", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { hello: { party: [B, C, D] } });
  const b = h.join(B, "Bob", { hello: { party: [A] } });
  const c = h.join(C, "Carol", { hello: { party: [A, B] } });
  const d = h.join(D, "Dave", { hello: { party: [B] } }); // lists B, not A
  for (const s of [a, b, c, d]) s.take();
  await say(a, h.core, "p", 9, "go");
  assert.equal(frames(b, "msg").length, 1);
  assert.equal(frames(c, "msg").length, 1);
  assert.equal(frames(d, "msg").length, 0);
  assert.deepEqual(a.take(), [{ t: "ack", id: 9, n: 2 }]);
  h.core.closed(c);
  b.take();
  await say(a, h.core, "p", 10, "again");
  assert.deepEqual(a.take(), [{ t: "ack", id: 10, n: 1 }]);
});

test("party: the {t:'party'} frame replaces the list; self is excluded; at most 20 UUIDs", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { hello: { party: [B] } });
  const b = h.join(B, "Bob", { hello: { party: [A] } });
  h.core.message(a, JSON.stringify({ t: "party", m: [A, C] }));
  a.take(); b.take();
  await say(a, h.core, "p", 1, "x");
  assert.deepEqual(a.take(), [{ t: "ack", id: 1, n: 0 }]);
  assert.deepEqual(a.deserializeAttachment().party, [C]);
  const many = Array.from({ length: 25 }, (_, i) => "e" + (i + 1).toString(16).padStart(31, "0"));
  h.core.message(a, JSON.stringify({ t: "party", m: many }));
  assert.equal(a.deserializeAttachment().party.length, 20);
  h.core.message(a, JSON.stringify({ t: "party", m: ["AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA".replace(/A/g, "B")] }));
  assert.deepEqual(a.deserializeAttachment().party, [B], "dashed upper-case input is normalized");
});

test("global: reaches only players with Global on, never the sender; Global off gets err off", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { hello: { global: true } });
  const b = h.join(B, "Bob", { hello: { global: true } });
  const c = h.join(C, "Carol", { hello: { global: false } });
  const d = h.join(D, "Dave");
  for (const s of [a, b, c, d]) s.take();
  await say(a, h.core, "g", 4, "hello everyone");
  assert.deepEqual(b.take(), [{ t: "msg", ch: "g", uuid: A, name: "Alice", text: "hello everyone", ts: T }]);
  assert.deepEqual(c.take(), []);
  assert.deepEqual(d.take(), []);
  assert.deepEqual(a.take(), [{ t: "ack", id: 4, n: 1 }]);
  await say(c, h.core, "g", 5, "can I talk?");
  assert.deepEqual(c.take(), [{ t: "err", id: 5, code: "off" }]);
  assert.deepEqual(a.take(), []);
  h.core.message(c, JSON.stringify({ t: "global", on: true }));
  await say(a, h.core, "g", 6, "welcome carol");
  assert.equal(frames(c, "msg").length, 1);
  assert.deepEqual(a.take(), [{ t: "ack", id: 6, n: 2 }]);
  h.core.message(b, JSON.stringify({ t: "global", on: false }));
  b.take(); c.take();
  await say(a, h.core, "g", 7, "who is left");
  assert.deepEqual(b.take(), []);
  assert.deepEqual(a.take(), [{ t: "ack", id: 7, n: 1 }]);
});

test("names and UUIDs come from the ticket, never the frame", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { hello: { party: [B] } });
  const b = h.join(B, "Bob", { hello: { party: [A] } });
  b.take();
  h.core.message(a, JSON.stringify({ t: "say", ch: "p", id: 1, text: "hi", uuid: C, name: "Notch" }));
  await Promise.resolve();
  const [m] = frames(b, "msg");
  assert.equal(m.uuid, A);
  assert.equal(m.name, "Alice");
});

test("text is cleaned server-side; text that cleans to nothing is err bad", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { hello: { party: [B], global: true } });
  const b = h.join(B, "Bob", { hello: { party: [A], global: true } });
  a.take(); b.take();
  await say(a, h.core, "p", 1, "§chi​  there‮");
  assert.equal(frames(b, "msg")[0].text, "chi there");
  await say(a, h.core, "p", 2, "§​ ");
  assert.deepEqual(a.take().at(-1), { t: "err", id: 2, code: "bad" });
  await say(a, h.core, "p", 3, "x".repeat(101));
  assert.deepEqual(a.take().at(-1), { t: "err", id: 3, code: "bad" });
});

test("global only: links are err link and profanity is err filter; party allows both", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { hello: { party: [B], global: true } });
  const b = h.join(B, "Bob", { hello: { party: [A], global: true } });
  a.take(); b.take();
  await say(a, h.core, "g", 1, "join scam.gg");
  assert.deepEqual(a.take(), [{ t: "err", id: 1, code: "link" }]);
  await say(a, h.core, "g", 2, "fuck this");
  assert.deepEqual(a.take(), [{ t: "err", id: 2, code: "filter" }]);
  await say(a, h.core, "g", 3, "discord.gg/abc");
  assert.deepEqual(a.take(), [{ t: "err", id: 3, code: "link" }]);
  assert.deepEqual(b.take(), []);
  await say(a, h.core, "p", 4, "my server is mc.example.net");
  assert.equal(frames(b, "msg").length, 1);
});

test("characters 1.8.9 draws at width 0 cannot hide a link or a filtered word on Global; Party gets them removed", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { hello: { party: [B], global: true } });
  const b = h.join(B, "Bob", { hello: { party: [A], global: true } });
  a.take(); b.take();
  let id = 1;
  for (const v of CLEANING.vectors) {
    const gid = id++;
    await say(a, h.core, "g", gid, v.input);
    if (v.check === null) {
      assert.deepEqual(b.take().map((f) => f.text), [v.global], `global delivered: ${v.about}`);
      assert.deepEqual(a.take(), [{ t: "ack", id: gid, n: 1 }], v.about);
    } else {
      assert.deepEqual(a.take(), [{ t: "err", id: gid, code: v.check }], `global: ${v.about}`);
      assert.deepEqual(b.take(), [], `global not delivered: ${v.about}`);
    }
    h.clock.t += 2_000; // refill the Global bucket
    const pid = id++;
    await say(a, h.core, "p", pid, v.input);
    if (v.party === null) {
      assert.deepEqual(a.take(), [{ t: "err", id: pid, code: "bad" }], `party: ${v.about}`);
      assert.deepEqual(b.take(), []);
    } else {
      assert.deepEqual(b.take().map((f) => f.text), [v.party], `party delivered: ${v.about}`);
      assert.deepEqual(a.take(), [{ t: "ack", id: pid, n: 1 }], v.about);
    }
  }
});

test("one socket per UUID: a newer connection closes the older with 4009 and takes over routing", async () => {
  const h = makeHub();
  const a1 = h.join(A, "Alice", { hello: { party: [B] } });
  const b = h.join(B, "Bob", { hello: { party: [A] } });
  const a2 = h.join(A, "Alice", { hello: { party: [B] } });
  assert.equal(a1.closed.code, 4009);
  assert.equal(a2.closed, null);
  b.take();
  await say(b, h.core, "p", 1, "which one?");
  assert.equal(frames(a2, "msg").length, 1);
  assert.equal(frames(a1, "msg").length, 0);
  // the old socket's late close event must not unregister the new one
  h.core.closed(a1);
  await say(b, h.core, "p", 2, "still there?");
  assert.equal(frames(a2, "msg").length, 2);
  assert.deepEqual(b.take().at(-1), { t: "ack", id: 2, n: 1 });
});

test("expired ticket: any frame after exp closes 4001 and does nothing; expired recipients are skipped and closed", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { exp: T + 1000, hello: { party: [B] } });
  const b = h.join(B, "Bob", { exp: T + 5000, hello: { party: [A] } });
  a.take(); b.take();
  h.clock.t = T + 1000;
  await say(a, h.core, "p", 1, "late");
  assert.equal(a.closed.code, 4001);
  assert.deepEqual(b.take(), []);
  const c = h.join(C, "Carol", { hello: { party: [B] } });
  h.core.message(b, JSON.stringify({ t: "party", m: [C] }));
  h.clock.t = T + 6000;
  await say(c, h.core, "p", 2, "hello bob");
  assert.equal(b.closed.code, 4001);
  assert.deepEqual(frames(b, "msg"), []);
  assert.deepEqual(c.take().at(-1), { t: "ack", id: 2, n: 0 });
});

test("frames over 1024 bytes close with 1009; 1024 bytes does not", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice");
  a.take();
  await h.core.message(a, "x".repeat(1024));
  assert.equal(a.closed, null);
  assert.deepEqual(a.take(), [{ t: "err", code: "bad" }]);
  await h.core.message(a, "é".repeat(513)); // 1026 UTF-8 bytes, 513 UTF-16 units
  assert.equal(a.closed.code, 1009);
  const b = h.join(B, "Bob");
  await h.core.message(b, new ArrayBuffer(2048));
  assert.equal(b.closed.code, 1009);
});

test("malformed and binary frames are err bad and keep the socket open", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice");
  a.take();
  await h.core.message(a, "not json");
  await h.core.message(a, JSON.stringify({ t: "say", ch: "z", id: 1, text: "x" }));
  await h.core.message(a, new Uint8Array([1, 2, 3]).buffer);
  assert.deepEqual(a.take(), [{ t: "err", code: "bad" }, { t: "err", code: "bad" }, { t: "err", code: "bad" }]);
  assert.equal(a.closed, null);
});

test("rate: party burst 8 then err rate (with id); a sustained flood closes with 1008", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { hello: { party: [B] } });
  const b = h.join(B, "Bob", { hello: { party: [A] } });
  a.take(); b.take();
  for (let i = 1; i <= 8; i++) await say(a, h.core, "p", i, "spam " + i);
  assert.equal(frames(a, "ack").length, 8);
  await say(a, h.core, "p", 9, "too fast");
  assert.deepEqual(a.take().at(-1), { t: "err", id: 9, code: "rate" });
  assert.equal(frames(b, "msg").length, 8);
  for (let i = 10; i < 29; i++) await say(a, h.core, "p", i, "x"); // rate errors 2..20
  assert.equal(a.closed, null);
  await say(a, h.core, "p", 29, "x"); // rate error 21 inside 10 s
  assert.equal(a.closed.code, 1008);
});

test("rate: global burst 5; other frames burst 10", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { hello: { global: true } });
  a.take();
  for (let i = 1; i <= 5; i++) await say(a, h.core, "g", i, "hi " + i);
  await say(a, h.core, "g", 6, "hi 6");
  assert.deepEqual(a.take().at(-1), { t: "err", id: 6, code: "rate" });
  const b = h.join(B, "Bob");
  b.take();
  for (let i = 0; i < 10; i++) h.core.message(b, JSON.stringify({ t: "global", on: true }));
  assert.deepEqual(b.take(), []);
  h.core.message(b, JSON.stringify({ t: "global", on: true }));
  assert.deepEqual(b.take(), [{ t: "err", code: "rate" }]);
});

test("a recipient whose send throws is not counted", async () => {
  const h = makeHub();
  const a = h.join(A, "Alice", { hello: { party: [B, C] } });
  const b = h.join(B, "Bob", { hello: { party: [A] } });
  h.join(C, "Carol", { hello: { party: [A] } });
  b.failSend = true;
  a.take();
  await say(a, h.core, "p", 1, "hi");
  assert.deepEqual(a.take(), [{ t: "ack", id: 1, n: 1 }]);
});

test("hibernation: a fresh HubCore rebuilds routing from the sockets' attachments", async () => {
  const db = new DatabaseSync(":memory:");
  const list = [];
  const clock = { t: T };
  const h1 = makeHub({ db, list, clock });
  const a = h1.join(A, "Alice", { hello: { party: [B], global: true } });
  const b = h1.join(B, "Bob", { hello: { party: [A], global: true } });
  const stale = h1.join(C, "Carol");
  stale.readyState = 3; // closed but still listed
  const h2 = makeHub({ db, list, clock });
  a.take(); b.take();
  await say(a, h2.core, "p", 1, "after wake");
  assert.deepEqual(b.take(), [{ t: "msg", ch: "p", uuid: A, name: "Alice", text: "after wake", ts: T }]);
  assert.deepEqual(a.take(), [{ t: "ack", id: 1, n: 1 }]);
  await say(b, h2.core, "g", 2, "global after wake");
  assert.deepEqual(b.take(), [{ t: "ack", id: 2, n: 1 }]);
});

test("hibernation: rate buckets persist in the attachment across a wake", async () => {
  const list = [];
  const db = new DatabaseSync(":memory:");
  const h1 = makeHub({ db, list });
  const a = h1.join(A, "Alice", { hello: { party: [B] } });
  for (let i = 1; i <= 8; i++) await say(a, h1.core, "p", i, "x");
  const h2 = makeHub({ db, list });
  a.take();
  await say(a, h2.core, "p", 9, "x");
  assert.deepEqual(a.take(), [{ t: "err", id: 9, code: "rate" }]);
});

test("parseOwners: comma list, dashes stripped, lower-cased, invalid entries dropped, empty means nobody", () => {
  assert.deepEqual([...parseOwners("")], []);
  assert.deepEqual([...parseOwners(undefined)], []);
  assert.deepEqual([...parseOwners(" 0000000F-0000-0000-0000-000000000000 , junk,, " + B)].sort(),
    ["0000000f000000000000000000000000", B].sort());
});

test("admin: non-owners get err notowner for every op and nothing changes", async () => {
  const h = makeHub({ owners: "", profiles: { griefer_1: { uuid: D, name: "Griefer_1" } } });
  const a = h.join(A, "Alice");
  a.take();
  for (const f of [
    { t: "admin", op: "ban", name: "Griefer_1", hours: 1 },
    { t: "admin", op: "unban", name: "Griefer_1" },
    { t: "admin", op: "kill", on: true },
  ]) await h.core.message(a, JSON.stringify(f));
  assert.deepEqual(a.take(), [{ t: "err", code: "notowner" }, { t: "err", code: "notowner" }, { t: "err", code: "notowner" }]);
  assert.equal(h.core.isBanned(D), false);
  assert.equal(h.core.refusal(B), null);
  assert.deepEqual(h.lookups, []);
});

test("admin ban: resolves a connected name (any case), sends err banned, closes 4003, refuses reconnects", async () => {
  const h = makeHub({ owners: O.toUpperCase() });
  const o = h.join(O, "Owner");
  const g = h.join(D, "Griefer_1");
  o.take(); g.take();
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "griefer_1", hours: 24 }));
  assert.deepEqual(g.take(), [{ t: "err", code: "banned" }]);
  assert.equal(g.closed.code, 4003);
  assert.deepEqual(o.take(), [{ t: "admin", ok: true, text: "Banned Griefer_1 for 24 h." }]);
  assert.deepEqual(h.lookups, [], "no Mojang lookup for a connected name");
  assert.equal(h.core.isBanned(D), true);
  assert.equal(h.core.refusal(D), "banned");
  const rows = h.db.prepare("SELECT uuid, until FROM bans").all();
  assert.deepEqual(rows.map((r) => ({ ...r })), [{ uuid: D, until: T + 24 * 3600 * 1000 }]);
  h.clock.t = T + 24 * 3600 * 1000;
  assert.equal(h.core.isBanned(D), false, "a timed ban expires");
  assert.equal(h.core.refusal(D), null);
});

test("admin ban: an offline name resolves through Mojang; no hours means permanent", async () => {
  const h = makeHub({ owners: O, profiles: { griefer_1: { uuid: D, name: "Griefer_1" } } });
  const o = h.join(O, "Owner");
  o.take();
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "Griefer_1" }));
  assert.deepEqual(h.lookups, ["Griefer_1"]);
  assert.deepEqual(o.take(), [{ t: "admin", ok: true, text: "Banned Griefer_1 permanently." }]);
  h.clock.t = T + 10 * 365 * 24 * 3600 * 1000;
  assert.equal(h.core.isBanned(D), true);
});

test("admin ban: unknown names, Mojang failures and owners are refused with ok:false", async () => {
  const h = makeHub({ owners: `${O},${B}` });
  const o = h.join(O, "Owner");
  h.join(B, "OtherOwner");
  o.take();
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "Ghost" }));
  assert.deepEqual(o.take(), [{ t: "admin", ok: false, text: "No player named Ghost." }]);
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "OtherOwner" }));
  assert.deepEqual(o.take(), [{ t: "admin", ok: false, text: "Owners cannot be banned." }]);
  const h2 = makeHub({ owners: O, lookupThrows: true });
  const o2 = h2.join(O, "Owner");
  o2.take();
  await h2.core.message(o2, JSON.stringify({ t: "admin", op: "ban", name: "Someone" }));
  assert.deepEqual(o2.take(), [{ t: "admin", ok: false, text: "Mojang lookup failed (Mojang may refuse the relay). Ban them while they are online." }]);
});

test("admin unban: lifts the ban; unbanning someone not banned says so", async () => {
  const h = makeHub({ owners: O, profiles: { griefer_1: { uuid: D, name: "Griefer_1" } } });
  const o = h.join(O, "Owner");
  o.take();
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "Griefer_1" }));
  await h.core.message(o, JSON.stringify({ t: "admin", op: "unban", name: "griefer_1" }));
  await h.core.message(o, JSON.stringify({ t: "admin", op: "unban", name: "Griefer_1" }));
  assert.deepEqual(o.take(), [
    { t: "admin", ok: true, text: "Banned Griefer_1 permanently." },
    { t: "admin", ok: true, text: "Unbanned Griefer_1." },
    { t: "admin", ok: true, text: "Griefer_1 was not banned." },
  ]);
  assert.equal(h.core.isBanned(D), false);
  assert.deepEqual(h.lookups, ["Griefer_1", "Griefer_1"],
    "the offline ban asked Mojang; unban asked only when no ban row had the name (the second unban)");
});

test("admin unban: a name in the bans table (any case) is unbanned with no Mojang call, even when Mojang fails", async () => {
  const h = makeHub({ owners: O.toUpperCase(), lookupThrows: true });
  const o = h.join(O, "Owner");
  const g = h.join(D, "Griefer_1");
  o.take(); g.take();
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "griefer_1" }));
  assert.equal(g.closed.code, 4003);
  h.core.closed(g);
  h.list.splice(h.list.indexOf(g), 1);
  const rows = h.db.prepare("SELECT uuid, name FROM bans").all().map((r) => ({ ...r }));
  assert.deepEqual(rows, [{ uuid: D, name: "Griefer_1" }], "the ban row keeps the name");
  await h.core.message(o, JSON.stringify({ t: "admin", op: "unban", name: "GRIEFER_1" }));
  assert.deepEqual(h.lookups, [], "no Mojang lookup for ban (connected) or an unban the table answers");
  await h.core.message(o, JSON.stringify({ t: "admin", op: "unban", name: "Nobody" }));
  assert.deepEqual(o.take(), [
    { t: "admin", ok: true, text: "Banned Griefer_1 permanently." },
    { t: "admin", ok: true, text: "Unbanned Griefer_1." },
    // No row: the fallback lookup ran and Mojang failed, so the relay cannot say whether that name's owner is banned.
    { t: "admin", ok: false, text: "No ban under Nobody, and the Mojang lookup failed (Mojang may refuse the relay)." },
  ]);
  assert.deepEqual(h.lookups, ["Nobody"]);
  assert.equal(h.core.isBanned(D), false);
  assert.equal(h.core.refusal(D), null);
});

// code-1 O1: a ban row follows the player's current name. The relay learns it, signed by Mojang, when the banned
// player's sign-in is refused (core.isBanned(uuid, name) from /auth/finish); unban also falls back to resolve().
test("admin unban: a renamed player is found under the signed name from their refused sign-in, with no Mojang call", async () => {
  const h = makeHub({ owners: O, lookupThrows: true });
  const o = h.join(O, "Owner");
  const g = h.join(D, "Griefer_1");
  o.take(); g.take();
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "Griefer_1" }));
  h.core.closed(g);
  h.list.splice(h.list.indexOf(g), 1);
  assert.equal(h.core.isBanned(D, "NewName"), true, "the refused sign-in, under the new name");
  assert.deepEqual(h.db.prepare("SELECT uuid, name FROM bans").all().map((r) => ({ ...r })), [{ uuid: D, name: "NewName" }]);
  await h.core.message(o, JSON.stringify({ t: "admin", op: "unban", name: "newname" }));
  assert.deepEqual(o.take().at(-1), { t: "admin", ok: true, text: "Unbanned NewName." });
  assert.equal(h.core.isBanned(D), false);
  assert.deepEqual(h.lookups, []);
  assert.equal(h.core.isBanned(B, "Someone"), false, "a player who is not banned gets no row");
  assert.deepEqual(h.db.prepare("SELECT uuid FROM bans").all(), []);
});

test("admin unban: with no ban row under the name, resolves it (connected sockets, then Mojang) and lifts that UUID's ban", async () => {
  const h = makeHub({ owners: O, profiles: { newname: { uuid: D, name: "NewName" }, clean_1: { uuid: C, name: "Clean_1" } } });
  const o = h.join(O, "Owner");
  const g = h.join(D, "Griefer_1");
  o.take(); g.take();
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "Griefer_1" }));
  h.core.closed(g);
  h.list.splice(h.list.indexOf(g), 1);
  // Renamed to NewName but never tried to sign in since: the row still says Griefer_1.
  await h.core.message(o, JSON.stringify({ t: "admin", op: "unban", name: "Clean_1" }));
  await h.core.message(o, JSON.stringify({ t: "admin", op: "unban", name: "Ghost" }));
  assert.equal(h.core.isBanned(D), true, "another player's name lifts nothing");
  await h.core.message(o, JSON.stringify({ t: "admin", op: "unban", name: "NewName" }));
  assert.deepEqual(o.take().slice(1), [
    { t: "admin", ok: true, text: "Clean_1 was not banned." },
    { t: "admin", ok: true, text: "Ghost was not banned." },
    { t: "admin", ok: true, text: "Unbanned NewName." },
  ]);
  assert.equal(h.core.isBanned(D), false);
  assert.deepEqual(h.lookups, ["Clean_1", "Ghost", "NewName"]);
  const down = makeHub({ owners: O, lookupThrows: true });
  const o2 = down.join(O, "Owner");
  o2.take();
  await down.core.message(o2, JSON.stringify({ t: "admin", op: "unban", name: "Someone" }));
  assert.deepEqual(o2.take(), [{ t: "admin", ok: false, text: "No ban under Someone, and the Mojang lookup failed (Mojang may refuse the relay)." }]);
});

test("admin unban: once refreshed, a stale old name now held by another player lifts no ban", async () => {
  const h = makeHub({ owners: O, profiles: { foo: { uuid: B, name: "Foo" } } });
  const o = h.join(O, "Owner");
  const u = h.join(D, "Foo");
  const e = h.join(C, "Bar");
  o.take(); u.take(); e.take();
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "Foo" })); // D as Foo
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "Bar" })); // C as Bar
  for (const s of [u, e]) {
    h.core.closed(s);
    h.list.splice(h.list.indexOf(s), 1);
  }
  // C renames away from Bar; D renames Foo -> Bar and is refused: Mojang signed "Bar" for D, so C's row is stale.
  assert.equal(h.core.isBanned(D, "Bar"), true);
  const rows = h.db.prepare("SELECT uuid, name FROM bans ORDER BY uuid").all().map((r) => ({ ...r }));
  assert.deepEqual(rows, [{ uuid: C, name: null }, { uuid: D, name: "Bar" }], "a signed name belongs to one ban row");
  // Another player (B) takes Foo and is online.
  h.join(B, "Foo").take();
  await h.core.message(o, JSON.stringify({ t: "admin", op: "unban", name: "Foo" }));
  assert.deepEqual(o.take().at(-1), { t: "admin", ok: true, text: "Foo was not banned." });
  assert.equal(h.core.isBanned(D), true, "D's ban stays");
  await h.core.message(o, JSON.stringify({ t: "admin", op: "unban", name: "Bar" }));
  assert.deepEqual(o.take().at(-1), { t: "admin", ok: true, text: "Unbanned Bar." });
  assert.equal(h.core.isBanned(D), false);
  assert.equal(h.core.isBanned(C), true, "C's ban was not lifted by D's new name");
});

test("admin unban: an expired ban is reported as not banned", async () => {
  const h = makeHub({ owners: O });
  const o = h.join(O, "Owner");
  h.join(D, "Griefer_1");
  o.take();
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "Griefer_1", hours: 1 }));
  h.clock.t = T + 3600_000;
  await h.core.message(o, JSON.stringify({ t: "admin", op: "unban", name: "Griefer_1" }));
  assert.deepEqual(o.take().at(-1), { t: "admin", ok: true, text: "Griefer_1 was not banned." });
});

test("bans table migration: an existing table without the name column gains it and keeps its rows", () => {
  const db = new DatabaseSync(":memory:");
  db.exec("CREATE TABLE bans (uuid TEXT PRIMARY KEY, until INTEGER, reason TEXT)");
  db.prepare("INSERT INTO bans (uuid, until, reason) VALUES (?, ?, ?)").run(D, null, "owner");
  const h = makeHub({ db });
  const cols = db.prepare("PRAGMA table_info(bans)").all().map((c) => c.name);
  assert.deepEqual(cols, ["uuid", "until", "reason", "name"]);
  assert.equal(h.core.isBanned(D), true);
  makeHub({ db }); // a second start finds the column and changes nothing
  assert.deepEqual(db.prepare("PRAGMA table_info(bans)").all().map((c) => c.name), ["uuid", "until", "reason", "name"]);
});

test("kill switch: on closes every non-owner with 4003 and refuses new non-owner connections; off reopens", async () => {
  const db = new DatabaseSync(":memory:");
  const h = makeHub({ owners: O, db });
  const o = h.join(O, "Owner", { hello: { global: true } });
  const a = h.join(A, "Alice", { hello: { global: true } });
  const b = h.join(B, "Bob");
  o.take();
  await h.core.message(o, JSON.stringify({ t: "admin", op: "kill", on: true }));
  assert.equal(a.closed.code, 4003);
  assert.equal(b.closed.code, 4003);
  assert.equal(o.closed, null);
  assert.deepEqual(o.take(), [{ t: "admin", ok: true, text: "Kill switch on: closed 2 connections." }]);
  assert.equal(h.core.refusal(C), "kill");
  assert.equal(h.core.refusal(O), null, "owners can still connect to turn it off");
  // the flag lives in SQLite, so it survives a restart
  const after = makeHub({ owners: O, db });
  assert.equal(after.core.refusal(C), "kill");
  await h.core.message(o, JSON.stringify({ t: "admin", op: "kill", on: false }));
  assert.deepEqual(o.take(), [{ t: "admin", ok: true, text: "Kill switch off." }]);
  assert.equal(h.core.refusal(C), null);
  assert.equal(makeHub({ owners: O, db }).core.refusal(C), null);
});

test("bans persist in SQLite across a restart; nothing but bans and flags is stored", async () => {
  const db = new DatabaseSync(":memory:");
  const h = makeHub({ owners: O, db, profiles: { griefer_1: { uuid: D, name: "Griefer_1" } } });
  const o = h.join(O, "Owner", { hello: { party: [A] } });
  h.join(A, "Alice", { hello: { party: [O] } });
  await say(o, h.core, "p", 1, "a chat message that must not be stored");
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "Griefer_1", hours: 2 }));
  assert.equal(makeHub({ db }).core.isBanned(D), true);
  const tables = db.prepare("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name").all().map((r) => r.name);
  assert.deepEqual(tables, ["bans", "flags"]);
  const dump = JSON.stringify([...db.prepare("SELECT * FROM bans").all(), ...db.prepare("SELECT * FROM flags").all()]);
  assert.ok(!dump.includes("must not be stored"));
});

function fakeIo() {
  const io = { accepted: [], switched: [] };
  io.newPair = () => { const client = { side: "client" }; const server = new FakeSocket(); return [client, server]; };
  io.accept = (ws) => { io.accepted.push(ws); };
  io.switching = (client) => { io.switched.push(client); return new Response("switched", { status: 200 }); };
  return io;
}

const upgradeRequest = (headers) => new Request("https://hub/ws", { headers: { upgrade: "websocket", ...headers } });

test("upgrade: accepts with the Worker's identity headers, sends welcome, answers the switch", async () => {
  const list = [];
  const h = makeHub({ list });
  const io = fakeIo();
  io.accept = (ws) => { io.accepted.push(ws); list.push(ws); };
  const r = await h.core.handleUpgrade(upgradeRequest({ "x-uuid": A, "x-name": "Alice", "x-exp": String(T + H12) }), io);
  assert.equal(await r.text(), "switched");
  assert.equal(io.accepted.length, 1);
  assert.deepEqual(io.accepted[0].sent, [{ t: "welcome", uuid: A, name: "Alice" }]);
  assert.deepEqual(io.switched, [{ side: "client" }]);
});

test("upgrade: banned or kill is a 403 before anything is accepted; bad identity is 400", async () => {
  const h = makeHub({ owners: O, profiles: { alice: { uuid: A, name: "Alice" } } });
  const o = h.join(O, "Owner");
  await h.core.message(o, JSON.stringify({ t: "admin", op: "ban", name: "Alice", hours: 1 }));
  const io = fakeIo();
  let r = await h.core.handleUpgrade(upgradeRequest({ "x-uuid": A, "x-name": "Alice", "x-exp": String(T + H12) }), io);
  assert.equal(r.status, 403);
  assert.deepEqual(await r.json(), { code: "banned" });
  await h.core.message(o, JSON.stringify({ t: "admin", op: "kill", on: true }));
  r = await h.core.handleUpgrade(upgradeRequest({ "x-uuid": B, "x-name": "Bob", "x-exp": String(T + H12) }), io);
  assert.equal(r.status, 403);
  assert.deepEqual(await r.json(), { code: "kill" });
  for (const hdr of [
    {}, { "x-uuid": "junk", "x-name": "Bob", "x-exp": String(T + H12) },
    { "x-uuid": B, "x-name": "bad name", "x-exp": String(T + H12) },
    { "x-uuid": B, "x-name": "Bob", "x-exp": "soon" },
    { "x-uuid": B, "x-name": "Bob", "x-exp": String(T - 1) },
  ]) {
    r = await h.core.handleUpgrade(upgradeRequest(hdr), io);
    assert.equal(r.status, 400, JSON.stringify(hdr));
  }
  assert.equal(io.accepted.length, 0);
  r = await h.core.handleUpgrade(new Request("https://hub/ws", { headers: { "x-uuid": B, "x-name": "Bob", "x-exp": String(T + H12) } }), io);
  assert.equal(r.status, 426);
});

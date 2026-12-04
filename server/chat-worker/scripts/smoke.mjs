#!/usr/bin/env node
// End-to-end smoke test on a local relay (C4; TASK 2026-12-02 S5). No Cloudflare login is needed.
//
//   npm run smoke                 run the checks, then tear everything down
//   npm run smoke -- --keep       run the checks, then keep the relay running (prints CHAT_SMOKE_URL and two
//                                 ready tickets; writes test certificates for the Java smoke; Ctrl-C stops)
//   node scripts/smoke.mjs --mint <name> --url http://127.0.0.1:<port>
//                                 mint a ticket from a relay started with --keep
//
// What it does: makes a test "Mojang" key pair (scripts/fake-mojang.mjs) that signs player certificates and
// textures for the smoke players, writes .dev.vars (TOKEN_KEY, MOJANG_TEST_KEYS = that public key, MOJANG_API_URL
// = a stub for owner-ban name lookups, OWNER_UUIDS; gitignored, any existing file is restored afterwards), runs
// `wrangler dev --local` on a free port with throwaway state, and drives Node's global WebSocket clients through
// sign-in (no request may reach the stub), each refusal code, a mutual party message (delivered), a one-sided one
// (not delivered), global on/off, acks, a /ws upgrade without a ticket, and one-socket-per-UUID (4009).

import http from "node:http";
import net from "node:net";
import { spawn } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { createFakeMojang } from "./fake-mojang.mjs";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const DEV_VARS = path.join(ROOT, ".dev.vars");
const DEV_VARS_BACKUP = path.join(ROOT, ".dev.vars.smoke-backup");
const MARKER = "# written by scripts/smoke.mjs";
const RELAY_INFO = path.join(ROOT, ".wrangler", "smoke-relay.json");
const OWNER_NAME = "SmokeOwner";
const HOUR = 3600_000;

const sha1 = (s) => createHash("sha1").update(s).digest("hex");
/** The smoke's UUID for a username: deterministic, so callers can predict it. */
export const smokeUuid = (name) => sha1("cobblify-chat-smoke:" + name.toLowerCase()).slice(0, 32);

const args = process.argv.slice(2);
const argValue = (flag) => {
  const i = args.indexOf(flag);
  return i >= 0 ? args[i + 1] : undefined;
};

function log(...parts) {
  console.log("[smoke]", ...parts);
}

// ---------- auth client (what the Java ChatAuthClient does, with the fake Mojang's certificate) ----------

/** Signs name in: /auth/start, a proof (overrides replace proof fields; make(nonce) builds it outright), /auth/finish. */
async function mint(base, name, mojang, { make = null } = {}) {
  const start = await fetch(`${base}/auth/start`, { method: "POST" });
  if (start.status !== 200) return { status: start.status };
  const { nonce } = await start.json();
  const uuid = smokeUuid(name);
  const proof = make ? make(nonce, uuid) : mojang.proof({ nonce, uuid, name, now: Date.now() });
  const finish = await fetch(`${base}/auth/finish`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(proof),
  });
  const body = await finish.json().catch(() => null);
  return { status: finish.status, body };
}

if (args.includes("--mint")) {
  const name = argValue("--mint");
  const base = (argValue("--url") ?? "").replace(/\/+$/, "").replace(/^ws/, "http");
  if (!name || !base) {
    console.error("usage: node scripts/smoke.mjs --mint <name> --url http://127.0.0.1:<port>");
    process.exit(2);
  }
  let info;
  try {
    info = JSON.parse(readFileSync(RELAY_INFO, "utf8"));
  } catch {
    console.error("mint needs a relay started with --keep (.wrangler/smoke-relay.json)");
    process.exit(2);
  }
  const r = await mint(base, name, createFakeMojang({ privateKeyPem: info.mojangTestKey }));
  if (r.status !== 200) {
    console.error(`mint failed: HTTP ${r.status} ${JSON.stringify(r.body)}`);
    process.exit(1);
  }
  console.log(JSON.stringify(r.body));
  process.exit(0);
}

// ---------- local processes ----------

function freePort() {
  return new Promise((resolve, reject) => {
    const s = net.createServer();
    s.unref();
    s.on("error", reject);
    s.listen(0, "127.0.0.1", () => {
      const { port } = s.address();
      s.close(() => resolve(port));
    });
  });
}

/** Stands in for api.mojang.com's name lookup (owner bans). Every request is recorded: sign-in must make none. */
function startStubMojang() {
  const seen = [];
  const server = http.createServer((req, res) => {
    const url = new URL(req.url, "http://stub");
    seen.push(`${req.method} ${url.pathname}`);
    const send = (status, body) => {
      res.writeHead(status, { "content-type": "application/json" });
      res.end(body === undefined ? "" : JSON.stringify(body));
    };
    const m = /^\/users\/profiles\/minecraft\/([A-Za-z0-9_]{1,16})$/.exec(url.pathname);
    if (req.method === "GET" && m) return send(200, { id: smokeUuid(m[1]), name: m[1] });
    send(404, { error: "not found" });
  });
  return new Promise((resolve) => server.listen(0, "127.0.0.1", () => resolve({ server, port: server.address().port, seen })));
}

function writeDevVars(stubPort, mojang) {
  let backedUp = false;
  if (existsSync(DEV_VARS) && !readFileSync(DEV_VARS, "utf8").startsWith(MARKER)) {
    renameSync(DEV_VARS, DEV_VARS_BACKUP);
    backedUp = true;
  }
  writeFileSync(
    DEV_VARS,
    [
      `${MARKER}; local dev only, never deployed, removed on exit`,
      `TOKEN_KEY=dev-only-smoke-${randomBytes(24).toString("hex")}`,
      `MOJANG_TEST_KEYS=${mojang.publicKeyB64}`,
      `MOJANG_API_URL=http://127.0.0.1:${stubPort}`,
      `OWNER_UUIDS=${smokeUuid(OWNER_NAME)}`,
      "",
    ].join("\n"),
    { mode: 0o600 },
  );
  return () => {
    rmSync(DEV_VARS, { force: true });
    if (backedUp) renameSync(DEV_VARS_BACKUP, DEV_VARS);
  };
}

function startWrangler(port, inspectorPort, persistTo) {
  const bin = path.join(ROOT, "node_modules", ".bin", process.platform === "win32" ? "wrangler.cmd" : "wrangler");
  const child = spawn(
    bin,
    [
      "dev", "--local", "--ip", "127.0.0.1", "--port", String(port), "--inspector-port", String(inspectorPort),
      "--persist-to", persistTo, "--show-interactive-dev-session=false",
    ],
    {
      cwd: ROOT,
      env: { ...process.env, WRANGLER_SEND_METRICS: "false", NO_COLOR: "1", FORCE_COLOR: "0" },
      stdio: ["ignore", "pipe", "pipe"],
      detached: process.platform !== "win32",
      shell: process.platform === "win32",
    },
  );
  let output = "";
  child.stdout.on("data", (d) => { output += d; });
  child.stderr.on("data", (d) => { output += d; });
  return { child, output: () => output };
}

async function stopWrangler(w) {
  if (!w || w.child.exitCode !== null) return;
  const exited = new Promise((resolve) => w.child.once("exit", resolve));
  const signal = (sig) => {
    try {
      if (process.platform === "win32") w.child.kill(sig);
      else process.kill(-w.child.pid, sig);
    } catch {
      // gone
    }
  };
  signal("SIGTERM");
  const timer = setTimeout(() => signal("SIGKILL"), 5000);
  await exited;
  clearTimeout(timer);
}

async function waitHealthy(base, w, ms = 90_000) {
  const deadline = Date.now() + ms;
  while (Date.now() < deadline) {
    if (w.child.exitCode !== null) throw new Error(`wrangler dev exited (${w.child.exitCode})`);
    try {
      const r = await fetch(`${base}/health`);
      if (r.status === 200) return;
    } catch {
      // not up yet
    }
    await sleep(250);
  }
  throw new Error("wrangler dev did not become healthy in time");
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// ---------- WebSocket clients ----------

class Client {
  constructor(label, wsUrl, ticket) {
    this.label = label;
    this.frames = [];
    this.waiters = [];
    this.closeCode = null;
    this.ws = new WebSocket(wsUrl, { headers: { Authorization: `Bearer ${ticket}` } });
    this.ws.addEventListener("message", (e) => {
      this.frames.push(JSON.parse(String(e.data)));
      this.wake();
    });
    this.ws.addEventListener("close", (e) => {
      this.closeCode = e.code;
      this.wake();
    });
  }

  wake() {
    for (const w of [...this.waiters]) w();
  }

  send(frame) {
    this.ws.send(typeof frame === "string" ? frame : JSON.stringify(frame));
  }

  /** Resolves (and removes) the first received frame matching pred. */
  next(pred, what, ms = 5000) {
    return new Promise((resolve, reject) => {
      const check = () => {
        const i = this.frames.findIndex(pred);
        if (i >= 0) {
          done();
          resolve(this.frames.splice(i, 1)[0]);
        } else if (this.closeCode !== null) {
          done();
          reject(new Error(`${this.label}: closed ${this.closeCode} while waiting for ${what}`));
        }
      };
      const timer = setTimeout(() => {
        done();
        reject(new Error(`${this.label}: timed out waiting for ${what}; got ${JSON.stringify(this.frames)}`));
      }, ms);
      const done = () => {
        clearTimeout(timer);
        this.waiters = this.waiters.filter((w) => w !== check);
      };
      this.waiters.push(check);
      check();
    });
  }

  closed(ms = 5000) {
    return new Promise((resolve, reject) => {
      if (this.closeCode !== null) return resolve(this.closeCode);
      const timer = setTimeout(() => reject(new Error(`${this.label}: not closed`)), ms);
      this.ws.addEventListener("close", (e) => { clearTimeout(timer); resolve(e.code); });
    });
  }

  /** A malformed frame always answers err bad, so its reply proves every earlier frame was handled. */
  async barrier() {
    this.send("sync");
    await this.next((f) => f.t === "err" && f.code === "bad" && f.id === undefined, "barrier");
  }

  end() {
    try {
      this.ws.close(1000, "done");
    } catch {
      // closed
    }
  }
}

function rawUpgradeStatus(port, headers = {}) {
  return new Promise((resolve, reject) => {
    const req = http.request({
      host: "127.0.0.1", port, path: "/ws", method: "GET",
      headers: {
        Connection: "Upgrade", Upgrade: "websocket", "Sec-WebSocket-Version": "13",
        "Sec-WebSocket-Key": randomBytes(16).toString("base64"), ...headers,
      },
    });
    req.on("response", (res) => { res.resume(); resolve(res.statusCode); });
    req.on("upgrade", (res, socket) => { socket.destroy(); resolve(101); });
    req.on("error", reject);
    req.end();
  });
}

function check(cond, message) {
  if (!cond) throw new Error(message);
  log("ok -", message);
}

// ---------- the checks ----------

async function runChecks(base, port, stub, mojang) {
  const wsUrl = `ws://127.0.0.1:${port}/ws`;

  const alice = await mint(base, "SmokeAlice", mojang);
  check(alice.status === 200 && alice.body.uuid === smokeUuid("SmokeAlice") && alice.body.name === "SmokeAlice",
    "auth: a Mojang-signed proof gets a ticket naming the certificate's UUID and the textures' name");
  check(alice.body.ttl > 11 * HOUR && alice.body.ttl <= 12 * HOUR && Number.isSafeInteger(alice.body.exp),
    "auth: /auth/finish reports the ticket's ttl (12 h at most)");
  const bob = await mint(base, "SmokeBob", mojang);
  const carol = await mint(base, "SmokeCarol", mojang);
  check(bob.status === 200 && carol.status === 200, "auth: two more players sign in");
  // The stub sees only MOJANG_API_URL requests; routes.test.mjs proves no fetch of any URL during sign-in.
  check(stub.seen.length === 0, "auth: no request reached the MOJANG_API_URL stub during sign-in (all URLs: routes.test.mjs)");

  const other = createFakeMojang();
  const refused = async (code, make) => {
    const r = await mint(base, "SmokeRefused", mojang, { make });
    check(r.status === 401 && r.body?.code === code, `auth: ${code} is refused with 401 {code:"${code}"}`);
  };
  const now = () => Date.now();
  await refused("key-expired", (nonce, uuid) =>
    mojang.proof({ nonce, uuid, name: "SmokeRefused", now: now(), cert: mojang.issueCertificate(uuid, { keyExpires: now() - 1000 }) }));
  await refused("key", (nonce, uuid) =>
    mojang.proof({ nonce, uuid, name: "SmokeRefused", now: now(), cert: other.issueCertificate(uuid, { keyExpires: now() + HOUR }) }));
  await refused("sig", (nonce, uuid) =>
    ({ ...mojang.proof({ nonce, uuid, name: "SmokeRefused", now: now() }), sig: mojang.proof({ nonce: "00.1.x", uuid, name: "x", now: now() }).sig }));
  await refused("profile", (nonce, uuid) =>
    mojang.proof({ nonce, uuid, name: "SmokeRefused", now: now(), textures: mojang.signTextures({ profileId: smokeUuid("SmokeBob"), profileName: "SmokeBob", timestamp: now() }) }));
  check(stub.seen.length === 0, "auth: still no request to the MOJANG_API_URL stub after the refusals");
  check((await rawUpgradeStatus(port)) === 401, "ws: an upgrade without a ticket is 401");
  check((await rawUpgradeStatus(port, { Authorization: "Bearer junk.junk" })) === 401, "ws: an upgrade with a bad ticket is 401");

  const A = new Client("alice", wsUrl, alice.body.ticket);
  const B = new Client("bob", wsUrl, bob.body.ticket);
  const C = new Client("carol", wsUrl, carol.body.ticket);
  const clients = [A, B, C];
  try {
    const wa = await A.next((f) => f.t === "welcome", "welcome");
    check(wa.uuid === alice.body.uuid && wa.name === "SmokeAlice", "ws: welcome names the ticket's identity");
    await B.next((f) => f.t === "welcome", "welcome");
    await C.next((f) => f.t === "welcome", "welcome");

    // Alice lists Bob and Carol; Bob lists Alice (mutual); Carol lists nobody (one-sided from Alice).
    A.send({ t: "hello", party: [bob.body.uuid, carol.body.uuid], global: true });
    B.send({ t: "hello", party: [alice.body.uuid], global: true });
    C.send({ t: "hello", party: [], global: false });
    await Promise.all(clients.map((c) => c.barrier()));

    A.send({ t: "say", ch: "p", id: 1, text: "hello §cparty" });
    const pm = await B.next((f) => f.t === "msg", "party msg");
    check(pm.ch === "p" && pm.uuid === alice.body.uuid && pm.name === "SmokeAlice" && pm.text === "hello cparty",
      "party: the mutual partymate gets the cleaned message with the sender's ticket identity");
    const ack1 = await A.next((f) => f.t === "ack" && f.id === 1, "ack 1");
    check(ack1.n === 1, "party: ack counts only the mutual partymate (n=1)");
    await C.barrier();
    check(!C.frames.some((f) => f.t === "msg"), "party: the one-sided member gets nothing");

    C.send({ t: "say", ch: "p", id: 2, text: "anyone?" });
    check((await C.next((f) => f.t === "ack" && f.id === 2, "ack 2")).n === 0, "party: a sender with no mutual partymates gets ack n=0");

    B.send({ t: "say", ch: "g", id: 3, text: "hello global" });
    const gm = await A.next((f) => f.t === "msg", "global msg");
    check(gm.ch === "g" && gm.name === "SmokeBob" && gm.text === "hello global", "global: a player with Global on gets it");
    check((await B.next((f) => f.t === "ack" && f.id === 3, "ack 3")).n === 1, "global: ack n=1 (Carol has Global off)");
    await C.barrier();
    check(!C.frames.some((f) => f.t === "msg"), "global: a player with Global off gets nothing");
    C.send({ t: "say", ch: "g", id: 4, text: "me too" });
    check((await C.next((f) => f.t === "err" && f.id === 4, "err 4")).code === "off", "global: sending with Global off is err off");
    B.send({ t: "say", ch: "g", id: 5, text: "see scam.gg" });
    check((await B.next((f) => f.t === "err" && f.id === 5, "err 5")).code === "link", "global: a link is err link");

    const B2 = new Client("bob-2", wsUrl, bob.body.ticket);
    clients.push(B2);
    await B2.next((f) => f.t === "welcome", "welcome");
    check((await B.closed()) === 4009, "ws: a second socket for the same UUID closes the first with 4009");

    // Owner tools: ban a connected player, then unban by name from the bans table, with no Mojang lookup.
    const owner = await mint(base, OWNER_NAME, mojang);
    const O = new Client("owner", wsUrl, owner.body.ticket);
    clients.push(O);
    await O.next((f) => f.t === "welcome", "welcome");
    O.send({ t: "admin", op: "ban", name: "smokecarol", hours: 1 });
    check((await O.next((f) => f.t === "admin", "ban reply")).text === "Banned SmokeCarol for 1 h.", "owner: ban a connected player");
    check((await C.closed()) === 4003, "owner: the banned player is closed with 4003");
    O.send({ t: "admin", op: "unban", name: "SMOKECAROL" });
    check((await O.next((f) => f.t === "admin", "unban reply")).text === "Unbanned SmokeCarol.",
      "owner: unban resolves the name from the bans table");
    check(stub.seen.length === 0, "owner: ban and unban made no Mojang lookup");
  } finally {
    for (const c of clients) c.end();
  }
}

// ---------- main ----------

const keep = args.includes("--keep");
let stub = null;
let wrangler = null;
let restoreDevVars = null;
let persistTo = null;
let tornDown = false;

async function teardown() {
  if (tornDown) return;
  tornDown = true;
  await stopWrangler(wrangler);
  if (stub) await new Promise((r) => stub.server.close(r));
  if (restoreDevVars) restoreDevVars();
  if (persistTo) rmSync(persistTo, { recursive: true, force: true });
  rmSync(RELAY_INFO, { force: true });
}

for (const sig of ["SIGINT", "SIGTERM"]) {
  process.on(sig, () => {
    teardown().finally(() => process.exit(keep ? 0 : 130));
  });
}

let exitCode = 0;
try {
  const mojang = createFakeMojang();
  stub = await startStubMojang();
  restoreDevVars = writeDevVars(stub.port, mojang);
  persistTo = mkdtempSync(path.join(tmpdir(), "cobblify-chat-smoke-"));
  const port = await freePort();
  const inspectorPort = await freePort();
  const base = `http://127.0.0.1:${port}`;
  wrangler = startWrangler(port, inspectorPort, persistTo);
  log(`test Mojang key made; stub name lookup on 127.0.0.1:${stub.port}; wrangler dev --local on ${base}`);
  try {
    await waitHealthy(base, wrangler);
  } catch (e) {
    console.error(wrangler.output());
    throw e;
  }
  await runChecks(base, port, stub, mojang);
  log("PASS");
  if (keep) {
    const a = await mint(base, "SmokeAlice", mojang);
    const b = await mint(base, "SmokeBob", mojang);
    // Test certificates (signed by the test "Mojang" key) and signed profiles for the Java smoke, which builds its
    // proof with PlayerKeys from these. Textures are fresh for 1 h: restart the relay after that.
    const player = (name) => {
      const uuid = smokeUuid(name);
      const cert = mojang.issueCertificate(uuid, { keyExpires: Date.now() + 47 * HOUR });
      return { uuid, name, certificate: cert.response, profile: mojang.profileResponse(uuid, name, Date.now()) };
    };
    const info = {
      url: base,
      chatSmokeUrl: `ws://127.0.0.1:${port}`,
      tickets: { SmokeAlice: a.body, SmokeBob: b.body },
      owner: { name: OWNER_NAME, uuid: smokeUuid(OWNER_NAME) },
      mojangTestPublicKeys: [mojang.publicKeyB64],
      mojangTestKey: mojang.privateKeyPem,
      players: { SmokeJava: player("SmokeJava"), SmokeEarly: player("SmokeEarly") },
    };
    mkdirSync(path.join(ROOT, ".wrangler"), { recursive: true });
    writeFileSync(RELAY_INFO, JSON.stringify(info, null, 2) + "\n", { mode: 0o600 });
    console.log(`
Local relay is running (Ctrl-C stops it and cleans up).
  HTTP:           ${base}   (WebSocket: ws://127.0.0.1:${port}/ws)
  CHAT_SMOKE_URL=ws://127.0.0.1:${port}
  Tickets (12 h): CHAT_SMOKE_TICKET_A=${a.body.ticket}
                  CHAT_SMOKE_TICKET_B=${b.body.ticket}
  Mint more:      node scripts/smoke.mjs --mint <name> --url ${base}
                  (any name; UUID = first 32 hex of sha1("cobblify-chat-smoke:" + lower-case name);
                   the test "Mojang" key signs its certificate and textures)
  Java smoke:     test certificates for SmokeJava and SmokeEarly (textures fresh for 1 h)
  Owner:          ${OWNER_NAME} (${smokeUuid(OWNER_NAME)}) may use admin frames
  Written to:     .wrangler/smoke-relay.json (throwaway test keys; removed on exit)
  Note: at most 6 /ws upgrades per minute per UUID.`);
    await new Promise(() => {}); // until a signal
  }
} catch (e) {
  console.error("[smoke] FAIL:", e.message);
  exitCode = 1;
} finally {
  if (!keep || exitCode !== 0) {
    await teardown();
    process.exit(exitCode);
  }
}

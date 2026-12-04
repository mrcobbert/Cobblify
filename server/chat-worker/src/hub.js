// The Hub: routing and safety for every Cobblify Chat socket. Pure logic with injected sockets,
// storage, clock and Mojang lookup (owner bans of offline players only); src/index.js wraps it in the Durable Object class.
//
// State per socket lives in its hibernation attachment:
//   {uuid, name, exp, cid, since, party: [uuid...], global, buckets, rateErrs}
// An in-memory index (uuid -> session) is rebuilt from the attachments after a wake. The only
// stored data is the bans and flags tables; no chat message is ever stored.

import { parseClient, encode, normalizeUuid, validName, frameBytes, CLOSE, MAX_FRAME_BYTES } from "./protocol.js";
import { clean, checkGlobal } from "./clean.js";
import { BUCKETS, freshBuckets, take, noteRateError } from "./limits.js";

const HOUR_MS = 3600 * 1000;
const OPEN = 1;

let ownersMemo = { raw: null, set: new Set() };

/** OWNER_UUIDS: comma list; dashes stripped, lower-cased, invalid entries dropped. Empty = no owner. */
export function parseOwners(raw) {
  const key = typeof raw === "string" ? raw : "";
  if (ownersMemo.raw !== key) {
    const set = new Set();
    for (const part of key.split(",")) {
      const u = normalizeUuid(part);
      if (u) set.add(u);
    }
    ownersMemo = { raw: key, set };
  }
  return new Set(ownersMemo.set);
}

/** The identity the Worker put on the upgrade request after verifying the ticket. */
export function identityFromHeaders(headers) {
  const uuid = headers.get("x-uuid");
  const name = headers.get("x-name");
  const expText = headers.get("x-exp");
  if (normalizeUuid(uuid) !== uuid || !validName(name) || !/^\d{1,15}$/.test(expText ?? "")) return null;
  return { uuid, name, exp: Number(expText) };
}

/** bans and flags over the Durable Object SQL API (ctx.storage.sql), or anything with the same exec(). */
export class SqlStore {
  constructor(sql) {
    this.sql = sql;
    sql.exec("CREATE TABLE IF NOT EXISTS bans (uuid TEXT PRIMARY KEY, until INTEGER, reason TEXT, name TEXT)");
    // Migration: the table deployed before 2026-12-02 has no name column (unban resolves names from it).
    const cols = sql.exec("PRAGMA table_info(bans)").toArray().map((c) => c.name);
    if (!cols.includes("name")) sql.exec("ALTER TABLE bans ADD COLUMN name TEXT");
    sql.exec("CREATE TABLE IF NOT EXISTS flags (key TEXT PRIMARY KEY, value TEXT)");
  }

  isBanned(uuid, now) {
    const [row] = this.sql.exec("SELECT until FROM bans WHERE uuid = ?", uuid).toArray();
    if (!row) return false;
    if (row.until === null || row.until > now) return true;
    this.sql.exec("DELETE FROM bans WHERE uuid = ?", uuid);
    return false;
  }

  ban(uuid, until, reason, name) {
    this.sql.exec("INSERT OR REPLACE INTO bans (uuid, until, reason, name) VALUES (?, ?, ?, ?)", uuid, until, reason, name);
  }

  /**
   * Records `name` (signed by Mojang for `uuid`) as the banned player's current name. A Minecraft name belongs to one
   * account at a time, so any other row still holding it is stale: its name is cleared (that ban stays, findable by
   * the next refresh or through resolve()). No-op when `uuid` has no ban row.
   */
  renameBan(uuid, name) {
    const [row] = this.sql.exec("SELECT uuid FROM bans WHERE uuid = ?", uuid).toArray();
    if (!row) return;
    this.sql.exec("UPDATE bans SET name = NULL WHERE lower(name) = lower(?) AND uuid != ?", name, uuid);
    this.sql.exec("UPDATE bans SET name = ? WHERE uuid = ?", name, uuid);
  }

  /** The active bans recorded under this name (any case), as {uuid, name}. Expired rows are dropped on the way. */
  bannedNamed(name, now) {
    const rows = this.sql.exec("SELECT uuid, name FROM bans WHERE lower(name) = lower(?)", name).toArray();
    return rows.filter((r) => this.isBanned(r.uuid, now)).map((r) => ({ uuid: r.uuid, name: r.name }));
  }

  /** Removes the ban; true when an active ban was lifted. */
  unban(uuid, now) {
    const active = this.isBanned(uuid, now);
    this.sql.exec("DELETE FROM bans WHERE uuid = ?", uuid);
    return active;
  }

  flag(key) {
    const [row] = this.sql.exec("SELECT value FROM flags WHERE key = ?", key).toArray();
    return row ? row.value : null;
  }

  setFlag(key, value) {
    if (value === null) this.sql.exec("DELETE FROM flags WHERE key = ?", key);
    else this.sql.exec("INSERT OR REPLACE INTO flags (key, value) VALUES (?, ?)", key, value);
  }
}

function send(ws, frame) {
  try {
    ws.send(JSON.stringify(frame));
    return true;
  } catch {
    return false;
  }
}

function closeQuietly(ws, code, reason) {
  try {
    ws.close(code, reason);
  } catch {
    // already closed
  }
}

function attachmentOf(ws) {
  try {
    const att = ws.deserializeAttachment();
    return att && typeof att === "object" && normalizeUuid(att.uuid) === att.uuid && typeof att.cid === "string" ? att : null;
  } catch {
    return null;
  }
}

const isOpen = (ws) => ws.readyState === undefined || ws.readyState === OPEN;

function connectionId() {
  return [...crypto.getRandomValues(new Uint8Array(8))].map((b) => b.toString(16).padStart(2, "0")).join("");
}

export class HubCore {
  /**
   * @param {object} o
   * @param {() => Iterable<WebSocket>} o.sockets  ctx.getWebSockets()
   * @param {SqlStore} o.store
   * @param {() => Set<string>} o.owners
   * @param {() => number} [o.now]
   * @param {(name: string) => Promise<{uuid: string, name: string} | null>} o.lookupProfile  throws when Mojang fails
   */
  constructor({ sockets, store, owners, now = Date.now, lookupProfile }) {
    this.sockets = sockets;
    this.store = store;
    this.owners = owners;
    this.now = now;
    this.lookupProfile = lookupProfile;
    this.sessions = null; // uuid -> {ws, att}; built lazily so a wake rebuilds it
  }

  index() {
    if (this.sessions) return this.sessions;
    const sessions = new Map();
    for (const ws of this.sockets()) {
      if (!isOpen(ws)) continue;
      const att = attachmentOf(ws);
      if (!att) continue; // accepted a moment ago, not attached yet
      const prev = sessions.get(att.uuid);
      if (prev) {
        // Two live sockets for one UUID should not happen; keep the newer.
        const [older, newer] = (prev.att.since ?? 0) <= (att.since ?? 0) ? [prev, { ws, att }] : [{ ws, att }, prev];
        closeQuietly(older.ws, CLOSE.REPLACED, "replaced");
        sessions.set(att.uuid, newer);
        continue;
      }
      sessions.set(att.uuid, { ws, att });
    }
    this.sessions = sessions;
    return sessions;
  }

  /**
   * Whether `uuid` is banned. `name`, when given, is the name Mojang signed for `uuid` in this sign-in (/auth/finish):
   * a banned player's row takes it, so `unban <current name>` finds them after a rename (code review 1, O1).
   */
  isBanned(uuid, name) {
    const u = normalizeUuid(uuid);
    if (u === null || !this.store.isBanned(u, this.now())) return false;
    if (validName(name)) this.store.renameBan(u, name);
    return true;
  }

  /** Why a new connection for this UUID is refused ("banned" or "kill"), or null. */
  refusal(uuid) {
    if (this.isBanned(uuid)) return "banned";
    if (this.store.flag("kill") === "1" && !this.owners().has(uuid)) return "kill";
    return null;
  }

  /** The Durable Object's fetch: a WebSocket upgrade forwarded by the Worker. */
  async handleUpgrade(request, io) {
    if ((request.headers.get("upgrade") ?? "").toLowerCase() !== "websocket") {
      return new Response("expected a WebSocket upgrade", { status: 426 });
    }
    const id = identityFromHeaders(request.headers);
    if (!id || id.exp <= this.now()) return new Response("bad identity", { status: 400 });
    const why = this.refusal(id.uuid);
    if (why) return Response.json({ code: why }, { status: 403 });
    const [client, server] = io.newPair();
    io.accept(server);
    this.connect(server, id);
    return io.switching(client);
  }

  /** Registers an accepted socket. A newer connection closes the older one for the same UUID (4009). */
  connect(ws, { uuid, name, exp }) {
    const sessions = this.index();
    const old = sessions.get(uuid);
    if (old && old.ws !== ws) closeQuietly(old.ws, CLOSE.REPLACED, "replaced");
    const now = this.now();
    const att = { uuid, name, exp, cid: connectionId(), since: now, party: [], global: false, buckets: freshBuckets(now), rateErrs: [] };
    ws.serializeAttachment(att);
    sessions.set(uuid, { ws, att });
    send(ws, encode.welcome(uuid, name));
  }

  /** webSocketClose / webSocketError: forget the socket unless a newer one took its UUID. */
  closed(ws) {
    const att = attachmentOf(ws);
    if (!att) return;
    const sessions = this.index();
    const s = sessions.get(att.uuid);
    if (s && s.att.cid === att.cid) sessions.delete(att.uuid);
  }

  drop(session, code, reason) {
    const sessions = this.index();
    const s = sessions.get(session.att.uuid);
    if (s && s.att.cid === session.att.cid) sessions.delete(session.att.uuid);
    closeQuietly(session.ws, code, reason);
  }

  save(session) {
    try {
      session.ws.serializeAttachment(session.att);
    } catch {
      // the socket is gone; its close event cleans up
    }
  }

  /** webSocketMessage. Everything before the first await is synchronous, so frames never interleave mid-update. */
  async message(ws, data) {
    const sessions = this.index();
    const mine = attachmentOf(ws);
    const session = mine ? sessions.get(mine.uuid) : null;
    if (!session || session.att.cid !== mine.cid) {
      closeQuietly(ws, mine ? CLOSE.REPLACED : 1011, mine ? "replaced" : "no session");
      return;
    }
    const att = session.att;
    const now = this.now();

    if (frameBytes(data) > MAX_FRAME_BYTES) return this.drop(session, CLOSE.TOO_BIG, "frame too large");
    if (now >= att.exp) return this.drop(session, CLOSE.EXPIRED, "ticket expired");

    const frame = typeof data === "string" ? parseClient(data) : null;
    const kind = frame?.t === "say" ? (frame.ch === "p" ? "party" : "global") : "other";
    const id = frame?.t === "say" ? frame.id : undefined;
    if (!take(att.buckets[kind], BUCKETS[kind], now)) {
      const r = noteRateError(att.rateErrs, now);
      att.rateErrs = r.list;
      if (r.flood) return this.drop(session, CLOSE.FLOOD, "flood");
      this.save(session);
      send(ws, encode.err("rate", id));
      return;
    }
    this.save(session);
    if (!frame) {
      send(ws, encode.err("bad"));
      return;
    }

    switch (frame.t) {
      case "hello":
        att.party = frame.party.filter((u) => u !== att.uuid);
        att.global = frame.global;
        this.save(session);
        return;
      case "party":
        att.party = frame.m.filter((u) => u !== att.uuid);
        this.save(session);
        return;
      case "global":
        att.global = frame.on;
        this.save(session);
        return;
      case "say":
        this.say(session, frame, now);
        return;
      case "admin":
        await this.admin(session, frame);
        return;
    }
  }

  say(session, { ch, id, text: raw }, now) {
    const att = session.att;
    const text = clean(raw, ch); // what Global checks below is exactly what is delivered
    if (text === null) return void send(session.ws, encode.err("bad", id));
    if (ch === "g") {
      if (!att.global) return void send(session.ws, encode.err("off", id));
      const why = checkGlobal(text);
      if (why) return void send(session.ws, encode.err(why, id));
    }
    const sessions = this.index();
    const recipients = [];
    if (ch === "p") {
      for (const u of att.party) {
        const s = sessions.get(u);
        if (s && s.att.party.includes(att.uuid)) recipients.push(s);
      }
    } else {
      for (const s of sessions.values()) if (s.att.global && s.att.uuid !== att.uuid) recipients.push(s);
    }
    const frame = encode.msg(ch, att.uuid, att.name, text, now);
    let n = 0;
    for (const s of recipients) {
      if (now >= s.att.exp) {
        this.drop(s, CLOSE.EXPIRED, "ticket expired");
        continue;
      }
      if (send(s.ws, frame)) n++;
    }
    send(session.ws, encode.ack(id, n));
  }

  async admin(session, frame) {
    const reply = (ok, text) => send(session.ws, encode.admin(ok, text));
    const owners = this.owners();
    if (!owners.has(session.att.uuid)) return void send(session.ws, encode.err("notowner"));

    if (frame.op === "kill") {
      if (!frame.on) {
        this.store.setFlag("kill", null);
        return void reply(true, "Kill switch off.");
      }
      this.store.setFlag("kill", "1");
      let n = 0;
      for (const s of [...this.index().values()]) {
        if (owners.has(s.att.uuid)) continue;
        this.drop(s, CLOSE.REFUSED, "kill switch");
        n++;
      }
      return void reply(true, `Kill switch on: closed ${n} connection${n === 1 ? "" : "s"}.`);
    }

    if (frame.op === "unban") {
      // The bans table first, with no Mojang call: each row holds the name at ban time, or the signed current name
      // from the player's last refused sign-in. Only when no row has the name: resolve() (connected sockets, then
      // Mojang, which may refuse the relay) and lift that UUID's ban, so a renamed player is found by the new name.
      const now = this.now();
      const rows = this.store.bannedNamed(frame.name, now);
      if (rows.length > 0) {
        for (const r of rows) this.store.unban(r.uuid, now);
        return void reply(true, `Unbanned ${rows[0].name}.`);
      }
      let who;
      try {
        who = await this.resolve(frame.name);
      } catch {
        return void reply(false, `No ban under ${frame.name}, and the Mojang lookup failed (Mojang may refuse the relay).`);
      }
      if (who && this.store.unban(who.uuid, now)) return void reply(true, `Unbanned ${who.name}.`);
      return void reply(true, `${frame.name} was not banned.`);
    }

    let target;
    try {
      target = await this.resolve(frame.name);
    } catch {
      // An offline player's UUID needs Mojang's name lookup, which may refuse Cloudflare's network.
      return void reply(false, "Mojang lookup failed (Mojang may refuse the relay). Ban them while they are online.");
    }
    if (!target) return void reply(false, `No player named ${frame.name}.`);

    // ban
    if (owners.has(target.uuid)) return void reply(false, "Owners cannot be banned.");
    const until = frame.hours === undefined ? null : this.now() + frame.hours * HOUR_MS;
    this.store.ban(target.uuid, until, "owner", target.name);
    const live = this.index().get(target.uuid);
    if (live) {
      send(live.ws, encode.err("banned"));
      this.drop(live, CLOSE.REFUSED, "banned");
    }
    reply(true, frame.hours === undefined ? `Banned ${target.name} permanently.` : `Banned ${target.name} for ${frame.hours} h.`);
  }

  /** Ban targets: a connected player's name (any case) first, then Mojang. */
  async resolve(name) {
    const lower = name.toLowerCase();
    for (const s of this.index().values()) {
      if (s.att.name.toLowerCase() === lower) return { uuid: s.att.uuid, name: s.att.name };
    }
    return this.lookupProfile(name);
  }
}

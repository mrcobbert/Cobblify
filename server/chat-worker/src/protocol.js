// Cobblify Chat wire protocol: JSON text frames. The canonical shapes live in
// test/fixtures/frames.json, which the Java client's ChatProtocolTest reads as well.
//
// UUIDs are 32 lowercase hex characters without dashes everywhere (wire, tickets, attachments,
// OWNER_UUIDS). Timestamps are epoch milliseconds.

export const MAX_FRAME_BYTES = 1024;
export const MAX_PARTY = 20;
export const MAX_TEXT_CHARS = 100;
export const MAX_BAN_HOURS = 8760;
const MAX_ID = 2147483647; // fits a Java int

export const CLOSE = Object.freeze({
  EXPIRED: 4001, // ticket expired: the client re-authenticates
  REFUSED: 4003, // banned, or the kill switch is on
  REPLACED: 4009, // a newer connection for the same UUID
  FLOOD: 1008, // sustained flood
  TOO_BIG: 1009, // frame over MAX_FRAME_BYTES
});

// "offline-target" is reserved: the plan lists it, but no hub path emits it in v1.
export const ERR_CODES = Object.freeze(["rate", "link", "filter", "banned", "off", "bad", "notowner", "offline-target"]);

export const NAME_RE = /^[A-Za-z0-9_]{1,16}$/;
const UUID_RE = /^[0-9a-f]{32}$/;
const DASHED_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/** 32 lowercase hex characters, or null. Accepts the dashed form in any case. */
export function normalizeUuid(value) {
  if (typeof value !== "string") return null;
  const s = value.trim().toLowerCase();
  if (UUID_RE.test(s)) return s;
  if (DASHED_RE.test(s)) return s.replace(/-/g, "");
  return null;
}

export function validName(value) {
  return typeof value === "string" && NAME_RE.test(value);
}

/** Normalized, de-duplicated UUIDs in input order, at most MAX_PARTY. Invalid entries are dropped. */
function uuidList(list) {
  const out = [];
  const seen = new Set();
  for (const v of list) {
    const u = normalizeUuid(v);
    if (u === null || seen.has(u)) continue;
    seen.add(u);
    out.push(u);
    if (out.length === MAX_PARTY) break;
  }
  return out;
}

const isObject = (v) => v !== null && typeof v === "object" && !Array.isArray(v);
const isId = (v) => Number.isInteger(v) && v >= 0 && v <= MAX_ID;

/**
 * Parses one client-to-server frame. Returns the canonical frame (only known fields, UUIDs
 * normalized) or null for anything malformed. Never throws.
 */
export function parseClient(text) {
  if (typeof text !== "string") return null;
  let f;
  try {
    f = JSON.parse(text);
  } catch {
    return null;
  }
  if (!isObject(f)) return null;
  switch (f.t) {
    case "hello": {
      if (f.party !== undefined && !Array.isArray(f.party)) return null;
      if (f.global !== undefined && typeof f.global !== "boolean") return null;
      return { t: "hello", party: uuidList(f.party ?? []), global: f.global === true };
    }
    case "party":
      if (!Array.isArray(f.m)) return null;
      return { t: "party", m: uuidList(f.m) };
    case "global":
      if (typeof f.on !== "boolean") return null;
      return { t: "global", on: f.on };
    case "say":
      if ((f.ch !== "p" && f.ch !== "g") || !isId(f.id) || typeof f.text !== "string") return null;
      return { t: "say", ch: f.ch, id: f.id, text: f.text };
    case "admin":
      return parseAdmin(f);
    default:
      return null;
  }
}

function parseAdmin(f) {
  switch (f.op) {
    case "ban": {
      if (!validName(f.name)) return null;
      if (f.hours === undefined) return { t: "admin", op: "ban", name: f.name };
      if (!Number.isInteger(f.hours) || f.hours < 1 || f.hours > MAX_BAN_HOURS) return null;
      return { t: "admin", op: "ban", name: f.name, hours: f.hours };
    }
    case "unban":
      if (!validName(f.name)) return null;
      return { t: "admin", op: "unban", name: f.name };
    case "kill":
      if (typeof f.on !== "boolean") return null;
      return { t: "admin", op: "kill", on: f.on };
    default:
      return null;
  }
}

/** Server-to-client frame builders (plain objects; the hub stringifies them). */
export const encode = Object.freeze({
  welcome: (uuid, name) => ({ t: "welcome", uuid, name }),
  msg: (ch, uuid, name, text, ts) => ({ t: "msg", ch, uuid, name, text, ts }),
  ack: (id, n) => ({ t: "ack", id, n }),
  err: (code, id) => (id === undefined ? { t: "err", code } : { t: "err", id, code }),
  admin: (ok, text) => ({ t: "admin", ok, text }),
});

const utf8 = new TextEncoder();

/** Size of a WebSocket message in bytes: UTF-8 for text, byte length for binary. */
export function frameBytes(data) {
  if (typeof data === "string") {
    // Every UTF-16 unit is at least one UTF-8 byte, so a long string is over the cap without encoding.
    if (data.length > MAX_FRAME_BYTES * 4) return data.length;
    return utf8.encode(data).length;
  }
  if (data instanceof ArrayBuffer) return data.byteLength;
  if (ArrayBuffer.isView(data)) return data.byteLength;
  return 0;
}

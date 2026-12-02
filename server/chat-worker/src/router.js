// All HTTP routing and auth, with an injected env (a HUB stub in tests). The ticket is checked here,
// before anything touches the Durable Object.
//
//   GET  /health       -> {ok:true}
//   POST /auth/start   -> {nonce, exp}
//   POST /auth/finish  {name, nonce, salt} -> {ticket, uuid, name, exp}
//                      400 malformed; 401 bad/expired nonce or hasJoined not 200; 403 {code:"banned"};
//                      502 Mojang unreachable; 503 relay unavailable
//   GET  /ws           Upgrade: websocket, Authorization: Bearer <ticket>
//                      401 bad ticket; 403 banned or kill (from the hub); 426 not an upgrade; 429 rate;
//                      503 relay unavailable

import { issueNonce, verifyNonce, deriveServerId, hasJoined, issueTicket, verifyTicket, signingKeys } from "./auth.js";
import { createUpgradeLimiter } from "./limits.js";
import { validName } from "./protocol.js";

export const DEFAULT_MOJANG_SESSION_URL = "https://sessionserver.mojang.com";
const MAX_BODY_CHARS = 1024;
const SALT_RE = /^[0-9a-f]{32}$/;
const BEARER_RE = /^Bearer ([A-Za-z0-9_.-]+)$/i;
const IDENTITY_HEADERS = ["x-uuid", "x-name", "x-exp"];

/** Per-isolate state the router keeps between requests (best effort). */
export function createRouterState() {
  return { upgrades: createUpgradeLimiter() };
}

const json = (body, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json", "cache-control": "no-store" } });
const fail = (status, code) => json({ code }, status);

export function hubStub(env) {
  return env.HUB.get(env.HUB.idFromName("hub"), { locationHint: "enam" });
}

/**
 * @param {Request} request
 * @param {object} env  TOKEN_KEY, TOKEN_KEY_OLD?, HUB, MOJANG_SESSION_URL?
 * @param {object} deps {now, fetch, sleep, upgrades}; fetch/sleep default to the platform's
 */
export async function route(request, env, deps = {}) {
  const now = deps.now ?? Date.now;
  const url = new URL(request.url);
  switch (url.pathname) {
    case "/health":
      if (request.method !== "GET") return fail(405, "method");
      return json({ ok: true });
    case "/auth/start":
      if (request.method !== "POST") return fail(405, "method");
      if (!(await configured(env))) return fail(503, "unavailable");
      return json(await issueNonce(env, now()));
    case "/auth/finish":
      if (request.method !== "POST") return fail(405, "method");
      if (!(await configured(env))) return fail(503, "unavailable");
      return finish(request, env, deps, now);
    case "/ws":
      if (request.method !== "GET") return fail(405, "method");
      if (!(await configured(env))) return fail(503, "unavailable");
      return upgrade(request, env, deps, now);
    default:
      return fail(404, "not-found");
  }
}

async function configured(env) {
  return (await signingKeys(env)).length > 0;
}

async function finish(request, env, deps, now) {
  const text = await request.text();
  if (text.length > MAX_BODY_CHARS) return fail(400, "bad");
  let body;
  try {
    body = JSON.parse(text);
  } catch {
    return fail(400, "bad");
  }
  if (body === null || typeof body !== "object" || Array.isArray(body)) return fail(400, "bad");
  const { name, nonce, salt } = body;
  if (!validName(name) || typeof nonce !== "string" || typeof salt !== "string" || !SALT_RE.test(salt)) {
    return fail(400, "bad");
  }
  const nonceHex = await verifyNonce(env, nonce, now());
  if (!nonceHex) return fail(401, "nonce");

  const serverId = await deriveServerId(nonceHex, salt);
  const joined = await hasJoined({
    base: env.MOJANG_SESSION_URL || DEFAULT_MOJANG_SESSION_URL,
    name,
    serverId,
    fetchImpl: deps.fetch ?? ((u, i) => fetch(u, i)),
    sleep: deps.sleep,
  });
  // Live-tail diagnostics: Mojang's status code only, never the name, nonce or serverId.
  if (joined.status === "unreachable") {
    console.log(JSON.stringify({ auth: "mojang-unreachable" }));
    return fail(502, "mojang-unreachable");
  }
  if (joined.status !== "ok") {
    console.log(JSON.stringify({ auth: "not-joined", mojang: joined.mojang ?? "bad-body" }));
    return fail(401, "not-joined");
  }

  let banned;
  try {
    banned = await hubStub(env).isBanned(joined.uuid);
  } catch {
    return fail(503, "unavailable");
  }
  if (banned) return fail(403, "banned");

  const { ticket, exp } = await issueTicket(env, { uuid: joined.uuid, name: joined.name }, now());
  return json({ ticket, uuid: joined.uuid, name: joined.name, exp });
}

async function upgrade(request, env, deps, now) {
  if ((request.headers.get("upgrade") ?? "").toLowerCase() !== "websocket") return fail(426, "upgrade");
  const m = BEARER_RE.exec(request.headers.get("authorization") ?? "");
  const id = m ? await verifyTicket(env, m[1], now()) : null;
  if (!id) return fail(401, "ticket");
  const upgrades = deps.upgrades ?? (deps.upgrades = createUpgradeLimiter());
  if (!upgrades.allow(id.uuid, now())) return fail(429, "rate");

  const headers = new Headers(request.headers);
  headers.delete("authorization");
  for (const h of IDENTITY_HEADERS) headers.delete(h);
  headers.set("x-uuid", id.uuid);
  headers.set("x-name", id.name);
  headers.set("x-exp", String(id.exp));
  return hubStub(env).fetch(new Request(request, { headers }));
}

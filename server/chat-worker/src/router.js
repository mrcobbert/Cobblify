// All HTTP routing and auth, with an injected env (a HUB stub in tests). The ticket is checked here,
// before anything touches the Durable Object.
//
//   GET  /health       -> {ok:true}
//   POST /auth/start   -> {nonce, exp}
//   POST /auth/finish  {nonce, uuid, key, keyExpires, keySig, sig, textures} (src/auth.js) -> {ticket, uuid, name, exp, ttl}
//                      ttl = ms the ticket has left. 400 malformed; 401 {code}: nonce, key-expired, key, sig, profile;
//                      403 {code:"banned"}; 503 relay unavailable. No outbound request: Mojang's keys are baked in.
//   GET  /ws           Upgrade: websocket, Authorization: Bearer <ticket>
//                      401 bad ticket; 403 banned or kill (from the hub); 426 not an upgrade; 429 rate;
//                      503 relay unavailable

import { issueNonce, verifyNonce, issueTicket, verifyTicket, signingKeys, parseProof, verifyProof, mojangKeys } from "./auth.js";
import { createUpgradeLimiter } from "./limits.js";

const MAX_BODY_BYTES = 8192;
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
 * @param {object} env  TOKEN_KEY, TOKEN_KEY_OLD?, HUB, MOJANG_TEST_KEYS? (loopback hosts only)
 * @param {object} deps {now, upgrades}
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

/** A refusal for the live tail: the code only, never a name, UUID, nonce or key. */
function refuse(status, code) {
  console.log(JSON.stringify({ auth: code }));
  return fail(status, code);
}

/** The body as text, or null as soon as it passes `max` bytes, so a large one is never held in memory. */
async function readBody(request, max) {
  const reader = request.body?.getReader();
  if (!reader) return "";
  const decoder = new TextDecoder();
  let text = "";
  let size = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) return text + decoder.decode();
    size += value.byteLength;
    if (size > max) {
      await reader.cancel();
      return null;
    }
    text += decoder.decode(value, { stream: true });
  }
}

async function finish(request, env, deps, now) {
  const text = await readBody(request, MAX_BODY_BYTES);
  if (text === null) return refuse(400, "bad");
  let body;
  try {
    body = JSON.parse(text);
  } catch {
    return refuse(400, "bad");
  }
  const proof = parseProof(body);
  if (!proof) return refuse(400, "bad");
  const nonceHex = await verifyNonce(env, proof.nonce, now());
  if (!nonceHex) return refuse(401, "nonce");

  const verdict = await verifyProof(proof, nonceHex, now(), mojangKeys(env, request.url));
  if (!verdict.ok) return refuse(401, verdict.code);

  let banned;
  try {
    banned = await hubStub(env).isBanned(verdict.uuid, verdict.name); // a banned row takes the signed name (unban)
  } catch {
    return fail(503, "unavailable");
  }
  if (banned) return refuse(403, "banned");

  const t = now();
  const { ticket, exp } = await issueTicket(env, { uuid: verdict.uuid, name: verdict.name }, t, proof.keyExpires);
  return json({ ticket, uuid: verdict.uuid, name: verdict.name, exp, ttl: exp - t });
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

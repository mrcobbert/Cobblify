# Cobblify stats worker

Cloudflare Worker that scrapes Hypixel stats and proxies Urchin cheater tags
for the mod. (Seraph was a second tag source until its API shut down in October
2026; see "Seraph (retired)" below.) Two deployment configs:

- `wrangler.toml` - self-hosters. Deploy with `npm run deploy`. No KV binding,
  so provider tags resolve unavailable; stats work.
- `wrangler.owner.toml` - the owner's shared deployment, with the STATS_KV
  binding. Deploy ONLY with `npm run deploy:owner` (a plain `wrangler deploy`
  strips the binding and silently disables the providers).

To deploy and immediately probe the result, run
`WRANGLER_CONFIG=wrangler.owner.toml WORKER_TOKEN=<token> npm run deploy-and-test`.
`WRANGLER_CONFIG` selects the config that script deploys (default `wrangler.toml`,
so the owner must set it, for the reason above) and it prints which one it used.
Both probe scripts send `WORKER_TOKEN` as the `X-BedwarsQol-Token` header: a
token-gated deployment answers 401 to every route without it, and the probe then
says so and names the variable.

The owner deployment can also serve private launcher updates. Add the
`UPDATE_BUCKET` R2 and `UPDATE_EVENTS` D1 bindings documented in
`wrangler.owner.toml`, apply `migrations/0001_launcher_update_events.sql`, and
set `UPDATE_URL_SECRET`. Metadata uses the existing `STATS_TOKEN` identity;
artifacts remain private behind expiring HMAC download tickets. Update telemetry
contains no identity and is deleted after 30 days.

Tests: `npm test` (note: the route tests bind a local server and fail with
`EPERM` in sandboxes that deny `listen` - run them outside such sandboxes).

## Stats routes

All four take the `X-BedwarsQol-Token` header, `?prio=1` (served first by the
origin pacer) and the Urchin / retired-Seraph opt-ins; the single routes also
take `?fresh=1` and `?uuid=`, the batch routes `?uuids=`.

- `GET /bedwars/<name>`, `GET /bedwars/batch?names=a,b` - Bed Wars. Reads the
  player page only up to ~22 KB past the Bed Wars block. Cache keys
  `cache/bedwars/v2/<name>` (L1) and `bw:v2:<name>` (KV). While the origin
  breaker is set, lookups go to the shmeado fallback.
- `GET /duels/<name>`, `GET /duels/batch?names=a,b` - Duels: `state`,
  `displayName`, `rank`, overall `wins`/`losses`/`kills`/`deaths` (flat and
  under `overall`), and `modes.<key>.{wins,bestWinstreak}` for the page's 18
  modes (`uhc`, `skywars`, `sumo`, `megaWalls`, `blitz`, `bow`, `bridge`, `op`,
  `classic`, `noDebuff`, `combo`, `tntGames`, `parkour`, `arena`, `boxing`,
  `bedwars`, `spleef`, `quakecraft`). The Duels block sits ~121 KB into the
  page, so a Duels read is about 147 KB. Cache keys `cache/duels/v1/<name>` and
  `du:v1:<name>`. No fallback source: while the breaker is set an uncached
  lookup answers `ERROR` / `origin_blocked` without any request.

Game-specific values (block marker, read limits, parser, cache keys, fallback)
live in `src/games.js`; everything else is shared.

## Tokens: the multi-token model

`STATS_TOKEN` (a Worker secret) is a **comma-separated list** of tokens, one
entry per user:

- Parsing: split on `,`, trim each entry, drop empties, dedupe preserving
  order. Each surviving entry must match `^[A-Za-z0-9_-]{16,64}$` (no commas
  or whitespace are possible inside a token); entries that do not are
  **dropped** and can never authenticate. The **first surviving valid entry
  is the owner**.
- Unset/empty secret = the Worker is open (self-host back-compat) and all
  provider routes fail closed. A secret with entries but **zero valid ones**
  means auth was intended and misconfigured: every authenticated route is
  denied (fail closed), never fallen open.
- The `URCHIN_KEY` env secret, when set, is the provider key for every token,
  and `POST /urchin/key` answers 409 `key_managed_by_secret`. Without it each
  token has its own slot, set through the `/cobblify urchinkey` command (there
  is no in-game UI for provider keys). A Worker whose token ships in a build
  must set it: everyone with that build is the same identity, so any of them
  could replace the slot they all use.
- Per-address limits: `wrangler.owner.toml` binds `LOOKUP_LIMIT`,
  `PROVIDER_LIMIT` and `EVENT_LIMIT`. Over a limit a request answers 429
  `rate_limited`, or simply carries no tags. Without the bindings there is no limit.
  An IPv6 /48 counts as one address. Apart from the bindings, one address can have
  32 lookups waiting for hypixel.net; the next ones answer `rate_limited`.

Each token maps to an **identity**: the first 16 hex chars of SHA-256(token).
All per-user provider state (stored key, backoff, disabled flag, breaker) is
keyed by that suffix, e.g. `urchin:cfg:key:<identity>`, so no token can read,
overwrite, or trip another token's provider access. People who share a token
share that state.

### Adding or revoking a token

Edit the list and set the secret again, then redeploy:

```sh
wrangler secret put STATS_TOKEN -c wrangler.owner.toml   # paste the new list
npm run deploy:owner
```

Revocation is per-token: remove that entry from the list, re-set the secret,
and redeploy. The revoked token stops authenticating; everyone else's identity
(and provider state) is unchanged.

## One-time migration after the first multi-token deploy

Provider state became per-identity; nothing reads the legacy unsuffixed KV
entries anymore. After the first deploy of the multi-token Worker:

1. Set your Urchin key: `npx wrangler secret put URCHIN_KEY -c wrangler.owner.toml`.
2. Delete the three legacy unsuffixed KV entries (use the namespace id from
   `wrangler.owner.toml`):

   ```sh
   wrangler kv key delete --namespace-id <id> "urchin:cfg:key"
   wrangler kv key delete --namespace-id <id> "urchin:cfg:backoff"
   wrangler kv key delete --namespace-id <id> "urchin:cfg:disabled"
   ```

## Seraph (retired)

Seraph's public API (the second cheater-tag source) shut down in October 2026
and the Worker no longer calls it. Mod builds with the removal never ask for
Seraph. Older clients (0.16.x, 0.17, and 0.18 dev builds before it) still send the
`X-BWQOL-Seraph: 1` opt-in header and may call `/seraph/<uuid>` and
`/seraph/key`; the Worker answers them without any upstream call, in the shape
they treat as final, so they stop asking:

- `/bedwars/<name>?uuid=<uuid>` and `/bedwars/batch?...&uuids=...`: each
  opted-in player gets `seraphUuid` + `seraphUnavailable: true` inline on its
  stats line (no follow-up lines). Without the uuid the batch client drops the
  answer and would re-ask every 60 s.
- `GET /seraph/<uuid>`: `{success: true, uuid, tags: [], notFound: false,
  unavailable: true}` (same identity + opt-in gate and uuid validation as before).
- `POST /seraph/key`: `{key: null}` deletes the caller's old `seraph:cfg:*`
  entries and answers `{success: true}` (503 `kv_write_failed` if a delete
  fails); any key is refused with 410 `seraph_retired` and nothing is stored.

`test/seraph-retired.test.mjs` pins all of this. Owner clean-up, once, after
deploying (neither is needed for correctness):

```sh
npx wrangler secret delete SERAPH_KEY -c wrangler.owner.toml
npx wrangler kv key list --namespace-id <id> --prefix "seraph:" -c wrangler.owner.toml
# then `wrangler kv key delete --namespace-id <id> "<name>"` for each listed entry
```

## Attribution

The Worker only ever sees identity hashes, never labels. The owner keeps a
**private label -> token mapping outside this repo** (which friend got which
token). To find the KV identity suffix for a token:

```sh
node -e "crypto.subtle.digest('SHA-256',new TextEncoder().encode(process.argv[1])).then(b=>console.log(Buffer.from(b).toString('hex').slice(0,16)))" <token>
```

That printed value is the `<identity>` suffix on the `urchin:cfg:*` KV entries.

## Backend in official builds

Official game builds get the backend URL and a token baked in at build time:

1. Put `cobblifyBackendUrl` and `cobblifyBackendToken` in
   `~/.gradle/gradle.properties` (never on a command line, never committed).
2. Build with `cd ornithe && ./gradlew build`. The values go into the jar as
   the `cobblify-backend.properties` resource.

With the properties unset the jar carries empty values and needs a
self-hosted Worker.

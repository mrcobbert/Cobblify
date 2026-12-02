# Cobblify Chat relay (`cobblify-chat`)

Cloudflare Worker plus one hibernating, SQLite-backed `Hub` Durable Object that routes Cobblify party
(`/cp`) and global (`/cg`) chat. Identity is the player's Minecraft account, proven through Mojang's
`hasJoined` check. It is separate from the stats Worker, so stats deploys never drop chat sockets.
No chat message is stored; the Durable Object's SQLite holds only `bans` and the `kill` flag.

## Layout

- `src/index.js`: glue only (the `Hub` Durable Object class and the Worker entry).
- `src/router.js`: HTTP routes and auth. The ticket is checked here, before the Durable Object is called.
- `src/hub.js`: routing, bans, kill switch and owner tools, with injected sockets and storage.
- `src/auth.js`: signed nonce, salted serverId, Mojang `hasJoined`, signed 12 h ticket.
- `src/clean.js`: message cleaning, link block and word filter. `src/limits.js`: token buckets.
- `src/protocol.js`: the frames. Their canonical shapes are in `test/fixtures/frames.json`, which
  the Java client's tests read too. Change both sides together.

## Routes

| Route | Result |
|---|---|
| `GET /health` | `{ok:true}` |
| `POST /auth/start` | `{nonce, exp}`: a stateless nonce, valid for 60 s |
| `POST /auth/finish` `{name, nonce, salt}` | `{ticket, uuid, name, exp}`. 400 malformed; 401 bad/expired nonce or `hasJoined` not 200; 403 `{code:"banned"}`; 502 Mojang unreachable; 503 relay unavailable |
| `GET /ws` (`Upgrade: websocket`, `Authorization: Bearer <ticket>`) | 101. 401 bad ticket; 403 banned or kill switch; 426 not an upgrade; 429 more than 6 upgrades a minute; 503 relay unavailable |

The client's Mojang `serverId` is `sha1("cobblify-chat:" + nonceHex + ":" + salt)`. The client picks
the 32-hex `salt`, so the relay can never make it join a `serverId` the relay chose. The test vector is
in `test/fixtures/frames.json`.

WebSocket close codes: 4001 ticket expired (re-authenticate), 4003 banned or kill switch, 4009
replaced by a newer connection, 1008 flood, 1009 frame over 1024 bytes.

## Message cleaning

`src/clean.js`, the same on both channels: NFKC; then the section sign, control characters, lone
surrogates, every `Default_Ignorable_Code_Point` and every character above U+FFFF are removed
(Minecraft 1.8.9 draws surrogates at width 0, so an emoji or a tag character inside a word would
vanish on screen); combining marks are capped at two; whitespace collapses; 100 characters at most.

Global then keeps only printable ASCII, Latin-1 Supplement and Latin Extended-A, which a 1.8.9
player can see and the English filter can judge. The link block and the word filter run on that
text, and that text is what is delivered. **v1 limitation: Global carries Latin text only.**
Cyrillic, CJK and other scripts are removed from Global messages (a message with nothing else
left is `err bad`). Party keeps any script. The sets are in `test/fixtures/frames.json`
(`cleaning`), which the Java client's tests read too.

## Deploy (the owner's terminal; needs a Cloudflare login)

```sh
cd server/chat-worker
npm ci
npx wrangler login
npx wrangler deploy
openssl rand -hex 32 | npx wrangler secret put TOKEN_KEY
curl https://cobblify-chat.<subdomain>.workers.dev/health
```

Optional, after `/cobblify chat whoami` prints your UUID:

```sh
npx wrangler secret put OWNER_UUIDS      # comma list; dashes allowed
```

Key rotation: set the current key as `TOKEN_KEY_OLD`, then put a new `TOKEN_KEY`. Existing tickets
keep working until they expire (12 h at most). Then delete `TOKEN_KEY_OLD`.

## Tests

```sh
npm test         # node --test: auth, routes, hub routing and safety, clean, limits, the shared fixture
npm run smoke    # end to end on wrangler dev --local with a stub Mojang; no login needed
```

`npm run smoke` writes `.dev.vars` (gitignored, restored or removed on exit) holding a throwaway
`TOKEN_KEY` and the stub's `MOJANG_SESSION_URL` / `MOJANG_API_URL`. Those two override Mojang's real
hosts only in local dev.

To keep a local relay running for the Java smoke test:

```sh
npm run smoke -- --keep
# prints CHAT_SMOKE_URL=ws://127.0.0.1:<port> and two ready tickets (SmokeAlice, SmokeBob);
# also written to .wrangler/smoke-relay.json. Ctrl-C stops it and cleans up.
node scripts/smoke.mjs --mint <name> --url http://127.0.0.1:<port>   # mint another ticket
```

The stub Mojang accepts every join except `SmokeRefused`. A player's UUID is the first 32 hex
characters of `sha1("cobblify-chat-smoke:" + lower-case name)`, and `SmokeOwner` is the owner.

# Cobblify Chat relay (`cobblify-chat`)

Cloudflare Worker plus one hibernating, SQLite-backed `Hub` Durable Object that routes Cobblify party
(`/cp`) and global (`/cg`) chat. Identity is the player's Minecraft account, proven with the chat-signing key
Mojang issues to every account (see "Sign-in"). It is separate from the stats Worker, so stats deploys never drop chat sockets.
No chat message is stored; the Durable Object's SQLite holds only `bans` and the `kill` flag.

## Layout

- `src/index.js`: glue only (the `Hub` Durable Object class and the Worker entry).
- `src/router.js`: HTTP routes and auth. The ticket is checked here, before the Durable Object is called.
- `src/hub.js`: routing, bans, kill switch and owner tools, with injected sockets and storage.
- `src/auth.js`: signed nonce, the proof check (Mojang-signed player certificate, nonce signature, signed
  textures), signed ticket.
- `src/mojang-keys.js`: Mojang's public verification keys, baked in (see "Mojang keys").
- `src/clean.js`: message cleaning, link block and word filter. `src/limits.js`: token buckets.
- `src/protocol.js`: the frames. Their canonical shapes are in `test/fixtures/frames.json`, which
  the Java client's tests read too. Change both sides together.

## Routes

| Route | Result |
|---|---|
| `GET /health` | `{ok:true}` |
| `POST /auth/start` | `{nonce, exp}`: a stateless nonce, valid for 60 s |
| `POST /auth/finish` (the proof, below) | `{ticket, uuid, name, exp, ttl}`, `ttl` = ms the ticket has left. 400 malformed; 401 `{code}` (`nonce`, `key-expired`, `key`, `sig`, `profile`); 403 `{code:"banned"}`; 503 relay unavailable |
| `GET /ws` (`Upgrade: websocket`, `Authorization: Bearer <ticket>`) | 101. 401 bad ticket; 403 banned or kill switch; 426 not an upgrade; 429 more than 6 upgrades a minute; 503 relay unavailable |

## Sign-in

The relay never calls Mojang during sign-in (Mojang's session server refuses Cloudflare's network). The client
proves its account with the key pair Mojang issues to every account for chat signing:

```
{ "nonce": <from /auth/start>, "uuid": <32 hex>,
  "key": <base64 X.509 DER>, "keyExpires": <epoch ms>, "keySig": <publicKeySignatureV2>,
  "sig": <base64 SHA256withRSA by the key over "cobblify-chat-auth:" + nonceHex + ":" + uuid>,
  "textures": { "value": <base64>, "signature": <base64> } }
```

The client gets `key`, `keyExpires` and `keySig` from `POST https://api.minecraftservices.com/player/certificates`
(its access token goes only there) and `textures` from
`GET https://sessionserver.mojang.com/session/minecraft/profile/<uuid>?unsigned=false`. The relay checks, in order:
the nonce is ours and fresh (`nonce`); `keyExpires` is in the future (`key-expired`); `keySig` is a Mojang
certificate key's SHA1withRSA over uuid msb ‖ uuid lsb ‖ keyExpires ‖ key DER (`key`; the layout of Velocity's
`IdentifiedKeyImpl`); `sig` verifies with `key` (`sig`); `textures.signature` is a Mojang profile key's SHA1withRSA
over the base64 `value`, and the decoded value names this `uuid`, a valid name and a timestamp at most 1 h old and
5 min ahead (`profile`). The ticket names the UUID and the signed `profileName`, and expires at the earlier of 12 h
and `keyExpires`. Each refusal is logged as `{"auth":"<code>"}` only, for `wrangler tail`. Body caps: `key`,
`keySig`, `sig` and `textures.signature` at most 1024 base64 characters, `textures.value` 4096, the body 8 KB.
The shared vectors are in `test/fixtures/frames.json` (`auth`).

## Mojang keys

`src/mojang-keys.js` holds Mojang's public keys from `GET https://api.minecraftservices.com/publickeys` (fetched
2026-12-02). Any listed key is accepted. If Mojang rotates them, every sign-in fails with `key` or `profile` in
`wrangler tail`. Fix: refetch that URL, replace both lists in `src/mojang-keys.js` and in
`common/src/main/java/com/bedwarsqol/feature/chat/MojangKeys.java` (a Java test pins them equal), and redeploy.
The client only uses its copy for a diagnostic self-check, so a client release is not needed for sign-in to work.

## Owner bans

`ban <name>` resolves a connected player from the relay's own sockets. An offline player needs Mojang's name
lookup (`api.mojang.com`), which may refuse Cloudflare the same way; the reply then says to ban them while they
are online. `unban <name>` looks in the bans table first, with no Mojang call. A ban row holds the name at ban time,
and takes the player's Mojang-signed current name whenever their sign-in is refused as banned (that name is cleared
from any other row, since a name belongs to one account at a time). Only when no row has the name does `unban`
resolve it like `ban` (connected players, then Mojang) and lift that account's ban.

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

`npm run smoke` makes a throwaway test "Mojang" key pair and writes `.dev.vars` (gitignored, restored or removed
on exit) holding a throwaway `TOKEN_KEY`, `MOJANG_TEST_KEYS` (that public key) and a stub `MOJANG_API_URL`.
`MOJANG_TEST_KEYS` replaces the baked Mojang keys only for a request to a loopback host, so only local dev
honours it; never set it in `wrangler.toml` or as a secret (a test checks `wrangler.toml`).

To keep a local relay running for the Java smoke test:

```sh
npm run smoke -- --keep
# prints CHAT_SMOKE_URL=ws://127.0.0.1:<port> and two ready tickets (SmokeAlice, SmokeBob);
# writes .wrangler/smoke-relay.json with them, plus test certificates and signed profiles for SmokeJava and
# SmokeEarly (textures fresh for 1 h). Ctrl-C stops it and cleans up.
node scripts/smoke.mjs --mint <name> --url http://127.0.0.1:<port>   # mint another ticket
```

A smoke player's UUID is the first 32 hex characters of `sha1("cobblify-chat-smoke:" + lower-case name)`, and
`SmokeOwner` is the owner.

# UI dev loop (`cobdev`)

Edit Cobblify's UI and see it in the real game within seconds, without building a jar or
relaunching Minecraft. Agents drive it end to end: hot-swap code, open screens, click, take
screenshots, and run the in-game smoke checks.

## How it works

- The **dev client** is the `ornithe/` project's Minecraft 1.8.9 client: Fabric Loader (Knot,
  started through DevLaunchInjector) with Pylon (LWJGL 3 + SDL3 behind the LWJGL 2 API) on
  **Java 25 arm64** (`/Library/Java/JavaVirtualMachines/temurin-25.jdk`). It runs in the **user's
  own macOS account**: the `agent` account cannot open windows.
- `/Users/agent` is private, so `cobdev stage` copies everything the game needs to
  `/Users/Shared/cobblify-dev` (owned by `agent`, world-readable). Each stage is a self-contained
  runtime: java binary, JVM flags, classpath, main class, mode and the agent jar all live in
  `runtimes/<name>/launch/`, so `start.sh` never changes when the launch does.
- `start.sh` (user's account) launches whatever is staged and relaunches it whenever an agent asks
  for a restart, including switches between dev and prod mode. The user starts it **once**.
- Two halves, both dev-only and never in the mod jar:
  - `agent/` - a Java agent (`-javaagent`): the control API on `127.0.0.1:47821`, hot-swap
    (`redefineClasses`), logs and restarts. Pure JDK: under Knot, LWJGL/Pylon/Minecraft load
    child-first, so the agent must never touch them itself. The API serves `cobdev` only: before
    any route runs it refuses, with HTTP 403 and no CORS headers, any `OPTIONS` request and any
    request that has an `Origin` header, lacks `X-Cobdev: 1`, or names a `Host` other than
    `127.0.0.1:<port>` or `localhost:<port>` (`agent/src/cobdev/Guard.java`). A web page in the user's browser can make
    it send plain GETs and form POSTs, but not a custom header without a preflight, and DNS
    rebinding shows up as a foreign `Host`. `curl` needs `-H 'X-Cobdev: 1'`. The jar is named
    after a hash of its sources (`/Users/Shared/cobblify-dev/agent/devagent-<hash>.jar`, built by
    `stage` when missing), so a worktree always stages the agent its own sources describe.
  - `bridge/` - a small Fabric mod (`cobdev-bridge`) with everything that touches Minecraft. It is
    compiled against the ornithe project's MCP-named classpath (names are compile-checked), remapped
    to intermediary, and loaded with `-Dfabric.addMods`. The agent reaches it through the system
    property `cobdev.bridge` (a `BiFunction`, JDK types only).
- `devloop.init.gradle` is passed with `--init-script`: it adds the bridge source set, the dev
  runtime mods (`modLocalRuntime`) and `cobdevDump`. No build file is edited.
- `cobdev swap` compiles, copies changed classes into the running game's class directory, and
  redefines them in place. Changes inside existing methods apply live; new fields or methods,
  added or removed lambdas, mixin changes and `fabric.mod.json`/mixin config edits need a restart,
  which `swap` does on its own.

### Modes

| | dev (default) | prod (`--prod`) |
|---|---|---|
| Cobblify | this worktree's classes (hot-swap works) | the release jar, `ornithe/build/libs/Cobblify-1.8.9-ornithe-<ver>.jar`, built by a plain `./gradlew remapJar` |
| Names | MCP (Loom dev run) | intermediary (production Fabric layout, vanilla client jar) |
| Runtime mods | Pylon, Sarcio, Slipstream (Loom-remapped) + OSL modules from the build | mods folder: Pylon, Argentum, Sarcio, Slipstream, full OSL 0.23.1 |
| Catches | UI and behaviour | remap/refmap/mixin failures, Argentum interplay |

Argentum is prod-only: Loom cannot remap it to MCP names (`ParticleCaptureBuffer` declares
`reset()` and also overrides a vanilla method MCP names `reset()`: "unfixable conflicts").
The pinned jars (CONTRACT "Pinned runtime mods") are downloaded once by `cobdev setup` into
`/Users/Shared/cobblify-dev/cache/mods` and kept only if size and sha512 match. `stage --prod`
refuses a release jar that contains bridge classes or nested runtime mods (`cobdev jarcheck`).

## One-time setup

1. Agent: `tools/devloop/cobdev setup`, then `tools/devloop/cobdev stage`.
2. User, in a terminal pane in their own account (leave it open):

   ```
   /Users/Shared/cobblify-dev/bin/start.sh             # offline dev account
   /Users/Shared/cobblify-dev/bin/start.sh --hypixel   # DevAuth (fabric) login, to test on Hypixel
   ```

   A running `start.sh` keeps the old script; after `cobdev setup` changes it, the user restarts it
   once.

## Agent workflow

```
cobdev status                 # who holds the lock, what is staged and running (and its mode)
cobdev open settings          # or: hud, or a com.bedwarsqol.* GuiScreen class (--arg N)
cobdev shot                   # PNG of the last frame; prints the path and the GUI scale
# edit code
cobdev swap                   # ~seconds; restarts the game itself if a live swap is impossible
cobdev click 120 80           # GUI coordinates = screenshot pixels / scale factor
cobdev shot --at 120 80       # hover first, then capture
```

Also: `down`, `up`, `drag`, `scroll X Y N` (positive = down), `hover X Y` / `hover off`,
`type TEXT`, `key esc|enter|backspace|…|a-z|0-9|CODE`, `scale 0-4`, `size W H` (dev mode only),
`reinit`, `close`, `world` (flat creative world "cobdev", clouds and view bobbing off),
`refresh` (resources), `restart [--prod]`, `log [N]`.

Precise input (Edit HUD checks):

```
cobdev drag 200 90 --mods alt          # modifier keys held for this one event: alt, shift, ctrl
cobdev key z --mods ctrl               # ctrl holds Ctrl and Cmd (GuiScreen.isCtrlKeyDown reads Cmd on macOS)
cobdev down 640 360 --device           # display pixels from the top-left (down, up, drag): one screen pixel
cobdev drag 641 360 --device           #   per step at any GUI scale
cobdev keyhold key.playerlist on --raw # hold the key's keyboard state, never the binding
cobdev keyhold key.playerlist off --raw
```

`--mods` writes the modifier bytes into `Keyboard.keyDownBuffer` right before the injected event and
puts them back right after it. A raw hold writes the keyboard state every few ms (and Pylon's SDL-side
copy that `poll()` reads each frame) and never calls `setKeyBindState`, on or off, so a screen sees
exactly what a real press and release produce while it is open. Raw holds are for Cobblify's bindings,
`key.playerlist` and `key.forward/left/back/right/jump`, on keyboard keys only.

State and probes (singleplayer only):

```
cobdev field com.bedwarsqol.BedwarsQol.config.keystrokesEnabled true   # read (no value) or set
cobdev invoke com.bedwarsqol.feature.ClutchRules.damage 3.0
cobdev has com.bedwarsqol.feature.ClutchPractice                       # is it in this build?
cobdev command "/time set 6000"
cobdev keyhold                                                         # list Cobblify's key bindings
cobdev keyhold Zoom on        # held until "off" (re-applied every few ms)
cobdev probe fov              # EntityRenderer.getFOVModifier(1, true), read-only
cobdev probe hurt             # hurtTime = maxHurtTime = 10 on the local player
cobdev probe player           # health, motion, hurtResistantTime, position (client + server); server inventory, world time
cobdev probe block 3 0 1 [minecraft:wool]          # read or place one block near the player
cobdev probe clutch-blast 3 0 0                    # Practice's own fireball blast (ClutchPractice), server thread
cobdev probe use-item [minecraft:fire_charge]      # server-side right-click with the held item
cobdev probe hud-boxes        # Edit HUD boxes, module states and the open editor's selection/menu rects
cobdev probe sheet-node resetPositions             # where the open settings sheet draws a node (GUI + display px)
cobdev probe sheet-node keystrokes MODULE_TOGGLE   # TYPE picks between nodes sharing an id (header vs switch)
cobdev probe sheet-texts                           # read-only: every node of the open sheet's frame (type, id, text, y, h)
cobdev probe open-shop full                        # a chest window from bridge/resources/team-upgrades-full.json
cobdev probe split-diag MARK                       # split: lines of ~/.cobblify/chat-diag.log after "cobdev-mark MARK"
cobdev probe spotify-song playing TITLE ARTIST 60  # a made-up song on the Spotify card (playing|paused|none, volume, quiet)
cobdev probe spotify-sent                          # what the card's buttons and keys sent since the last call
cobdev probe spotify-end                           # the module's own helper back
cobdev probe practice-dummy                        # the Practice dummy: server state, per-dimension count, client entity (head yaw too), tab entry
cobdev probe practice-hit [sprint] [again] [ticks N]   # a real client attack on it, then one server sample per tick
cobdev probe practice-hit burst N                  # N damaging server-side melee hits in one tick
cobdev probe practice-travel 1|0                   # the owner to the End and back out (cobdev save only)
cobdev probe practice-lan                          # opens the cobdev world to LAN; reports the ticks until the dummy is gone
cobdev probe practice-respawn                      # the death screen's Respawn
cobdev probe practice-chunk X Z                    # read-only: block X Z's chunk loaded on the server (which object); spawn chunk
cobdev probe practice-pickups                      # read-only: XP orbs and items within 16 blocks of the owner; the dummy's XP
cobdev probe practice-combo blast|both DX DY DZ    # one server task: (both: the owner's melee hit, then) a block-safe blast
                                                   #   beside the dummy; push, knock and the next ticks' samples
```

`hud-boxes` returns `{scale, sw, sh, boxes, states, editor}`: every `getEditorBoxes` box (content box
and `pad`, GUI px, `shown`), every module's stored state (`x, y, fracX, fracY, anchor, scale, enabled,
background`), and, while `EditHudGui` is open, its `selectedId`, `menuId`, `mode`, `tabHeld`,
`playerListPressed` (`keyBindPlayerList.isKeyDown()`), `visibleIds` and the menu rows with GUI rects.
It also reports `gui` (`[sw, sh]`) and `scaleFactor`, which the Team Upgrades steps read.
It reads Cobblify by reflection, so a field a build does not have yet comes back as null.

Overlay items (the scoreboard, chat and tab list as HUD items), also singleplayer only:

```
cobdev probe overlay-boxes                  # scoreboard, chat, tablist boxes (GUI px), scale factor, GUI size
cobdev probe place-item chat 4 4            # put an item's box at GUI (x, y), as Edit HUD does
cobdev probe chat-fixture overlays          # prints bridge/resources/chat-overlays.json (link, hover, wrap)
cobdev probe chat-clear
cobdev probe chat-open                      # vanilla's chat screen
cobdev probe chat-at 40 300                 # what a click there hits, and what Copy Chat would copy (read-only)
cobdev probe chat-click 40 300              # a left click in vanilla's chat screen only; reports screenAfter
cobdev probe tab-header-footer "H" "F"      # or: tab-header-footer clear
cobdev probe chat-heights 1.0 1.0           # vanilla's chat height sliders this session; or: chat-heights restore
cobdev probe chat-defaults                  # vanilla's default chat width, scale, heights, opacity (restore as above)
```

`chat-click` is the one input that reaches a vanilla screen: it is refused unless vanilla's chat screen is
open, is a left click only (a right click is Copy Chat, which would overwrite the clipboard), and is refused
while Chat Links Prompt is off (a link click would open the browser).

The smoke also leaves the world through the bridge (`/world` with `leave=1`, its own `cobdev` save only)
to get a real world load; `cobdev world` opens it again.

## Smoke checks

`cobdev smoke [--prod] [--boot-only] [--only overlays|team-upgrades|motion-blur|split|clutch|...]` runs PLAN Verification A3-A6,
the Practice check `A2-clutch`, the HUD look step `HL`, the overlay steps `OV-*`, the Team Upgrades steps (synthetic
Bed Wars scoreboard, chat lines, titles and shop windows, then an Edit HUD sweep over window sizes, GUI scales
and HUD Size that checks Team Upgrades' default spot against every switched-on module and the hotbar, with the
profile's modules and again with all of them on, where only a screen whose other modules already overlap one
another is a note, not a failure) and the Edit HUD step `A4-edithud` (its E-checks, from E0: the probe on an
open editor), then the Motion Blur step `MB`, against the running game and writes every command, status, shot
path and pass/fail per check to `~/.cache/cobdev/smoke/smoke-<time>-<mode>.json`. It stages and restarts into the requested mode
first (`--no-stage` reuses a running game of that mode); `--prod` switches back to dev afterwards
unless `--keep`. Steps that need code the build does not have yet report "not available yet"
instead of failing. Exit status is 1 if any check failed.

The HUD look step (`HL`, cycle 2026-11-14-hud-look) follows the HUD check in `cobdev smoke`. In the `cobdev`
world at GUI scale 2, Minecraft font, Pale Blue accent and HUD Size Medium, it turns on one module at a time and finds
it by diffing frames. With its Background on, each module must draw a see-through panel: every pixel of a ring
just inside the panel equals the backdrop darkened by alpha 0x6F (Keystrokes: one pixel in each cap). With it off,
that ring equals the backdrop and the module's content is still drawn. Sub-checks: `HL-bg` (every module),
`HL-persist` (an Off survives a restart), `HL-potion` (rows, blink), `HL-mapinfo` (accent labels), `HL-keys`
(pressed cap in the editor), `HL-text` (FPS/CPS/Ping boxes, divider, bare text, Auto layout), `HL-edit` (drag, resize,
Delete), `HL-scale` (module scale 0.3 at GUI 1, 0.75 at GUI 2), `HL-font` (Modern font shadows) and the modern
potion icons, `HL-icons-cold` then `HL-icons-warm`. Those two restart the game and point
`EffectIconTextures.cacheDirOverride` at a new `/private/tmp/cobblify-smoke-icons-*` directory before the loader
exists, so the cold run makes one real fetch (NETWORK, 1 request, 23 icons) and the warm run none (CACHE). The real
icon cache is never used for them. The step saves every setting it touches and restores it at the end.

`cobdev smoke --only overlays` runs the boot and world steps, then only the overlay item checks (OV-scoreboard,
OV-tab, OV-tabhide, OV-chat, OV-chatclick): drawn bounding boxes against `probe overlay-boxes` at three
placements, Background fill ratios against the plain-sky backdrop, chat rows closed/open, the Tab-hides-HUD
frame comparison with `TabHudGate.mismatchFrames`, and scripted chat clicks. The full smoke runs them too.

`cobdev smoke --only clutch` runs the boot and world steps, then only `A2-clutch`: Practice (labelled Clutch Practice
before; the class is still `ClutchPractice`). With Practice on in survival it gives one ender pearl and one fire charge
and checks the server inventory is unchanged after 100 server ticks (no refills), then the fireball blast's damage
and knockback, Block Damage, the TNT isolation checks and the fire-charge throw. Last, the owner's void reset: on the
repaired ground at 0.5 4 0.5 it clears the column at x 3, z 0 down to y 0 with `/setblock`, teleports the owner above
it and checks the owner is back on the recorded spot, alive, at full health and with no fall speed left (the
resting motion it had standing there, which a server tick on the ground sets after the reset zeroes it); the
column is put back. The full smoke runs the same step.

`cobdev smoke --only practice` runs the boot and world steps, then `PR` (cycle 2026-12-10-practice, TASK A5-A11); the
full smoke runs it after `A2-clutch`. It presses the "Place Practice Dummy" binding with `keyhold on`/`off` (one press
through the binding) after aiming with `/tp`, and reads the dummy with `probe practice-dummy` (server, every dimension,
the client's entity and the tab entry):
- A5: Practice off, the key places nothing; the sky, nothing; a block 3 ahead, exactly one dummy on its top centre facing
  the player (its client head yaw equals the server's within the head-look packet's 360/256 step, here and after every
  move and return home); another block, the same dummy moves there; the sky again, it stays; aimed at, it is removed; a block whose
  top is taken, the cell on the aimed face. A6: `EntityOtherPlayerMP` named Dummy, 0.6 x 1.8, a tab entry, hurtTime
  after a client attack (shot `practice-hurt`), never in the server's player list.
- A7: `practice-hit` makes a real client attack (`PlayerControllerMP.attackEntity`; for a sprint hit the owner's
  server-side sprint is set first, since a standing client cannot hold one) and samples the server once per tick. A
  standing hit must give (0, 0.3608, 0.4) and a sprint hit (0, 0.4308, 0.9); the first-tick displacement must equal
  `PracticeRules.meleeKnockback` from that tick's inputs and the resting spot a vanilla flight simulated from that knock
  (`practice_flight`); the sprint is cleared. An airborne second hit (`sprint again`, the player looking away so the
  dummy stays in reach) must lift by the shadow motion's sequence counted from the lift-off, not 0.3608.
- A11 (Phase 4): with the dummy resting 3 blocks ahead, Stats (tab, nametag, chat hover), Urchin (badges, alert), Nick
  Utils and the chat relay (party and global) switched on, and the tab list held open for 5 s: the dummy stays in the
  world, on the client and in the tab list, `StatsCache.SEQ` (one per lookup queued) and
  `ScraperBackendClient.REQUESTS` (one per request opened, a refused connection included) do not move, the relay has
  no socket and the party roster is empty (shot `practice-lookups`). Meanwhile the stats backend URL and the relay URL
  point at `http://127.0.0.1:9`, so not even a lookup that slipped its gate could leave the Mac; both are read and put
  back outside the report, and every switch is put back.
- A8: 100 damaging hits (`burst`, a diamond sword): full health after each; back home 30 ground ticks after landing;
  a return home after the owner stepped 2 blocks east faces the new spot (client head yaw too);
  knocked into a hole cleared through the bedrock, its next move takes it below y 0 and it is home in that same tick
  (the reset runs in the tick it crosses y 0, so no sample shows it below); off a platform 25 blocks up
  (more than 30 ticks of flight measured) it stays where it landed for 30 ticks and only then returns.
- Code review round 1 (`practice_review_round1`, between A8 and A9): I2 a dummy resting by the world spawn (a spawn
  chunk), the owner 1,000 blocks away and back without touching it: the re-created client entity's head yaw is the
  server's; I4 the owner a spectator, a fresh dummy placed on a pickup-ready XP orb and item: both still lie there 40
  ticks later, the dummy has no experience and no items; I3 a floating two-high wall (0 16 3, 0 17 3) with nothing
  under its face cell down to y 0: the key places nothing; with only a sign under it (no collision box) nothing either
  and an existing dummy stays home; a dummy placed over a stone that is broken while it falls never stands and is
  removed below y 0 (blocks put back); I1 a dummy at 300.5 4 3.5 (not a
  spawn chunk), the owner 1,000 blocks away until `practice-chunk` reads the chunk unloaded or loaded again as a new
  Chunk object (vanilla's block ticking reloads the chunks around every entry of the world's player list): no dummy
  anywhere, no tab entry, and the key places exactly one new one.
- Code review round 2 (`practice_melee_then_blast`): a blast 1.5 blocks east alone, then a melee hit and the same blast
  in one server task (before the dummy's tick): the first-tick displacement is the melee knock plus the blast's push
  (the same push as alone), not the knock alone.
- A1 (first): the settings sheet's Combat page (`sheet-texts`) names the row "Practice", nothing reads "Clutch
  Practice" (there or in a search for "clutch"), Block Damage's label and switch sit in the row's well; shot
  `practice-sheet`. A8 also knocks it into the void hole over two signs (0 1 5, 0 2 6): back home as over empty void.
- A9: the Practice fireball blast (`clutch-blast`), a summoned arrow and TNT: alive at full health, pushed. A6's
  `EntityOtherPlayerMP` check reads the bridge's `instanceof` (`otherPlayer`), so it holds on remapped release names.
- A10: Practice off removes it; `/kill` of the owner removes it and, after `practice-respawn`, the new player object
  places one again; `practice-travel 1` (`transferPlayerToDimension` to the End, in creative so the dragon cannot hurt the
  player) leaves no dummy in any dimension, on the client or in the tab list, then `practice-travel 0` brings the
  player back the way vanilla leaves the End (`recreatePlayerEntity`, the respawn after the credits). The Nether is not
  used: vanilla places a player there only after it stood in a portal; leaving and reopening the world leaves no dummy (never saved), and the reopened world (a new server) places
  one; `practice-lan` opens the world to LAN: the dummy must be gone on the server within 2 ticks and on the client,
  the key places nothing, then the step leaves the world (which closes the LAN port) and reopens it. A real LAN guest is
  never exercised; the claim checked is that no dummy exists while the world is public.

`cobdev smoke --only motion-blur` runs the boot and world steps, then the Motion Blur step `MB` (cycle
2026-11-17-motion-blur; the full smoke runs it last). It saves and puts back every field it sets (`motionBlur`,
`mbStrength`, FPS/CPS/Ping), the GUI scale, `sendCommandFeedback` and the board, and frees the effect's GL objects
(`MotionBlur.release`) when it leaves the module off.
- `MB`: GUI scale 2, frozen time, weather and entities, FPS/CPS/Ping off, Strength 5, chat cleared. A 21 x 9
  black-and-white wool checkerboard at x -10..10, y 4..12, z 8, 7.5 blocks ahead of the start pose
  `/tp @p 0.5 4 0.5 0 0`. Guard: the board must fill the detail region (the middle 50% of the width, 15-55% of the
  height) at rest, or the step fails as "fixture not in view" (a FOV far above 70 can push the top rows out).
- `MB-cut`: a real position correction (`/tp @p ~0.5 ~ ~ ~90 ~`, an S08) bumps `cutSerial`, and the frame right after it
  has `resetReason = position-correction`, `smearPx = 0` and `worldPassRan = false` (read from a frame log).
- `MB-still`: at rest with the module on, ten reads over 1 s show `active` and `worldPassRan` false and `glEntries`
  unchanged; then one frame on and one off: the hotbar, the crosshair and every shown HUD box are pixel-identical (the
  whole-frame difference is a note).
- `MB-turn`: a frame T 75 ms into a 200 deg/s turn from yaw -15 to 15, against R*, the same recorded yaw at rest. In
  the detail region, T's horizontal detail (mean squared neighbour difference of luma) is at most 0.8 x R*'s, its
  vertical detail at least 0.8 x, its mean luminance within 10% and its variance above 0; T has `smearPx > 0`, the
  world pass ran and `failed` is null. FPS is a note.

Its probes (singleplayer only; Cobblify's `MotionBlur.record()` by reflection, so they work in dev and prod):

```
cobdev probe mb-record              # the last drawn frame's record (frameId, yaw, pitch, smearPx, taps, active,
                                    #   worldPassRan, resetReason, cutSerial, cutSerialNow, glEntries, failed,
                                    #   suppressed) plus Minecraft.getDebugFPS()
cobdev probe mb-record watch        # start a frame log: one record per drawn frame (at most 4096 frames or 10 s)
cobdev probe mb-record log          # stop it and print it
cobdev probe mb-turn -15 15 200     # turn the player's yaw from -15 to 15 at 200 deg/s, then rest there
cobdev probe mb-pose 0.5 0          # stop any turn; yaw and pitch, current and previous, become exactly these floats
cobdev probe mb-shot [stopTurn]     # one game-thread task: the last frame's record and that frame (PNG, base64)
```

A frame driver thread keeps one task queued on the game thread while a turn or a log runs, so it runs once per pass
of the game loop, between frames: it sets the turn's yaw from the time since the start (current and previous yaw
alike, so the camera's interpolated yaw is exactly that at any partial tick) and logs the frame just drawn. Above
roughly 1,000 FPS the log can skip a frame; `MB-cut` then fails with "frames skipped" rather than guessing.

`cobdev smoke --only split` runs the boot and world steps, then `SP` (cycle 2026-12-04-split-robust, TASK A3, A4,
A8), dev mode only (prod reports "not available yet"). It is not part of the full smoke. Split counts a teammate's
death only on Hypixel, so dev runtimes are staged with the **dev-only fake-Hypixel switch**
`-Dcobblify.dev.fakeHypixel=split` (`launch_flags`). The game honours it only when
`FabricLoader.isDevelopmentEnvironment()` is true (never in a release install), only in singleplayer, and only in
Split's own host check (`HypixelContext.isOnHypixelFor("split")`, decided by `DevFakeHypixel` in `common/`); stats,
Urchin, the chat relay and the party roster keep the real `isOnHypixel()`. The step:
- writes a marker line `cobdev-mark split-<time>` into the diagnostic log (`invoke DiagLog.log`), waits 3.6 s with no
  game (the engine's gate grace), then builds the game: teams `cobsplit` (red: the player and the fake teammate
  `SplitMate`, a scoreboard entry only) and `cobsplitdead` (gray), survival mode (the forge learner skips a player who
  can fly), an iron ingot nobody can pick up at `0.5 4 3.5`, and the Team Upgrades `BED WARS` sidebar plus below-name
  objective. Checks through `invoke` on `SplitWatch.ENGINE`: game on, forge locked on the ingot, own colour `c`,
  `SplitMate` a teammate.
- sends `§cSplitMate§7 was killed by §9Eve§7.` with `/tellraw`, then moves `SplitMate` to the gray team (Hypixel greys a
  dead player's prefix until they respawn), and clears chat so the red line never reaches a shot.
- shots, with Split-red (0xFF5555) pixel counts in two centred boxes, the crosshair cue's (GUI centre - 80 to - 20 px)
  and the world label's (3% of the height above the centre to 12% below): `split-near` 3 blocks from the forge facing
  away (crosshair cue, no label); `split-far` 20 blocks out facing the forge (label, no cue); `split-hold` at 7.8 s, past
  the 7 s no-grey end, still grey (plain `SPLIT`, narrower than the countdown's `SPLIT n`); then `SplitMate` back on red
  and, 1.9 s later, `split-after-near` and `split-after-far` (nothing in either box, and the engine's window closed).
- reads `probe split-diag <marker>`: the game account's `~/.cobblify/chat-diag.log` (the agent cannot read that home)
  returns only `split:` lines written after the step's own marker. Checks: `game-start`, `forge-lock`,
  `death-counted name=SplitMate`, `window-end reason=restored name=SplitMate`.
- puts back the board, both teams, the item, creative mode, the start spot, `sendCommandFeedback`, Split's switch (and
  saves it) and the GUI scale, whatever happened.

`cobdev smoke --only rewind` runs the boot and world steps, then `RW` (Rewind, PLAN A11): with Rewind and Record
Games on it rejoins the smoke world, places a Practice dummy north of the player with the Practice key (when the build
has it; Practice is switched back afterwards) so it is in the recorded world and still there at the end, walks for a second, presses the Marker Key (`invoke
com.bedwarsqol.rewind.Rewind.markerKeyPressed`), leaves, and checks the newest closed recording with
`probe rewind-latest` (RewindCheck's counts only; pass = complete, no torn tail, NET and TICK records, a KEY marker,
every segment starting at its boundary packet). Every staged runtime records into its own folder,
`-Dcobblify.rewindDir=cobdev-rewind`, relative to the game's run folder in the user's account, never
`~/.cobblify/rewind`; `probe rewind-clear` deletes the closed recordings there and refuses without that flag. Both
Rewind probes work without a world (never on a server).

`cobdev smoke [--prod] --only rewind-export-spike` runs the boot and world steps, then `RWX` (Rewind Export PLAN
Phase 2, checks K1-K10): it records a fixture in the smoke world (a turn, blocks placed and broken in view, a 200-block
teleport), watches it and exports it off-screen through the `rewind-export-*` probes. The game writes the PNGs and
`frames.json` to `/Users/Shared/cobblify-dev/exports/spike/<run>` (`stage` makes `exports/` world-writable) and
compares them itself; replies are counts, means, boxes and ticks.

RWW then watches that recording (`rewind-watch-*` probes). Its FOV check `3d` (TASK C7) uses
`probe rewind-watch-fov`, while a recording plays: the world FOV the frame uses (`getFOVModifier(partial, true)` with
every injector), the client's FOV setting, and the recording's own FOV at the playback time, decoded by the bridge from
its FOV records. `rewind-watch-fov set DEGREES` (30 to 110) changes the client's FOV setting for this session only
(never written to options.txt) and `rewind-watch-fov restore` puts the first value back; 3d restores it whatever
happens.

`cobdev smoke [--prod] --only rewind-export` runs the boot and world steps, then `RWE` (Rewind Export PLAN Phase 5:
real MP4 exports into `/Users/Shared/cobblify-dev/exports/rwe`, checked with ffprobe) and after it `RWU`. `--only
rewind-export-ui` runs `RWU` alone, `--only rewind-export-k11` the K11 terrain check. `RWU` (Phase 7) drives export
mode through the real screens with cobdev's input: the Esc menu's Export, the range handles (a drag), the panel's rows
clicked, a full export from its key, Esc cancel, the gallery's Export, and Failed with no helper (TASK U1-U6). It never
presses Open Folder (that would open Finder in the user's session). Its shots go to
`/Users/Shared/cobblify-dev/shots/export-p7/`. U5 also checks the presented picture itself: mid-export it differs from
the viewer's outside the panel (the preview), and the key's filled width is wider in the later of two shots. `RWE`
takes two shots of one export across the fixture's turn (the frame log's camera pose changed between them) and checks
the preview's top differs, so a preview frozen on its first frame fails; its forced-WINDOW file is compared, frame
for frame, with an OWN export at the window's size. Both need the game **windowed and visible**
for the whole step: they sample `presenter` before, during and after the export and fail unless every sample is
`direct`, so they never pass on Slipstream's GL-swap fallback (fullscreen, or a window that is not visible). The probes it uses:

```
cobdev probe rewind-export-ui                    # the open Rewind screen's rects (GUI px) and export mode's state:
                                                 #   range, panel key state and fill, chosen values, playhead (read only)
cobdev probe rewind-export-shot RUN NAME window  # the picture last handed to presentation as exports/spike/RUN/NAME.png:
                                                 #   the main framebuffer (where an export draws its preview and key;
                                                 #   vanilla's swap and Slipstream both show it), or the window's back
                                                 #   buffer when framebuffers are off; without window, the main framebuffer
cobdev probe rewind-export-gl                    # GL state an export must put back, and `presenter`: direct (Slipstream
                                                 #   presents the main framebuffer; windowed and visible only), swap,
                                                 #   none, unknown
cobdev probe rewind-export-helper hide|restore   # point cobblify.encodeHelper at a missing file / put it back
```

The encoder helper: `stage` copies `encoder/dist/cobblify-encode` (`bash encoder/build.sh`) into the runtime and
passes `-Dcobblify.encodeHelper` in dev, and in prod when the release jar has no helper. A release jar that carries
the helper (`ornithe/build.gradle.kts` puts it in when `encoder/dist/` holds one) runs as a release does: no override,
the game unpacks the jar's helper to `~/.cobblify/bin/` in the user's account. `RWU`'s Failed check moves the staged
copy away; with the jar's helper it uses `rewind-export-helper hide` instead. Both are put back whatever happens.

`cobdev selftest` runs the checks that need no game: the bridge's refusal rules
(`bridge/test/.../PolicyTest.java`), the agent's request guard (`agent/test/.../GuardTest.java`, and
`DevAgentHttpTest.java`: the agent's handler behind a real HTTP server on a free loopback port), image
and launch-config helpers (`test_cobdev.py`), and the release-jar check.

Run `tools/devloop/cobdev` from any checkout with the `ornithe/` project, or
`/Users/Shared/cobblify-dev/bin/cobdev` from a branch that predates this tool (it stages the agent
`setup` last built, recorded in `/Users/Shared/cobblify-dev/agent/installed`).

Old clients: a `cobdev` from before the request guard sends no `X-Cobdev` header. It keeps working
with the agent it stages itself (the old shared `agent/devagent.jar`, which newer `cobdev` never
writes), but pointed at a client that a newer worktree staged it is refused and reports the game as
not running. That pairing breaks "one session drives the game at a time" (Rules); stage from the
worktree you drive with. A newer `cobdev status` prints the agent's refusal instead.

## Rules

- **One session drives the game at a time.** The first mutating command takes a lock for its
  worktree; another worktree gets an error until the lock is released (`cobdev unlock`) or taken
  over (`--steal`, only when that session is finished).
- Input, `open`, `field`, `invoke` and `keyhold` only reach Cobblify (`com.bedwarsqol.*`, never its
  mixins, key bindings in the "Cobblify" category; a raw hold may also set the keyboard state of Tab
  and the five movement keys), and are refused while the game is connected to a multiplayer server. `command` and `probe` need the singleplayer world. Screenshots and
  hot-swap still work on a server.
- Input is injected into Pylon's mouse state (not the SDL event queue) and never moves the user's
  real pointer. Real device input, IME and focus behaviour are not exercised.
- Screens and HUD elements with example data: `cobdev open hud` shows the HUD editor's preview.

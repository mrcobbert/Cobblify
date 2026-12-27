# Cobblify Launcher

A small desktop app (macOS and Windows) that sets Cobblify up in Prism Launcher and
launches it. The game is Cobblify's own Minecraft 1.8.9 **Ornithe instance**, which
the launcher builds itself, so the mod loads whenever the game is started from that
instance.

## Launcher updates

The home window includes a compact updater row. Every install checks stable
metadata at startup and again every six hours (with ±10% jitter). The first run
offers an inline, non-blocking choice to enable automatic downloads; manual
**Check** and **Update** actions remain available when automatic downloads are
off. Downloads are resumable and remain cached after restart, and are verified with
both SHA-256 and the Tauri Minisign key before **Restart to update** is offered.

The stable channel is private: authenticated metadata comes from the existing
stats Worker, artifacts are streamed from a private R2 bucket through expiring
signed URLs, and minimum-version policy is independently signed. A critical
minimum version blocks only a new game launch—it never interrupts an active
session. Ordinary releases can be deferred for the current launcher run.

Local builds deliberately compile without update credentials and stay fully
usable. `Launcher Update Candidate` builds private platform artifacts; the
separate manually started `Promote Launcher Update` workflow publishes those
exact stored files without rebuilding them. Provisioning, key backup, required
secrets, and promotion details are in [UPDATE_RELEASE.md](UPDATE_RELEASE.md).

### Native GUI preview without touching the installed launcher

For macOS window/fullscreen testing, [the native GUI fixture app](tools/native-preview/README.md)
runs the current frontend with real Tauri window events and in-memory fixture
settings. It has a distinct app name and identifier, and cannot launch games,
install anything or download updates. Build it with
`python3 launcher/tools/native-preview/build.py` from the repository root; open
`/Users/Shared/Cobblify-GUI-Test/Cobblify GUI Test.app` in your normal GUI account.
The fixture app stays open for manual testing; automated fullscreen checks run
only when explicitly started with `--check`.

## How it works

Cobblify runs as a Fabric Loader mod on Ornithe (Minecraft 1.8.9), in a Prism Launcher
instance that the launcher makes and keeps current (see "Prism (Ornithe)" below). The
launcher never starts Minecraft itself; it asks Prism to.

**Launch Cobblify** runs the Prism executable that holds the instance with

    --launch <instance id>

and nothing else (`launch.rs`). There is never a `--server` argument, so launches
never join a server: the player joins Hypixel themselves. Before it dispatches, the
launch re-reads the preferences and refuses a stale External Overlay choice, and it
stops with **Game Already Running** when a game that exports `lobby.json` is already
alive (see "Lobby writer identity" below).

Launch progress is read from the instance's `logs/latest.log` (Fabric Loader's
lines): Fabric started, Fabric listed a non-zero number of mods, then Cobblify's own
`Cobblify ready (ornithe)` line. The stages are cosmetic and fail-soft. The game's
JVM is found by its working directory (inside the instance folder) and told apart by
its OS birth time, never by its command line.

## First run and setup

Startup only reads: it never writes into a Prism instance the player has not set up.
Prism is **set up** once a valid saved Ornithe instance is in the `ornithe` key of
`~/.cobblify/launcher-targets.json`. A set-up instance still gets the current Cobblify
jar silently after an update.

- **Prism not installed:** the window opens Prism's download page and waits for the
  install (detection is polled every 2 s); setup starts by itself once Prism is
  installed.
- **Setup** (`begin_setup` / `resume_setup`, progress on `setup://progress`)
  runs six checks, each held to 0.9 s so the island visibly builds one part per
  check: Cobblify's own files, Prism and the instance, sign-in, the instance closed
  (or made), Java 25 and the mods, then adding Cobblify. It stops at "Sign in to
  Prism" + Open until an account exists, at "Close Minecraft" while the instance's
  game runs, and fails with "Try again" (which resumes at the failed check). Launch
  arrives with the bed.
- **The instance:** setup uses the saved Ornithe target, else finds Cobblify's
  instance by its marker, else makes "Cobblify 1.8.9 Ornithe" (see "Prism (Ornithe)"
  below). Check 5 pins Java 25 and downloads the pinned mods ("Downloading Java 25" /
  "Downloading mods" appear only when something downloads); check 6 places the mods
  and the Cobblify jar and saves the target.
- **Settings:** Repair re-runs setup.
- **The window** is created hidden and shown once the island's first frame is
  drawn (at once without one, 1.5 s at most); the backend shows it after 3 s if
  it is somehow still hidden.

## Prism (Ornithe)

The Prism build is Cobblify's own **Ornithe instance**: Minecraft 1.8.9 on Ornithe's
Fabric Loader, built by the launcher (`ornithe.rs`) with no runtime call to Ornithe's
meta. The Cobblify jar is `Cobblify-1.8.9-ornithe-<x.y.z>.jar`. Prism is the launch
target because it can start an instance by id from the command line.

**The instance.** It is named `Cobblify 1.8.9 Ornithe` (`(1)`, `(2)`... if the folder
exists), staged and renamed into Prism's instances directory in one step. Its pack
is Ornithe's 1.8.9 Gen2 Fabric layout minus Flap: the LWJGL 2 placeholder, a local
`net.minecraft` patch (embedded in the launcher, `src/profile/ornithe-net.minecraft.json`;
it declares Java 25 only), the calamus gen2 intermediary patch, Fabric Loader 0.20.1
and Ornithe's nine library upgrades. Prism downloads Minecraft and the loader on the
first launch, which the UI shows as "Downloading Minecraft".

**The marker.** `.cobblify-ornithe.json` in the instance folder says Cobblify made it
and records every file Cobblify placed in `mods/` (name + sha512). A re-run finds the
instance by it instead of making another, and an instance only counts as ours while
it has the marker, Minecraft 1.8.9 and Fabric Loader.

**Java 25.** The instance is always pinned to Prism's `java-runtime-epsilon`
(`OverrideJavaLocation` + `JavaPath` + `IgnoreJavaCompatibility` in the instance's
`instance.cfg`; Prism's global settings are never written). An existing Prism copy is
reused; otherwise Java 25 is downloaded from Prism's meta (`java25`) through the same
hash-checked chain. Prism's automatic Java is never used, because an
installed 8, 17 or 21 cannot load Argentum or Sarcio.

**What is downloaded.** Each mod is a pin in `ornithe.rs` (URL, size, sha512, platform):
Pylon, Argentum, Sarcio, Ornithe Standard Libraries, and Slipstream on macOS only. Every
download goes to `.cobblify-downloads/` over HTTPS and is checked by size and sha512
before it is kept; the first mismatch fails setup and names the mod. Argentum and Sarcio
come only from their upstream GitHub releases and are **never bundled**; a missing
asset is a failure, not a mirror. A pin change is never fetched silently: the saved
target carries a fingerprint of the profile, Java 25 and the pins, and a different one
shows "Prism needs a new setup."

### The install transaction

Fabric refuses two mods with id `bedwarsqol`, so a stray Cobblify jar is fatal. Order:

1. scan the instance's `mods/` and install nothing if a pin file Cobblify did not place
   is there with other bytes, or any Cobblify-named jar (`cobblify*` / `bedwarsqol*`)
   other than the one being installed is present that the marker does not record;
2. stage and hash every file (a failure here deletes nothing);
3. remove the recorded files that are no longer wanted (an old Cobblify jar, a
   superseded pin), only when the file still has the recorded sha512, so a mod
   the player changed or added is never touched;
4. commit the staged files, write the record, clear `.cobblify-downloads/`.

When the instance is closed, a launcher refresh at startup also replaces the Cobblify
jar with the current one (only Cobblify's own files) while the pins are in place.

## Build

```sh
cd launcher
npm install
npm run tauri build -- --bundles app
```

`--bundles app` is not optional in practice: the plain `npm run tauri build`
also tries to produce a `.dmg`, and that step needs Finder automation permission
and fails with `AppleEvent timed out (-1712)`. The `.app` itself builds fine
either way; only the dmg step fails.

The build is **blank on purpose** - no jar inside it. That is what keeps the
backend token out of every build artifact. The Ornithe jar and a `manifest.json`
(`ornithe_jar`, `ornithe_sha256`, `mod_version`) are injected later, locally. The app
verifies the jar against the manifest before setup uses it (`resources.rs`); a
development build has neither, which is reported as a normal error state.

The app icon (a pocket island with a red bed) is drawn by
`node tools/make-app-icon.mjs`, which writes everything in `src-tauri/icons/`; edit
the script, never the images. `Cobblify.icon` is the macOS 26 icon with its light and
dark tiles. Tauri compiles it with actool, which has to be Xcode 26's: without it
the build logs an actool error and ships only `icon.icns` (the dark tile), which is
what older macOS shows anyway. The release workflow points actool at the runner's
Xcode 26 and fails if `Assets.car` is missing.

### Build on Windows

A Windows machine builds and tests the whole launcher locally - this is the
dev loop; releases come from `Launcher Update Candidate`. Verified 2026-08-14 on
Windows 11:

```powershell
cd launcher
npm ci
npm run build                  # vite -> dist/, which generate_context! needs
cargo test --manifest-path src-tauri/Cargo.toml
npx tauri build --no-bundle    # -> src-tauri/target/release/cobblify-launcher.exe
```

Prerequisites: Rust (rustup, MSVC toolchain), VS Build Tools 2022 with the C++
workload, a Windows 10/11 SDK, the WebView2 runtime (present on Windows 11), and
Node 22. `--no-bundle` skips the NSIS installer; the release workflow builds
that with credentials baked in.

To run a local build end to end, drop the exe next to any existing `resources/`
folder (the jar + `manifest.json` from a bundle) - resource resolution is
relative to the executable, and the file name does not matter, so a second exe
can sit beside the shipped one as a control.

This does NOT change the distribution rules: friends get the signed setup exe
published by `Promote Launcher Update`. A locally built exe is for the dev
loop, never for a friend.

## Test it without packaging

`launcher/tools/test-injection.sh` proves the packaging path - injection,
manifest, signing, signature validation and the archive listing - using a fake
jar and no token.

### A Next test build beside the stable launcher

`launcher/tools/next-build.sh <N> --vendor <dir>` builds "Cobblify Launcher
(Next)", version `0.18.0-next.<N>`, identifier `club.cobblify.launcher.next`.

- **Updater:** built with the three updater values unset. `strings` confirms
  the binary has no update host.
- **Jar:** the vendor dir is a released launcher's
  `Contents/Resources/resources` (the Ornithe jar + `manifest.json`). The jar is
  checked against that manifest. Only the launcher carries the prerelease version;
  the jar keeps its release name.
- **Output:** `/Users/Shared/CobblifyNext/<version>/`. That folder is sticky:
  copy the app out, don't move it. `--quarantine` makes Gatekeeper ask as it
  would for a download.

The identity only separates the single-instance lock and the `~/Library`
webview folders. Every other launcher file is in `$HOME`, shared with the
stable launcher (`~/.cobblify`, the saved Prism instance). Open it only with
your setup set aside.

### Testing as a brand-new player: fresh-mac.sh

`launcher/tools/fresh-mac.sh`, delivered next to the Next build, moves a Mac's
Prism / Cobblify state out of the way and puts it back exactly. Run it
in your own account, with Prism, its game and both launchers closed.

1. **`status`** is read-only. It lists every known path, other matches in
   `~/Library`, related processes, login items, and any active stash.
2. **`aside <prism|all> [--data-only]`** moves Prism's state,
   plus Cobblify's own, into `~/CobblifyStash/<timestamp>/`. Before anything
   moves, it records every file's path, mode, size and sha256. Apps become
   `.app.stashed` so nothing can start them. `--data-only` leaves the apps
   installed.
3. **`restore`** first finishes any move a crash interrupted. It then moves
   anything created while testing into `<stash>/new/`, moves the originals back,
   and checks every file against the record. If something fails, run it again;
   it picks up where it stopped.

It never deletes. Delete the stash folder yourself once you are happy.
Reinstall Prism into `/Applications` while testing. On macOS 15, moving apps may need Terminal to have App Management
(System Settings › Privacy & Security); the tool says so when that is the
cause.

`launcher/tools/test-fresh-mac.sh` runs the tool against a fake home and a fake
`/Applications`. It covers round trips, refusals, injected move failures,
crashes between a move and its journal entry, and a file changed while
stashed.

### A Next test build on Windows: next-build.ps1

`launcher\tools\next-build.ps1 <N> -Vendor <dir>`, run on the Windows build box, is the
twin of `next-build.sh`: "Cobblify Launcher (Next)", version `0.18.0-next.<N>`, identifier
`club.cobblify.launcher.next` (its own single-instance lock and webview folder,
`%LOCALAPPDATA%\club.cobblify.launcher.next`).

- **Updater:** the three updater values are removed from the build's environment, and the
  exe is searched for the update host (with a string that must be present, so the search is
  known to work).
- **Jar:** as on the Mac: checked against the vendor manifest.
- **Output:** `C:\ProgramData\CobblifyNext\<version>\` holds `Cobblify Launcher (Next).exe`
  and `resources\` (resource resolution is relative to the exe), plus `fresh-win.ps1` one
  folder up. Every account on the PC can read it. `-Replace` overwrites the same version.

```powershell
git push win feat/launcher-redesign          # from the Mac; the vendor dir goes over with scp
powershell -ExecutionPolicy Bypass -File launcher\tools\next-build.ps1 11 -Vendor C:\Users\agent\cobblify-vendor
```

### Testing as a brand-new player on Windows: fresh-win.ps1

`fresh-win.ps1` is `fresh-mac.sh` for Windows (PowerShell 5.1), with the same `status`,
`aside <prism|all> [--data-only] [--yes]` and `restore [--yes]`. Run it in your own
account with Prism, its game and both launchers closed:

```powershell
powershell -ExecutionPolicy Bypass -File C:\ProgramData\CobblifyNext\fresh-win.ps1 status
```

- It moves Cobblify's state (`.cobblify`, the installed launcher, its webview data and
  shortcuts) and Prism's (installer and Scoop installs, its data folders, shortcuts; a
  portable Prism Cobblify remembered; absolute `InstanceDir`/`JavaDir`) into
  `%USERPROFILE%\CobblifyStash\<timestamp>\`, recording every file first. Nothing
  outside your user folder is moved; a Prism folder outside it stops `aside` before
  anything moves.
- It never deletes. `restore` moves what testing created into `<stash>\new\`, returns the
  originals and checks every file. It can be re-run after a crash or a failure.
- It records login-time starters (the Run key, the Startup folder) for you to re-check, and
  never writes the registry. A reinstalled Prism re-registers its own links.

`launcher\tools\test-fresh-win.ps1` runs it against a fake profile in `%TEMP%`.

## Ship it

This Mac cannot build Windows binaries. The Windows setup exe (and the Mac ZIP)
come from the manually started `Launcher Update Candidate` workflow, driven by
`tools/local-ci/run-release.py` (see [tools/local-ci/README.md](../tools/local-ci/README.md)),
and `Promote Launcher Update` publishes those exact files to the private R2 bucket.
See [UPDATE_RELEASE.md](UPDATE_RELEASE.md). Never attach these files to a public
GitHub Release.

### Verification status

The cargo suite (including the argv-canary privacy test) runs on the Windows
box during the dev loop and in `Launcher Update Candidate`.

## Gotchas worth knowing

**Never run the `.app` from `/tmp`.** Tauri refuses to resolve its bundled
resources when the executable has a symlinked ancestor on macOS, and `/tmp` is a
symlink to `/private/tmp`. The app dies with "Cannot locate the bundled
resources". `~/Applications`, `/Applications` and `~/Downloads` are fine.
`friend/MAC INSTALL.txt` tells the player to run it from Applications.

**Gatekeeper blocks the first open.** The bundle is ad-hoc signed, not
notarized, so macOS blocks it once and the user clears it through
System Settings > Privacy & Security > Open Anyway. The ad-hoc signature is what
keeps this in the "cannot be checked" case, which has that override, rather than
the "damaged" case, which does not. Measured: the signature stays valid with a
quarantine attribute applied. macOS 15 removed the old right-click > Open
bypass, so the instructions name the System Settings path specifically.

**`status()` is computed once at startup and cached.** There is deliberately no
Retry button - it would report stale state. Blocked and error states tell the
user to quit and reopen. It lives behind a `Mutex` because an *explicit* user
action - setting up Prism - produces a new one; it is never recomputed behind
the user's back.

**No auto-join.** Prism launches with `--launch <instance-id>`, plus `--profile <name>` for the
account the player picked, never with a server. The
`auto_join_hypixel` key in `~/.cobblify/launcher-preferences.json` is still read
leniently and written back unchanged, but nothing acts on it. The UI does not
narrate Hypixel connectivity until a verified live lobby snapshot proves it.

**Accounts and memory.** Prism owns the sign-in and the accounts; the launcher reads six fields
per account from `accounts.json` (`src-tauri/src/accounts.rs`, privacy note) and never writes it.
The pick and the memory are kept in `~/.cobblify/launcher-preferences.json` and applied at each
launch: the name as `--profile`, the memory in the instance's own `instance.cfg`. If either cannot
be applied, nothing starts. Prism's own default account and global settings stay as they are.

**Preview updates (update channel).** A settings checkbox switches the
updater to the opt-in dev channel (`update_channel` in the same preference file). Ticked,
the launcher is offered whichever of the stable and dev channels is newer and labels a
`-dev.N` build as a dev build in the update strip; unticked, nothing about the update
request changes. See `UPDATE_RELEASE.md`, "Dev channel", for how a build gets there.

**Lobby writer identity and session binding.** Every `lobby.json` snapshot carries
`jvmPid` and `jvmStartTimeMs` from the exporting JVM (operational metadata only — never
argv). Each JVM writes through its own temp file (`lobby.<pid>.<start>.tmp`) before an
atomic replace. The launcher admits only a writer whose OS process is alive, whose birth
time is at/after the launch baseline, and whose JVM start time matches that process
within strict bounds. A pre-existing alive writer is detected before native dispatch and
surfaces **Game Already Running** with **Try Again**; stale files from prior sessions
never activate the dashboard.

**`lobby.json` is contract v2 and the launcher only draws it.** Every presentation decision
about a player - FKDR tier, cheater flag, single priority badge, gated tag chips, which mode the
numbers came from, nick reveal with the real account's stats - is made once in the mod by
`PlayerCard` (the same policy the tab list and chat use, honouring the Tag Utils (Urchin) and
Nick Utils / Auto Denick toggles, tag expiry, the identity gate and the forced `/bw mode`) and
exported
verbatim. `row-model.js` arranges those fields into classes, chips and cells; nothing in the
launcher derives a tier, a cheater flag or a badge, and `main-no-policy.test.js` pins that. The
shared fixtures under `common/src/test/resources/lobby-contract/` (`valid/`, `invalid/`,
`valid-v1/`) are consumed by the mod's DTO test, `lobby-contract.test.js` and the Rust validator
tests, so the three copies of the shape cannot drift. A well-formed v1 file from an older mod jar
still binds the session but the dashboard shows "Update Cobblify to use the overlay" instead of a
roster.
`seraphThreat` is retired with Seraph (its API shut down in October 2026): mod jars keep writing
`-1` because launchers built before the removal require the key, while the launcher accepts a player without it
(fixture `valid/no-seraph-threat.json`) and never draws it.

**The dashboard binds to the launch.** A launch stamps a
per-launch baseline; only snapshots from a JVM born after that baseline and still alive
at poll time can connect. Prism cosmetic progress still comes from the saved Ornithe
instance's `logs/latest.log` (Fabric Loader's lines).

**`proc.rs` is the only file allowed to use `sysinfo`.** A Minecraft game JVM
can carry a live access token in its command line, so process inspection
uses an exe-only refresh
(`ProcessRefreshKind::nothing().with_exe(...)`) and never reads argv. There is a
test that proves a process's `cmd()` is empty under that refresh; do not weaken
it, and do not call `new_all()` or `refresh_all()` anywhere.

**Windows console.** The Windows exe is linked into the GUI subsystem
(`windows_subsystem = "windows"` in `main.rs`, release builds only). Without
it Windows opens a console window next to the launcher that the user cannot
close - closing a console kills the process attached to it.

## Layout

```
launcher/
  src/            UI - main.js (backend wiring), dash.css (the post-launch dashboard),
                  release-notes.json (What's New and the history)
  src/ui/         the 0.18 home: app.js (DOM), model.js (backend -> what it shows),
                  island3d.js (three.js island), kit.js, tokens.css, fonts/
  src-tauri/
    src/main.rs         startup sequence + the commands
    src/proc.rs         the only sysinfo call site
    src/resources.rs    manifest verification: fail-closed on the manifest, per-jar digest check
    src/install.rs      stage_verified + commit, the atomic jar primitive
    src/ornithe.rs      the Ornithe instance, pinned mods, marker, saved target
    src/prism.rs        Prism facts: where it is installed, its data, sign-in
    src/setup.rs        the six-check setup engine
    src/launch.rs       the launch dispatch (`--launch <instance id>`)
    resources/          empty in git; the Ornithe jar + manifest injected at package time
  tools/          test-injection, app-inject-lib, next-build, fresh-mac / fresh-win
  friend/         MAC INSTALL.txt - rides inside the release .dmg.
                  Lives OUTSIDE dist/ because Vite wipes dist/ on every build.
```

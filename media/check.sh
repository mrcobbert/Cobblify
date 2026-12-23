#!/usr/bin/env bash
# What the media helper may contain, checked before every release build:
#   1. on Windows only Microsoft's own bindings, in versions the encoder helper already uses, with a reviewed feature list;
#      on macOS nothing but this folder
#   2. no way to the network, and no other program is started, anywhere in the source
#   3. the test-only stand-in for Spotify is in no release build
#   4. the built Mac helper is the pinned one, properly signed, with one entitlement: Apple events
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
fail=0
bad() { echo "check.sh: $1" >&2; fail=1; }

# --- 1. libraries ---
locked() { tr -d '\r' < "$1" | awk '/^\[\[package\]\]/ {n=""; v=""} /^name = / {n=$3} /^version = / {v=$3} /^checksum = / {print n, v, $3}' | sort; }
more="$(comm -23 <(locked "$here/Cargo.lock") <(locked "$here/../encoder/Cargo.lock"))"
[ -z "$more" ] || bad "libraries or versions the encoder helper does not use:"$'\n'"$more"

read -r -d '' features <<'LIST' || true
Foundation_Collections
Graphics_Imaging
Media_Control
Storage_Streams
Win32_Media_Audio
Win32_System_Com_StructuredStorage
Win32_System_Diagnostics_ToolHelp
Win32_System_LibraryLoader
Win32_System_Threading
Win32_System_Variant
std
LIST
now="$(tr -d '\r' < "$here/Cargo.toml" | sed -n '/^windows = /,/^\]/p' | sed -n 's/^    "\(.*\)",$/\1/p' | LC_ALL=C sort)"
[ "$now" = "$features" ] || bad "the Windows features differ from the reviewed list:"$'\n'"$(diff <(echo "$features") <(echo "$now") || true)"
direct="$(tr -d '\r' < "$here/Cargo.toml" | sed -n '/dependencies\]/,/^\[profile/p' | sed -n 's/^\([a-z-]*\) = .*/\1/p' | LC_ALL=C sort | tr '\n' ' ')"
[ "$direct" = "windows windows-future " ] || bad "direct libraries: $direct"
[ ! -e "$here/build.rs" ] || bad "a build script"

# --- 2. network and other programs ---
network='std::net|TcpStream|TcpListener|UdpSocket|ToSocketAddrs|WinSock|WinHttp|WinInet|Networking|getaddrinfo|CFSocket|CFStream|CFNetwork|NSURL|nw_connection|https?://'
# stand_in.rs only makes up a cover's address for a test, and is in no release build.
if grep -rnE "$network" "$here/src" --exclude=stand_in.rs | grep -vE '^[^:]+:[0-9]+:\s*//'; then bad "a way to the network in src/"; fi
# Two reviewed places: own.rs, where the Mac program replaces itself once, and the Windows test mode, which starts a second
# copy of itself to kill it while quiet is on.
if grep -rnE 'process::Command|Command::new|CreateProcess|ShellExecute|posix_spawn|execv|fork\(|system\(|popen|NSTask|LSOpen' "$here/src" \
  | grep -v '/src/mac/own\.rs:' | grep -vE '/src/win/probe\.rs:[0-9]+:.*Command::new\(&me\)' | grep -vE '^[^:]+:[0-9]+:\s*//'; then bad "another program is started in src/"; fi

# --- 3. the stand-in ---
if grep -nE 'stand-in|--all-features|--features' "$here/build.sh"; then bad "build.sh names a feature"; fi
for program in "$here/dist/cobblify-media.exe" "$here/dist/Cobblify Music Helper.app/Contents/MacOS/cobblify-media"; do
  [ -f "$program" ] || continue
  if LC_ALL=C grep -aq 'COBBLIFY_FAKE_SPOTIFY' "$program"; then bad "$program holds the stand-in"; fi
done

# --- 4. the Mac helper ---
app="$here/dist/Cobblify Music Helper.app"
if [ -d "$app" ]; then
  [ "$(shasum -a 256 "$app/Contents/MacOS/cobblify-media" | cut -d' ' -f1)" = "$(cat "$here/mac-helper.sha256")" ] \
    || bad "the Mac helper in dist/ is not the one in mac-helper.sha256"
  codesign --verify --strict "$app" || bad "the Mac helper's signature"
  keys="$(codesign -d --entitlements - --xml "$app" 2>/dev/null | plutil -convert json -o - - | tr -d ' \n')"
  [ "$keys" = '{"com.apple.security.automation.apple-events":true}' ] || bad "the Mac helper's entitlements: $keys"
fi

[ "$fail" = 0 ] || exit 1
echo "check.sh: ok ($(locked "$here/Cargo.lock" | wc -l | tr -d ' ') locked libraries, all of them also in the encoder's)"

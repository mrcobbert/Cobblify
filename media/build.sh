#!/usr/bin/env bash
# Builds the media helper for this machine's OS into media/dist/.
#   macOS:   "media/dist/Cobblify Music Helper.app", universal, ad-hoc signed with the hardened runtime and one entitlement
#   Windows: media/dist/cobblify-media.exe (x64; run from Git Bash)
#
# The Mac program must have the same bytes in every release: macOS ties the player's permission to them. So it is built with
# rustc alone (it uses no crates), a pinned compiler and SDK, and linker flags that keep the build folder out of the result.
# The result must match mac-helper.sha256. After a wanted change of the source: bash media/build.sh --update-pin
# COBBLIFY_MEDIA_BUNDLE_ID gives a test copy its own identity, so a test never touches the real helper's permission.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
dist="$here/dist"
pin="$here/mac-helper.sha256"
update_pin=""
case "${1:-}" in
  "") ;;
  --update-pin) update_pin=1 ;;
  *) echo "usage: build.sh [--update-pin]" >&2; exit 2 ;;
esac
pinned_rustc="1.98.1"
pinned_sdk="/Library/Developer/CommandLineTools/SDKs/MacOSX26.5.sdk"

case "$(uname -s)" in
  Darwin)
    version="$(rustc --version | awk '{print $2}')"
    [ "$version" = "$pinned_rustc" ] || { echo "build.sh: rustc $version, but the Mac helper is pinned to $pinned_rustc" >&2; exit 1; }
    [ -d "$pinned_sdk" ] || { echo "build.sh: $pinned_sdk is missing, and the Mac helper is pinned to it" >&2; exit 1; }
    export SDKROOT="$pinned_sdk" MACOSX_DEPLOYMENT_TARGET=11.0
    unset RUSTFLAGS CARGO_ENCODED_RUSTFLAGS
    work="$(mktemp -d)"
    trap 'rm -rf "$work"' EXIT
    cd "$here"
    pids=()
    for arch in aarch64 x86_64; do
      mkdir "$work/$arch"
      rustc --crate-name cobblify_media --crate-type bin --edition 2021 --target "$arch-apple-darwin" \
        -C opt-level=3 -C lto=fat -C codegen-units=1 -C panic=abort -C strip=symbols \
        -C link-arg=-Wl,-reproducible -C link-arg=-Wl,-S -C link-arg=-Wl,-x \
        --remap-path-prefix "$here=/cobblify" -o "$work/$arch/cobblify-media" src/main.rs &
      pids+=("$!")
    done
    for pid in "${pids[@]}"; do wait "$pid"; done
    app="$work/Cobblify Music Helper.app"
    mkdir -p "$app/Contents/MacOS"
    cp bundle/Info.plist "$app/Contents/Info.plist"
    if [ -n "${COBBLIFY_MEDIA_BUNDLE_ID:-}" ]; then
      /usr/libexec/PlistBuddy -c "Set :CFBundleIdentifier $COBBLIFY_MEDIA_BUNDLE_ID" "$app/Contents/Info.plist"
    fi
    lipo -create -output "$app/Contents/MacOS/cobblify-media" "$work/aarch64/cobblify-media" "$work/x86_64/cobblify-media"
    codesign --force --sign - --options runtime --timestamp=none --entitlements bundle/entitlements.plist "$app"
    codesign --verify --strict "$app"
    if [ -z "${COBBLIFY_MEDIA_BUNDLE_ID:-}" ]; then
      # The program's signature seals Info.plist, the entitlements and the resources, so its digest stands for the whole bundle.
      sum="$(shasum -a 256 "$app/Contents/MacOS/cobblify-media" | cut -d' ' -f1)"
      [ -z "$update_pin" ] || echo "$sum" > "$pin"
      if [ "$sum" != "$(cat "$pin")" ]; then
        echo "build.sh: the Mac helper is $sum, but mac-helper.sha256 says $(cat "$pin")" >&2
        exit 1
      fi
    fi
    mkdir -p "$dist"
    rm -rf "$dist/Cobblify Music Helper.app"
    mv "$app" "$dist/"
    out="$dist/Cobblify Music Helper.app/Contents/MacOS/cobblify-media"
    ;;
  MINGW* | MSYS* | CYGWIN*)
    target_dir="${CARGO_TARGET_DIR:-$here/target}"
    case "$target_dir" in
      /* | [A-Za-z]:[\\/]*) ;;
      *) target_dir="$PWD/$target_dir" ;;
    esac
    # DEPENDENTLOADFLAG: the program's own libraries come from System32 only, never from the folder it lies in.
    # crt-static: nothing to install first.
    export CARGO_TARGET_DIR="$target_dir"
    export RUSTFLAGS="-C target-feature=+crt-static -C link-arg=/DEPENDENTLOADFLAG:0x800 --remap-path-prefix=$(cygpath -w "$here")=cobblify --remap-path-prefix=$(cygpath -w "${CARGO_HOME:-$HOME/.cargo}")=cargo"
    unset CARGO_ENCODED_RUSTFLAGS
    cargo build --release --locked --manifest-path "$here/Cargo.toml"
    mkdir -p "$dist"
    cp -f "$target_dir/release/cobblify-media.exe" "$dist/cobblify-media.exe"
    out="$dist/cobblify-media.exe"
    ;;
  *)
    echo "build.sh: unsupported OS $(uname -s)" >&2
    exit 1
    ;;
esac

echo "built $out ($(wc -c <"$out" | tr -d ' ') bytes, sha256 $( (shasum -a 256 "$out" 2>/dev/null || sha256sum "$out") | cut -d' ' -f1))"

#!/usr/bin/env bash
#
# Proves the launcher packaging path WITHOUT any secret.
#
# This script drives the injection functions - it sources
# launcher/tools/app-inject-lib.sh, the one next-build.sh sources - against a FAKE
# Ornithe jar it creates in a temp directory. No token, no Gradle build, nothing
# written outside $tmpd.
#
# Sections 0 and 0b need no launcher build: 0b runs the launcher's own resource
# reader (resources::verify, via cargo test) on a hand-made bundle it injects.
# The rest needs one real artifact: a built, blank Cobblify Launcher.app, because
# the expected-layout list, signing and the archive are only meaningful against a
# real bundle. Build it with:
#   cd launcher && npm run tauri build -- --bundles app
#
# Usage: launcher/tools/test-injection.sh
# Exit:  0 = every case behaved as expected
#        1 = a case failed (details on stderr)

set -euo pipefail

die() { echo "error: $*" >&2; exit 1; }

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
. "$repo_root/launcher/tools/app-inject-lib.sh"

# `pwd -P` matters, it is not tidiness. mktemp -d returns a path under
# /var/folders/..., and /var is a symlink to /private/var. tauri-utils refuses
# any current_exe() with a symlinked ancestor on macOS (starting_binary.rs, the
# process-relaunch-dangerous-allow-symlink-macos guard), so an extracted bundle
# run from there could not find its resources. MEASURED 2026-08-04: the
# identical bundle reads its resources from /private/tmp/... and errors from
# /var/folders/....
tmpd=$(mktemp -d) || die "mktemp failed"
tmpd=$(cd "$tmpd" && pwd -P) || die "could not resolve the temp directory"
chmod 700 "$tmpd"
trap 'rm -rf "$tmpd"' EXIT

pass=0
ok()   { pass=$((pass + 1)); echo "  PASS  $*"; }
fail() { echo "  FAIL  $*" >&2; exit 1; }

# A case that must FAIL runs in a subshell, because die() exits.
refuses() { # <description> <command...>
  local what=$1; shift
  if ( "$@" ) >/dev/null 2>&1; then
    fail "$what - it was ACCEPTED"
  fi
  ok "$what"
}

# Section 0 needs no launcher build, so it runs even where the .app below is missing.
echo "== 0. the manifest the injection writes is the one the launcher reads =="
# resources.rs deserialises RawManifest with deny_unknown_fields: the key list is
# read from there, so the two sides cannot drift apart unnoticed.
rust_keys=$(sed -n '/^struct RawManifest {/,/^}/p' "$repo_root/launcher/src-tauri/src/resources.rs" \
  | sed -nE 's/^ *([a-z_0-9]+): String,$/\1/p' | LC_ALL=C sort)
[ -n "$rust_keys" ] || fail "could not read RawManifest's fields from resources.rs"
fake_app="$tmpd/fake/$COBBLIFY_APP_NAME"
mkdir -p "$fake_app/$COBBLIFY_APP_RESOURCES"
printf 'fake ornithe jar, not a real build\n' > "$tmpd/Cobblify-1.8.9-ornithe-0.0.1.jar"
cobblify_inject_app "$fake_app" "$tmpd/Cobblify-1.8.9-ornithe-0.0.1.jar" "0.0.1"
written_keys=$(tr ',{}' '\n\n\n' < "$fake_app/$COBBLIFY_APP_RESOURCES/manifest.json" \
  | sed -nE 's/^"([a-z_0-9]+)":.*/\1/p' | LC_ALL=C sort)
[ "$written_keys" = "$rust_keys" ] \
  || fail "manifest.json keys [$(echo $written_keys)] differ from RawManifest's [$(echo $rust_keys)]"
ok "manifest.json carries exactly RawManifest's fields: $(echo $rust_keys)"
grep -q 'dir.join("resources")' "$repo_root/launcher/src-tauri/src/main.rs" \
  || fail "main.rs no longer reads resource_dir()/resources"
case "$COBBLIFY_APP_RESOURCES" in
  Contents/Resources/resources) ok "the launcher reads resource_dir()/resources, where the injection writes" ;;
  *) fail "the injection writes $COBBLIFY_APP_RESOURCES, not Contents/Resources/resources" ;;
esac

# The fixture every later section injects. It must be release-shaped
# (<prefix>-<major>.<minor>.<patch>.jar): section 0b proves the launcher reads it.
version="9.9.9"
ornithe_jar="$tmpd/Cobblify-1.8.9-ornithe-$version.jar"
printf 'fake ornithe jar, not a real build\n' > "$ornithe_jar"

# Section 0b needs no launcher build either: resources::verify reads only the
# resources directory, so a hand-made .app tree is enough to run it.
echo "== 0b. the launcher's own resource reader accepts what the injection wrote =="
# The reader is resources::verify itself, run through an #[ignore]d test in
# resources.rs that verifies the directory named by COBBLIFY_VERIFY_RESOURCES_DIR.
# The shell checks above and below cannot stand in for it: they accept names the
# reader refuses.
reader_test="resources::tests::verifies_the_directory_named_by_env"
run_reader() { # <what> <resources dir> [VAR=value...]
  local what=$1 dir=$2 log="$tmpd/reader.log"; shift 2
  if ! env COBBLIFY_VERIFY_RESOURCES_DIR="$dir" "$@" \
      cargo test --locked --manifest-path "$repo_root/launcher/src-tauri/Cargo.toml" \
      "$reader_test" -- --ignored --exact --nocapture > "$log" 2>&1; then
    tail -n 30 "$log" >&2
    fail "$what"
  fi
  # --exact with a stale name runs nothing and still exits 0.
  grep -q '^test result: ok\. 1 passed' "$log" \
    || { tail -n 30 "$log" >&2; fail "$what - $reader_test did not run exactly once"; }
  ok "$what ($(grep -E '^(verified|refused) ' "$log" | head -n 1))"
}

reader_app="$tmpd/reader/$COBBLIFY_APP_NAME"
mkdir -p "$reader_app/$COBBLIFY_APP_RESOURCES"
cobblify_inject_app "$reader_app" "$ornithe_jar" "$version"
run_reader "resources::verify accepts the injected bundle" \
  "$reader_app/$COBBLIFY_APP_RESOURCES" COBBLIFY_VERIFY_EXPECT=ok \
  COBBLIFY_VERIFY_VERSION="$version" COBBLIFY_VERIFY_JAR="$(basename "$ornithe_jar")"

# Control: a name the shell injection accepts but the reader refuses must fail
# the reader, or passing it above proves nothing.
mkdir "$tmpd/badname"
bad_jar="$tmpd/badname/Cobblify-1.8.9-ornithe-9.9.9-test.jar"
printf 'fake ornithe jar, not a real build\n' > "$bad_jar"
bad_app="$tmpd/reader-bad/$COBBLIFY_APP_NAME"
mkdir -p "$bad_app/$COBBLIFY_APP_RESOURCES"
cobblify_inject_app "$bad_app" "$bad_jar" "9.9.9-test"
run_reader "control: resources::verify refuses a jar not named <prefix>-<major>.<minor>.<patch>.jar" \
  "$bad_app/$COBBLIFY_APP_RESOURCES" COBBLIFY_VERIFY_EXPECT=refused \
  COBBLIFY_VERIFY_ERROR="<prefix>-<major>.<minor>.<patch>.jar"

app_src="$repo_root/$COBBLIFY_APP_BUILD_DIR/$COBBLIFY_APP_NAME"
[ -d "$app_src" ] || die "no launcher build at $app_src
Build it first: cd \"$repo_root/launcher\" && npm run tauri build -- --bundles app"

echo "== 1. the build output is blank =="
cobblify_assert_blank_app "$app_src"
ok "a freshly built .app carries no jar and no manifest"

echo "== 2. stage, inject, sign =="
stage="$tmpd/stage"
mkdir "$stage"
staged_app="$stage/$COBBLIFY_APP_NAME"
cp -R "$app_src" "$stage/"
cobblify_inject_app "$staged_app" "$ornithe_jar" "$version"
ok "injection wrote the Ornithe jar and manifest.json"

res="$staged_app/$COBBLIFY_APP_RESOURCES"
manifest=$(cat "$res/manifest.json")
# deny_unknown_fields on the Rust side: an extra key is a hard failure there, so
# the count must be exactly three (section 0 checked which three).
keys=$(printf '%s' "$manifest" | tr ',' '\n' | grep -c '":' || true)
[ "$keys" = "3" ] || fail "manifest.json has $keys keys, expected exactly 3"
ok "manifest.json has exactly the 3 fields resources.rs deserialises"

expect_sha=$(shasum -a 256 "$ornithe_jar" | awk '{print $1}')
case "$manifest" in
  *"\"ornithe_sha256\":\"$expect_sha\""*) ok "manifest records the real sha256 of the injected Ornithe jar" ;;
  *) fail "manifest sha256 does not match the injected Ornithe jar" ;;
esac
case "$manifest" in
  *"\"mod_version\":\"$version\""*) ok "manifest records the version" ;;
  *) fail "manifest does not record version $version" ;;
esac

echo "== 3. the original build output was not mutated =="
cobblify_assert_blank_app "$app_src"
ok "injection happened only in the staging copy"

echo "== 4. signing and validation =="
cobblify_sign_app "$staged_app"
ok "ad-hoc signed after injection, and codesign --verify --deep --strict passed"

# Positive control: the verification must actually detect tampering, otherwise
# passing it proves nothing. `codesign -dv` would still report a signature here.
tamper="$tmpd/tampered"
mkdir "$tamper"
cp -R "$staged_app" "$tamper/"
printf 'x' >> "$tamper/$COBBLIFY_APP_NAME/$COBBLIFY_APP_RESOURCES/manifest.json"
if codesign --verify --deep --strict "$tamper/$COBBLIFY_APP_NAME" >/dev/null 2>&1; then
  fail "a file changed after signing still verified - the check proves nothing"
fi
ok "control: a file changed after signing FAILS --verify --deep --strict"

echo "== 5. the archive holds exactly the expected paths =="
bundle="$tmpd/bundle.zip"
zip_stage() { # rebuilds the archive from whatever is in $stage right now
  rm -f "$bundle"
  ( cd "$stage" && zip -q -r -X -y -D "$bundle" "$COBBLIFY_APP_NAME" ) || die "zip failed"
}
want_entries() {
  cobblify_app_zip_entries "$COBBLIFY_APP_NAME" "$(basename "$ornithe_jar")" | LC_ALL=C sort
}

zip_stage
zipinfo -1 "$bundle" | LC_ALL=C sort > "$tmpd/got"
want_entries > "$tmpd/want"
if ! cmp -s "$tmpd/got" "$tmpd/want"; then
  echo "  (< expected, > in the zip)" >&2
  diff "$tmpd/want" "$tmpd/got" >&2 || true
  fail "the archive listing does not match the independently built expectation"
fi
ok "archive listing matches the expected paths exactly ($(wc -l < "$tmpd/want" | tr -d '[:space:]') of them)"

# Positive control for that comparison: an unexpected file must break it. This
# is the case the old "exactly 4 entries" count could not catch once the .app
# made the entry count large and variable.
printf 'stowaway' > "$stage/$COBBLIFY_APP_NAME/Contents/Resources/EXTRA.txt"
zip_stage
zipinfo -1 "$bundle" | LC_ALL=C sort > "$tmpd/got"
if cmp -s "$tmpd/got" "$tmpd/want"; then
  fail "an unexpected file inside the .app was accepted by the comparison"
fi
ok "control: one unexpected file inside the .app FAILS the comparison"
rm "$stage/$COBBLIFY_APP_NAME/Contents/Resources/EXTRA.txt"
zip_stage

echo "== 6. the archive survives a round trip =="
out="$tmpd/unzipped"
mkdir "$out"
( cd "$out" && unzip -q "$bundle" ) || die "unzip failed"
[ -x "$out/$COBBLIFY_APP_NAME/Contents/MacOS/cobblify-launcher" ] \
  || fail "the launcher binary lost its executable bit through the archive"
ok "the launcher binary is still executable after unzip"
codesign --verify --deep --strict "$out/$COBBLIFY_APP_NAME" \
  || fail "the signature did not survive the archive round trip"
ok "codesign --verify --deep --strict passes on the extracted .app"

echo "== 7. fail-closed guards =="
dirty="$tmpd/dirty"
mkdir "$dirty"
cp -R "$app_src" "$dirty/"
printf 'x' > "$dirty/$COBBLIFY_APP_NAME/$COBBLIFY_APP_RESOURCES/Sneaky.jar"
refuses "a build with a jar already inside it is refused" \
  cobblify_assert_blank_app "$dirty/$COBBLIFY_APP_NAME"

refuses "a missing Ornithe jar is refused" \
  cobblify_inject_app "$staged_app" "$tmpd/does-not-exist.jar" "$version"
refuses "a missing version is refused" \
  cobblify_inject_app "$staged_app" "$ornithe_jar"
refuses "a version that would break the JSON is refused" \
  cobblify_inject_app "$staged_app" "$ornithe_jar" 'ver"sion'
printf 'x' > "$tmpd/NUL.payload.jar"
refuses "a reserved Windows device name is refused" \
  cobblify_inject_app "$staged_app" "$tmpd/NUL.payload.jar" "$version"
printf 'x' > "$res/Second.jar"
refuses "a second jar in the resources is refused" \
  cobblify_inject_app "$staged_app" "$ornithe_jar" "$version"
rm "$res/Second.jar"

echo
echo "all $pass checks passed - injection, manifest, signing, verification and"
echo "the archive listing are proven with a fake jar and no token."

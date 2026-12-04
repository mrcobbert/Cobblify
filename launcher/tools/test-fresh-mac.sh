#!/bin/bash
#
# Tests fresh-mac.sh against a fake home and a fake /Applications in a temp
# dir. Nothing outside the temp dir is read or written; pgrep, lsregister,
# osascript and mv are stubs.
#
# Usage: launcher/tools/test-fresh-mac.sh
# Exit:  0 = every case passed

set -u
export LC_ALL=C

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)
tool="$here/fresh-mac.sh"
T=$(mktemp -d) || exit 1
T=$(cd "$T" && pwd -P)
trap 'chmod -R u+w "$T" 2>/dev/null; command rm -rf "$T"' EXIT

pass=0 failed=0
ok()   { pass=$((pass + 1)); echo "  PASS  $*"; }
bad()  { failed=$((failed + 1)); echo "  FAIL  $*"; }
TAB=$(printf '\t')

# --- stubs ------------------------------------------------------------------
mkdir -p "$T/bin"
cat > "$T/bin/pgrep" <<'EOF'
#!/bin/bash
# Matches the pattern (last arg) against the "running" lines ("<pid> <full command line>"), like pgrep -f.
# Like the real pgrep, it prints only the PIDs - unless asked for -l / -a, when it prints each
# process's full command line too, as macOS `pgrep -fl` does. fresh-mac.sh must never ask.
pat=${!#}
long=0
for a in "$@"; do
  [ "$a" = -- ] && break
  case "$a" in -*l*|-*a*) long=1 ;; esac
done
[ -f "$FAKE_RUNNING" ] || exit 1
lines=$(grep -F -- "$pat" "$FAKE_RUNNING") || exit 1
if [ "$long" = 1 ]; then printf '%s\n' "$lines"; else printf '%s\n' "$lines" | cut -d' ' -f1; fi
EOF
cat > "$T/bin/lsregister" <<'EOF'
#!/bin/bash
echo "$*" >> "$FAKE_LSLOG"
EOF
cat > "$T/bin/osascript" <<'EOF'
#!/bin/bash
echo "Some App"
EOF
# mv wrapper: FAKE_FAIL_DST (ERE on the destination) makes the move fail;
# FAKE_CRASH_DST does the move and then SIGKILLs the calling script, i.e. a crash
# between the journal's "intent" and "done".
cat > "$T/bin/mv" <<'EOF'
#!/bin/bash
src=$1 dst=$2
if [ -n "${FAKE_FAIL_DST:-}" ] && printf '%s' "$dst" | grep -Eq -- "$FAKE_FAIL_DST"; then
  echo "mv: injected failure" >&2; exit 1
fi
/bin/mv "$src" "$dst" || exit 1
# FAKE_JOURNAL_RO_DST: after this move, the stash journal stops accepting writes (a full disk, a permission).
if [ -n "${FAKE_JOURNAL_RO_DST:-}" ] && printf '%s' "$dst" | grep -Eq -- "$FAKE_JOURNAL_RO_DST"; then
  chmod 400 "${dst%%/items/*}/journal.tsv"
fi
if [ -n "${FAKE_CRASH_DST:-}" ] && printf '%s' "$dst" | grep -Eq -- "$FAKE_CRASH_DST"; then
  kill -9 "$PPID"
fi
EOF
chmod +x "$T/bin/"*

# --- fixture ----------------------------------------------------------------
HOME_="$T/home" APPS_="$T/Applications"

mkfile() { mkdir -p "$(dirname "$1")"; printf '%s\n' "${2:-$1}" > "$1"; }

populate() {   # populate [sparse]: sparse leaves ~/.bedwarsqol and Prism's cache absent
  command rm -rf "${T:?}/home" "${T:?}/Applications"
  mkdir -p "$HOME_" "$APPS_"
  local L="$HOME_/Library" P="$HOME_/Library/Application Support/PrismLauncher"
  mkfile "$P/prismlauncher.cfg" 'original prism cfg'
  mkfile "$P/instances/My 1.8.9/mmc-pack.json"
  mkfile "$P/java/java-runtime-epsilon/bin/java" 'java'
  chmod 755 "$P/java/java-runtime-epsilon/bin/java"
  mkdir -p "$P/empty dir"
  ln -s prismlauncher.cfg "$P/link"
  mkfile "$HOME_/.cobblify/launcher-preferences.json" '{"auto_join_hypixel":true}'
  chmod 600 "$HOME_/.cobblify/launcher-preferences.json"
  [ "${1:-}" = sparse ] || mkfile "$HOME_/.bedwarsqol/config.json"
  [ "${1:-}" = sparse ] || mkfile "$L/Caches/PrismLauncher/x"
  mkfile "$L/Preferences/org.prismlauncher.PrismLauncher.plist"
  mkfile "$L/Caches/club.cobblify.launcher/WebKit/x"
  mkfile "$L/Logs/PrismLauncher/launcher.log"
  mkfile "$L/Preferences/com.apple.unrelated.plist"
  mkfile "$HOME_/Documents/keep me.txt"
  mkfile "$APPS_/Prism Launcher.app/Contents/Info.plist"
  mkfile "$APPS_/Cobblify Launcher.app/Contents/Info.plist"
  mkfile "$APPS_/Safari.app/Contents/Info.plist"
}

# Paths, types, modes, sizes, link targets and hashes of both roots, minus the
# stash the tool creates.
tree() {
  ( cd "$T" && find home Applications -path home/CobblifyStash -prune -o -print0 \
      | xargs -0 stat -f "%N$TAB%HT$TAB%Lp$TAB%z$TAB%Y" | while IFS="$TAB" read -r p t m z y; do
        if [ "$t" = "Regular File" ]; then s=$(shasum -a 256 "$p" | cut -c1-64); else s=-; fi
        [ "$t" = Directory ] && z=-
        printf '%s\t%s\t%s\t%s\t%s\t%s\n' "$p" "$t" "$m" "$z" "$y" "$s"
      done | sort )
}

run() {   # run <args...>  (env FAKE_* passes through)
  # The subshell swallows bash's "Killed: 9" notice for the crash cases.
  ( FRESH_HOME="$HOME_" FRESH_APPS="$APPS_" FRESH_PGREP="$T/bin/pgrep" \
    FRESH_LSREGISTER="$T/bin/lsregister" FRESH_OSASCRIPT="$T/bin/osascript" FRESH_MV="$T/bin/mv" \
    FAKE_RUNNING="$T/running" FAKE_LSLOG="$T/lslog" \
      "$tool" "$@" > "$T/out" 2>&1; exit $? ) 2>/dev/null
}

stash() { ls -d "$HOME_"/CobblifyStash/*/ 2>/dev/null | tail -1 | sed 's:/$::'; }

simulate_testing() {
  mkfile "$HOME_/Library/Application Support/PrismLauncher/prismlauncher.cfg" 'fresh prism'
  mkfile "$HOME_/.bedwarsqol/config.json" 'new config'
  mkfile "$HOME_/.cobblify/launcher-last-seen" '0.18.0-next.1'
  mkfile "$HOME_/Library/Caches/PrismLauncher/y" 'new cache'
  mkfile "$HOME_/Library/Caches/club.cobblify.launcher.next/x"
  mkfile "$HOME_/Library/WebKit/club.cobblify.launcher.next/y"
  mkfile "$HOME_/Applications/Cobblify Launcher (Next).app/Contents/Info.plist"
  mkfile "$APPS_/Prism Launcher.app/Contents/Info.plist" 'fresh install'
}

expect_tree() { if [ "$(tree)" = "$1" ]; then ok "$2"; else bad "$2"; diff <(echo "$1") <(tree) | head -20; fi; }

# --- cases ------------------------------------------------------------------
echo "== status is read-only =="
populate; : > "$T/running"; before=$(tree)
run status && grep -q 'present  \[prism\]' "$T/out" && ok "status lists present paths" || bad "status output"
expect_tree "$before" "status changes nothing"
[ ! -e "$HOME_/CobblifyStash" ] && ok "status makes no stash" || bad "status made a stash"

echo "== aside all, test, restore: exact round trip =="
populate; : > "$T/lslog"; before=$(tree)
run aside all --yes; rc=$?
[ $rc = 0 ] && ok "aside all succeeds" || { bad "aside all exit $rc"; cat "$T/out"; }
for p in .cobblify .bedwarsqol "Library/Application Support/PrismLauncher" "Library/Logs/PrismLauncher" "Library/Caches/club.cobblify.launcher"; do
  [ ! -e "$HOME_/$p" ] || bad "still present after aside: $p"
done
[ ! -e "$APPS_/Prism Launcher.app" ] && [ -d "$(stash)/items/apps/Prism Launcher.app.stashed" ] \
  && ok "apps stashed as .app.stashed" || bad "app stash layout"
grep -q -- "-u $APPS_/Prism Launcher.app" "$T/lslog" && ok "lsregister -u before moving an app" || bad "no lsregister -u"
[ -e "$HOME_/Documents/keep me.txt" ] && [ -e "$HOME_/Library/Preferences/com.apple.unrelated.plist" ] && [ -e "$APPS_/Safari.app" ] \
  && ok "unrelated files untouched" || bad "unrelated files moved"
[ "$(cat "$(stash)/state")" = active ] && ok "stash is active" || bad "stash state"
simulate_testing
run restore --yes; rc=$?
[ $rc = 0 ] && ok "restore succeeds" || { bad "restore exit $rc"; cat "$T/out"; }
expect_tree "$before" "every original path is byte-identical after restore"
s=$(stash)
[ -f "$s/new/1/home/.cobblify/launcher-last-seen" ] && [ -d "$s/new/1/home/Applications/Cobblify Launcher (Next).app.stashed" ] \
  && [ -d "$s/new/1/home/Library/Caches/club.cobblify.launcher.next" ] && [ -d "$s/new/1/apps/Prism Launcher.app.stashed" ] \
  && ok "test-created items are under new/" || { bad "new/ contents"; find "$s/new" -maxdepth 4; }
grep -q -- "-f $APPS_/Prism Launcher.app" "$T/lslog" && ok "lsregister -f after returning an app" || bad "no lsregister -f"
[ "$(cat "$s/state")" = restored ] && ok "stash marked restored" || bad "stash state after restore"

echo "== paths absent before testing are swept (B1) =="
populate sparse; before=$(tree)
run aside all --yes || bad "aside (sparse) failed"
grep -q "absent${TAB}$HOME_/.bedwarsqol" "$(stash)/inventory.tsv" && ok "absent paths recorded" || bad "absent not recorded"
simulate_testing
run restore --yes || { bad "restore (sparse) failed"; cat "$T/out"; }
expect_tree "$before" "absent-before paths do not survive restore"
[ -d "$(stash)/new/1/home/.bedwarsqol" ] && [ -d "$(stash)/new/1/home/Library/Caches/PrismLauncher" ] \
  && ok "created ~/.bedwarsqol and Prism's cache are under new/" || bad "absent-before items not in new/"

echo "== --data-only keeps the apps =="
populate; before=$(tree)
run aside prism --data-only --yes || bad "aside --data-only failed"
[ -e "$APPS_/Prism Launcher.app" ] && [ ! -e "$HOME_/Library/Application Support/PrismLauncher" ] && ok "Prism app kept, data moved" || bad "data-only layout"
[ ! -e "$APPS_/Cobblify Launcher.app" ] && ok "Cobblify's own app is set aside even with --data-only" || bad "Cobblify app kept with --data-only"
run restore --yes || { bad "restore after data-only failed"; cat "$T/out"; }
expect_tree "$before" "data-only round trip"

echo "== refusals =="
populate; before=$(tree)
echo "123 /Applications/Prism Launcher.app/Contents/MacOS/prismlauncher" > "$T/running"
run aside all --yes && bad "aside ran while Prism runs" || ok "aside refuses while Prism runs"
expect_tree "$before" "refused aside moved nothing"
echo "456 $HOME_/Library/Application Support/PrismLauncher/java/java-runtime-epsilon/bin/java -cp x" > "$T/running"
run aside all --yes && bad "aside ran while the game JVM runs" || ok "aside refuses while the game JVM runs"
: > "$T/running"
run restore --yes && bad "restore without a stash" || ok "restore refuses with no active stash"
run aside all --yes || bad "aside failed"
run aside prism --yes && bad "second aside allowed" || ok "a second aside is refused"
echo "789 /Users/me/Applications/Cobblify Launcher (Next).app/Contents/MacOS/cobblify-launcher" > "$T/running"
run restore --yes && bad "restore ran while Next runs" || ok "restore refuses while Next runs"
: > "$T/running"
run restore --yes || bad "restore failed"
expect_tree "$before" "round trip after refusals"

echo "== no process command line is ever printed (code review B1) =="
# A signed-in game's JVM carries the account's access token in its arguments. PIDs above
# macOS's 99999 never exist, so ps describes nothing and the tool prints "process <pid>".
populate; before=$(tree)
canary_line="9900001 $HOME_/Library/Application Support/PrismLauncher/java/java-runtime-epsilon/bin/java -Xmx4G --accessToken SYNTHETIC_CANARY --username Player"
echo "$canary_line" > "$T/running"
run status; rc=$?
[ $rc = 0 ] && grep -q '^process 9900001$' "$T/out" && ok "status reports the running game JVM by PID" || { bad "status running report (exit $rc)"; cat "$T/out"; }
! grep -q 'SYNTHETIC_CANARY\|accessToken' "$T/out" && ok "status never prints the game's arguments" || bad "status printed the command line"
run aside all --yes && bad "aside ran while the game JVM runs" || ok "aside refuses while the game JVM runs (token in argv)"
grep -q 'process 9900001' "$T/out" && ok "aside's refusal names the PID" || { bad "aside refusal output"; cat "$T/out"; }
! grep -q 'SYNTHETIC_CANARY\|accessToken' "$T/out" && ok "aside's refusal never prints the game's arguments" || bad "aside printed the command line"
expect_tree "$before" "refused aside moved nothing"
: > "$T/running"
run aside all --yes || bad "aside failed"
echo "$canary_line" > "$T/running"
run restore --yes && bad "restore ran while the game JVM runs" || ok "restore refuses while the game JVM runs (token in argv)"
grep -q 'process 9900001' "$T/out" && ok "restore's refusal names the PID" || { bad "restore refusal output"; cat "$T/out"; }
! grep -q 'SYNTHETIC_CANARY\|accessToken' "$T/out" && ok "restore's refusal never prints the game's arguments" || bad "restore printed the command line"
: > "$T/running"
run restore --yes || bad "restore failed"
expect_tree "$before" "round trip after the canary refusals"
# The source itself: pgrep only ever lists PIDs, ps only ever the executable (comm), never argv.
calls=$(grep -vE '^[[:space:]]*#' "$tool")
if printf '%s\n' "$calls" | grep -E '(PGREP"|pgrep)[[:space:]]+-' | grep -qE '[[:space:]]-[[:alnum:]]*[la]'; then
  bad "fresh-mac.sh calls pgrep with -l/-a:"; printf '%s\n' "$calls" | grep -nE '(PGREP"|pgrep)[[:space:]]+-'
else
  ok "pgrep is never asked for command lines (-l/-a)"
fi
if printf '%s\n' "$calls" | grep -E '(^|[^[:alnum:]_.-])ps[[:space:]]' | grep -vqxE '.*ps -o pid=,comm= -p "\$pid".*' \
   || printf '%s\n' "$calls" | grep -E '(^|[^[:alnum:]_.-])ps[[:space:]]' | grep -qE 'args|command|ucomm|-[[:alnum:]]*[efwj]'; then
  bad "fresh-mac.sh calls ps with something other than -o pid=,comm=:"; printf '%s\n' "$calls" | grep -nE '(^|[^[:alnum:]_.-])ps[[:space:]]'
else
  ok "ps is only ever asked for pid and comm"
fi

echo "== a failed aside puts everything back =="
populate; before=$(tree)
FAKE_FAIL_DST='items/home/Library/Application Support/PrismLauncher$' run aside all --yes && bad "aside should fail" || ok "aside fails on an injected move error"
expect_tree "$before" "failed aside is fully rolled back"
[ "$(cat "$(stash)/state")" = aborted ] && ok "stash not left active" || bad "stash state after rollback"
run aside all --yes && ok "a new aside is allowed after a rollback" || bad "aside after rollback refused"
run restore --yes || bad "restore failed"
expect_tree "$before" "round trip after a rolled-back aside"

echo "== a failed rollback leaves the stash active for restore =="
populate; before=$(tree)
FAKE_FAIL_DST="items/home/Library/Application Support/PrismLauncher\$|^$HOME_/\\.cobblify\$" run aside all --yes && bad "aside should fail"
grep -q 'putting things back failed' "$T/out" && ok "aside reports the failed rollback" || { bad "rollback failure message"; cat "$T/out"; }
[ "$(cat "$(stash)/state")" = active ] && ok "stash stays active" || bad "stash state"
run restore --yes || { bad "restore after failed rollback"; cat "$T/out"; }
expect_tree "$before" "restore completes a failed rollback"

echo "== restore that fails partway can be retried (B2) =="
populate; before=$(tree)
run aside all --yes || bad "aside failed"
simulate_testing
FAKE_FAIL_DST="^$HOME_/Library/Application Support/PrismLauncher\$" run restore --yes && bad "restore should fail"
[ -e "$HOME_/.cobblify/launcher-preferences.json" ] && ok "earlier originals were returned before the failure" || bad "nothing returned"
run restore --yes || { bad "retried restore failed"; cat "$T/out"; }
expect_tree "$before" "retried restore is exact"
! find "$(stash)/new" -path '*/.cobblify/launcher-preferences.json' | grep -q . \
  && ok "a returned original is never swept on retry" || bad "returned original was swept"

echo "== crash between intent and done, at every op =="
for c in "stash:items/home/\\.bedwarsqol\$" "sweep:new/1/home/\\.cobblify\$" "return:^$HOME_/Library/Application Support/PrismLauncher\$"; do
  op=${c%%:*} pat=${c#*:}
  populate; before=$(tree)
  if [ "$op" = stash ]; then
    FAKE_CRASH_DST="$pat" run aside all --yes
  else
    run aside all --yes || bad "aside failed"
    simulate_testing
    FAKE_CRASH_DST="$pat" run restore --yes
  fi
  awk -F'\t' '$3 == "intent" { i[$1] = 1 } $3 != "intent" { delete i[$1] } END { exit !length(i) }' "$(stash)/journal.tsv" \
    && ok "$op: crash left an intent without done" || bad "$op: crash did not interrupt a move"
  run restore --yes || { bad "$op: restore after crash failed"; cat "$T/out"; }
  expect_tree "$before" "$op: restore after a crash is exact"
done
! find "$(stash)/new" -path '*/PrismLauncher/prismlauncher.cfg' -exec grep -q 'original prism cfg' {} \; -print | grep -q . \
  && ok "the crashed return was reconciled, not swept" || bad "crashed return was swept as test data"

echo "== a journal that stops accepting writes stops the moves (code review B1) =="
populate; before=$(tree)
FAKE_JOURNAL_RO_DST='items/home/\.cobblify$' run aside all --yes && bad "aside should fail when its journal cannot be written"
grep -q 'cannot write the stash journal' "$T/out" && ok "aside names the journal" || { bad "journal failure message"; cat "$T/out"; }
[ -e "$HOME_/.bedwarsqol" ] && [ -e "$HOME_/Library/Application Support/PrismLauncher" ] && [ -e "$APPS_/Prism Launcher.app" ] \
  && ok "nothing moves once the journal cannot be written" || bad "items moved without a journal record"
[ "$(cat "$(stash)/state")" = active ] && ok "the stash stays active for restore" || bad "stash state"
chmod 600 "$(stash)/journal.tsv"
run restore --yes || { bad "restore after a journal failure"; cat "$T/out"; }
expect_tree "$before" "restore after a journal failure is exact"

echo "== a folder that cannot be listed is refused at aside (code review I1) =="
populate
mkfile "$HOME_/.cobblify/private/original.txt" original
before=$(tree)
chmod 000 "$HOME_/.cobblify/private"
run aside all --yes && bad "aside should refuse an unlistable folder"
grep -q 'could not list every folder' "$T/out" && ok "aside names the folder problem" || { bad "unlistable message"; cat "$T/out"; }
chmod 755 "$HOME_/.cobblify/private"
expect_tree "$before" "nothing moved"
[ "$(cat "$(stash)/state" 2>/dev/null)" != active ] && ok "no active stash left behind" || bad "stash left active"
populate; run aside all --yes || bad "aside failed"
mkfile "$(stash)/items/home/.cobblify/private/original.txt" original
chmod 000 "$(stash)/items/home/.cobblify/private"
run restore --yes && bad "restore accepted an item it could not read"
grep -q 'CHANGED.*\.cobblify' "$T/out" && ok "restore reports an unreadable returned item" || { bad "unreadable at restore not reported"; cat "$T/out"; }
chmod 700 "$HOME_/.cobblify/private" 2>/dev/null; chmod 700 "$(stash)/items/home/.cobblify/private" 2>/dev/null

echo "== a resumed sweep still removes the folders testing created (code review I2) =="
populate; before=$(tree)
run aside all --yes || bad "aside failed"
simulate_testing
FAKE_CRASH_DST='new/1/home/Applications/Cobblify Launcher \(Next\)\.app\.stashed$' run restore --yes
[ -d "$HOME_/Applications" ] && ok "the crash left the new ~/Applications behind" || bad "crash did not interrupt the sweep"
run restore --yes || { bad "retried restore failed"; cat "$T/out"; }
expect_tree "$before" "the retried restore removes the folder testing created"

echo "== a file changed while stashed is reported =="
populate
run aside all --yes || bad "aside failed"
printf 'tampered\n' > "$(stash)/items/home/.cobblify/launcher-preferences.json"
run restore --yes && bad "restore accepted a changed file" || ok "restore fails on a changed file"
grep -q 'CHANGED.*\.cobblify' "$T/out" && ok "the changed path is named" || { bad "changed path not named"; cat "$T/out"; }
[ "$(cat "$(stash)/state")" = active ] && ok "stash stays active after a mismatch" || bad "stash state after mismatch"

echo "== a stash from an older version, with a group this one does not know, restores whole =="
# An older version stashed groups this one no longer has. The group is only a label in the
# inventory, so relabel a real stash: every item must come back byte-identical, an untouched
# path must stay untouched, and an absent-at-aside path testing created is moved to new/,
# never deleted.
populate
mkfile "$HOME_/.retired-client/settings.json" 'theirs'
before=$(tree)
run aside all --yes || bad "aside failed"
s=$(stash)
for f in inventory.tsv confirmed.tsv; do
  awk -F'\t' 'BEGIN { OFS = "\t" } $1 == "prism" { $1 = "retired" } { print }' "$s/$f" > "$s/$f.new" && command mv "$s/$f.new" "$s/$f"
  printf 'retired\tuntouched\t%s\t-\n' "$HOME_/.retired-client" >> "$s/$f"
  printf 'retired\tabsent\t%s\t-\n' "$APPS_/Retired Client.app" >> "$s/$f"
done
printf 'retired\n0\n' > "$s/mode"
grep -q "^retired${TAB}present${TAB}" "$s/inventory.tsv" && ok "the stash now holds items of a group this version does not know" \
  || bad "relabelling the stash failed"
simulate_testing
mkfile "$APPS_/Retired Client.app/Contents/Info.plist" 'installed while testing'
run restore --yes; rc=$?
[ $rc = 0 ] && ok "restore of an older stash succeeds" || { bad "older stash restore exit $rc"; cat "$T/out"; }
[ -d "$s/new/1/apps/Retired Client.app.stashed" ] \
  && ok "a path of the unknown group created while testing is moved to new/, not deleted" \
  || { bad "unknown-group path not in new/"; find "$s/new" -maxdepth 3; }
expect_tree "$before" "every item of the unknown group is returned byte-identical; untouched stays untouched"
[ "$(cat "$s/state")" = restored ] && ok "the older stash is marked restored" || bad "older stash state"

echo "== the tool never deletes user data =="
if grep -nE '(^|[^[:alnum:]_])rm ' "$tool" | grep -vE 'command rm -f -- "\$(cover|plan|sweep|swept|tmp_hashes)"' | grep -q .; then
  bad "fresh-mac.sh has an rm outside its own temp files:"; grep -nE '(^|[^[:alnum:]_])rm ' "$tool"
else
  ok "only its own mktemp files are ever removed"
fi

echo
echo "$pass passed, $failed failed"
[ "$failed" = 0 ]

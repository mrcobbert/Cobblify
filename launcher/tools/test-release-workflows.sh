#!/usr/bin/env bash
#
# Simulates the release workflows' retention and channel-guard shell steps.
#
# These steps only ever run inside GitHub Actions against the real R2 bucket, so
# the failure mode they guard against (deleting the release a channel points at,
# or publishing over a newer channel because a wrangler error read as "no channel
# yet") is exactly the kind that is discovered in production. This script lifts
# each step's `run:` text straight out of the YAML with the same loader the YAML
# check uses - no copy of the shell here to drift - and executes it against fake
# `aws` and `npx wrangler` CLIs.
#
# Two details keep the simulation honest:
#
#   * Steps without `shell:` run under GitHub's default `bash -e {0}`: no
#     `pipefail`, no `-u`. That is what the cases use. One case also runs under
#     `bash -eo pipefail` to prove the retention step is correct under the
#     stricter shell too, since a pipeline whose `grep` legitimately finds
#     nothing must not fail the job.
#   * The fake `wrangler r2 object get` reproduces wrangler 4.x's wording for a
#     missing remote key ("The specified key does not exist.") separately from an
#     API failure, because the guards classify the two differently.
#
# Nothing here touches the network, the real bucket, or anything outside one
# mktemp -d.
#
# Usage: launcher/tools/test-release-workflows.sh
# Exit:  0 = every case behaved as specified, 1 = at least one did not.

set -uo pipefail

repo=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$repo" || exit 1

PROMOTE=.github/workflows/launcher-promote.yml
UPDATE=.github/workflows/launcher-update.yml

pass=0
fail=0

tmp=$(mktemp -d) || { echo "mktemp failed" >&2; exit 1; }
trap 'rm -rf "$tmp"' EXIT

# --- fake CLIs --------------------------------------------------------------

bin="$tmp/bin"
mkdir -p "$bin" || exit 1

# `aws s3api list-objects-v2 --output text` prints the keys separated by tabs;
# `aws s3 rm` records the prefix it was asked to delete instead of deleting it.
cat > "$bin/aws" <<'FAKE_AWS'
#!/usr/bin/env bash
if [ "${1:-}" = "s3api" ] && [ "${2:-}" = "list-objects-v2" ]; then
  printf '%s\n' "${FAKE_LISTING:-}" | tr '\n' '\t'
  printf '\n'
  exit 0
fi
if [ "${1:-}" = "s3" ] && [ "${2:-}" = "rm" ]; then
  printf '%s\n' "${3:-}" >> "$FAKE_RM_LOG"
  exit 0
fi
echo "fake aws: unexpected invocation: $*" >&2
exit 1
FAKE_AWS

# Only `wrangler r2 object get` is modelled. FAKE_R2_GET picks the outcome:
#   ok       - writes {"version": "$FAKE_CHANNEL_VERSION"} to --file, exit 0
#   notfound - wrangler 4.x's UserError for a missing remote key, exit 1
#   error    - an API/auth failure, exit 1
cat > "$bin/npx" <<'FAKE_NPX'
#!/usr/bin/env bash
if [ "${1:-}" = "wrangler" ] && [ "${2:-}" = "r2" ] && [ "${3:-}" = "object" ] && [ "${4:-}" = "get" ]; then
  file=""
  while [ $# -gt 0 ]; do
    case "$1" in
      --file) file=${2:-}; shift 2 ;;
      *) shift ;;
    esac
  done
  case "${FAKE_R2_GET:-}" in
    ok)
      printf '{"version":"%s"}\n' "${FAKE_CHANNEL_VERSION:-}" > "$file"
      exit 0 ;;
    notfound)
      echo "✘ [ERROR] The specified key does not exist." >&2
      exit 1 ;;
    error)
      echo "✘ [ERROR] A request to the Cloudflare API failed. Authentication error [code: 10000]" >&2
      exit 1 ;;
  esac
fi
echo "fake npx: unexpected invocation: $*" >&2
exit 1
FAKE_NPX

# The steps run `npm ci` before using node/jq; there is nothing to install here.
cat > "$bin/npm" <<'FAKE_NPM'
#!/usr/bin/env bash
exit 0
FAKE_NPM

chmod +x "$bin/aws" "$bin/npx" "$bin/npm" || exit 1

# --- harness ----------------------------------------------------------------

last_rc=0

extract() { # <yaml> <job> <step name> <out file>
  ruby -ryaml -e '
    doc = YAML.load_file(ARGV[0])
    jobs = doc["jobs"] or abort "no jobs in #{ARGV[0]}"
    job = jobs[ARGV[1]] or abort "no job #{ARGV[1]}"
    step = job["steps"].find { |s| s["name"] == ARGV[2] } or abort "no step named #{ARGV[2].inspect} in job #{ARGV[1]}"
    run = step["run"] or abort "step #{ARGV[2].inspect} has no run:"
    File.write(ARGV[3], run)
  ' "$1" "$2" "$3" "$4"
}

simulate() { # <yaml> <job> <step name> <working dir> <bash options>
  local yaml=$1 job=$2 step=$3 wd=$4 opts=$5
  : > "$tmp/rm.log"
  : > "$tmp/out"
  : > "$tmp/err"
  if ! extract "$yaml" "$job" "$step" "$tmp/step.sh" 2>"$tmp/err"; then
    last_rc=127
    return 127
  fi
  (
    cd "$repo/$wd" || exit 127
    PATH="$bin:$PATH" \
    RUNNER_TEMP="$tmp" \
    BUCKET=b \
    R2_ENDPOINT=https://r2.test \
    CLOUDFLARE_API_TOKEN=x \
    CLOUDFLARE_ACCOUNT_ID=x \
    FAKE_RM_LOG="$tmp/rm.log" \
    bash $opts "$tmp/step.sh"
  ) >"$tmp/out" 2>"$tmp/err"
  last_rc=$?
  return 0
}

ok()  { pass=$((pass + 1)); printf '  PASS  %s\n' "$1"; }
bad() {
  fail=$((fail + 1))
  printf '  FAIL  %s\n' "$1" >&2
  if [ -n "${2:-}" ]; then printf '        %s\n' "$2" >&2; fi
  printf '        exit=%s\n' "$last_rc" >&2
  sed 's/^/        out| /' "$tmp/out" >&2
  sed 's/^/        err| /' "$tmp/err" >&2
}

expect_rc() { # <label> <expected rc>
  if [ "$last_rc" = "$2" ]; then return 0; fi
  bad "$1" "expected exit $2"
  return 1
}

expect_deleted() { # <label> <expected rm log, newline separated or empty>
  local got want
  got=$(cat "$tmp/rm.log")
  want=$2
  if [ "$got" = "$want" ]; then return 0; fi
  bad "$1" "deleted [$got], expected [$want]"
  return 1
}

expect_text() { # <label> <file> <substring>
  if grep -q -F -- "$3" "$2"; then return 0; fi
  bad "$1" "expected to see: $3"
  return 1
}

case_retention() { # <label> <yaml> <job> <step> <version var> <version> <listing> <expected rm log> [bash opts]
  local label=$1 yaml=$2 job=$3 step=$4 var=$5 opts=${9:-'-e'}
  export FAKE_LISTING=$7
  unset RELEASE_VERSION BUILD_VERSION
  export "$var=$6"
  simulate "$yaml" "$job" "$step" . "$opts" || { bad "$label" "$(cat "$tmp/err")"; return; }
  expect_rc "$label" 0 || return
  expect_deleted "$label" "$8" || return
  ok "$label"
}

case_channel() { # <label> <yaml> <job> <step> <version var> <version> <mode> <channel version> <expected rc> [stdout text] [stderr text]
  local label=$1 yaml=$2 job=$3 step=$4 var=$5
  export FAKE_R2_GET=$7 FAKE_CHANNEL_VERSION=$8
  unset RELEASE_VERSION BUILD_VERSION
  export "$var=$6"
  simulate "$yaml" "$job" "$step" server/stats-worker '-e' || { bad "$label" "$(cat "$tmp/err")"; return; }
  expect_rc "$label" "$9" || return
  if [ -n "${10:-}" ]; then expect_text "$label" "$tmp/out" "${10}" || return; fi
  if [ -n "${11:-}" ]; then expect_text "$label" "$tmp/err" "${11}" || return; fi
  ok "$label"
}

STABLE_STEP='Refuse to move the stable channel backwards'
DEV_STEP='Refuse to move the dev channel backwards'
PROMOTE_RETAIN='Retain only the newest three immutable releases'
DEV_RETAIN='Retain only the newest two dev releases'

FOUR='releases/0.15.2/a
releases/0.16.0/a
releases/0.16.1/a
releases/0.16.2/a
releases/0.16.2-dev.5/a'

RUN='releases/0.16.0/a
releases/0.16.1/a
releases/0.16.2/a
releases/0.16.3/a'

DEVS='releases/0.16.2-dev.5/a
releases/0.16.2-dev.6/a
releases/0.16.2-dev.7/a
releases/0.16.1/a'

echo "== A7: retention never deletes the release the channel now names =="
case_retention 'promoting a hotfix below the newest prefixes keeps it' \
  "$PROMOTE" promote "$PROMOTE_RETAIN" RELEASE_VERSION 0.15.2 "$FOUR" 's3://b/releases/0.16.0/'
case_retention 'promoting the newest version prunes the oldest plain prefix' \
  "$PROMOTE" promote "$PROMOTE_RETAIN" RELEASE_VERSION 0.16.3 "$RUN" 's3://b/releases/0.16.0/'
case_retention 'a first release deletes nothing' \
  "$PROMOTE" promote "$PROMOTE_RETAIN" RELEASE_VERSION 0.16.0 'releases/0.16.0/a' ''
case_retention 'a first release deletes nothing under pipefail' \
  "$PROMOTE" promote "$PROMOTE_RETAIN" RELEASE_VERSION 0.16.0 'releases/0.16.0/a' '' '-eo pipefail'
case_retention 'dev retention keeps the published build and the newest other' \
  "$UPDATE" publish-dev "$DEV_RETAIN" BUILD_VERSION 0.16.2-dev.5 "$DEVS" 's3://b/releases/0.16.2-dev.6/'

echo "== A8: promotion only moves the stable channel forward =="
case_channel 'a newer version is promoted' \
  "$PROMOTE" promote "$STABLE_STEP" RELEASE_VERSION 0.16.0 ok 0.15.1 0
case_channel 'the version already on stable is refused' \
  "$PROMOTE" promote "$STABLE_STEP" RELEASE_VERSION 0.16.0 ok 0.16.0 1
case_channel 'a version below stable is refused' \
  "$PROMOTE" promote "$STABLE_STEP" RELEASE_VERSION 0.16.0 ok 0.16.1 1
case_channel 'a missing stable.json is the first release' \
  "$PROMOTE" promote "$STABLE_STEP" RELEASE_VERSION 0.16.0 notfound '' 0 'no stable channel yet'
case_channel 'an API failure refuses to promote blind' \
  "$PROMOTE" promote "$STABLE_STEP" RELEASE_VERSION 0.16.0 error '' 1 '' 'Authentication error'

echo "== A9: the dev guard fails closed on an unreadable channel =="
case_channel 'a newer dev build is published' \
  "$UPDATE" publish-dev "$DEV_STEP" BUILD_VERSION 0.16.0-dev.7 ok 0.16.0-dev.5 0
case_channel 'an older dev build is refused' \
  "$UPDATE" publish-dev "$DEV_STEP" BUILD_VERSION 0.16.0-dev.7 ok 0.16.0-dev.9 1
case_channel 'the dev build already published is refused' \
  "$UPDATE" publish-dev "$DEV_STEP" BUILD_VERSION 0.16.0-dev.7 ok 0.16.0-dev.7 1
case_channel 'a missing dev.json is the first dev build' \
  "$UPDATE" publish-dev "$DEV_STEP" BUILD_VERSION 0.16.0-dev.7 notfound '' 0 'no dev channel yet'
case_channel 'an API failure refuses to publish blind' \
  "$UPDATE" publish-dev "$DEV_STEP" BUILD_VERSION 0.16.0-dev.7 error '' 1 '' 'Authentication error'

echo "== A10: the candidate builds and stages the Ornithe jar alone =="
# Static checks over the build jobs, read with the same YAML loader. Each prints one
# problem per line; no output is a pass.
check_yaml() { # <label> <ruby body using `doc`>
  local label=$1
  if ! ruby -ryaml -rshellwords -e "doc = YAML.load_file(ARGV[0]); $2" "$UPDATE" >"$tmp/out" 2>"$tmp/err"; then
    last_rc=1; bad "$label"; return
  fi
  if [ -s "$tmp/out" ]; then last_rc=0; bad "$label"; return; fi
  ok "$label"
}

check_yaml 'every repository script a build job runs exists' '
  doc["jobs"].each do |job_name, job|
    (job["steps"] || []).each do |step|
      next unless step["run"]
      base = step["working-directory"] || "."
      step["run"].scan(%r{(?:^|[\s(;&|])(?:bash |node |python3 |\./)?((?:\.\./|launcher/|tools/|encoder/|media/)[\w./-]+\.(?:sh|mjs|py))}).each do |(path)|
        full = File.expand_path(path, base)
        puts "#{job_name} / #{step["name"]}: #{path} does not exist" unless File.file?(full)
      end
    end
  end'

check_yaml 'the resources step stages exactly the Ornithe jar and the version' '
  %w[macos windows].each do |job_name|
    step = doc["jobs"][job_name]["steps"].find { |s| s["name"] == "Build private mod resources" }
    next puts("#{job_name}: no Build private mod resources step") unless step
    calls = step["run"].gsub(/\\\n\s*/, " ").lines.grep(/stage-update-resources\.mjs/)
    next puts("#{job_name}: #{calls.size} stage-update-resources calls") unless calls.size == 1
    args = Shellwords.split(calls[0])
    args = args.drop(args.index { |a| a.end_with?("stage-update-resources.mjs") } + 1)
    puts "#{job_name}: stages #{args.size - 1} jar(s): #{args.inspect}" unless args.size == 3
    puts "#{job_name}: stages #{args[1]}, not the Ornithe jar" unless args[1].to_s.include?("ornithe/build/libs/Cobblify-1.8.9-ornithe-")
  end'

check_yaml 'the helpers are checked, tested and built where no secret is' '
  %w[macos windows].each do |job_name|
    job = doc["jobs"][job_name]
    steps = job["steps"]
    at = steps.index { |s| s["name"] == "Build helpers" }
    next puts("#{job_name}: no Build helpers step") unless at
    step = steps[at]
    puts "#{job_name}: a secret in reach of Build helpers" if [doc["env"], job["env"], step].any? { |x| x.to_s =~ /secrets\b/ }
    lines = step["run"].lines.map(&:strip)
    ["bash media/check.sh", "cargo test --locked --manifest-path encoder/Cargo.toml",
     "cargo test --locked --features stand-in --manifest-path media/Cargo.toml",
     "bash encoder/build.sh", "bash media/build.sh"].each do |line|
      puts "#{job_name}: Build helpers does not run: #{line}" unless lines.include?(line)
    end
    puts "#{job_name}: the built helper is not checked" unless lines.rindex("bash media/check.sh").to_i > lines.index("bash media/build.sh").to_i
    resources = steps.index { |s| s["name"] == "Build private mod resources" }
    puts "#{job_name}: the helpers are built after the mod" unless resources && at < resources
    puts "#{job_name}: a helper is built beside the secrets" if resources && steps[resources]["run"] =~ /cargo |(?:encoder|media)\/build\.sh/
    puts "#{job_name}: the mod may lack a helper" unless resources && steps[resources]["run"] =~ /-PrequireEncodeHelper=true -PrequireMediaHelper=true/
  end'

check_yaml 'the build jobs set up JDK 25 only' '
  %w[macos windows].each do |job_name|
    doc["jobs"][job_name]["steps"].select { |s| s["uses"].to_s.start_with?("actions/setup-java") }.each do |s|
      versions = s["with"]["java-version"].to_s.split
      puts "#{job_name}: setup-java installs #{versions.inspect}" unless versions == ["25"]
    end
    caches = doc["jobs"][job_name]["steps"].find { |s| s["name"] == "Configure private local caches" }
    caches["run"].scan(/JAVA_HOME_\d+_X64|java_home -v \d+|JavaVirtualMachines\/[\w.-]+/).each do |hit|
      puts "#{job_name}: local runner sets #{hit}" unless hit =~ /\b25\b|_25_/
    end
  end'

check_yaml 'the mod version is read from ornithe/gradle.properties' '
  [%w[macos Verify\ version], %w[windows Verify\ version], ["publish-dev", "Check source version"]].each do |job_name, name|
    step = doc["jobs"][job_name]["steps"].find { |s| s["name"] == name }
    next puts("#{job_name}: no #{name} step") unless step
    reads = step["run"].scan(/sed -n .s\/\^mod_version=\/\/p. (\S+)\)/).flatten
    puts "#{job_name} / #{name}: reads #{reads.inspect}" unless reads == ["ornithe/gradle.properties"]
  end'

echo "== A11: the signing key and upload tokens stay out of reach of package and build scripts =="
label='release secrets are only in steps that run no package or build script'
ruby launcher/tools/check-release-secrets.rb >"$tmp/out" 2>"$tmp/err"
last_rc=$?
if [ "$last_rc" -eq 0 ]; then ok "$label"; else bad "$label"; fi

# Each line changes one thing in a copy of the update workflow; the check must refuse every copy.
# `sign` and `mac` are the steps of those jobs, `key` and `build` the steps that sign and build.
leaks=0
while IFS='|' read -r label change; do
  leaks=$((leaks + 1))
  mkdir -p "$tmp/leak$leaks"
  if ! ruby -ryaml -e "
    doc = YAML.load_file(ARGV[0])
    sign, mac = %w[sign macos].map { |name| doc['jobs'][name]['steps'] }
    key = sign.find { |s| s['name'] == 'Sign both updater artifacts' }
    build = mac.find { |s| s['name'] == 'Build universal updater artifact' }
    $change
    File.write(ARGV[1], YAML.dump(doc))" "$UPDATE" "$tmp/leak$leaks/launcher-update.yml" 2>"$tmp/err"; then
    last_rc=1; bad "$label"; continue
  fi
  ruby launcher/tools/check-release-secrets.rb "$tmp/leak$leaks/launcher-update.yml" >"$tmp/out" 2>"$tmp/err"
  last_rc=$?
  if [ "$last_rc" -eq 1 ] && [ -s "$tmp/out" ]; then ok "refused: $label"; else bad "refused: $label"; fi
done <<'LEAKS'
package code in an earlier step of the signing job|sign.insert(1, { 'run' => 'npm test' })
a repository script beside the key|key['run'] = 'bash encoder/build.sh'
the key handed to an action|sign.push({ 'uses' => 'someone/action@v1', 'with' => { 'key' => '${{ secrets.TAURI_SIGNING_PRIVATE_KEY }}' } })
the signing job moved to a local runner|doc['jobs']['sign']['runs-on'] = 'self-hosted'
the key in a build job|build['env']['K'] = '${{ secrets.TAURI_SIGNING_PRIVATE_KEY }}'
the key by index|build['env']['K'] = %q(${{ secrets['TAURI_SIGNING_PRIVATE_KEY'] }})
the key in lower case|build['env']['K'] = '${{ secrets.tauri_signing_private_key }}'
all secrets at once|build['env']['K'] = '${{ toJSON(secrets) }}'
a called workflow that inherits all secrets|doc['jobs']['more'] = { 'uses' => './.github/workflows/more.yml', 'secrets' => 'inherit' }
the key for the whole workflow|doc['env']['K'] = '${{ secrets.TAURI_SIGNING_PRIVATE_KEY }}'
install scripts, with the flag only in a comment|build['run'] = 'npm ci # --ignore-scripts'
install scripts, with options before the command|build['run'] = 'npm --prefix . ci'
LEAKS

echo
if [ "$fail" -ne 0 ]; then
  echo "$fail of $((pass + fail)) cases FAILED" >&2
  exit 1
fi
echo "all $pass cases passed"

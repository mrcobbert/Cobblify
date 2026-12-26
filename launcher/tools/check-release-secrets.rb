#!/usr/bin/env ruby
# Static check over every workflow: the update signing key and the upload tokens stay out of reach of package and
# build scripts, which can read their environment and change what a later step on the same machine runs.
#   1. Jobs may use the BUILD secrets, written exactly `${{ secrets.NAME }}`. Any other mention of `secrets`, in any
#      spelling, counts as a release secret.
#   2. Only a job in PINNED may hold a release secret. The digest covers the whole job, so any change to one fails
#      here until somebody has read the job again.
#   3. No job runs package install scripts: a local build would run them as the owner.
# It does not look inside the scripts and actions that a job calls.
# Usage: check-release-secrets.rb [workflow.yml...]   Default: all of .github/workflows. Prints one problem per line
# and exits 1 if there is any.
require "digest"
require "json"
require "yaml"

BUILD = /\$\{\{ secrets\.(?:COBBLIFY_BACKEND_URL|COBBLIFY_BACKEND_TOKEN|COBBLIFY_UPDATE_URL|TAURI_SIGNING_PUBLIC_KEY) \}\}/
PINNED = {
  "launcher-promote.yml/promote" => "906ee159de1447eba39ddde0c5383a84ccbbd76dae3ddc049244daff0e925857",
  "launcher-update.yml/publish-dev" => "0094803de48f8672e02dcb67ab7b6adb48144a690c2aaeb074daf5cf483db614",
  "launcher-update.yml/sign" => "37a9897ad2d881f96e3aabf7628739dfe5fcac1e801d28a2941edf580875eaf5",
}
FOREIGN = /\bnpm (?:ci|i|install|test|run|exec)\b|\bcargo\b|\bgradlew\b|\btauri build\b|\bpip3? install\b/

def release_secret?(part)
  JSON.generate(part).gsub(BUILD, "").match?(/\bsecrets\b/i)
end

paths = ARGV.empty? ? Dir[File.expand_path("../../.github/workflows/*.{yml,yaml}", __dir__)].sort : ARGV
abort "no workflow to check" if paths.empty?

problems = paths.flat_map do |path|
  doc = YAML.load_file(path)
  shared = doc.reject { |key, _| key == "jobs" }
  found = []
  found << "a release secret outside the jobs, so in all of them" if release_secret?(shared)
  doc.fetch("jobs").each do |name, job|
    steps = job["steps"] || []
    steps.each do |step|
      script = step["run"].to_s.gsub(/\\\n/, " ").gsub(/(?:^|\s)#.*/, "")
      script.scan(/\bnpm\b[^|;&\n]*/).each do |command|
        next unless command.match?(/\s(?:ci|i|install|add)\b/) && !command.match?(/\s--ignore-scripts(?![=\w]|\s+false)/)
        found << "#{name} / #{step["name"]}: package install scripts run: #{command.strip}"
      end
    end
    next unless release_secret?(job)
    id = "#{File.basename(path)}/#{name}"
    digest = Digest::SHA256.hexdigest(JSON.generate([shared.slice("env", "defaults"), job]))
    if !PINNED.key?(id)
      found << "#{name}: a release secret in a job that may not hold one"
    elsif PINNED[id] != digest
      found << "#{name}: this job holds a release secret and has changed. Check that no step runs a package or build " \
               "script or hands the secret on, then set its digest in PINNED to #{digest}"
    end
    # The mistakes a pattern can name, so that a new digest is not the only thing between them and a release.
    found << "#{name}: a release secret on #{job["runs-on"]}, not a fresh hosted machine" unless job["runs-on"] == "ubuntu-latest"
    steps.select { |step| release_secret?(step) }.each do |step|
      hit = step["run"].to_s[FOREIGN]
      found << "#{name} / #{step["name"] || step["uses"]}: `#{hit}` beside a release secret" if hit
    end
  end
  found.map { |problem| "#{File.basename(path)}: #{problem}" }
end
puts problems
exit problems.empty?

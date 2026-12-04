#
# Builds "Cobblify Launcher (Next)" for Windows: a local test build of the launcher
# that can sit beside the stable one, and hands it over in C:\ProgramData (C:\Users\Public can be closed to
# other accounts; ProgramData folders are readable by every account). The
# Windows twin of next-build.sh; run it on the Windows build box.
#
# What makes it safe to open (see .ai research BUILD-PLAN "Release safety"):
#   - Its own identity (club.cobblify.launcher.next), so its single-instance lock
#     and its webview folder (%LOCALAPPDATA%\club.cobblify.launcher.next) are its
#     own. Everything else the launcher touches is in the profile and shared with
#     the stable launcher, so only open it with your real setup set aside
#     (fresh-win.ps1 aside).
#   - No updater: built with the three compile-time updater values removed from
#     the environment, then the exe is searched for the update host.
#   - Only the launcher carries the prerelease version (0.18.0-next.N). The mod
#     jar keeps its release name and version: the launcher rejects a prerelease
#     jar name (resources.rs is_release_jar_name).
#
# The jar comes from a vendor dir holding a released launcher's resources: the
# Ornithe jar plus its manifest.json. The jar is checked against that manifest.
#
# Usage: powershell -ExecutionPolicy Bypass -File launcher\tools\next-build.ps1 <N> -Vendor <dir> [-Replace]
#   <N>       the build number: version 0.18.0-next.<N>
#   -Vendor   the vendor dir (a copy of .ai\vendor)
#   -Replace  overwrite an earlier delivery of the same version
#
# Output: C:\ProgramData\CobblifyNext\0.18.0-next.<N>\Cobblify Launcher (Next).exe
# with resources\ beside it, and C:\ProgramData\CobblifyNext\fresh-win.ps1
# (NEXT_DELIVER_ROOT overrides the root). Every account on the PC can read it.

param(
  [Parameter(Mandatory = $true, Position = 0)] [string]$N,
  [Parameter(Mandatory = $true)] [string]$Vendor,
  [switch]$Replace
)

Set-StrictMode -Version 2
$ErrorActionPreference = 'Stop'

function Die([string]$s) { [Console]::Error.WriteLine("next-build: $s"); exit 1 }
function Step([string]$s) { Write-Output "==> $s" }
function Check([string]$s) { Write-Output "  ok  $s" }

$NEXT_BASE_VERSION = '0.18.0'
$NEXT_NAME = 'Cobblify Launcher (Next)'
$NEXT_IDENTIFIER = 'club.cobblify.launcher.next'
# Hosts an updater-enabled build embeds (updater.rs: the URL is compiled in verbatim).
$UPDATE_HOSTS = @('workers.dev', 'bedwarsqol-stats')
# Always in the binary (updater.rs). Proves the search actually read it.
$ALWAYS_PRESENT = '/launcher/update-event'
$UPDATER_VARS = @('COBBLIFY_UPDATE_URL', 'COBBLIFY_UPDATE_TOKEN', 'COBBLIFY_UPDATER_PUBKEY')

if ($N -notmatch '^[1-9][0-9]*$') { Die 'usage: next-build.ps1 <N> -Vendor <dir> (N a positive integer)' }
$version = "$NEXT_BASE_VERSION-next.$N"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$launcher = Join-Path $repoRoot 'launcher'
if (-not (Test-Path -LiteralPath $Vendor -PathType Container)) { Die "vendor dir not found: $Vendor" }
$Vendor = (Resolve-Path -LiteralPath $Vendor).Path
$deliverRoot = if ($env:NEXT_DELIVER_ROOT) { $env:NEXT_DELIVER_ROOT } else { 'C:\ProgramData\CobblifyNext' }
$exeName = "$NEXT_NAME.exe"

function Sha([string]$f) { return (Get-FileHash -LiteralPath $f -Algorithm SHA256).Hash.ToLowerInvariant() }
function Field($obj, [string]$name) {
  $p = $obj.PSObject.Properties[$name]
  if (-not $p -or -not $p.Value) { Die "manifest has no $name" }
  return [string]$p.Value
}

# 1. The vendor jar is the released one.
Step "checking the vendor jar in $Vendor"
$vm = Join-Path $Vendor 'manifest.json'
if (-not (Test-Path -LiteralPath $vm)) { Die "$vm not found" }
$manifest = Get-Content -LiteralPath $vm -Raw | ConvertFrom-Json
$modVersion = Field $manifest 'mod_version'
if ($modVersion -notmatch '^[0-9]+\.[0-9]+\.[0-9]+$') { Die "vendor mod_version '$modVersion' is not X.Y.Z; the launcher only accepts release-named jars" }
$pairs = @(,@('ornithe_jar', 'ornithe_sha256'))
foreach ($pair in $pairs) {
  $name = Field $manifest $pair[0]; $want = Field $manifest $pair[1]
  if ($name -notmatch '^[0-9A-Za-z._+-]+\.jar$') { Die "jar name '$name' is not a plain .jar name" }
  $f = Join-Path $Vendor $name
  if (-not (Test-Path -LiteralPath $f)) { Die "vendor jar $name missing" }
  $got = Sha $f
  if ($got -ne $want.ToLowerInvariant()) { Die "$name sha256 $got does not match the vendor manifest ($want)" }
  Check "$name matches the vendor manifest"
}

# 2. Build, blank, with no updater.
Step "building $NEXT_NAME $version (updater values unset)"
$resSrc = Join-Path $launcher 'src-tauri\resources'
$dirty = @(Get-ChildItem -LiteralPath $resSrc -Recurse -Force -File | Where-Object { $_.Name -like '*.jar' -or $_.Name -eq 'manifest.json' })
if ($dirty.Count -gt 0) { Die 'launcher\src-tauri\resources holds staged jars or a manifest; the build must be blank' }
foreach ($v in $UPDATER_VARS) { [Environment]::SetEnvironmentVariable($v, $null, 'Process') }
$conf = Join-Path ([IO.Path]::GetTempPath()) "cobblify-next-$version.conf.json"
$confJson = @{ productName = $NEXT_NAME; identifier = $NEXT_IDENTIFIER; version = $version } | ConvertTo-Json -Compress
[IO.File]::WriteAllText($conf, $confJson, (New-Object System.Text.UTF8Encoding $false))
$builtExe = Join-Path $launcher 'src-tauri\target\release\cobblify-launcher.exe'
# The tauri CLI rewrites Cargo.toml with LF endings; on a CRLF checkout that leaves the tree
# dirty and the next `git push win` refused. Put it back when that is all that changed.
$cargoToml = 'launcher/src-tauri/Cargo.toml'
& git -C $repoRoot diff --quiet -- $cargoToml
$cargoWasClean = ($LASTEXITCODE -eq 0)
$started = Get-Date
Push-Location $launcher
try {
  & npm.cmd ci
  if ($LASTEXITCODE -ne 0) { Die 'npm ci failed' }
  & npx.cmd --no-install tauri build --no-bundle --config $conf
  if ($LASTEXITCODE -ne 0) { Die 'tauri build failed' }
} finally {
  Pop-Location
  Remove-Item -LiteralPath $conf -ErrorAction SilentlyContinue
  if ($cargoWasClean) {
    & git -C $repoRoot diff --quiet --ignore-cr-at-eol -- $cargoToml
    if ($LASTEXITCODE -eq 0) { & git -C $repoRoot checkout -- $cargoToml 2>$null }
  }
}
if (-not (Test-Path -LiteralPath $builtExe)) { Die "no exe at $builtExe" }
if ((Get-Item -LiteralPath $builtExe).LastWriteTime -lt $started.AddSeconds(-5)) { Die "$builtExe was not rebuilt" }
Check 'built'

# 3. Stage the exe and its resources.
Step 'staging'
$stage = Join-Path $launcher "src-tauri\target\next\$version"
if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Recurse -Force }
[void](New-Item -ItemType Directory -Path $stage)
Copy-Item -LiteralPath $builtExe -Destination (Join-Path $stage $exeName)
# The release workflow's own writer stages the jar and writes the manifest the launcher reads
# (exactly ornithe_jar, ornithe_sha256, mod_version), whatever extra keys the vendor manifest has.
& node (Join-Path $launcher 'tools\stage-update-resources.mjs') (Join-Path $stage 'resources') (Join-Path $Vendor (Field $manifest 'ornithe_jar')) $modVersion
if ($LASTEXITCODE -ne 0) { Die 'staging the resources failed' }
Check 'staged'

# 4. Verify what will be handed over.
function Verify-Build([string]$dir) {
  $exe = Join-Path $dir $exeName
  if (-not (Test-Path -LiteralPath $exe)) { Die "${dir}: no $exeName" }
  # The version resource (what Explorer shows) carries the name and version; the identifier is
  # compiled into the exe's embedded config.
  $info = (Get-Item -LiteralPath $exe).VersionInfo
  if ($info.ProductName -ne $NEXT_NAME) { Die "${dir}: product name is '$($info.ProductName)', not '$NEXT_NAME'" }
  if ($info.ProductVersion -ne $version) { Die "${dir}: product version is '$($info.ProductVersion)', not '$version'" }
  $text = [Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes($exe))
  if ($text.IndexOf($NEXT_IDENTIFIER, [StringComparison]::Ordinal) -lt 0) { Die "${dir}: the exe does not carry $NEXT_IDENTIFIER" }
  if ($text -match 'club\.cobblify\.launcher(?!\.next)') { Die "${dir}: the exe carries the stable launcher's identifier" }
  Check "identity $NEXT_IDENTIFIER, `"$NEXT_NAME`", $version"
  if ($text.IndexOf($ALWAYS_PRESENT, [StringComparison]::Ordinal) -lt 0) { Die "${dir}: the search did not find $ALWAYS_PRESENT; the update-host check would prove nothing" }
  foreach ($h in $UPDATE_HOSTS) {
    if ($text.IndexOf($h, [StringComparison]::OrdinalIgnoreCase) -ge 0) { Die "${dir}: the exe contains an update host ($h)" }
  }
  Check 'no update host in the exe'
  $res = Join-Path $dir 'resources'
  $staged = Get-Content -LiteralPath (Join-Path $res 'manifest.json') -Raw | ConvertFrom-Json
  $keys = (@($staged.PSObject.Properties.Name) | Sort-Object) -join ','
  if ($keys -ne 'mod_version,ornithe_jar,ornithe_sha256') { Die "${dir}: resources\manifest.json keys are '$keys', not exactly mod_version, ornithe_jar, ornithe_sha256" }
  foreach ($k in 'mod_version', 'ornithe_jar', 'ornithe_sha256') {
    if ((Field $staged $k) -ne (Field $manifest $k)) { Die "${dir}: resources\manifest.json $k differs from the vendor manifest" }
  }
  $jars = @(Get-ChildItem -LiteralPath $res -File -Filter '*.jar')
  if ($jars.Count -ne 1) { Die "${dir}: resources holds $($jars.Count) jar(s), expected exactly 1" }
  foreach ($pair in $pairs) {
    $f = Join-Path $res (Field $manifest $pair[0])
    if (-not (Test-Path -LiteralPath $f) -or (Sha $f) -ne (Field $manifest $pair[1]).ToLowerInvariant()) { Die "${dir}: bundled $(Field $manifest $pair[0]) differs from the vendor" }
  }
  Check 'the bundled jar matches the vendor manifest'
}
Step 'verifying the staged build'
Verify-Build $stage

# 5. Deliver.
Step "delivering to $deliverRoot\$version"
$dest = Join-Path $deliverRoot $version
if (Test-Path -LiteralPath $dest) {
  if (-not $Replace) { Die "$dest exists; pass -Replace to overwrite it" }
  Remove-Item -LiteralPath $dest -Recurse -Force
}
[void](New-Item -ItemType Directory -Path $dest -Force)
Copy-Item -LiteralPath (Join-Path $stage $exeName) -Destination $dest
Copy-Item -LiteralPath (Join-Path $stage 'resources') -Destination $dest -Recurse
# The reset tool goes beside it: the player's account cannot read this checkout.
Copy-Item -LiteralPath (Join-Path $launcher 'tools\fresh-win.ps1') -Destination (Join-Path $deliverRoot 'fresh-win.ps1') -Force
# Readable (and runnable) by every account on the PC: the Users group, by SID.
& icacls.exe $deliverRoot /grant '*S-1-5-32-545:(OI)(CI)RX' /T /Q | Out-Null
if ($LASTEXITCODE -ne 0) { Die "could not grant Users read access to $deliverRoot" }
Check 'readable by every account'
Step 'verifying the delivered copy'
Verify-Build $dest
if ((Sha (Join-Path $deliverRoot 'fresh-win.ps1')) -ne (Sha (Join-Path $launcher 'tools\fresh-win.ps1'))) { Die 'the delivered fresh-win.ps1 differs from the checkout' }
Check 'fresh-win.ps1 delivered'

Write-Output ''
Write-Output "Delivered: $dest\$exeName"
Write-Output "  exe sha256 $(Sha (Join-Path $dest $exeName))"
Write-Output 'Only open it with your setup set aside:'
Write-Output "  powershell -ExecutionPolicy Bypass -File $deliverRoot\fresh-win.ps1 aside all"

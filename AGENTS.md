# BedwarsQOL Agent Instructions

## Project shape

- This is a Java 8 Minecraft 1.8.9 mod built with Gradle. The game tree is `ornithe/` (Fabric
  Loader on Ornithe, run on Java 25 through a Prism instance the launcher builds); its sources are
  under `ornithe/src/main/`.
- `common/src/` holds platform-neutral code that imports no Minecraft, Fabric, LWJGL or Mixin
  type. The Ornithe build compiles it as additional main and test source directories. Edit it once.
- Writing **new** platform-neutral code? Put it straight in `common/`.
- Build with `cd ornithe && ./gradlew build`. Gradle runs on JDK 25, picked by
  `ornithe/gradle/gradle-daemon-jvm.properties`; Ploceus maps it to MCP names. The mod version is
  `mod_version` in `ornithe/gradle.properties`. Run narrower relevant checks first when available.
  Note `harness.LaneContrastTest` (in `ornithe/src/test`) is a wall-clock benchmark, not a
  correctness test. It dominates the suite runtime and is timing-sensitive.
- There is no per-push CI. The only workflows are the manual launcher release pair
  (`Launcher Update Candidate`, `Promote Launcher Update`); every other check runs locally.
- The `launcher/` Tauri app builds and tests on Windows as well as macOS - see `launcher/README.md`,
  "Build on Windows".

## UI dev loop

- For GUI and HUD work, use the live dev client instead of building jars: `tools/devloop/cobdev`
  hot-swaps code into a running game, opens and clicks Cobblify screens, and saves screenshots you
  can look at. The game runs in the user's account (agents cannot open windows); read
  `tools/devloop/README.md` before using it. One worktree drives it at a time (`cobdev status`).
- It runs the Ornithe tree. A screenshot from it is real Minecraft rendering, but a build alone or
  a screenshot is not proof of behavior in a real game session.

## Windows build box

- A Windows 11 machine is reachable from this Mac as `ssh win` (Tailscale +
  OpenSSH, key auth, PowerShell 5.1 shell). Clone lives at
  `C:\Users\agent\Cobblify`. Rust, Node 22, git and the launcher toolchain are
  installed; see `launcher/README.md` "Build on Windows" for the build commands.
- The box has no GitHub credentials. Ship code to it by pushing from the Mac:
  `git push win <branch>`, then `ssh win 'cd C:\Users\agent\Cobblify; git checkout <branch>'`.
  The clone uses `receive.denyCurrentBranch=updateInstead`, so a push refuses
  if the Windows working tree is dirty.
- Run builds and tests with `ssh win 'cd C:\Users\agent\Cobblify\launcher; <command>'`.
  PowerShell prints git's stderr (e.g. "Switched to branch") as a red
  NativeCommandError; that is not a failure, check the exit code and output.
- This is for iteration and manual verification. Release exes still come from
  the `Launcher Update Candidate` workflow.

## Releases

- Every launcher release build runs on the owner's machines, never GitHub-hosted runners:
  `python3 tools/local-ci/run-release.py` (add `--publish-dev` for a dev build). It needs this
  Mac and the Windows box (`ssh win`) up. Do not dispatch `Launcher Update Candidate` with
  `local_build=false`; hosted Mac minutes count 10x against the account's free allowance.
- If a local build cannot run (machine down, runner fails), stop and tell the user; do not fall
  back to hosted runners without their explicit say-so.
- `Promote Launcher Update` runs on hosted Linux and stays as is.

## Safety

- Read `git status --short` before editing.
- Preserve unrelated and pre-existing changes. Never discard or overwrite them.
- Treat generated output, game logs, credentials, API keys, and player data as sensitive.
- Do not claim Minecraft runtime behavior was verified unless the relevant client scenario was actually exercised.
- Prefer focused changes over opportunistic refactors.

## Workflow selection

Use the normal workflow for small, well-understood changes: inspect, implement, run relevant checks, and summarize.

Use the `deep-change` workflow when the user invokes it or when work involves unclear game behavior, mixins, networking, compatibility, security, architectural changes, migrations, or a bug whose cause requires substantial research. Do not impose this workflow on routine edits unless the risk justifies it.

The shared protocol is `.ai/workflows/deep-change.md`. Provider skills are thin entry points to that protocol.

## Coordination files

- `.ai/TASK.md`: user-owned task contract: problem, scope, constraints, acceptance criteria, and approval state.
- `.ai/PLAN.md`: planner-owned research and proposed implementation plan.
- `.ai/REVIEW.md`: reviewer-owned findings. Reviewers do not edit implementation code unless explicitly asked later to implement fixes.
- `.ai/HANDOFF.md`: implementer-owned concise state for the next agent or session.

Do not treat these files as automatic orchestration. Follow the ownership and stage rules in the selected workflow. Never overwrite another role's artifact without being assigned that role.

## Verification

- Record exact commands and outcomes in `.ai/HANDOFF.md` during a deep-change run.
- Distinguish passing checks, failing checks, and checks not run.
- A build alone does not prove in-game behavior. State any remaining manual verification clearly.

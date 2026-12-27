//! Process inspection - the privacy boundary.
//!
//! This is the ONLY file in the crate allowed to `use sysinfo`. The game JVM carries a live
//! Minecraft `--accessToken` in its argv, so the launcher must never hold a process command
//! line. The snapshot below requests the executable path and nothing else; Phase 0
//! proved empirically that this leaves `Process::cmd()` empty (see the canary test below).
//!
//! `System::new_all()`, `System::refresh_all()` and `ProcessRefreshKind::everything()` all
//! populate argv and must never appear in non-test code.
//!
//! Path identity is per-platform: macOS keeps exact comparison; Windows compares
//! component-wise and case-insensitively, because NTFS treats `C:\Users\JANE` and
//! `C:\Users\Jane` as the same path and a case-sensitive match would silently break
//! both Prism detection and the setup's game gate.

use std::ffi::OsStr;
use std::path::{Path, PathBuf};

use sysinfo::{ProcessRefreshKind, ProcessesToUpdate, System, UpdateKind};

/// The computer's memory in bytes.
pub fn computer_memory() -> u64 {
    let mut system = System::new();
    system.refresh_memory();
    system.total_memory()
}

/// The system's name and version, as "macOS 27.0" or "Windows 11 (26200)".
pub fn system_name() -> String {
    let name = if cfg!(target_os = "macos") { "macOS".into() } else { System::name().unwrap_or_default() };
    format!("{name} {}", System::os_version().unwrap_or_default())
}

/// The default process snapshot shape: executable path only. The scan path
/// additionally refreshes the owning user (`scan_snapshot`) - and nothing
/// else, ever: argv carries the game's live access token (see the module
/// header, `exe_only_snapshot_leaves_argv_empty`, and
/// `scan_snapshot_leaves_argv_empty`).
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
fn exe_snapshot() -> System {
    let mut system = System::new();
    system.refresh_processes_specifics(
        ProcessesToUpdate::All,
        true,
        ProcessRefreshKind::nothing().with_exe(UpdateKind::Always),
    );
    system
}

/// The first running process whose executable is EXACTLY one of `exes` (exact equality:
/// loose substring matching would also hit an app's helper processes).
#[cfg(target_os = "macos")]
fn pid_with_exe_among(exes: &[PathBuf]) -> Option<u32> {
    exe_snapshot()
        .processes()
        .iter()
        .find(|(_, process)| process.exe().is_some_and(|exe| exes.iter().any(|w| w == exe)))
        .map(|(pid, _)| pid.as_u32())
}

/// Whether Prism Launcher's own app is running (its bundle's main executable, by an exact
/// path match), or `Err` when that cannot be told. The launch watch waits as long
/// as it runs and no game has appeared (TEST-NOTES 2).
#[cfg(target_os = "macos")]
pub fn prism_running_checked() -> Result<bool, String> {
    let home = std::env::var_os("HOME").map(PathBuf::from).ok_or("no home folder")?;
    let mut apps = crate::prism::app_candidates(&home);
    if crate::prism::find_app_in(&apps).is_none() {
        apps.extend(crate::prism::find_app(&home));
    }
    let exes: Vec<PathBuf> = apps.iter().map(|a| a.join(crate::prism::BUNDLE_EXE)).collect();
    Ok(pid_with_exe_among(&exes).is_some())
}

/// Windows: any process of THIS account whose executable is named `prismlauncher.exe`
/// (caseless), wherever it was installed: an installed, Scoop or portable Prism alike.
/// `Err` when this process's own account can't be read (the launch watch then keeps waiting).
#[cfg(windows)]
pub fn prism_running_checked() -> Result<bool, String> {
    own_prism_exe().map(|exe| exe.is_some())
}

/// The executable of a running Prism of this account (see `prism_running_checked`), for
/// finding a portable Prism that is open. None when there is none or it can't be told.
#[cfg(windows)]
pub fn running_prism_exe() -> Option<PathBuf> {
    own_prism_exe().ok().flatten()
}

/// One exe + owner snapshot; only processes whose owner is provably this process's own
/// account count (another signed-in player's Prism is not this player's, even when an
/// elevated Cobblify could read its path).
#[cfg(windows)]
fn own_prism_exe() -> Result<Option<PathBuf>, String> {
    let system = scan_snapshot();
    let own = system
        .process(sysinfo::Pid::from_u32(std::process::id()))
        .and_then(|p| p.user_id().cloned())
        .ok_or("Cannot tell whether Prism is running.")?;
    Ok(system
        .processes()
        .values()
        .filter(|p| p.user_id() == Some(&own))
        .filter_map(|p| p.exe())
        .find(|exe| is_prism_exe(exe))
        .map(Path::to_path_buf))
}

#[cfg_attr(not(windows), allow(dead_code))]
fn is_prism_exe(exe: &Path) -> bool {
    exe.file_name()
        .is_some_and(|name| caseless_component_eq(name, OsStr::new(crate::prism::WIN_EXE)))
}

/// Not told elsewhere: the launch watch keeps waiting while no game has appeared.
#[cfg(not(any(target_os = "macos", windows)))]
pub fn prism_running_checked() -> Result<bool, String> {
    Err("Cannot tell whether Prism is running.".to_string())
}

/// A game-JVM enumeration that also answers for its own completeness.
pub struct GameJvmScan {
    pub pids: Vec<u32>,
    /// Whether "no game JVM was found" may be trusted as authoritative.
    /// Proven, not assumed, by two independent checks:
    ///
    /// 1. Reconciliation: every pid a SEPARATE raw kernel enumeration saw
    ///    must either appear in the snapshot or be provably dead
    ///    (`process_exists == DefinitelyGone`). A snapshot that silently
    ///    truncated (sysinfo's Windows iteration stops on ANY error) loses
    ///    live pids and fails this.
    /// 2. Per-process readability: a SAME-USER process whose executable
    ///    lookup failed could itself be the game JVM, so unless it is
    ///    provably dead the snapshot may not claim absence. Other users'
    ///    processes cannot be our game and are exempt (on Windows their
    ///    exe lookup routinely fails).
    ///
    /// `complete: false` never blocks discovery - found pids are still
    /// returned - it only downgrades "nothing found" to uncertainty.
    pub complete: bool,
}

/// Snapshot for the running-Prism check (Windows): executable path plus owning user,
/// nothing else. Argv stays off-limits exactly as in `exe_snapshot` (the canary test covers
/// this refresh shape too).
#[cfg_attr(not(windows), allow(dead_code))]
fn scan_snapshot() -> System {
    let mut system = System::new();
    system.refresh_processes_specifics(
        ProcessesToUpdate::All,
        true,
        ProcessRefreshKind::nothing()
            .with_exe(UpdateKind::Always)
            .with_user(UpdateKind::Always),
    );
    system
}

/// A Prism game for one instance: a Java process (exe `.../bin/java`) whose WORKING
/// DIRECTORY is inside `game_dir`. Prism starts the game JVM in the instance's game folder.
/// Read from an exe + cwd + user snapshot - never the command line, which carries the
/// game's live access token (`no_production_snapshot_holds_any_command_line` covers this
/// shape too).
///
/// `complete` is the game scan's proof (raw-list reconciliation, readable same-user exes),
/// plus: a same-user Java process whose working directory cannot be read could be this
/// game, so unless it is provably dead "none found" is not trusted.
pub fn java_in_dir_scan(game_dir: &Path) -> GameJvmScan {
    scan_cwd_in(game_dir, is_game_java_tail)
}

fn scan_cwd_in(dir: &Path, is_candidate: impl Fn(&Path) -> bool) -> GameJvmScan {
    use crate::process_liveness::{process_exists, IdentityCheck};
    let raw = raw_pid_list();
    let system = cwd_snapshot();
    let mut wanted = vec![dir.to_path_buf()];
    if let Ok(real) = std::fs::canonicalize(dir) {
        if real != dir {
            wanted.push(real);
        }
    }
    let inside = |cwd: &Path| wanted.iter().any(|w| path_has_prefix(cwd, w));
    let own_uid = system
        .process(sysinfo::Pid::from_u32(std::process::id()))
        .and_then(|p| p.user_id().cloned());
    let mut pids = Vec::new();
    let mut unreadable_cwd = false;
    for (pid, process) in system.processes() {
        if !process.exe().is_some_and(&is_candidate) {
            continue;
        }
        match process.cwd() {
            Some(cwd) if !cwd.as_os_str().is_empty() => {
                if inside(cwd) {
                    pids.push(pid.as_u32());
                }
            }
            _ => {
                let other_user = match (process.user_id(), own_uid.as_ref()) {
                    (Some(uid), Some(own)) => uid != own,
                    _ => false,
                } || other_account(pid.as_u32());
                if !other_user && process_exists(pid.as_u32()) != IdentityCheck::DefinitelyGone {
                    unreadable_cwd = true;
                }
            }
        }
    }
    GameJvmScan {
        complete: !unreadable_cwd && scan_is_complete(&system, raw),
        pids,
    }
}

/// Snapshot for `java_in_dir_scan`: executable path, working directory and owning user.
/// Never argv.
fn cwd_snapshot() -> System {
    let mut system = System::new();
    system.refresh_processes_specifics(
        ProcessesToUpdate::All,
        true,
        ProcessRefreshKind::nothing()
            .with_exe(UpdateKind::Always)
            .with_cwd(UpdateKind::Always)
            .with_user(UpdateKind::Always),
    );
    system
}

/// An own-user process whose executable path cannot be read only makes a scan
/// uncertain if it could be a game JVM. macOS cannot read the path of a process
/// whose binary was replaced after it started (an app that updated itself while
/// running - a browser, Discord, a game launcher), and such a process would
/// otherwise keep every scan "incomplete" for as long as it lives, leaving
/// setup's game gate waiting forever. The kernel's short process name (p_comm,
/// not argv) of a JVM is `java`; anything else cannot be the game. An empty or
/// unreadable name still fails closed.
fn could_be_java(name: &std::ffi::OsStr) -> bool {
    let name = name.to_string_lossy().to_ascii_lowercase();
    name.is_empty() || name.contains("java")
}

fn scan_is_complete(system: &System, raw: Option<Vec<u32>>) -> bool {
    use crate::process_liveness::{process_exists, IdentityCheck};
    let own_pid = sysinfo::Pid::from_u32(std::process::id());
    let Some(own) = system.process(own_pid) else {
        return false;
    };
    if own.exe().is_none_or(|e| e.as_os_str().is_empty()) {
        return false;
    }
    let Some(own_uid) = own.user_id() else {
        return false;
    };
    for (pid, process) in system.processes() {
        if *pid == own_pid {
            continue;
        }
        // PID 4 is Windows' kernel System process. It has neither a normal
        // user token nor an executable path, and it cannot be a game JVM.
        // Treating that expected shape as an unreadable same-user process
        // makes every otherwise-complete Windows scan permanently uncertain.
        #[cfg(windows)]
        if is_windows_system_pid(pid.as_u32()) {
            continue;
        }
        // Only a KNOWN different user is exempt; a failed uid lookup could
        // be our own process and must fail closed like a failed exe lookup.
        let provably_other_user = process.user_id().is_some_and(|uid| uid != own_uid);
        if provably_other_user {
            continue;
        }
        if process.exe().is_none_or(|e| e.as_os_str().is_empty())
            && process_exists(pid.as_u32()) != IdentityCheck::DefinitelyGone
            && could_be_java(process.name())
            && !other_account(pid.as_u32())
        {
            return false;
        }
    }
    let Some(raw) = raw else {
        return false;
    };
    raw.into_iter().all(|pid| {
        system.process(sysinfo::Pid::from_u32(pid)).is_some()
            || process_exists(pid) == IdentityCheck::DefinitelyGone
            || other_account(pid)
    })
}

/// Whether the OS refuses to let this process even signal `pid` (`kill(pid, 0)` failing
/// with EPERM): it belongs to another account, so it cannot be this player's game. macOS
/// hides some of another logged-in account's processes from the snapshot entirely, and
/// without this every scan on a Mac with two accounts in use stays incomplete and setup's
/// game gate fails with Try again. Root may signal anything, so this never fires as root.
#[cfg(unix)]
fn other_account(pid: u32) -> bool {
    extern "C" {
        fn kill(pid: i32, sig: i32) -> i32;
    }
    const EPERM: i32 = 1;
    let Ok(pid) = i32::try_from(pid) else {
        return false;
    };
    if pid <= 0 {
        return false;
    }
    // Signal 0 only checks that the process exists and may be signalled; nothing is sent.
    let refused = unsafe { kill(pid, 0) } == -1;
    refused && std::io::Error::last_os_error().raw_os_error() == Some(EPERM)
}

#[cfg(not(unix))]
fn other_account(_pid: u32) -> bool {
    false
}

#[cfg(windows)]
fn is_windows_system_pid(pid: u32) -> bool {
    pid == 4
}

/// Pid enumeration independent of the sysinfo snapshot - the reconciliation
/// source for `scan_is_complete`. Returns None on any failure (fails the
/// scan closed).
#[cfg(target_os = "macos")]
fn raw_pid_list() -> Option<Vec<u32>> {
    // libproc's byte-counted two-call pattern; same header family as the
    // proc_pidinfo binding in `process_liveness`.
    extern "C" {
        fn proc_listallpids(
            buffer: *mut std::ffi::c_void,
            buffersize: std::ffi::c_int,
        ) -> std::ffi::c_int;
    }
    const PID_BYTES: usize = std::mem::size_of::<i32>();
    unsafe {
        // BOTH returns are PID COUNTS: Apple's wrapper divides the kernel's
        // byte count by sizeof(int) before returning (libproc.c,
        // proc_listallpids). Only the buffersize ARGUMENT is bytes.
        let needed = proc_listallpids(std::ptr::null_mut(), 0);
        if needed <= 0 {
            return None;
        }
        // Headroom for processes spawned between the two calls.
        let cap = needed as usize + 64;
        let mut buf = vec![0i32; cap];
        let got = proc_listallpids(buf.as_mut_ptr().cast(), (cap * PID_BYTES) as std::ffi::c_int);
        if got <= 0 {
            return None;
        }
        let count = (got as usize).min(cap);
        Some(buf[..count].iter().filter(|p| **p > 0).map(|p| *p as u32).collect())
    }
}

#[cfg(windows)]
fn raw_pid_list() -> Option<Vec<u32>> {
    use windows_sys::Win32::System::ProcessStatus::K32EnumProcesses;
    let mut cap = 1024usize;
    loop {
        let mut buf = vec![0u32; cap];
        let mut used_bytes = 0u32;
        let ok = unsafe { K32EnumProcesses(buf.as_mut_ptr(), (cap * 4) as u32, &mut used_bytes) };
        if ok == 0 {
            return None;
        }
        let count = used_bytes as usize / 4;
        if count < cap {
            buf.truncate(count);
            buf.retain(|p| *p > 0);
            return Some(buf);
        }
        cap *= 2;
    }
}

#[cfg(all(not(windows), not(target_os = "macos")))]
fn raw_pid_list() -> Option<Vec<u32>> {
    // Any entry error fails the whole enumeration closed - a partial raw
    // list would silently weaken the reconciliation it exists to serve.
    let mut pids = Vec::new();
    for entry in std::fs::read_dir("/proc").ok()? {
        let entry = entry.ok()?;
        if let Some(pid) = entry.file_name().to_str().and_then(|n| n.parse::<u32>().ok()) {
            pids.push(pid);
        }
    }
    Some(pids)
}

// Per-platform path identity. macOS keeps the exact std comparisons it has
// always used; Windows dispatches to the caseless component logic below.

#[cfg(not(windows))]
fn path_has_prefix(path: &Path, prefix: &Path) -> bool {
    path.starts_with(prefix)
}

#[cfg(windows)]
fn path_has_prefix(path: &Path, prefix: &Path) -> bool {
    caseless_has_prefix(path, prefix)
}

#[cfg(not(windows))]
fn is_game_java_tail(exe: &Path) -> bool {
    exe.ends_with("bin/java")
}

#[cfg(windows)]
fn is_game_java_tail(exe: &Path) -> bool {
    caseless_ends_with(exe, Path::new("bin/javaw.exe"))
        || caseless_ends_with(exe, Path::new("bin/java.exe"))
}

// The caseless component logic itself is platform-neutral so its tests run
// everywhere; only the dispatch above is cfg'd. Unicode lowercasing can
// diverge from NTFS's own casing table for exotic non-ASCII names - accepted
// in PLAN.md - and is strictly safer than exact matching on Windows.

#[cfg_attr(not(windows), allow(dead_code))]
fn caseless_component_eq(a: &OsStr, b: &OsStr) -> bool {
    a.to_string_lossy().to_lowercase() == b.to_string_lossy().to_lowercase()
}

#[cfg_attr(not(windows), allow(dead_code))]
fn caseless_has_prefix(path: &Path, prefix: &Path) -> bool {
    let mut components = path.components();
    for want in prefix.components() {
        match components.next() {
            Some(got) if caseless_component_eq(got.as_os_str(), want.as_os_str()) => {}
            _ => return false,
        }
    }
    true
}

#[cfg_attr(not(windows), allow(dead_code))]
fn caseless_ends_with(path: &Path, tail: &Path) -> bool {
    let path: Vec<_> = path.components().collect();
    let tail: Vec<_> = tail.components().collect();
    if tail.len() > path.len() {
        return false;
    }
    path[path.len() - tail.len()..]
        .iter()
        .zip(&tail)
        .all(|(a, b)| caseless_component_eq(a.as_os_str(), b.as_os_str()))
}

#[cfg(test)]
mod tests {
    #[test]
    fn an_unreadable_non_java_process_does_not_make_a_scan_uncertain() {
        use std::ffi::OsStr;
        assert!(!super::could_be_java(OsStr::new("claude")));
        assert!(!super::could_be_java(OsStr::new("Google Chrome Helper")));
        assert!(super::could_be_java(OsStr::new("java")));
        assert!(super::could_be_java(OsStr::new("JavaAppLauncher")));
        assert!(super::could_be_java(OsStr::new("")), "an unreadable name fails closed");
    }

    use super::*;
    use std::process::Command;
    use sysinfo::Pid;

    const CANARY: &str = "COBBLIFY_CANARY_7F2A9C4E";

    /// Kills and reaps the canary child on every exit path, panic included.
    /// The child is single-process by construction on both platforms, so
    /// killing the tracked PID is complete cleanup - nothing to orphan.
    struct KillOnDrop {
        child: std::process::Child,
        /// Unix only: the held write end of the child's stdin pipe. While it
        /// lives, the shell stays blocked in its `read` builtin.
        _stdin: Option<std::process::ChildStdin>,
    }

    impl Drop for KillOnDrop {
        fn drop(&mut self) {
            let _ = self.child.kill();
            let _ = self.child.wait();
        }
    }

    /// The shell blocks on its own `read` BUILTIN against our pipe: one
    /// process, the token in its own argv, no external command is ever
    /// spawned, nothing can be exec-replaced or orphaned.
    #[cfg(unix)]
    fn spawn_canary() -> KillOnDrop {
        let mut child = Command::new("/bin/sh")
            .arg("-c")
            .arg(format!("{CANARY}=1; read _l"))
            .stdin(std::process::Stdio::piped())
            .spawn()
            .expect("spawn canary child");
        let stdin = child.stdin.take();
        KillOnDrop {
            child,
            _stdin: stdin,
        }
    }

    /// Single-process sleeper: `Start-Sleep` is an in-process cmdlet, the
    /// token rides in the tracked PID's own `-Command` argument, and there
    /// are no descendants (`cmd /C ping` was rejected for exactly that -
    /// killing the parent orphans `ping.exe`).
    #[cfg(windows)]
    fn spawn_canary() -> KillOnDrop {
        let child = Command::new("powershell")
            .args([
                "-NoProfile",
                "-Command",
                &format!("${CANARY}=1; Start-Sleep -Seconds 30"),
            ])
            .spawn()
            .expect("spawn canary child");
        KillOnDrop {
            child,
            _stdin: None,
        }
    }

    /// Regression test for the Phase 0 finding (H8): an exe-only refresh does not populate
    /// argv. It spawns its own throwaway child carrying a unique token in its command line,
    /// takes the production snapshot, and asserts the token is not reachable.
    ///
    /// This test calls `Process::cmd()` - the one place in the crate that may - precisely
    /// because it is proving the ABSENCE of argv. The positive control below refreshes argv
    /// deliberately, scoped to this test's own child PID only, and must surface the EXACT
    /// token, so that the main assertion cannot pass vacuously (e.g. if the OS simply
    /// refused to hand out any command line, or the child never carried the token at all).
    #[test]
    fn exe_only_snapshot_leaves_argv_empty() {
        let guard = spawn_canary();
        let pid = Pid::from_u32(guard.child.id());

        // Give the kernel a moment to publish the new process.
        std::thread::sleep(std::time::Duration::from_millis(250));

        let mut system = System::new();
        system.refresh_processes_specifics(
            ProcessesToUpdate::All,
            true,
            ProcessRefreshKind::nothing().with_exe(UpdateKind::Always),
        );
        let seen = system
            .process(pid)
            .expect("canary child must appear in the snapshot");
        assert!(
            seen.cmd().is_empty(),
            "exe-only refresh leaked argv: {:?}",
            seen.cmd()
        );

        // Positive control, this test's own child only, exact token required.
        let mut full = System::new();
        full.refresh_processes_specifics(
            ProcessesToUpdate::Some(&[pid]),
            true,
            ProcessRefreshKind::everything(),
        );
        let control = full.process(pid).expect("canary child still alive");
        assert!(
            control
                .cmd()
                .iter()
                .any(|arg| arg.to_string_lossy().contains(CANARY)),
            "positive control did not surface the canary token, so the main \
             assertion proves nothing: {:?}",
            control.cmd()
        );
    }

    #[test]
    fn running_check_is_side_effect_free() {
        // Whatever the answer is on this machine, the call must complete without panicking
        // or mutating anything.
        let _ = prism_running_checked();
    }

    /// Windows' Prism running check matches the exe name only, caseless, in any folder.
    #[cfg(windows)]
    #[test]
    fn a_prism_exe_is_known_by_its_name_in_any_folder() {
        for exe in [
            "C:\\Users\\J\\AppData\\Local\\Programs\\PrismLauncher\\prismlauncher.exe",
            "D:\\Games\\Prism\\PrismLauncher.EXE",
            "/x/prismlauncher.exe",
        ] {
            assert!(is_prism_exe(Path::new(exe)), "{exe}");
        }
        for exe in ["C:\\P\\prismlauncher_updater.exe", "C:\\P\\prismlauncher.exe.bak", "C:\\prismlauncher\\java.exe"] {
            assert!(!is_prism_exe(Path::new(exe)), "{exe}");
        }
    }

    #[test]
    fn caseless_predicates_ignore_component_case_only() {
        assert!(caseless_component_eq(
            OsStr::new("Prism Launcher.EXE"),
            OsStr::new("prism launcher.exe")
        ));
        assert!(!caseless_component_eq(
            OsStr::new("Prism Launchers.exe"),
            OsStr::new("prism launcher.exe")
        ));
        assert!(caseless_has_prefix(
            Path::new("Users/JANE/AppData/Roaming/PrismLauncher/instances/x"),
            Path::new("users/jane/appdata/roaming/prismlauncher/instances")
        ));
        assert!(!caseless_has_prefix(
            Path::new("users/janet/AppData/x"),
            Path::new("users/jane")
        ));
        assert!(caseless_ends_with(
            Path::new("jre/x/bin/JAVAW.EXE"),
            Path::new("bin/javaw.exe")
        ));
        assert!(!caseless_ends_with(
            Path::new("jre/x/bin/notjavaw.exe"),
            Path::new("bin/javaw.exe")
        ));
    }

    /// Positive identity controls over real absolute Windows paths - these
    /// fail under the old case-sensitive `==`/`starts_with`/`ends_with` code
    /// and run for real in the Windows CI job.
    #[cfg(windows)]
    #[test]
    fn windows_identity_is_case_insensitive_for_absolute_paths() {
        let exe = Path::new("C:\\Users\\JANE\\AppData\\Roaming\\PrismLauncher\\java\\abc\\bin\\javaw.exe");
        assert!(path_has_prefix(
            exe,
            Path::new("c:\\users\\Jane\\appdata\\roaming\\prismlauncher\\java")
        ));
        assert!(is_game_java_tail(exe));
        assert!(is_game_java_tail(Path::new("C:\\x\\bin\\JAVA.EXE")));
        assert!(!is_game_java_tail(Path::new("C:\\x\\bin\\notjava.exe")));
    }

    #[cfg(windows)]
    #[test]
    fn the_kernel_system_pid_is_not_a_candidate_user_process() {
        assert!(is_windows_system_pid(4));
        assert!(!is_windows_system_pid(std::process::id()));
    }

    /// A real host can legitimately be uncertain (protected Windows processes, for example).
    /// It must still never invent a game in this nonexistent folder.
    #[test]
    fn a_real_scan_does_not_invent_game_candidates() {
        let scan = java_in_dir_scan(Path::new("/nonexistent-instance-for-this-test"));
        assert!(scan.pids.is_empty(), "no game JVM in a nonexistent folder");
    }

    /// Completeness is proved against a controlled snapshot, independent of other apps on the host.
    #[test]
    fn completeness_requires_a_readable_self_and_every_live_raw_pid() {
        let own = Pid::from_u32(std::process::id());
        let mut system = System::new();
        system.refresh_processes_specifics(
            ProcessesToUpdate::Some(&[own]), true,
            ProcessRefreshKind::nothing().with_exe(UpdateKind::Always).with_user(UpdateKind::Always),
        );
        assert!(scan_is_complete(&system, Some(vec![own.as_u32()])));
        assert!(!scan_is_complete(&system, None), "failed raw enumeration cannot prove absence");
        assert!(!scan_is_complete(&System::new(), Some(vec![own.as_u32()])), "missing self fails closed");
        let child = spawn_canary();
        assert!(!scan_is_complete(&system, Some(vec![own.as_u32(), child.child.id()])),
            "a live process omitted by the snapshot makes it uncertain");
    }

    /// The reconciliation source must be a real, independent enumeration:
    /// it has to contain this very process.
    #[cfg(unix)]
    #[test]
    fn only_a_process_this_account_may_not_signal_is_another_accounts() {
        assert!(!other_account(std::process::id()), "this process is our own");
        assert!(!other_account(0), "pid 0 is never a candidate");
        // pid 1 runs as root: refused to an ordinary account, signallable as root.
        extern "C" {
            fn geteuid() -> u32;
        }
        let root = unsafe { geteuid() } == 0;
        assert_eq!(other_account(1), !root);
    }

    #[test]
    fn the_raw_pid_list_sees_this_process() {
        let raw = raw_pid_list().expect("raw enumeration available");
        assert!(raw.contains(&std::process::id()));
    }

    /// Cardinality lock for the raw enumeration's count semantics: it must
    /// be the same order of magnitude as the snapshot, not a divided prefix
    /// (`proc_listallpids` returns PID counts, not bytes - the confusion
    /// this test exists to catch).
    #[test]
    fn the_raw_pid_list_matches_snapshot_cardinality() {
        let raw = raw_pid_list().expect("raw enumeration available").len();
        let snapshot = scan_snapshot().processes().len();
        assert!(
            raw * 2 > snapshot,
            "raw enumeration ({raw}) is a divided prefix of the snapshot ({snapshot})"
        );
    }

    /// Every production snapshot shape, checked against EVERY process it saw, not only
    /// the canary: `cmd()` must be empty across the whole snapshot. This is the
    /// launcher-wide form of the rule (PLAN round 1 B1) - any new refresh kind that
    /// starts populating argv fails here. The positive control in
    /// `exe_only_snapshot_leaves_argv_empty` proves the OS would hand argv out.
    #[test]
    fn no_production_snapshot_holds_any_command_line() {
        let guard = spawn_canary();
        let pid = Pid::from_u32(guard.child.id());
        std::thread::sleep(std::time::Duration::from_millis(250));
        for (shape, system) in [
            ("exe", exe_snapshot()),
            ("exe+user", scan_snapshot()),
            ("exe+cwd+user", cwd_snapshot()),
        ] {
            assert!(
                system.process(pid).is_some(),
                "{shape}: the canary child must be visible"
            );
            for (seen, process) in system.processes() {
                assert!(
                    process.cmd().is_empty(),
                    "{shape} snapshot leaked argv for pid {seen}"
                );
            }
        }
    }

    /// The running check follows the bundle-derived exe list: a process whose exe is not
    /// one of them (this test binary) never matches, and an empty list matches nothing.
    #[cfg(target_os = "macos")]
    #[test]
    fn the_launcher_pid_matches_only_the_listed_bundle_exes() {
        assert_eq!(pid_with_exe_among(&[]), None);
        let own = std::env::current_exe().unwrap();
        let own = std::fs::canonicalize(&own).unwrap_or(own);
        assert_eq!(
            pid_with_exe_among(&[own]),
            Some(std::process::id()),
            "an exact exe match is found"
        );
        assert_eq!(
            pid_with_exe_among(&[PathBuf::from("/nonexistent/Prism Launcher.app/Contents/MacOS/prismlauncher")]),
            None
        );
    }

    /// The cwd scan reads working directories (the canary runs in a folder of ours and is
    /// found there, and nowhere else) while argv stays empty in that same snapshot.
    #[cfg(unix)]
    #[test]
    fn the_cwd_scan_finds_a_process_by_its_working_directory_without_argv() {
        let dir = tempfile::tempdir().unwrap();
        let game = dir.path().join("minecraft");
        std::fs::create_dir_all(&game).unwrap();
        let mut child = Command::new("/bin/sh")
            .arg("-c")
            .arg(format!("{CANARY}=1; read _l"))
            .current_dir(&game)
            .stdin(std::process::Stdio::piped())
            .spawn()
            .expect("spawn canary child");
        let stdin = child.stdin.take();
        let guard = KillOnDrop { child, _stdin: stdin };
        let pid = guard.child.id();
        std::thread::sleep(std::time::Duration::from_millis(250));

        let system = cwd_snapshot();
        let seen = system.process(Pid::from_u32(pid)).expect("canary visible");
        assert!(seen.cmd().is_empty(), "exe+cwd refresh must never populate argv");
        assert!(seen.cwd().is_some(), "the cwd is readable for our own child");

        // macOS's /bin/sh may exec bash or dash: match any shell.
        let shell = |exe: &Path| exe.file_name().is_some_and(|n| n.to_string_lossy().ends_with("sh"));
        let found = scan_cwd_in(&game, shell);
        assert!(found.pids.contains(&pid), "found by its working directory");
        let elsewhere = scan_cwd_in(&dir.path().join("other"), shell);
        assert!(!elsewhere.pids.contains(&pid));
        // A game folder no Java runs in: nothing found (sh is not a java).
        assert!(!java_in_dir_scan(&game).pids.contains(&pid));
    }

    /// The argv ban holds for the scan snapshot's exe+user refresh shape
    /// exactly as it does for the exe-only shape (same canary discipline).
    #[test]
    fn scan_snapshot_leaves_argv_empty() {
        let guard = spawn_canary();
        let pid = Pid::from_u32(guard.child.id());
        std::thread::sleep(std::time::Duration::from_millis(250));
        let system = scan_snapshot();
        let seen = system
            .process(pid)
            .expect("canary child visible in the scan snapshot");
        assert!(
            seen.cmd().is_empty(),
            "exe+user refresh must never populate argv"
        );
    }
}

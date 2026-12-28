//! Prism Launcher facts, read-only except for the one instance Cobblify makes.
//!
//! * Installed: `Prism Launcher.app` in `/Applications` or `~/Applications`, else - only when
//!   neither holds it - wherever Spotlight knows Prism's bundle id (an app left in Downloads,
//!   say), counting only registrations that are a real install (`usable_registration`).
//!   Windows: `prismlauncher.exe` in the folder the installer recorded, its default per-user
//!   folder, an all-users copy, or Scoop; else the Prism Cobblify remembered, the portable Prism
//!   owning the saved instance, or - the stand-in for Spotlight - a running `prismlauncher.exe`
//!   (`find_exe_among`).
//! * Data: `~/Library/Application Support/PrismLauncher`; Windows: Prism's own rule
//!   (`windows_data_dir`). Instances under its `InstanceDir` (`prismlauncher.cfg`, default
//!   `instances`), Java downloads under `JavaDir` (`java`).
//! * Signed in: `accounts.json` (formatVersion 3) has a non-Offline account whose
//!   `entitlement.ownsMinecraft` is true. It need not be Prism's active one: Cobblify names
//!   the account it launches as (`accounts.rs`).
//! * Made instance: Cobblify's Ornithe instance (`ornithe.rs`), staged under
//!   `<instances>/.cobblify-staging/<random>/` and renamed into place once, never over an
//!   existing folder (Prism watches only the instances folder itself, so the instance must
//!   appear whole, in one rename; `make_instance_from`).
//!
//! PRIVACY: Prism keeps live Microsoft tokens in plain text in `accounts.json`. It is read
//! ONLY through the narrow deserializer below (`parse_accounts`), which keeps `formatVersion`
//! and, per account: whether its `type` is Offline, `active`, `entitlement.ownsMinecraft`,
//! `profile.id`, `profile.name` and the skin picture `profile.skin.data`. Every other key (all
//! tokens, capes, links) is skipped by serde without being kept. The id, name and picture are
//! for Cobblify's own window (`accounts.rs`) and the name for Prism's `--profile`; they go
//! nowhere else. Nothing here may ever print the file or any part of it: the types have no
//! `Debug`, and a failed read says only that it failed.
//!
//! Prism's global settings (`prismlauncher.cfg`) are read, never written.

use std::collections::HashMap;
use std::ffi::{OsStr, OsString};
use std::fmt;
use std::fs;
use std::io::{self, Read};
use std::path::{Component, Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};

use serde::de::value::MapAccessDeserializer;
use serde::de::{Deserializer, IgnoredAny, MapAccess, SeqAccess, Visitor};
use serde::Deserialize;

#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
pub const BUNDLE_NAME: &str = "Prism Launcher.app";
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
pub const BUNDLE_EXE: &str = "Contents/MacOS/prismlauncher";
pub const GLOBAL_CFG: &str = "prismlauncher.cfg";
pub const INSTANCE_CFG: &str = "instance.cfg";
pub const PACK_FILE: &str = "mmc-pack.json";
/// Two levels below the instances folder, so Prism never discovers anything staged there.
/// (`.tmp` is Prism's own and is wiped at its startup.)
pub const STAGING_DIR: &str = ".cobblify-staging";

// ── where things are ────────────────────────────────────────────────────────────

/// Every place a Prism bundle is looked for, in order.
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
pub fn app_candidates(home: &Path) -> Vec<PathBuf> {
    vec![
        Path::new("/Applications").join(BUNDLE_NAME),
        home.join("Applications").join(BUNDLE_NAME),
    ]
}

/// The first candidate whose executable exists.
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
pub fn find_app_in(candidates: &[PathBuf]) -> Option<PathBuf> {
    candidates
        .iter()
        .find(|app| app.join(BUNDLE_EXE).is_file())
        .cloned()
}

/// Prism's bundle identifier (`CFBundleIdentifier`).
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
pub const BUNDLE_ID: &str = "org.prismlauncher.PrismLauncher";

/// The installed Prism. macOS: the app bundle.
#[cfg(target_os = "macos")]
pub fn find_app(home: &Path) -> Option<PathBuf> {
    find_app_with(home, &|| spotlight_lookup_id(Path::new(MDFIND), BUNDLE_ID, LOOKUP_TIMEOUT))
}

/// The installed bundle: a standard folder's first, else the first usable registration the
/// bundle-id `lookup` names (run only when neither standard folder has one) whose executable
/// exists.
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
pub fn find_app_with(home: &Path, lookup: &dyn Fn() -> Vec<PathBuf>) -> Option<PathBuf> {
    find_app_among(&app_candidates(home), lookup)
}

/// `find_app_with` over given standard `candidates` (tests keep the real `/Applications` out).
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
fn find_app_among(candidates: &[PathBuf], lookup: &dyn Fn() -> Vec<PathBuf>) -> Option<PathBuf> {
    find_app_in(candidates).or_else(|| {
        lookup()
            .into_iter()
            .find(|app| usable_registration(app) && app.join(BUNDLE_EXE).is_file())
    })
}

/// The longest the bundle-id lookup may take; past it, nothing was found.
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
pub(crate) const LOOKUP_TIMEOUT: Duration = Duration::from_secs(2);
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
pub(crate) const MDFIND: &str = "/usr/bin/mdfind";

/// Folder names whose contents are never an install: the Trash, Time Machine and local
/// snapshots, macOS's own bookkeeping, and Gatekeeper's App Translocation copies.
const UNUSABLE_DIRS: &[&str] = &[
    ".Trash",
    ".Trashes",
    "Backups.backupdb",
    ".MobileBackups",
    ".timemachine",
    ".DocumentRevisions-V100",
    ".Spotlight-V100",
    "AppTranslocation",
];

/// Whether a bundle-id registration may be taken as the install, by its path alone:
/// absolute, a `.app`, not under `/Volumes` (a mounted installer image, another disk or a
/// backup volume - it can vanish, and it is not where the player installed the app), and
/// not inside any `UNUSABLE_DIRS` folder.
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
pub fn usable_registration(path: &Path) -> bool {
    if !path.is_absolute() || path.starts_with("/Volumes") {
        return false;
    }
    let is_app = path
        .extension()
        .and_then(OsStr::to_str)
        .is_some_and(|e| e.eq_ignore_ascii_case("app"));
    is_app
        && !path.components().any(|c| match c {
            Component::Normal(name) => UNUSABLE_DIRS.iter().any(|d| OsStr::new(d) == name),
            _ => false,
        })
}

/// Runs `program -0 "kMDItemCFBundleIdentifier == '<bundle_id>'"` (Spotlight's
/// LaunchServices metadata) for at most `timeout` and reads its NUL-separated paths. A
/// missing program, a non-zero exit or the timeout (the child is killed) all answer nothing
/// found. Never blocks past the timeout.
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
pub fn spotlight_lookup_id(program: &Path, bundle_id: &str, timeout: Duration) -> Vec<PathBuf> {
    let mut cmd = Command::new(program);
    cmd.arg("-0")
        .arg(format!("kMDItemCFBundleIdentifier == '{bundle_id}'"));
    run_bounded(cmd, timeout)
        .map(|out| {
            out.split(|b| *b == 0)
                .filter(|p| !p.is_empty())
                .map(|p| PathBuf::from(String::from_utf8_lossy(p).into_owned()))
                .collect()
        })
        .unwrap_or_default()
}

/// A command's stdout when it exits successfully within `timeout`; None otherwise. The
/// output is read on its own thread so a full pipe cannot stall the child, and that thread
/// is waited for only up to the deadline.
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
pub(crate) fn run_bounded(mut cmd: Command, timeout: Duration) -> Option<Vec<u8>> {
    let deadline = Instant::now() + timeout;
    let mut child = cmd
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .ok()?;
    let Some(mut stdout) = child.stdout.take() else {
        let _ = child.kill();
        let _ = child.wait();
        return None;
    };
    let (tx, rx) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        let mut buf = Vec::new();
        let _ = stdout.read_to_end(&mut buf);
        let _ = tx.send(buf);
    });
    loop {
        match child.try_wait() {
            Ok(Some(status)) => {
                if !status.success() {
                    return None;
                }
                let left = deadline.saturating_duration_since(Instant::now());
                return rx.recv_timeout(left.max(Duration::from_millis(50))).ok();
            }
            Ok(None) if Instant::now() < deadline => {
                std::thread::sleep(Duration::from_millis(15));
            }
            _ => {
                let _ = child.kill();
                let _ = child.wait();
                return None;
            }
        }
    }
}

/// Prism's executable in a Windows install folder.
#[cfg_attr(not(windows), allow(dead_code))]
pub const WIN_EXE: &str = "prismlauncher.exe";
/// The install folder's name (the installer's `Launcher_CommonName`).
#[cfg_attr(not(windows), allow(dead_code))]
const WIN_DIR: &str = "PrismLauncher";
/// Where Cobblify remembers a Prism found outside the standard places (Windows).
#[cfg_attr(not(windows), allow(dead_code))]
const REMEMBERED: &str = ".cobblify/prism-location.json";

/// The standard places a Windows Prism lives, in order: the folder the installer recorded
/// (`HKCU\Software\PrismLauncher\InstallDir`, passed in), the installer's default per-user
/// folder, all-users copies, then Scoop's current version (the user's Scoop, then the global
/// one). `var` reads an environment variable; unusable (empty or relative) values are skipped.
#[cfg_attr(not(windows), allow(dead_code))]
pub fn windows_candidates(var: &dyn Fn(&str) -> Option<OsString>, install_dir: Option<PathBuf>) -> Vec<PathBuf> {
    let path = |k: &str| {
        var(k)
            .filter(|v| !v.is_empty())
            .map(PathBuf::from)
            .filter(|p| p.is_absolute())
    };
    let mut dirs: Vec<PathBuf> = install_dir.filter(|p| p.is_absolute()).into_iter().collect();
    dirs.extend(path("LOCALAPPDATA").map(|l| l.join("Programs").join(WIN_DIR)));
    for k in ["ProgramFiles", "ProgramFiles(x86)"] {
        dirs.extend(path(k).map(|p| p.join(WIN_DIR)));
    }
    let scoop_user = path("SCOOP").or_else(|| path("USERPROFILE").map(|h| h.join("scoop")));
    let scoop_global = path("SCOOP_GLOBAL").or_else(|| path("ProgramData").map(|d| d.join("scoop")));
    for scoop in [scoop_user, scoop_global].into_iter().flatten() {
        dirs.push(scoop.join("apps").join("prismlauncher").join("current"));
    }
    dirs.into_iter().map(|d| d.join(WIN_EXE)).collect()
}

/// The portable Prism that owns a saved instance folder, by Prism's portable layouts: the
/// instances folder sits in the data folder, which is the exe's own folder (`portable.txt`)
/// or its `UserData` subfolder. None when no exe is there (an installed Prism, or a custom
/// `InstanceDir`).
#[cfg_attr(not(windows), allow(dead_code))]
pub fn owner_of_instance(instance_root: &Path) -> Option<PathBuf> {
    let data = instance_root.parent()?.parent()?;
    let beside = data.join(WIN_EXE);
    if beside.is_file() && data.join("portable.txt").is_file() {
        return Some(beside);
    }
    let is_user_data = data
        .file_name()
        .is_some_and(|n| n.to_string_lossy().eq_ignore_ascii_case("UserData"));
    data.parent()
        .filter(|_| is_user_data)
        .map(|dir| dir.join(WIN_EXE))
        .filter(|exe| exe.is_file())
}

/// The Windows lookup with every source injected: the first standard candidate that exists,
/// else the remembered exe, else the saved instance's portable owner, else a running Prism
/// (`running` is asked only then). The flag says the find should be remembered: it came from
/// the owner or the running process and is not already the remembered one.
#[cfg_attr(not(windows), allow(dead_code))]
pub fn find_exe_among(
    standard: &[PathBuf],
    remembered: Option<PathBuf>,
    owner: Option<PathBuf>,
    running: &dyn Fn() -> Option<PathBuf>,
) -> Option<(PathBuf, bool)> {
    if let Some(exe) = standard.iter().find(|e| e.is_file()) {
        return Some((exe.clone(), false));
    }
    let remembered = remembered.filter(|e| e.is_file());
    if let Some(exe) = remembered.clone() {
        return Some((exe, false));
    }
    owner
        .filter(|e| e.is_file())
        .or_else(|| running().filter(|e| e.is_file()))
        .map(|exe| {
            let new = remembered.as_ref() != Some(&exe);
            (exe, new)
        })
}

/// The exe Cobblify remembered, if the record is readable.
#[cfg_attr(not(windows), allow(dead_code))]
pub fn remembered_exe(home: &Path) -> Option<PathBuf> {
    let v: serde_json::Value = serde_json::from_slice(&fs::read(home.join(REMEMBERED)).ok()?).ok()?;
    v.get("exe")
        .and_then(serde_json::Value::as_str)
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
}

/// Records `exe` as the Prism to find next time (Cobblify's own state, never Prism's).
#[cfg_attr(not(windows), allow(dead_code))]
pub fn remember_exe(home: &Path, exe: &Path) -> Result<(), String> {
    let file = home.join(REMEMBERED);
    let dir = file.parent().ok_or("No folder for the Prism record.")?;
    fs::create_dir_all(dir).map_err(|e| format!("Cannot create {}: {e}", dir.display()))?;
    let body = serde_json::json!({ "exe": exe.to_string_lossy() }).to_string();
    write_atomic(&file, body.as_bytes())
}

/// The installed Prism. Windows: its `prismlauncher.exe` - the one holding the saved Ornithe
/// instance when there is one (so its data folder, sign-in and launch all agree, review
/// code-1 I3), else see `find_exe_among`.
#[cfg(windows)]
pub fn find_app(home: &Path) -> Option<PathBuf> {
    let saved = || crate::ornithe::saved_root(home);
    if let Some(exe) = saved().and_then(|root| exe_owning(home, &root)) {
        return Some(exe);
    }
    let install = crate::win_reg::string(
        crate::win_reg::HKEY_CURRENT_USER,
        r"Software\PrismLauncher",
        "InstallDir",
    )
    .map(PathBuf::from);
    let standard = windows_candidates(&|k| std::env::var_os(k), install);
    let owner = saved().and_then(|r| owner_of_instance(&r));
    let (exe, remember) = find_exe_among(&standard, remembered_exe(home), owner, &crate::proc::running_prism_exe)?;
    if remember {
        let _ = remember_exe(home, &exe);
    }
    Some(exe)
}

/// The Prism whose data folder holds the saved instance (review code-1 I3): a launch must go
/// to that Prism, whichever one discovery would find first - `--launch <id>` names the
/// instance only inside its own Prism's instances folder. The first `candidates` exe whose
/// data folder's instances folder is `instance_root`'s parent; None when none is.
#[cfg_attr(not(windows), allow(dead_code))]
pub fn exe_owning_with(
    instance_root: &Path,
    candidates: &[PathBuf],
    appdata: Option<&Path>,
    data_env: Option<OsString>,
) -> Option<PathBuf> {
    let instances = instance_root.parent()?;
    candidates
        .iter()
        .filter(|exe| exe.is_file())
        .find(|exe| {
            windows_data_dir(Some(exe), appdata, data_env.clone())
                .map(|data| instances_dir(&data))
                .is_some_and(|dir| same_dir(&dir, instances))
        })
        .cloned()
}

/// Two folder paths name the same folder: both resolved when they exist, else compared as
/// written (caseless on Windows, as NTFS is).
fn same_dir(a: &Path, b: &Path) -> bool {
    let norm = |p: &Path| fs::canonicalize(p).unwrap_or_else(|_| p.to_path_buf());
    let (a, b) = (norm(a), norm(b));
    if cfg!(windows) {
        a.to_string_lossy().to_lowercase() == b.to_string_lossy().to_lowercase()
    } else {
        a == b
    }
}

/// `exe_owning_with` on this machine: the saved instance's portable owner, the remembered
/// Prism, then the standard places.
#[cfg(windows)]
pub fn exe_owning(home: &Path, instance_root: &Path) -> Option<PathBuf> {
    let install = crate::win_reg::string(
        crate::win_reg::HKEY_CURRENT_USER,
        r"Software\PrismLauncher",
        "InstallDir",
    )
    .map(PathBuf::from);
    let mut candidates: Vec<PathBuf> = owner_of_instance(instance_root).into_iter().collect();
    candidates.extend(remembered_exe(home));
    candidates.extend(windows_candidates(&|k| std::env::var_os(k), install));
    let appdata = std::env::var_os("APPDATA").map(PathBuf::from);
    exe_owning_with(instance_root, &candidates, appdata.as_deref(), std::env::var_os("PRISMLAUNCHER_DATA_DIR"))
}

/// Prism's data folder on Windows, by Prism's own rule (`Application.cpp`): the
/// `PRISMLAUNCHER_DATA_DIR` environment value, else the exe's `UserData` folder if it exists,
/// else the exe's own folder when `portable.txt` is beside it, else `%APPDATA%\PrismLauncher`.
#[cfg_attr(not(windows), allow(dead_code))]
pub fn windows_data_dir(exe: Option<&Path>, appdata: Option<&Path>, data_env: Option<OsString>) -> Option<PathBuf> {
    if let Some(dir) = data_env.filter(|d| !d.is_empty()) {
        return Some(PathBuf::from(dir));
    }
    if let Some(dir) = exe.and_then(Path::parent) {
        let user_data = dir.join("UserData");
        if user_data.is_dir() {
            return Some(user_data);
        }
        if dir.join("portable.txt").is_file() {
            return Some(dir.to_path_buf());
        }
    }
    appdata.map(data_dir)
}

// ── the executable and the data folder ─────────────────────────────────────────

/// The Prism executable used for launch and setup detection. macOS: the bundle `find_app`
/// finds (`/Applications`, `~/Applications`, then by bundle id), else `/Applications`'.
/// Windows: the exe `find_app` finds, else the installer's default per-user one.
pub fn prism_exe() -> PathBuf {
    #[cfg(windows)]
    {
        let home = std::env::var_os("USERPROFILE").map(PathBuf::from).unwrap_or_default();
        find_app(&home).unwrap_or_else(|| {
            PathBuf::from(std::env::var_os("LOCALAPPDATA").unwrap_or_default())
                .join("Programs/PrismLauncher")
                .join(WIN_EXE)
        })
    }
    #[cfg(target_os = "macos")]
    {
        let home = std::env::var_os("HOME").map(PathBuf::from).unwrap_or_default();
        find_app(&home)
            .unwrap_or_else(|| app_candidates(&home)[0].clone())
            .join(BUNDLE_EXE)
    }
    #[cfg(not(any(windows, target_os = "macos")))]
    {
        PathBuf::from("prismlauncher")
    }
}

/// The Prism to launch a saved instance with: on Windows the one whose data folder holds it
/// (`exe_owning`), else `prism_exe`. macOS has one Prism.
pub fn prism_exe_for(instance_root: Option<&Path>) -> PathBuf {
    #[cfg(windows)]
    {
        let home = std::env::var_os("USERPROFILE").map(PathBuf::from).unwrap_or_default();
        if let Some(exe) = instance_root.and_then(|root| exe_owning(&home, root)) {
            return exe;
        }
    }
    #[cfg(not(windows))]
    let _ = instance_root;
    prism_exe()
}

/// The data folder of the Prism that launches the saved instance (`prism_exe_for`): the one whose
/// accounts and settings count. Without an instance, that of the Prism found first.
pub fn data_for(instance_root: Option<&Path>) -> PathBuf {
    #[cfg(windows)]
    {
        windows_data_dir(
            Some(&prism_exe_for(instance_root)),
            std::env::var_os("APPDATA").map(PathBuf::from).as_deref(),
            std::env::var_os("PRISMLAUNCHER_DATA_DIR"),
        )
        .unwrap_or_default()
    }
    #[cfg(not(windows))]
    {
        let _ = instance_root;
        Env::from_process().and_then(|env| env.prism_data()).unwrap_or_default()
    }
}

pub fn prism_installed() -> bool {
    prism_exe().is_file()
}

/// The environment Prism's data folder is found from, injected so the whole matrix is
/// unit-testable on any platform. `%APPDATA%` matters: `home()` is `%USERPROFILE%` on
/// Windows while Prism's data lives under `%APPDATA%`, so building that path off the home
/// directory would silently find nothing.
#[derive(Debug, Clone, Default)]
pub struct Env {
    #[cfg_attr(windows, allow(dead_code))]
    pub home: PathBuf,
    #[cfg_attr(not(windows), allow(dead_code))]
    pub appdata: Option<PathBuf>,
    /// Windows: the Prism exe found (its folder can hold the data: portable, Scoop).
    #[cfg_attr(not(windows), allow(dead_code))]
    pub prism_exe: Option<PathBuf>,
    /// Windows: `PRISMLAUNCHER_DATA_DIR`, which Prism itself obeys first.
    #[cfg_attr(not(windows), allow(dead_code))]
    pub prism_data_env: Option<std::ffi::OsString>,
}

impl Env {
    pub fn from_process() -> Option<Env> {
        #[cfg(windows)]
        {
            let home = PathBuf::from(std::env::var_os("USERPROFILE")?);
            Some(Env {
                prism_exe: find_app(&home),
                home,
                appdata: std::env::var_os("APPDATA").map(PathBuf::from),
                prism_data_env: std::env::var_os("PRISMLAUNCHER_DATA_DIR"),
            })
        }
        #[cfg(not(windows))]
        {
            let home = std::env::var_os("HOME")?;
            Some(Env {
                home: PathBuf::from(home),
                ..Env::default()
            })
        }
    }

    /// Prism's data directory: `<app data>/PrismLauncher`, or on Windows wherever Prism's own
    /// rule puts it for the exe found (`windows_data_dir`).
    pub fn prism_data(&self) -> Option<PathBuf> {
        #[cfg(windows)]
        {
            windows_data_dir(
                self.prism_exe.as_deref(),
                self.appdata.as_deref(),
                self.prism_data_env.clone(),
            )
        }
        #[cfg(not(windows))]
        {
            self.app_support().map(|p| data_dir(&p))
        }
    }

    /// macOS's per-application data root; on Windows this is `%APPDATA%`.
    fn app_support(&self) -> Option<PathBuf> {
        #[cfg(windows)]
        {
            self.appdata.clone()
        }
        #[cfg(not(windows))]
        {
            Some(self.home.join("Library/Application Support"))
        }
    }
}

/// Prism's game folder rule (9.0 through 11.1.1, `MinecraftInstance::gameRoot`): the
/// instance's `minecraft` folder, unless only `.minecraft` exists. A brand-new instance has
/// neither yet; Prism will make `minecraft` on its first launch.
pub fn prism_game_dir(instance: &Path) -> PathBuf {
    let modern = instance.join("minecraft");
    let legacy = instance.join(".minecraft");
    if !modern.exists() && legacy.exists() {
        legacy
    } else {
        modern
    }
}

/// Prism's data directory under the per-application data root.
pub fn data_dir(app_support: &Path) -> PathBuf {
    app_support.join("PrismLauncher")
}

/// `prismlauncher.cfg` as key/value pairs (empty when missing or unreadable).
pub fn global_cfg(data: &Path) -> HashMap<String, String> {
    read_ini(&data.join(GLOBAL_CFG)).unwrap_or_default()
}

/// A directory setting of `prismlauncher.cfg`, relative to the data dir unless absolute.
fn cfg_dir(data: &Path, cfg: &HashMap<String, String>, key: &str, default: &str) -> PathBuf {
    let value = cfg
        .get(key)
        .map(|v| v.trim())
        .filter(|v| !v.is_empty())
        .unwrap_or(default);
    let path = Path::new(value);
    if path.is_absolute() {
        path.to_path_buf()
    } else {
        data.join(path)
    }
}

/// Where Prism keeps its instances (`InstanceDir`, default `instances`).
pub fn instances_dir(data: &Path) -> PathBuf {
    cfg_dir(data, &global_cfg(data), "InstanceDir", "instances")
}

/// Where Prism keeps the Java runtimes it downloads (`JavaDir`, default `java`).
pub fn java_dir(data: &Path) -> PathBuf {
    cfg_dir(data, &global_cfg(data), "JavaDir", "java")
}

// ── INI (Qt QSettings IniFormat, as Prism writes it) ───────────────────────────────

/// The top-level and `[General]` keys of a Prism cfg file; other sections are skipped.
/// `None` when the file cannot be read.
pub fn read_ini(path: &Path) -> Option<HashMap<String, String>> {
    let bytes = fs::read(path).ok()?;
    Some(parse_ini(&String::from_utf8_lossy(&bytes)))
}

pub fn parse_ini(text: &str) -> HashMap<String, String> {
    let mut out = HashMap::new();
    let mut in_general = true;
    for line in text.lines() {
        let line = line.trim();
        if line.is_empty() || line.starts_with(';') || line.starts_with('#') {
            continue;
        }
        if line.starts_with('[') && line.ends_with(']') {
            in_general = line.eq_ignore_ascii_case("[General]");
            continue;
        }
        if !in_general {
            continue;
        }
        if let Some((k, v)) = line.split_once('=') {
            out.insert(k.trim().to_string(), unquote(v.trim()));
        }
    }
    out
}

/// A QSettings value: `"..."` with `\"` / `\\` escapes, or a bare value.
fn unquote(v: &str) -> String {
    let Some(inner) = v.strip_prefix('"') else {
        return v.replace("\\\\", "\\");
    };
    let mut out = String::new();
    let mut chars = inner.chars();
    while let Some(c) = chars.next() {
        match c {
            '"' => break,
            '\\' => match chars.next() {
                Some('n') => out.push('\n'),
                Some('t') => out.push('\t'),
                Some(other) => out.push(other),
                None => break,
            },
            c => out.push(c),
        }
    }
    out
}

/// How QSettings writes a value: bare unless it holds a character it must quote.
pub fn ini_value(v: &str) -> String {
    let needs_quotes = v.chars().any(|c| matches!(c, ';' | ',' | '=' | '"' | '\\') || c.is_control())
        || v.starts_with(' ')
        || v.ends_with(' ');
    if !needs_quotes {
        return v.to_string();
    }
    let mut out = String::from("\"");
    for c in v.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\t' => out.push_str("\\t"),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

/// Sets `keys` in the `[General]` section of an existing cfg file and writes it atomically
/// (temp file in the same folder, then rename). No other byte changes: every line keeps its own
/// ending, and a missing newline at the end of the file stays missing.
pub fn set_ini_keys(path: &Path, keys: &[(&str, &str)]) -> Result<(), String> {
    let text = fs::read_to_string(path).map_err(|e| format!("Cannot read {}: {e}", path.display()))?;
    let newline = if text.contains("\r\n") { "\r\n" } else { "\n" };
    // Each line with its ending.
    let mut lines: Vec<String> = text.split_inclusive('\n').map(str::to_string).collect();
    let is_header = |l: &String| l.trim().starts_with('[') && l.trim().ends_with(']');
    // The [General] section's line range; a file without sections is all "General".
    let (start, mut end) = if lines.iter().any(is_header) {
        match lines.iter().position(|l| l.trim().eq_ignore_ascii_case("[General]")) {
            Some(header) => {
                let end = lines[header + 1..]
                    .iter()
                    .position(is_header)
                    .map_or(lines.len(), |i| header + 1 + i);
                (header + 1, end)
            }
            None => {
                lines.insert(0, format!("[General]{newline}"));
                (1, 1)
            }
        }
    } else {
        (0, lines.len())
    };
    for (key, value) in keys {
        let line = format!("{key}={}", ini_value(value));
        let matches = |l: &String| l.split_once('=').is_some_and(|(k, _)| k.trim() == *key);
        match lines[start..end].iter().position(matches) {
            Some(i) => {
                let old = &lines[start + i];
                let ending = &old[old.trim_end_matches(['\r', '\n']).len()..];
                lines[start + i] = format!("{line}{ending}");
                // Drop any later duplicate of the key in the section.
                let mut j = start + i + 1;
                while j < end {
                    if matches(&lines[j]) {
                        lines.remove(j);
                        end -= 1;
                    } else {
                        j += 1;
                    }
                }
            }
            None => {
                // After the section's last non-empty line.
                let mut at = end;
                while at > start && lines[at - 1].trim().is_empty() {
                    at -= 1;
                }
                match at.checked_sub(1).map(|i| &mut lines[i]).filter(|l| !l.ends_with('\n')) {
                    // The file ends without a newline, and still does.
                    Some(last) => {
                        last.push_str(newline);
                        lines.insert(at, line);
                    }
                    None => lines.insert(at, format!("{line}{newline}")),
                }
                end += 1;
            }
        }
    }
    write_atomic(path, lines.concat().as_bytes())
}

/// Temp file beside `path`, then rename over it.
pub fn write_atomic(path: &Path, bytes: &[u8]) -> Result<(), String> {
    let dir = path.parent().ok_or("A file has no folder.")?;
    let name = path.file_name().unwrap_or_default().to_string_lossy();
    let tmp = dir.join(format!(".{name}.cobblify-{}", unique()));
    fs::write(&tmp, bytes).map_err(|e| format!("Cannot write {}: {e}", tmp.display()))?;
    fs::rename(&tmp, path).map_err(|e| {
        let _ = fs::remove_file(&tmp);
        format!("Cannot write {}: {e}", path.display())
    })
}

/// A short unique token for temp and staging names (no randomness crate needed).
pub fn unique() -> String {
    static COUNTER: AtomicU64 = AtomicU64::new(0);
    let nanos = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_nanos() as u64)
        .unwrap_or(0);
    let n = COUNTER.fetch_add(1, Ordering::Relaxed);
    format!("{:x}{:x}{n:x}", std::process::id(), nanos)
}

/// Renames `from` to `to` only if nothing exists at `to`: never replaces a folder (or
/// anything else) that raced into place. macOS: `renamex_np(RENAME_EXCL)`; Windows:
/// `MoveFileExW` without `MOVEFILE_REPLACE_EXISTING`.
pub fn rename_no_replace(from: &Path, to: &Path) -> io::Result<()> {
    #[cfg(target_os = "macos")]
    {
        use std::ffi::CString;
        use std::os::unix::ffi::OsStrExt;
        extern "C" {
            fn renamex_np(
                from: *const std::ffi::c_char,
                to: *const std::ffi::c_char,
                flags: std::ffi::c_uint,
            ) -> std::ffi::c_int;
        }
        const RENAME_EXCL: std::ffi::c_uint = 0x0000_0004;
        let a = CString::new(from.as_os_str().as_bytes())
            .map_err(|_| io::Error::from(io::ErrorKind::InvalidInput))?;
        let b = CString::new(to.as_os_str().as_bytes())
            .map_err(|_| io::Error::from(io::ErrorKind::InvalidInput))?;
        // SAFETY: two valid NUL-terminated paths; the call reads them only.
        let rc = unsafe { renamex_np(a.as_ptr(), b.as_ptr(), RENAME_EXCL) };
        if rc == 0 {
            Ok(())
        } else {
            Err(io::Error::last_os_error())
        }
    }
    // Windows: MoveFileExW without MOVEFILE_REPLACE_EXISTING never replaces a file or a folder
    // (`fs::rename` would replace a file).
    #[cfg(windows)]
    {
        use std::os::windows::ffi::OsStrExt;
        let wide = |p: &Path| -> Vec<u16> { p.as_os_str().encode_wide().chain(std::iter::once(0)).collect() };
        let (a, b) = (wide(from), wide(to));
        // SAFETY: two valid NUL-terminated paths; the call reads them only.
        let ok = unsafe { windows_sys::Win32::Storage::FileSystem::MoveFileExW(a.as_ptr(), b.as_ptr(), 0) };
        if ok != 0 {
            return Ok(());
        }
        let err = io::Error::last_os_error();
        if fs::symlink_metadata(to).is_ok() {
            return Err(io::Error::from(io::ErrorKind::AlreadyExists));
        }
        Err(err)
    }
    #[cfg(not(any(target_os = "macos", windows)))]
    {
        if fs::symlink_metadata(to).is_ok() {
            return Err(io::Error::from(io::ErrorKind::AlreadyExists));
        }
        fs::rename(from, to)
    }
}

// ── signed in ───────────────────────────────────────────────────────────────────

pub fn accounts_json(data: &Path) -> PathBuf {
    data.join("accounts.json")
}

/// Missing, unreadable or malformed reads as not signed in.
pub fn signed_in(data: &Path) -> bool {
    match fs::read(accounts_json(data)) {
        Ok(bytes) => signed_in_from(&bytes),
        Err(_) => false,
    }
}

/// formatVersion 3 (any other version Prism itself discards), and an account that is not
/// Offline and owns Minecraft.
pub(crate) fn signed_in_from(bytes: &[u8]) -> bool {
    parse_accounts(bytes).is_some_and(|all| all.iter().any(|a| a.online && a.owns))
}

/// All that is ever kept of one account in `accounts.json`. No `Debug`, on purpose.
pub struct PrismAccount {
    /// `profile.id`: 32 hex digits, lowercased; anything else is no id.
    pub id: Option<String>,
    pub name: Option<String>,
    /// The skin as a base64 PNG, checked by [`skin_png`].
    pub skin: Option<String>,
    pub active: bool,
    pub owns: bool,
    /// Has a type, and it is not Offline.
    pub online: bool,
}

/// Every account in Prism's order, or `None` for a file that is malformed or of another format.
pub fn parse_accounts(bytes: &[u8]) -> Option<Vec<PrismAccount>> {
    let file = serde_json::from_slice::<AccountsFile>(bytes).ok()?;
    (file.format_version == Some(3)).then(|| file.accounts.into_iter().map(Account::keep).collect())
}

/// The largest skin picture passed on; a 64x64 skin is about 1 to 5 KB.
const MAX_SKIN: usize = 64 * 1024;

/// `data` if it is the base64 of a PNG no larger than [`MAX_SKIN`].
fn skin_png(data: String) -> Option<String> {
    use base64::Engine as _;
    if data.len() > MAX_SKIN * 4 / 3 + 4 {
        return None;
    }
    let png = base64::engine::general_purpose::STANDARD.decode(&data).ok()?;
    png.starts_with(b"\x89PNG\r\n\x1a\n").then_some(data)
}

/// The only shape `accounts.json` is ever read into.
#[derive(Deserialize)]
struct AccountsFile {
    #[serde(rename = "formatVersion", default)]
    format_version: Option<u64>,
    #[serde(default)]
    accounts: Vec<Account>,
}

#[derive(Deserialize)]
struct Account {
    #[serde(rename = "type", default)]
    kind: TypeOf,
    #[serde(default)]
    active: bool,
    #[serde(default)]
    entitlement: Option<Entitlement>,
    #[serde(default)]
    profile: Part<Profile>,
}

impl Account {
    fn keep(self) -> PrismAccount {
        let profile = self.profile.0.unwrap_or_default();
        PrismAccount {
            id: profile.id.0.map(|id| id.to_ascii_lowercase()).filter(|id| id.len() == 32 && id.bytes().all(|b| b.is_ascii_hexdigit())),
            name: profile.name.0,
            skin: profile.skin.0.and_then(|s| s.data.0).and_then(skin_png),
            active: self.active,
            owns: self.entitlement.is_some_and(|e| e.owns_minecraft),
            online: self.kind.0 == AccountKind::Online,
        }
    }
}

#[derive(Deserialize, Default)]
struct Profile {
    #[serde(default)]
    id: Text,
    #[serde(default)]
    name: Text,
    #[serde(default)]
    skin: Part<Skin>,
}

#[derive(Deserialize, Default)]
struct Skin {
    #[serde(default)]
    data: Text,
}

/// A text, or nothing when it is anything else: an odd profile never makes the file unreadable.
#[derive(Default)]
struct Text(Option<String>);

impl<'de> Deserialize<'de> for Text {
    fn deserialize<D: Deserializer<'de>>(d: D) -> Result<Self, D::Error> {
        struct V;
        impl<'de> Visitor<'de> for V {
            type Value = Text;
            fn expecting(&self, f: &mut fmt::Formatter) -> fmt::Result {
                f.write_str("a text")
            }
            fn visit_str<E: serde::de::Error>(self, v: &str) -> Result<Text, E> {
                Ok(Text(Some(v.to_string())))
            }
            fn visit_unit<E: serde::de::Error>(self) -> Result<Text, E> {
                Ok(Text(None))
            }
            fn visit_bool<E: serde::de::Error>(self, _: bool) -> Result<Text, E> {
                Ok(Text(None))
            }
            fn visit_u64<E: serde::de::Error>(self, _: u64) -> Result<Text, E> {
                Ok(Text(None))
            }
            fn visit_i64<E: serde::de::Error>(self, _: i64) -> Result<Text, E> {
                Ok(Text(None))
            }
            fn visit_f64<E: serde::de::Error>(self, _: f64) -> Result<Text, E> {
                Ok(Text(None))
            }
            fn visit_seq<A: SeqAccess<'de>>(self, mut a: A) -> Result<Text, A::Error> {
                while a.next_element::<IgnoredAny>()?.is_some() {}
                Ok(Text(None))
            }
            fn visit_map<A: MapAccess<'de>>(self, mut a: A) -> Result<Text, A::Error> {
                while a.next_entry::<IgnoredAny, IgnoredAny>()?.is_some() {}
                Ok(Text(None))
            }
        }
        d.deserialize_any(V)
    }
}

/// An object, or nothing when it is anything else.
struct Part<T>(Option<T>);

impl<T> Default for Part<T> {
    fn default() -> Self {
        Part(None)
    }
}

impl<'de, T: Deserialize<'de>> Deserialize<'de> for Part<T> {
    fn deserialize<D: Deserializer<'de>>(d: D) -> Result<Self, D::Error> {
        struct V<T>(std::marker::PhantomData<T>);
        impl<'de, T: Deserialize<'de>> Visitor<'de> for V<T> {
            type Value = Part<T>;
            fn expecting(&self, f: &mut fmt::Formatter) -> fmt::Result {
                f.write_str("an object")
            }
            fn visit_map<A: MapAccess<'de>>(self, a: A) -> Result<Part<T>, A::Error> {
                T::deserialize(MapAccessDeserializer::new(a)).map(|v| Part(Some(v)))
            }
            fn visit_str<E: serde::de::Error>(self, _: &str) -> Result<Part<T>, E> {
                Ok(Part(None))
            }
            fn visit_unit<E: serde::de::Error>(self) -> Result<Part<T>, E> {
                Ok(Part(None))
            }
            fn visit_bool<E: serde::de::Error>(self, _: bool) -> Result<Part<T>, E> {
                Ok(Part(None))
            }
            fn visit_u64<E: serde::de::Error>(self, _: u64) -> Result<Part<T>, E> {
                Ok(Part(None))
            }
            fn visit_i64<E: serde::de::Error>(self, _: i64) -> Result<Part<T>, E> {
                Ok(Part(None))
            }
            fn visit_f64<E: serde::de::Error>(self, _: f64) -> Result<Part<T>, E> {
                Ok(Part(None))
            }
            fn visit_seq<A: SeqAccess<'de>>(self, mut a: A) -> Result<Part<T>, A::Error> {
                while a.next_element::<IgnoredAny>()?.is_some() {}
                Ok(Part(None))
            }
        }
        d.deserialize_any(V(std::marker::PhantomData))
    }
}

#[derive(Deserialize)]
struct Entitlement {
    #[serde(rename = "ownsMinecraft", default)]
    owns_minecraft: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
enum AccountKind {
    /// No type, or a non-string one.
    #[default]
    Missing,
    Offline,
    Online,
}

/// Whether `type` is "Offline"; the string itself is never kept.
#[derive(Default)]
struct TypeOf(AccountKind);

impl<'de> Deserialize<'de> for TypeOf {
    fn deserialize<D: Deserializer<'de>>(d: D) -> Result<Self, D::Error> {
        struct V;
        impl<'de> Visitor<'de> for V {
            type Value = TypeOf;
            fn expecting(&self, f: &mut fmt::Formatter) -> fmt::Result {
                f.write_str("an account type")
            }
            fn visit_str<E: serde::de::Error>(self, v: &str) -> Result<Self::Value, E> {
                Ok(TypeOf(if v.is_empty() {
                    AccountKind::Missing
                } else if v == "Offline" {
                    AccountKind::Offline
                } else {
                    AccountKind::Online
                }))
            }
            fn visit_unit<E: serde::de::Error>(self) -> Result<Self::Value, E> {
                Ok(TypeOf(AccountKind::Missing))
            }
        }
        d.deserialize_any(V)
    }
}

// ── the made instance ───────────────────────────────────────────────────────────

/// Prism writes JSON keys sorted; this sorts them whatever order serde_json keeps.
pub(crate) fn sort_keys(v: serde_json::Value) -> serde_json::Value {
    match v {
        serde_json::Value::Object(map) => {
            let mut entries: Vec<_> = map.into_iter().collect();
            entries.sort_by(|a, b| a.0.cmp(&b.0));
            serde_json::Value::Object(entries.into_iter().map(|(k, v)| (k, sort_keys(v))).collect())
        }
        serde_json::Value::Array(items) => {
            serde_json::Value::Array(items.into_iter().map(sort_keys).collect())
        }
        other => other,
    }
}

/// Makes an instance named `name` in `instances`: every file (a relative path with `/`
/// separators, and its bytes) is written into a staging folder, `fill` adds whatever else
/// belongs in it (it gets the staging folder), and the folder is then renamed ONCE into
/// `<name>`, `<name>(1)`, ... - never over anything that exists. Returns the new instance
/// folder. On failure nothing is left in the instances folder (the staging folder is removed).
pub fn make_instance_from(
    instances: &Path,
    name: &str,
    files: &[(String, Vec<u8>)],
    fill: &dyn Fn(&Path) -> Result<(), String>,
) -> Result<PathBuf, String> {
    fs::create_dir_all(instances)
        .map_err(|e| format!("Cannot create {}: {e}", instances.display()))?;
    let staging_root = instances.join(STAGING_DIR);
    let staged = staging_root.join(unique());
    let result = (|| -> Result<PathBuf, String> {
        fs::create_dir_all(&staged)
            .map_err(|e| format!("Cannot create {}: {e}", staged.display()))?;
        for (rel, bytes) in files {
            let path = rel.split('/').fold(staged.clone(), |p, part| p.join(part));
            if let Some(parent) = path.parent() {
                fs::create_dir_all(parent)
                    .map_err(|e| format!("Cannot write the instance: {e}"))?;
            }
            fs::write(&path, bytes).map_err(|e| format!("Cannot write the instance: {e}"))?;
        }
        fill(&staged)?;
        // Prism's own naming: the name with path separators replaced, then (1), (2), ...
        let base = name.replace(['/', '\\'], "-");
        for n in 0..1000u32 {
            let name = if n == 0 {
                base.clone()
            } else {
                format!("{base}({n})")
            };
            let target = instances.join(&name);
            match rename_no_replace(&staged, &target) {
                Ok(()) => return Ok(target),
                Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
                // Anything else in the way also means "taken": try the next name.
                Err(_) if fs::symlink_metadata(&target).is_ok() => continue,
                Err(e) => return Err(format!("Cannot add the instance to Prism: {e}")),
            }
        }
        Err("Prism already has too many instances with this name.".to_string())
    })();
    if result.is_err() {
        let _ = fs::remove_dir_all(&staged);
    }
    // Only removed when empty: another run's staging is never touched.
    let _ = fs::remove_dir(&staging_root);
    result
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    pub(crate) const SIGNED_IN: &str = r#"{"formatVersion":3,"accounts":[
        {"type":"Offline","active":false,"profile":{"id":"x","name":"y"}},
        {"type":"MSA","active":true,"msa":{"token":"SECRET-TOKEN"},"profile":{"id":"a","name":"Player"},
         "entitlement":{"ownsMinecraft":true,"canPlayMinecraft":true}}]}"#;

    pub(crate) fn write_accounts(data: &Path, json: &str) {
        fs::create_dir_all(data).unwrap();
        fs::write(accounts_json(data), json).unwrap();
    }

    /// A Prism instance folder as Prism lists it: `instance.cfg` plus `mmc-pack.json`.
    pub(crate) fn write_instance(dir: &Path, pack: &[u8], last_launch_ms: i64) {
        fs::create_dir_all(dir).unwrap();
        let name = dir.file_name().unwrap_or_default().to_string_lossy().into_owned();
        fs::write(
            dir.join("instance.cfg"),
            format!(
                "[General]\nConfigVersion=1.3\nInstanceType=OneSix\nname={name}\nlastLaunchTime={last_launch_ms}\n"
            ),
        )
        .unwrap();
        fs::write(dir.join("mmc-pack.json"), pack).unwrap();
    }

    #[test]
    fn signed_in_needs_an_owning_online_account_in_format_3() {
        assert!(signed_in_from(SIGNED_IN.as_bytes()));
        // Offline only.
        assert!(!signed_in_from(
            br#"{"formatVersion":3,"accounts":[{"type":"Offline","active":true,"entitlement":{"ownsMinecraft":true}}]}"#
        ));
        // No entitlement (never checked) - not counted.
        assert!(!signed_in_from(
            br#"{"formatVersion":3,"accounts":[{"type":"MSA","active":true,"profile":{"id":"a"}}]}"#
        ));
        // Entitlement says no.
        assert!(!signed_in_from(
            br#"{"formatVersion":3,"accounts":[{"type":"MSA","active":true,"entitlement":{"ownsMinecraft":false}}]}"#
        ));
        // Not Prism's active one: Cobblify names the account it launches as.
        assert!(signed_in_from(
            br#"{"formatVersion":3,"accounts":[{"type":"MSA","entitlement":{"ownsMinecraft":true}}]}"#
        ));
        assert!(signed_in_from(
            br#"{"formatVersion":3,"accounts":[{"type":"Offline","active":true},{"type":"MSA","entitlement":{"ownsMinecraft":true}}]}"#
        ));
        // Wrong format version (Prism discards the file).
        assert!(!signed_in_from(
            br#"{"formatVersion":2,"accounts":[{"type":"MSA","active":true,"entitlement":{"ownsMinecraft":true}}]}"#
        ));
        // No type.
        assert!(!signed_in_from(
            br#"{"formatVersion":3,"accounts":[{"active":true,"entitlement":{"ownsMinecraft":true}}]}"#
        ));
        // Malformed, empty, wrong shapes.
        for bad in [&b"{"[..], b"", b"[]", b"null", br#"{"formatVersion":3,"accounts":{}}"#,
                    br#"{"formatVersion":3,"accounts":[{"type":"MSA","active":"yes"}]}"#] {
            assert!(!signed_in_from(bad), "{}", String::from_utf8_lossy(bad));
        }
    }

    #[test]
    fn an_odd_profile_is_no_profile_and_never_spoils_the_file() {
        for odd in ["null", "7", "-7", "1.5", "true", "\"x\"", "[1,{\"a\":2}]", "{}", r#"{"id":5,"name":{"a":[1]},"skin":"x"}"#, r#"{"id":"short","skin":{"data":7}}"#] {
            let json = format!(r#"{{"formatVersion":3,"accounts":[{{"type":"MSA","active":true,"entitlement":{{"ownsMinecraft":true}},"profile":{odd}}}]}}"#);
            let all = parse_accounts(json.as_bytes()).unwrap_or_else(|| panic!("unreadable with {odd}"));
            assert!(all[0].id.is_none() && all[0].name.is_none() && all[0].skin.is_none() && all[0].owns, "{odd}");
            assert!(signed_in_from(json.as_bytes()));
        }
    }

    #[test]
    fn only_a_small_png_is_a_skin() {
        use base64::Engine as _;
        let b64 = |b: &[u8]| base64::engine::general_purpose::STANDARD.encode(b);
        let mut png = b"\x89PNG\r\n\x1a\n".to_vec();
        png.extend([0; 100]);
        assert_eq!(skin_png(b64(&png)), Some(b64(&png)));
        assert_eq!(skin_png(b64(b"GIF89a")), None);
        assert_eq!(skin_png("not base64 \"><script>".into()), None);
        png.resize(MAX_SKIN + 10, 0);
        assert_eq!(skin_png(b64(&png)), None);
    }

    #[test]
    fn signed_in_reads_the_data_dir_file() {
        let data = tempfile::tempdir().unwrap();
        assert!(!signed_in(data.path()), "missing file");
        write_accounts(data.path(), SIGNED_IN);
        assert!(signed_in(data.path()));
    }

    #[test]
    fn instance_and_java_dirs_come_from_prismlauncher_cfg() {
        let data = tempfile::tempdir().unwrap();
        assert_eq!(instances_dir(data.path()), data.path().join("instances"));
        assert_eq!(java_dir(data.path()), data.path().join("java"));
        // An absolute path as Prism writes one on this platform (forward slashes on Windows too).
        let abs = if cfg!(windows) { "C:/opt/prism-java" } else { "/opt/prism-java" };
        fs::write(
            data.path().join(GLOBAL_CFG),
            format!("[General]\nConfigVersion=1.3\nInstanceDir=My Instances\nJavaDir={abs}\n"),
        )
        .unwrap();
        assert_eq!(instances_dir(data.path()), data.path().join("My Instances"));
        assert_eq!(java_dir(data.path()), PathBuf::from(abs));
        // The old MultiMC format has no sections.
        fs::write(data.path().join(GLOBAL_CFG), "InstanceDir=\"inst, old\"\n").unwrap();
        assert_eq!(instances_dir(data.path()), data.path().join("inst, old"));
        // Keys in other sections are not General's.
        fs::write(data.path().join(GLOBAL_CFG), "[General]\n[Other]\nInstanceDir=x\n").unwrap();
        assert_eq!(instances_dir(data.path()), data.path().join("instances"));
    }

    #[test]
    fn ini_values_round_trip_through_quoting() {
        for v in ["plain", "/Users/a b/Library/Application Support/x/bin/java", "a,b", "x=y",
                  "q\"uote", "back\\slash", " lead", ""] {
            let line = format!("k={}", ini_value(v));
            assert_eq!(parse_ini(&line).get("k").map(String::as_str), Some(v), "{line}");
        }
        assert_eq!(ini_value("/Users/a/Library/Application Support/j"), "/Users/a/Library/Application Support/j");
    }

    #[test]
    fn set_ini_keys_replaces_or_appends_in_general_and_keeps_the_rest() {
        let dir = tempfile::tempdir().unwrap();
        let cfg = dir.path().join("instance.cfg");
        fs::write(
            &cfg,
            "[General]\nConfigVersion=1.3\nJavaPath=/old\nname=Cobblify 1.8.9\nuuid=abc\n\n[Other]\nJavaPath=keep\n",
        )
        .unwrap();
        set_ini_keys(&cfg, &[("OverrideJavaLocation", "true"), ("JavaPath", "/new java/bin/java")])
            .unwrap();
        assert_eq!(
            fs::read_to_string(&cfg).unwrap(),
            "[General]\nConfigVersion=1.3\nJavaPath=/new java/bin/java\nname=Cobblify 1.8.9\nuuid=abc\nOverrideJavaLocation=true\n\n[Other]\nJavaPath=keep\n"
        );
        let leftovers: Vec<_> = fs::read_dir(dir.path()).unwrap().collect();
        assert_eq!(leftovers.len(), 1, "no temp file left");
    }

    #[test]
    fn set_ini_keys_keeps_every_other_byte() {
        let dir = tempfile::tempdir().unwrap();
        let cfg = dir.path().join("instance.cfg");
        for (before, after) in [
            ("[General]\na=1\nk=0", "[General]\na=1\nk=9"),
            ("[General]\na=1", "[General]\na=1\nk=9"),
            ("[General]\r\na=1\r\n", "[General]\r\na=1\r\nk=9\r\n"),
            ("[General]\r\nk=0\r\nb=2\n", "[General]\r\nk=9\r\nb=2\n"),
            ("[General]\nk=0\nk=1\nb=[2]\n", "[General]\nk=9\nb=[2]\n"),
            ("[General]\nb=1\n[list\nk=0\n", "[General]\nb=1\n[list\nk=9\n"),
            ("[UI]\r\nk=0", "[General]\r\nk=9\r\n[UI]\r\nk=0"),
            ("a=1\n", "a=1\nk=9\n"),
            ("", "k=9\n"),
        ] {
            fs::write(&cfg, before).unwrap();
            set_ini_keys(&cfg, &[("k", "9")]).unwrap();
            assert_eq!(fs::read_to_string(&cfg).unwrap(), after, "{before:?}");
        }
    }

    #[test]
    fn make_instance_from_renames_once_and_never_overwrites() {
        let instances = tempfile::tempdir().unwrap();
        let name = "Cobblify Test";
        // Something already named like the instance (a player's own) is never replaced.
        let theirs = instances.path().join(name);
        fs::create_dir_all(&theirs).unwrap();
        fs::write(theirs.join(INSTANCE_CFG), "theirs").unwrap();
        let files = vec![(INSTANCE_CFG.to_string(), b"ours".to_vec()), ("patches/x.json".to_string(), b"{}".to_vec())];

        let made = make_instance_from(instances.path(), name, &files, &|_| Ok(())).unwrap();
        assert_eq!(made, instances.path().join("Cobblify Test(1)"));
        assert_eq!(fs::read_to_string(theirs.join(INSTANCE_CFG)).unwrap(), "theirs");
        assert_eq!(fs::read_to_string(made.join(INSTANCE_CFG)).unwrap(), "ours");
        assert_eq!(fs::read_to_string(made.join("patches/x.json")).unwrap(), "{}");
        assert!(!instances.path().join(STAGING_DIR).exists(), "staging removed");

        let again = make_instance_from(instances.path(), name, &files, &|_| Ok(())).unwrap();
        assert_eq!(again, instances.path().join("Cobblify Test(2)"));

        // A failure leaves nothing in the instances folder.
        let err = make_instance_from(instances.path(), name, &files, &|_| Err("no".into()));
        assert!(err.is_err());
        assert!(!instances.path().join("Cobblify Test(3)").exists());
        assert!(!instances.path().join(STAGING_DIR).exists());
    }

    /// Prism 9+'s rule: `minecraft` unless only `.minecraft` exists - so `minecraft` wins
    /// when both exist, and is the folder of a brand-new instance.
    #[test]
    fn prism_game_dir_is_minecraft_unless_only_dot_minecraft_exists() {
        let inst = tempfile::tempdir().unwrap();
        assert_eq!(prism_game_dir(inst.path()), inst.path().join("minecraft"), "neither yet");

        fs::create_dir_all(inst.path().join(".minecraft")).unwrap();
        assert_eq!(prism_game_dir(inst.path()), inst.path().join(".minecraft"), "only .minecraft");

        fs::create_dir_all(inst.path().join("minecraft")).unwrap();
        assert_eq!(prism_game_dir(inst.path()), inst.path().join("minecraft"), "both");
    }

    // ── Windows discovery (pure; every source injected, so it runs on any platform) ─────

    fn touch(p: &Path) {
        fs::create_dir_all(p.parent().unwrap()).unwrap();
        fs::write(p, b"").unwrap();
    }

    fn vars(pairs: &[(&str, &Path)]) -> impl Fn(&str) -> Option<OsString> {
        let map: HashMap<String, OsString> =
            pairs.iter().map(|(k, v)| (k.to_string(), v.as_os_str().to_os_string())).collect();
        move |k: &str| map.get(k).cloned()
    }

    #[test]
    fn windows_candidates_come_in_the_planned_order_and_skip_unusable_values() {
        let r = tempfile::tempdir().unwrap();
        let root = r.path();
        let var = vars(&[
            ("LOCALAPPDATA", &root.join("Local")),
            ("ProgramFiles", &root.join("PF")),
            ("ProgramFiles(x86)", &root.join("PF86")),
            ("USERPROFILE", &root.join("home")),
            ("ProgramData", &root.join("PD")),
        ]);
        let got = windows_candidates(&var, Some(root.join("Custom")));
        let want: Vec<PathBuf> = [
            root.join("Custom"),
            root.join("Local/Programs/PrismLauncher"),
            root.join("PF/PrismLauncher"),
            root.join("PF86/PrismLauncher"),
            root.join("home/scoop/apps/prismlauncher/current"),
            root.join("PD/scoop/apps/prismlauncher/current"),
        ]
        .into_iter()
        .map(|d| d.join(WIN_EXE))
        .collect();
        assert_eq!(got, want);

        // SCOOP / SCOOP_GLOBAL win over the defaults; relative and empty values are skipped.
        let var = vars(&[
            ("SCOOP", &root.join("S")),
            ("SCOOP_GLOBAL", &root.join("SG")),
            ("USERPROFILE", &root.join("home")),
            ("LOCALAPPDATA", Path::new("relative")),
            ("ProgramFiles", Path::new("")),
        ]);
        assert_eq!(
            windows_candidates(&var, Some(PathBuf::from("relative/install"))),
            vec![
                root.join("S/apps/prismlauncher/current").join(WIN_EXE),
                root.join("SG/apps/prismlauncher/current").join(WIN_EXE),
            ]
        );
    }

    #[test]
    fn the_first_existing_standard_place_wins_and_nothing_else_is_asked() {
        let r = tempfile::tempdir().unwrap();
        let a = r.path().join("a").join(WIN_EXE);
        let b = r.path().join("b").join(WIN_EXE);
        touch(&b);
        let found = find_exe_among(&[a.clone(), b.clone()], None, None, &|| panic!("no process scan"));
        assert_eq!(found, Some((b.clone(), false)));
        touch(&a);
        assert_eq!(find_exe_among(&[a.clone(), b], None, None, &|| None), Some((a, false)));
    }

    /// Review plan-2 B1: a portable Prism seen running is remembered, and is found again once
    /// it is closed; a remembered exe that is gone is not.
    #[test]
    fn a_running_portable_prism_is_remembered_and_found_again_when_closed() {
        let r = tempfile::tempdir().unwrap();
        let home = r.path().join("home");
        let portable = r.path().join("Games/Prism").join(WIN_EXE);
        touch(&portable);
        let standard = vec![r.path().join("Local/Programs/PrismLauncher").join(WIN_EXE)];

        let running = { let p = portable.clone(); move || Some(p.clone()) };
        let (exe, remember) = find_exe_among(&standard, remembered_exe(&home), None, &running).unwrap();
        assert_eq!((exe.clone(), remember), (portable.clone(), true));
        remember_exe(&home, &exe).unwrap();
        assert_eq!(remembered_exe(&home), Some(portable.clone()));

        // Closed now: the record finds it, and asks nothing else.
        let found = find_exe_among(&standard, remembered_exe(&home), None, &|| panic!("no process scan"));
        assert_eq!(found, Some((portable.clone(), false)));

        // Gone: nothing (the stale record is not trusted).
        fs::remove_file(&portable).unwrap();
        assert_eq!(find_exe_among(&standard, remembered_exe(&home), None, &|| None), None);
        // A malformed record reads as none.
        fs::write(home.join(REMEMBERED), b"{").unwrap();
        assert_eq!(remembered_exe(&home), None);
    }

    /// Both portable layouts own their instances: the exe beside `portable.txt` with the data
    /// in its folder, and the exe above a `UserData` data folder. An installed Prism (data in
    /// %APPDATA%) owns nothing this way.
    #[test]
    fn a_saved_instance_leads_back_to_its_portable_prism_in_both_layouts() {
        let r = tempfile::tempdir().unwrap();
        let flat = r.path().join("Flat");
        touch(&flat.join(WIN_EXE));
        touch(&flat.join("portable.txt"));
        assert_eq!(owner_of_instance(&flat.join("instances/Cobblify 1.8.9")), Some(flat.join(WIN_EXE)));
        fs::remove_file(flat.join("portable.txt")).unwrap();
        assert_eq!(owner_of_instance(&flat.join("instances/Cobblify 1.8.9")), None, "no portable.txt");

        let nested = r.path().join("Nested");
        touch(&nested.join(WIN_EXE));
        let inst = nested.join("UserData/instances/Cobblify 1.8.9");
        fs::create_dir_all(&inst).unwrap();
        assert_eq!(owner_of_instance(&inst), Some(nested.join(WIN_EXE)));

        let installed = r.path().join("Roaming/PrismLauncher/instances/X");
        fs::create_dir_all(&installed).unwrap();
        assert_eq!(owner_of_instance(&installed), None);

        // Found through the owner, with the standard places empty, and remembered.
        let found = find_exe_among(&[], None, owner_of_instance(&inst), &|| None);
        assert_eq!(found, Some((nested.join(WIN_EXE), true)));
    }

    /// Review code-1 I3: with a portable Prism (owning the saved instance) and an installed one
    /// (its data in %APPDATA%), a launch goes to the portable one, whatever comes first.
    #[test]
    fn a_saved_instance_is_launched_by_the_prism_that_holds_it() {
        let r = tempfile::tempdir().unwrap();
        let appdata = r.path().join("Roaming");
        let installed = r.path().join("Local/Programs/PrismLauncher").join(WIN_EXE);
        touch(&installed);
        let portable_dir = r.path().join("Games/Prism");
        let portable = portable_dir.join(WIN_EXE);
        touch(&portable);
        touch(&portable_dir.join("portable.txt"));
        let saved = portable_dir.join("instances/Cobblify 1.8.9");
        fs::create_dir_all(&saved).unwrap();
        let both = vec![installed.clone(), portable.clone()];
        assert_eq!(exe_owning_with(&saved, &both, Some(&appdata), None), Some(portable.clone()));

        // An instance in %APPDATA%'s Prism goes to the installed one.
        let theirs = appdata.join("PrismLauncher/instances/Mine");
        fs::create_dir_all(&theirs).unwrap();
        assert_eq!(exe_owning_with(&theirs, &both, Some(&appdata), None), Some(installed.clone()));
        // A custom InstanceDir in the installed Prism's settings is followed.
        fs::write(appdata.join("PrismLauncher").join(GLOBAL_CFG), "[General]\nInstanceDir=Elsewhere\n").unwrap();
        let custom = appdata.join("PrismLauncher/Elsewhere/Mine");
        fs::create_dir_all(&custom).unwrap();
        assert_eq!(exe_owning_with(&custom, &both, Some(&appdata), None), Some(installed));
        // Nobody holds it: None (the caller falls back to discovery).
        assert_eq!(exe_owning_with(&r.path().join("x/instances/y"), &both, Some(&appdata), None), None);
    }

    /// Prism's `Application.cpp` rule, in its order.
    #[test]
    fn the_windows_data_folder_follows_prisms_own_rule() {
        let r = tempfile::tempdir().unwrap();
        let appdata = r.path().join("Roaming");
        let exe_dir = r.path().join("Prism");
        let exe = exe_dir.join(WIN_EXE);
        touch(&exe);
        let installed = windows_data_dir(Some(&exe), Some(&appdata), None);
        assert_eq!(installed, Some(appdata.join("PrismLauncher")));
        assert_eq!(windows_data_dir(None, Some(&appdata), None), Some(appdata.join("PrismLauncher")));
        assert_eq!(windows_data_dir(None, None, None), None);

        touch(&exe_dir.join("portable.txt"));
        assert_eq!(windows_data_dir(Some(&exe), Some(&appdata), None), Some(exe_dir.clone()));
        fs::create_dir_all(exe_dir.join("UserData")).unwrap();
        assert_eq!(
            windows_data_dir(Some(&exe), Some(&appdata), None),
            Some(exe_dir.join("UserData")),
            "UserData wins over portable.txt"
        );
        let env_dir = r.path().join("Elsewhere");
        assert_eq!(
            windows_data_dir(Some(&exe), Some(&appdata), Some(env_dir.clone().into_os_string())),
            Some(env_dir),
            "PRISMLAUNCHER_DATA_DIR wins over everything"
        );
        assert_eq!(
            windows_data_dir(None, Some(&appdata), Some(OsString::new())),
            Some(appdata.join("PrismLauncher")),
            "an empty value is unset"
        );
    }

    #[test]
    fn rename_no_replace_refuses_an_existing_file_target() {
        let dir = tempfile::tempdir().unwrap();
        let a = dir.path().join("a.jar");
        let b = dir.path().join("b.jar");
        fs::write(&a, b"new").unwrap();
        fs::write(&b, b"theirs").unwrap();
        let err = rename_no_replace(&a, &b).unwrap_err();
        assert_eq!(err.kind(), io::ErrorKind::AlreadyExists);
        assert_eq!(fs::read(&b).unwrap(), b"theirs", "never replaced");
        assert_eq!(fs::read(&a).unwrap(), b"new");
        fs::remove_file(&b).unwrap();
        rename_no_replace(&a, &b).unwrap();
        assert_eq!(fs::read(&b).unwrap(), b"new");
    }

    #[test]
    fn rename_no_replace_refuses_an_existing_target() {
        let dir = tempfile::tempdir().unwrap();
        let a = dir.path().join("a");
        let b = dir.path().join("b");
        fs::create_dir_all(&a).unwrap();
        fs::create_dir_all(&b).unwrap(); // empty: plain rename(2) would replace it
        let err = rename_no_replace(&a, &b).unwrap_err();
        assert_eq!(err.kind(), io::ErrorKind::AlreadyExists);
        assert!(a.exists());
        fs::remove_dir(&b).unwrap();
        rename_no_replace(&a, &b).unwrap();
        assert!(b.exists() && !a.exists());
    }

    #[test]
    fn the_app_is_found_in_either_applications_folder() {
        let root = tempfile::tempdir().unwrap();
        let system = root.path().join("sys").join(BUNDLE_NAME);
        let user = root.path().join("user").join(BUNDLE_NAME);
        let candidates = vec![system.clone(), user.clone()];
        assert_eq!(find_app_in(&candidates), None);
        fs::create_dir_all(user.join("Contents/MacOS")).unwrap();
        fs::write(user.join(BUNDLE_EXE), b"").unwrap();
        assert_eq!(find_app_in(&candidates), Some(user));
        fs::create_dir_all(system.join("Contents/MacOS")).unwrap();
        fs::write(system.join(BUNDLE_EXE), b"").unwrap();
        assert_eq!(find_app_in(&candidates), Some(system));
    }

    fn make_bundle(app: &Path) {
        fs::create_dir_all(app.join("Contents/MacOS")).unwrap();
        fs::write(app.join(BUNDLE_EXE), b"").unwrap();
    }

    #[test]
    fn a_bundle_outside_the_applications_folders_is_found_by_its_bundle_id() {
        let root = tempfile::tempdir().unwrap();
        let home = root.path().join("home");
        let standard = vec![root.path().join("sys").join(BUNDLE_NAME), home.join("Applications").join(BUNDLE_NAME)];
        let downloads = home.join("Downloads").join(BUNDLE_NAME);
        let trashed = home.join(".Trash").join(BUNDLE_NAME);
        let empty = home.join("Games").join(BUNDLE_NAME);
        make_bundle(&downloads);
        make_bundle(&trashed);
        fs::create_dir_all(&empty).unwrap();
        let lookup = || vec![trashed.clone(), empty.clone(), downloads.clone()];
        assert_eq!(find_app_among(&standard, &lookup), Some(downloads.clone()));
        assert_eq!(find_app_among(&standard, &Vec::new), None);

        make_bundle(&standard[1]);
        let found = find_app_among(&standard, &|| panic!("no lookup when a standard folder has Prism"));
        assert_eq!(found, Some(standard[1].clone()));
    }

    /// Registrations that are not an install: missing, not a bundle, in the Trash, a mounted
    /// volume (an installer image, another disk, a backup), a Time Machine backup, an App
    /// Translocation copy, a bundle without Prism's executable. The first usable one is picked.
    #[test]
    fn unusable_registrations_are_skipped_and_the_first_usable_bundle_is_picked() {
        let root = tempfile::tempdir().unwrap();
        let home = root.path().join("home");
        let standard = vec![root.path().join("sys").join(BUNDLE_NAME), home.join("Applications").join(BUNDLE_NAME)];
        let trash = home.join(".Trash").join(BUNDLE_NAME);
        let backup = root.path().join("Backups.backupdb/Mac/Latest/Applications").join(BUNDLE_NAME);
        let translocated = root.path().join("AppTranslocation/ABCD/d").join(BUNDLE_NAME);
        let not_a_bundle = root.path().join("Prism Launcher");
        let file_app = root.path().join("Plain.app");
        let good = root.path().join("Games").join(BUNDLE_NAME);
        let second = root.path().join("More").join(BUNDLE_NAME);
        for app in [&trash, &backup, &translocated, &good, &second] {
            make_bundle(app);
        }
        fs::create_dir_all(not_a_bundle.join("Contents/MacOS")).unwrap();
        fs::write(not_a_bundle.join(BUNDLE_EXE), b"").unwrap();
        fs::write(&file_app, b"").unwrap();
        let paths = vec![
            root.path().join("Gone").join(BUNDLE_NAME),
            PathBuf::from("relative").join(BUNDLE_NAME),
            trash,
            PathBuf::from("/Volumes/Prism Launcher").join(BUNDLE_NAME),
            backup,
            translocated,
            not_a_bundle,
            file_app,
            good.clone(),
            second,
        ];
        let lookup = move || paths.clone();
        assert_eq!(find_app_among(&standard, &lookup), Some(good));
        assert!(!usable_registration(&Path::new("/Volumes/Backup/Applications").join(BUNDLE_NAME)));
    }

    /// A failed lookup (nothing found, mdfind missing, failing or hung) is "not installed",
    /// promptly.
    #[cfg(unix)]
    #[test]
    fn a_failed_or_hung_lookup_is_not_installed_and_never_hangs() {
        let root = tempfile::tempdir().unwrap();
        let home = root.path().join("home");
        fs::create_dir_all(&home).unwrap();
        let standard = vec![root.path().join("sys").join(BUNDLE_NAME), home.join("Applications").join(BUNDLE_NAME)];
        assert_eq!(find_app_among(&standard, &Vec::new), None);

        let missing = root.path().join("no-such-mdfind");
        assert!(spotlight_lookup_id(&missing, BUNDLE_ID, Duration::from_secs(2)).is_empty());

        let failing = root.path().join("failing-mdfind");
        fs::write(&failing, "#!/bin/sh\nprintf '/Applications/Prism Launcher.app'\nexit 1\n").unwrap();
        make_executable(&failing);
        assert!(
            spotlight_lookup_id(&failing, BUNDLE_ID, Duration::from_secs(2)).is_empty(),
            "a failing run finds nothing"
        );

        let hung = root.path().join("hung-mdfind");
        fs::write(&hung, "#!/bin/sh\nexec sleep 30\n").unwrap();
        make_executable(&hung);
        let started = std::time::Instant::now();
        let lookup = || spotlight_lookup_id(&hung, BUNDLE_ID, Duration::from_millis(300));
        assert_eq!(find_app_among(&standard, &lookup), None);
        assert!(started.elapsed() < Duration::from_secs(5), "bounded: {:?}", started.elapsed());
    }

    /// mdfind's `-0` output: NUL-separated paths, each one kept whole.
    #[cfg(unix)]
    #[test]
    fn the_lookup_reads_nul_separated_paths() {
        let root = tempfile::tempdir().unwrap();
        let fake = root.path().join("fake-mdfind");
        fs::write(
            &fake,
            "#!/bin/sh\nprintf '/Users/x/Games/Prism Launcher.app\\000/Other/Prism\\nLauncher.app\\000'\n",
        )
        .unwrap();
        make_executable(&fake);
        assert_eq!(
            spotlight_lookup_id(&fake, BUNDLE_ID, Duration::from_secs(5)),
            vec![
                PathBuf::from("/Users/x/Games/Prism Launcher.app"),
                PathBuf::from("/Other/Prism\nLauncher.app"),
            ]
        );
    }

    #[cfg(unix)]
    fn make_executable(path: &Path) {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(0o755)).unwrap();
    }
}

// Windows: link as a GUI binary so no console window is created for the app.
// Without this the exe is built into the CONSOLE subsystem and Windows opens a
// conhost window alongside the launcher - one the user cannot close, because
// closing the console terminates the process attached to it. Kept off debug
// builds so `cargo run`/`tauri dev` still print to the terminal. No effect on
// macOS. (Verified against the shipped 0.9.0 exe: PE Subsystem = 3, CONSOLE.)
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod accounts;
mod game_settings;
mod launch;
mod launch_watch;
#[cfg(test)]
mod leftover_files_test;
mod lifecycle;
mod lobby;
mod preferences;
mod process_liveness;
mod install;
mod open_info;
mod ornithe;
mod prism;
mod prism_java;
mod proc;
mod progress;
mod report;
mod resources;
mod setup;
mod theme;
mod updater;
mod window_chrome;
#[cfg(windows)]
mod win_reg;

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::SystemTime;

use serde::Serialize;
use tauri::{Emitter, Manager};

use launch::{LaunchKind, LaunchReply};
use lifecycle::{Coordinator, LifecycleError};
use lobby::{LobbyPoll, LobbySession};
use preferences::{
    LaunchPreferencesView, PreferenceSaveReply, UpdatePreferenceSaveReply, UpdatePreferencesView,
};
use resources::OrnitheJar;

#[tauri::command]
fn window_top_inset(chrome: tauri::State<window_chrome::WindowChrome>) -> window_chrome::Snapshot {
    chrome.snapshot()
}

/// Stable issue codes the frontend maps to setup UI. Never infer state from message text.
mod issue {
    pub const MISSING_LAUNCHER: &str = "missing_launcher";
    pub const SETUP_ERROR: &str = "setup_error";
    /// Prism was set up (with other pins) and needs Cobblify's new instance: a visible
    /// setup, never a silent download.
    pub const PRISM_NEW_SETUP: &str = "prism_new_setup";
}

/// Prism's outcome: the one install target (`kind` "prism" on the wire).
#[derive(Clone, Serialize)]
struct TargetStatus {
    /// "prism"
    kind: &'static str,
    /// "ready" | "blocked" | "absent" | "error"
    state: &'static str,
    /// Typed setup issue for the frontend. Omitted when there is nothing to act on.
    #[serde(skip_serializing_if = "Option::is_none")]
    issue: Option<&'static str>,
    message: String,
    /// Optional semantic detail (exact error text).
    #[serde(skip_serializing_if = "Option::is_none")]
    detail: Option<String>,
    /// Prism Launcher is installed.
    installed: bool,
    /// Cobblify is set up in Prism (a valid saved Ornithe instance). Only a set-up client is
    /// ever written to outside a setup run.
    set_up: bool,
    /// Backend-owned path; never sent to the frontend.
    #[serde(skip)]
    install_path: Option<PathBuf>,
}

impl TargetStatus {
    fn new(kind: &'static str, state: &'static str, message: impl Into<String>) -> Self {
        TargetStatus {
            kind,
            state,
            issue: None,
            message: message.into(),
            detail: None,
            installed: false,
            set_up: false,
            install_path: None,
        }
    }

    fn with_issue(mut self, issue: &'static str) -> Self {
        self.issue = Some(issue);
        self
    }

    fn with_detail(mut self, detail: impl Into<String>) -> Self {
        self.detail = Some(detail.into());
        self
    }
}

/// Readiness is computed at startup and on explicit refresh. It DOES change in response to
/// an explicit user action (a setup run finishing), which is why it lives behind a `Mutex`.
#[derive(Clone, Serialize)]
struct Status {
    /// "ready" | "blocked" | "error"
    state: &'static str,
    message: String,
    mod_version: Option<String>,
    targets: Vec<TargetStatus>,
    /// The cache's revision: every publish into the managed `Status` bumps it (`commit_status`,
    /// `republish`). A refresh that read Prism before a newer publish (a setup finishing)
    /// is dropped at commit, and the frontend ignores a reply older than the last it applied.
    rev: u64,
}

impl Status {
    fn error(message: String) -> Self {
        Status {
            state: "error",
            message,
            mod_version: None,
            targets: Vec::new(),
            rev: 0,
        }
    }
}

#[cfg(not(windows))]
fn home() -> Result<PathBuf, String> {
    std::env::var("HOME")
        .map(PathBuf::from)
        .map_err(|_| "HOME is not set.".to_string())
}

/// `HOME` is unset on Windows; the profile directory lives in `USERPROFILE`.
#[cfg(windows)]
fn home() -> Result<PathBuf, String> {
    std::env::var("USERPROFILE")
        .map(PathBuf::from)
        .map_err(|_| "USERPROFILE is not set.".to_string())
}

// ── Prism (the Ornithe instance) ────────────────────────────────────────────────

/// Whether a status rebuild may write. Startup and an ordinary refresh may (into a client
/// that is already set up, and only when nothing is running); a refresh while a setup run
/// owns the coordinator may not.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Refresh {
    Write,
    ReadOnly,
}

/// The machine facts Prism's status needs, injected so tests never see the real machine.
struct PrismProbe<'a> {
    installed: bool,
    os: ornithe::Os,
    pins: &'a [ornithe::Pin],
    /// A scan for a game working in an instance folder.
    game: &'a dyn Fn(&Path) -> setup::GameScan,
}

/// Prism set up before with other pins: shown as set up, with its new setup to run. Nothing
/// is written for it.
fn prism_new_setup() -> TargetStatus {
    let mut t = TargetStatus::new("prism", "absent", "Prism needs a new setup.")
        .with_issue(issue::PRISM_NEW_SETUP);
    t.set_up = true;
    t
}

/// Prism's target status. A valid Ornithe target with this launcher's pins all in place is
/// set up; on a writing refresh with its game closed, the bundled Cobblify jar replaces the
/// old one (startup refresh: Cobblify's own files only, nothing downloaded). Other pins, or a
/// pin gone missing: "Prism needs a new setup".
fn prism_status(
    jar: &Result<OrnitheJar, String>,
    home: &Path,
    mode: Refresh,
    probe: &PrismProbe,
) -> TargetStatus {
    let saved = ornithe::load_target(home);
    let Some((target, root)) = saved
        .as_ref()
        .and_then(|t| ornithe::revalidate(t).map(|r| (t, r)))
    else {
        return match jar {
            _ if !probe.installed => {
                TargetStatus::new("prism", "absent", "Prism Launcher is not installed.")
                    .with_issue(issue::MISSING_LAUNCHER)
            }
            Err(e) => TargetStatus::new("prism", "error", "Setup failed.")
                .with_issue(issue::SETUP_ERROR)
                .with_detail(e.clone()),
            Ok(_) => TargetStatus::new("prism", "absent", "Set up Prism."),
        };
    };
    let jar = match jar {
        Ok(jar) => jar,
        Err(e) => {
            let mut t = TargetStatus::new("prism", "error", "Setup failed.")
                .with_issue(issue::SETUP_ERROR)
                .with_detail(e.clone());
            t.set_up = true;
            return t;
        }
    };
    let game = ornithe::game_dir(&root);
    let pins = ornithe::pins_for(probe.pins, probe.os);
    if target.pins != ornithe::pins_id(probe.pins, probe.os) || !ornithe::pins_in_place(&game, &pins) {
        return prism_new_setup();
    }
    let mut t = TargetStatus::new("prism", "ready", "Prism 1.8.9");
    t.install_path = Some(game.join("mods").join(&jar.name));
    t.set_up = true;
    let scan = (probe.game)(&root);
    if mode == Refresh::Write && !scan.running && scan.complete {
        if let Err(e) = ornithe::place(&root, &game, &pins, jar) {
            let mut failed = TargetStatus::new("prism", "error", "Setup failed.")
                .with_issue(issue::SETUP_ERROR)
                .with_detail(e);
            failed.set_up = true;
            return failed;
        }
    }
    t
}

// ── aggregation ─────────────────────────────────────────────────────────────────

/// The overall state of the one target (PLAN 2.7). `absent` never surfaces at the top level,
/// so the frontend's coercion of an unknown state to `error` is unreachable.
fn aggregate(version: Option<String>, target: TargetStatus) -> Status {
    let (state, message) = match target.state {
        "ready" => {
            let v = version.clone().unwrap_or_default();
            (
                "ready",
                format!(
                    "Cobblify v{v} ready for {} - Right Shift for settings in game",
                    target.message
                ),
            )
        }
        "blocked" => ("blocked", target.message.clone()),
        "error" => ("error", target.message.clone()),
        _ => (
            "blocked",
            match target.issue {
                Some(issue::MISSING_LAUNCHER) => "Install Prism Launcher to set up Prism.",
                Some(issue::PRISM_NEW_SETUP) => "Prism needs a new setup.",
                _ => "Setup needed.",
            }
            .to_string(),
        ),
    };
    Status {
        state,
        message,
        mod_version: version,
        targets: vec![target],
        rev: 0,
    }
}

/// Cached verified resources so `refresh_setup` can rebuild without re-reading the manifest path.
#[derive(Clone)]
struct SetupContext {
    resource_dir: PathBuf,
    mod_version: Option<String>,
}

fn rebuild_setup(home: &Path, ctx: &SetupContext, mode: Refresh) -> Status {
    let verified = match resources::verify(&ctx.resource_dir) {
        Ok(v) => v,
        Err(e) => return Status::error(e),
    };

    let prism_installed = prism::prism_installed();
    let game = |root: &Path| {
        let scan = crate::proc::java_in_dir_scan(root);
        setup::GameScan {
            running: !scan.pids.is_empty(),
            complete: scan.complete,
        }
    };
    let pins = ornithe::PINS;
    let probe = PrismProbe {
        installed: prism_installed,
        os: ornithe::Os::host(),
        pins: &pins,
        game: &game,
    };
    let mut target = prism_status(&verified.ornithe, home, mode, &probe);
    target.installed = prism_installed;

    aggregate(ctx.mod_version.clone(), target)
}

fn start_up(app: &tauri::AppHandle) -> (Status, SetupContext) {
    let resource_dir = match app.path().resource_dir() {
        Ok(dir) => dir.join("resources"),
        Err(e) => {
            return (
                Status::error(format!("Cannot locate the bundled resources: {e}")),
                SetupContext {
                    resource_dir: PathBuf::new(),
                    mod_version: None,
                },
            )
        }
    };
    let verified = match resources::verify(&resource_dir) {
        Ok(v) => v,
        Err(e) => {
            return (
                Status::error(e),
                SetupContext {
                    resource_dir,
                    mod_version: None,
                },
            )
        }
    };
    let version = verified.manifest.mod_version.clone();

    let home = match home() {
        Ok(h) => h,
        Err(e) => {
            return (
                Status::error(e),
                SetupContext {
                    resource_dir,
                    mod_version: Some(version),
                },
            )
        }
    };

    let ctx = SetupContext {
        resource_dir: resource_dir.clone(),
        mod_version: Some(version.clone()),
    };
    let status = rebuild_setup(&home, &ctx, Refresh::Write);
    (status, ctx)
}

// ── commands ────────────────────────────────────────────────────────────────────

/// Fresh install, first open after an update, or neither: captured once at startup.
#[tauri::command]
fn open_info(state: tauri::State<'_, open_info::OpenInfo>) -> open_info::OpenInfo {
    state.inner().clone()
}

/// The accent and font of the client `kind` ("prism") plays with. Read-only.
#[tauri::command]
fn game_theme(kind: String) -> Result<theme::GameTheme, String> {
    let home = home()?;
    let game_dir = if kind == "prism" {
        ornithe::saved_game_dir(&home).map(|d| d.display().to_string())
    } else {
        None
    };
    Ok(theme::config_path(&kind, game_dir.as_deref())
        .map(|path| theme::read(&path))
        .unwrap_or_default())
}

#[tauri::command]
fn status(state: tauri::State<'_, Mutex<Status>>) -> Status {
    state.lock().unwrap_or_else(|e| e.into_inner()).clone()
}

/// The revision of the cached status, read by a refresh before it reads anything else.
fn status_rev(status: &Mutex<Status>) -> u64 {
    status.lock().unwrap_or_else(|e| e.into_inner()).rev
}

/// Publishes a rebuilt status into the cache, bumping the revision.
///
/// `since` is the revision a refresh recorded when it started. If the cache moved since
/// (a setup finished and published its own rebuild while this refresh was reading), the
/// refresh's read is older than what is cached: nothing is written and the current cached
/// status is returned instead (code review round 1, I2). `None` publishes unconditionally
/// (a finished setup). The status lock is held across the check and the write, so no
/// publish can land between them.
fn commit_status(status: &Mutex<Status>, mut next: Status, since: Option<u64>) -> Status {
    let mut cached = status.lock().unwrap_or_else(|e| e.into_inner());
    if since.is_some_and(|rev| rev != cached.rev) {
        return cached.clone();
    }
    next.rev = cached.rev + 1;
    *cached = next.clone();
    next
}

/// Refresh admission. While a setup run owns the coordinator - stopped or not - a refresh
/// is admitted READ-ONLY and claims nothing (it never runs the silent refresh, so it can
/// never write under a setup). Otherwise it takes the usual refresh claim, which may write
/// into a client that is already set up.
fn refresh_admission(coordinator: &Mutex<Coordinator>) -> Result<Refresh, LifecycleError> {
    let mut c = coordinator.lock().unwrap_or_else(|e| e.into_inner());
    if c.in_setup() {
        return Ok(Refresh::ReadOnly);
    }
    c.try_refresh()?;
    Ok(Refresh::Write)
}

/// Async: Tauri runs sync commands on the main thread, and a rebuild scans processes and
/// hashes jars.
#[tauri::command]
async fn refresh_setup(
    status: tauri::State<'_, Mutex<Status>>,
    ctx: tauri::State<'_, SetupContext>,
    session: tauri::State<'_, SessionParts>,
) -> Result<Status, String> {
    let mode = refresh_admission(&session.coordinator).map_err(lifecycle_err)?;
    // Recorded before the rebuild reads any client: a publish after this point is newer.
    let since = status_rev(&status);
    let coordinator = Arc::clone(&session.coordinator);
    let release = move || {
        if mode == Refresh::Write {
            coordinator.lock().unwrap_or_else(|e| e.into_inner()).release();
        }
    };
    let home = match home() {
        Ok(h) => h,
        Err(e) => {
            release();
            return Err(e);
        }
    };
    let ctx = ctx.inner().clone();
    let built =
        tauri::async_runtime::spawn_blocking(move || rebuild_setup(&home, &ctx, mode)).await;
    release();
    let next = built.map_err(|e| e.to_string())?;
    Ok(commit_status(&status, next, Some(since)))
}

// ── setup runs (setup.rs) ─────────────────────────────────────────────────────────

fn parse_setup_kind(kind: &str) -> Result<setup::Kind, String> {
    match kind {
        "prism" => Ok(setup::Kind::Prism),
        _ => Err("Unknown launcher kind.".to_string()),
    }
}

/// Unminimize, show, focus, and bounce the Dock icon once: the sign-in hand-off. Best
/// effort - macOS may refuse activation while another app is frontmost.
fn bring_forward(app: &tauri::AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.unminimize();
        let _ = window.show();
        let _ = window.set_focus();
        let _ = window.request_user_attention(Some(tauri::UserAttentionType::Informational));
    }
}

/// Runs a claimed setup off the main thread. When it is done, the status is rebuilt
/// read-only so `status` reflects the new client at once.
fn spawn_setup_run(
    app: tauri::AppHandle,
    svc: Arc<setup::Service>,
    paths: setup::Paths,
    run: setup::Run,
) {
    tauri::async_runtime::spawn_blocking(move || {
        let forward = app.clone();
        let world = setup::ProdWorld::new(Box::new(move || bring_forward(&forward)));
        if setup::run_guarded(&svc, &world, &paths, run) == setup::Outcome::Done {
            let ctx = app.state::<SetupContext>().inner().clone();
            let next = rebuild_setup(&paths.home, &ctx, Refresh::ReadOnly);
            commit_status(&app.state::<Mutex<Status>>(), next, None);
        }
    });
}

/// The data folder of the Prism that setup works in (empty when it cannot be located).
fn prism_data() -> PathBuf {
    prism::Env::from_process()
        .and_then(|env| env.prism_data())
        .unwrap_or_default()
}

/// The data folder of the Prism a launch starts, so what the window shows is what a launch gets.
fn launch_data(home: &Path) -> PathBuf {
    prism::data_for(ornithe::saved_root(home).as_deref())
}

/// Starts setting up `kind` ("prism") from check 1. Prism always gets Cobblify's
/// own Ornithe instance (the saved one, else the one Cobblify made, else a new one -
/// `setup::choose_instance`). Replies with the first snapshot; progress follows on
/// `setup://progress`. Refused with "busy" (etc.) while anything else holds the lifecycle -
/// another setup included, even a stopped one.
#[tauri::command]
async fn begin_setup(
    app: tauri::AppHandle,
    kind: String,
    ctx: tauri::State<'_, SetupContext>,
    svc: tauri::State<'_, Arc<setup::Service>>,
) -> Result<setup::Snapshot, String> {
    let kind = parse_setup_kind(&kind)?;
    let home = home()?;
    let prism = prism_data();
    let instance = {
        let (home, prism) = (home.clone(), prism.clone());
        Some(
            tauri::async_runtime::spawn_blocking(move || setup::choose_instance(&home, &prism))
                .await
                .map_err(|e| e.to_string())?,
        )
    };
    let run = svc.begin(kind, instance)?;
    let first = svc.latest().ok_or("Setup did not start.")?;
    let paths = setup::Paths {
        home,
        resource_dir: ctx.resource_dir.clone(),
        prism,
    };
    spawn_setup_run(app, Arc::clone(&svc), paths, run);
    Ok(first)
}

/// Try again: runs a failed setup of `kind` again from the check it failed at. Refused
/// with "nothing_to_resume" when the last run of that kind did not fail.
#[tauri::command]
async fn resume_setup(
    app: tauri::AppHandle,
    kind: String,
    ctx: tauri::State<'_, SetupContext>,
    svc: tauri::State<'_, Arc<setup::Service>>,
) -> Result<setup::Snapshot, String> {
    let kind = parse_setup_kind(&kind)?;
    let home = home()?;
    let run = svc.resume(kind)?;
    let first = svc.latest().ok_or("Setup did not start.")?;
    let paths = setup::Paths {
        home,
        resource_dir: ctx.resource_dir.clone(),
        prism: prism_data(),
    };
    spawn_setup_run(app, Arc::clone(&svc), paths, run);
    Ok(first)
}

/// The current setup snapshot, or null before any setup ran (a webview that missed events
/// catches up here).
#[tauri::command]
fn setup_state(svc: tauri::State<'_, Arc<setup::Service>>) -> Option<setup::Snapshot> {
    svc.latest()
}

#[derive(Serialize)]
struct LauncherInfo {
    installed: bool,
    download_url: &'static str,
}

fn parse_launcher_kind(kind: &str) -> Result<&'static str, String> {
    match kind {
        "prism" => Ok("prism"),
        _ => Err("Unknown launcher kind.".to_string()),
    }
}

const PRISM_DOWNLOAD_URL: &str = "https://prismlauncher.org/download/";

fn open_download_url(url: &str) -> Result<(), String> {
    #[cfg(windows)]
    {
        tauri_plugin_opener::open_url(url, None::<&str>)
            .map_err(|e| format!("Cannot open download page: {e}"))
    }
    #[cfg(target_os = "macos")]
    {
        std::process::Command::new("/usr/bin/open")
            .arg(url)
            .status()
            .map_err(|e| format!("Cannot open download page: {e}"))?;
        Ok(())
    }
    #[cfg(not(any(windows, target_os = "macos")))]
    {
        let _ = url;
        Err("Opening download pages is not supported on this platform.".to_string())
    }
}

#[tauri::command]
fn get_launcher(
    kind: String,
    session: tauri::State<'_, SessionParts>,
) -> Result<LauncherInfo, String> {
    with_claim(&session.coordinator, Coordinator::try_setup, || {
        parse_launcher_kind(&kind)?;
        let installed = prism::prism_installed();
        let download_url = PRISM_DOWNLOAD_URL;
        open_download_url(download_url).map(|()| LauncherInfo {
            installed,
            download_url,
        })
    })
}

/// Opening a client is also the sign-in stop's "Open", so it is admitted while a setup
/// run owns the coordinator (it only starts the client's app; the run is untouched).
#[tauri::command]
fn open_launcher(
    kind: String,
    session: tauri::State<'_, SessionParts>,
) -> Result<(), String> {
    let claimed = {
        let mut c = session.coordinator.lock().unwrap_or_else(|e| e.into_inner());
        if c.in_setup() {
            false
        } else {
            c.try_setup().map_err(lifecycle_err)?;
            true
        }
    };
    let result = (|| -> Result<(), String> {
        parse_launcher_kind(&kind)?;
        // Setup works in the Prism found first; after it, the one that holds Cobblify counts.
        let root = if claimed { ornithe::saved_root(&home()?) } else { None };
        let exe = prism::prism_exe_for(root.as_deref());
        if !exe.is_file() {
            return Err("Prism Launcher is not installed.".to_string());
        }
        std::process::Command::new(&exe)
            .spawn()
            .map_err(|e| format!("Cannot open Prism Launcher: {e}"))?;
        Ok(())
    })();
    if claimed {
        session
            .coordinator
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .release();
    }
    result
}

/// Launch-progress session state for cosmetic milestone polling.
#[derive(Default)]
struct ProgressState {
    baseline: Option<SystemTime>,
    last_mtime: Option<SystemTime>,
    steady_polls: u32,
    /// Whether Cobblify loaded in this launch's game, or the launch ended without it.
    watch: launch_watch::Watch,
    /// The last launch, kept after its end for "Copy report", and how it ended.
    last: Option<(launch::Started, &'static str)>,
}

/// How a report names the end of its launch.
const NOT_LOADED: &str = "Cobblify didn't load";
const CRASHED: &str = "Minecraft crashed";

/// Split mutexes so stalled lobby polling cannot block lifecycle admission.
#[derive(Clone)]
struct SessionParts {
    coordinator: Arc<Mutex<Coordinator>>,
    lobby: Arc<Mutex<LobbySession>>,
    progress: Arc<Mutex<ProgressState>>,
}

impl SessionParts {
    fn new() -> Self {
        SessionParts {
            coordinator: Arc::new(Mutex::new(Coordinator::default())),
            lobby: Arc::new(Mutex::new(LobbySession::default())),
            progress: Arc::new(Mutex::new(ProgressState::default())),
        }
    }

    /// Same parts around a pre-built lobby session (injected clock/probe).
    #[cfg(test)]
    fn with_lobby(lobby: LobbySession) -> Self {
        SessionParts {
            coordinator: Arc::new(Mutex::new(Coordinator::default())),
            lobby: Arc::new(Mutex::new(lobby)),
            progress: Arc::new(Mutex::new(ProgressState::default())),
        }
    }
}

fn lifecycle_err(e: LifecycleError) -> String {
    match e {
        LifecycleError::Busy => "busy".into(),
        LifecycleError::Active => "active".into(),
        LifecycleError::PreferenceUncertain => "preference_uncertain".into(),
    }
}

/// Runs `body` under a lifecycle claim (`try_refresh` or `try_setup`) that is released on EVERY
/// exit path.
///
/// The lock is held only to claim and to release, never across the body, so a slow setup
/// cannot block admission checks. What it buys is that the release is not on the happy
/// path: a `?` between the claim and the release - which is what these commands used to
/// do - leaves the coordinator out of `Idle` forever, and every later setup, save or
/// launch is refused as busy until the app restarts.
fn with_claim<T>(
    coordinator: &Mutex<Coordinator>,
    claim: impl FnOnce(&mut Coordinator) -> Result<(), LifecycleError>,
    body: impl FnOnce() -> Result<T, String>,
) -> Result<T, String> {
    claim(&mut coordinator.lock().unwrap_or_else(|e| e.into_inner())).map_err(lifecycle_err)?;
    let result = body();
    coordinator
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .release();
    result
}

fn launch_rejection(code: &'static str) -> LaunchReply {
    LaunchReply::Rejected {
        code,
        preferences: None,
        message: Some(code.into()),
    }
}

fn launch_rejection_msg(code: &'static str, message: String) -> LaunchReply {
    LaunchReply::Rejected {
        code,
        preferences: None,
        message: Some(message),
    }
}

fn lifecycle_to_launch(e: LifecycleError) -> LaunchReply {
    match e {
        LifecycleError::Busy => launch_rejection("busy"),
        LifecycleError::Active => launch_rejection("active"),
        LifecycleError::PreferenceUncertain => launch_rejection("preference_uncertain"),
    }
}

#[tauri::command]
async fn launch_preferences(
    session: tauri::State<'_, SessionParts>,
) -> Result<LaunchPreferencesView, String> {
    let home = home()?;
    session
        .coordinator
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .try_refresh()
        .map_err(lifecycle_err)?;
    let coordinator = Arc::clone(&session.coordinator);
    match tauri::async_runtime::spawn_blocking(move || preferences::launch_preferences(&home)).await
    {
        Ok(Ok(view)) => {
            coordinator
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .release();
            Ok(view)
        }
        Ok(Err(e)) => {
            coordinator
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .release();
            Err(format!("{e:?}"))
        }
        Err(e) => {
            coordinator
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .release();
            Err(e.to_string())
        }
    }
}

#[tauri::command]
async fn update_preferences() -> Result<UpdatePreferencesView, String> {
    let home = home()?;
    tauri::async_runtime::spawn_blocking(move || preferences::update_preferences(&home))
        .await
        .map_err(|e| e.to_string())?
        .map_err(|e| format!("{e:?}"))
}

#[tauri::command]
async fn set_auto_update(enabled: bool) -> Result<UpdatePreferenceSaveReply, String> {
    let home = home()?;
    tauri::async_runtime::spawn_blocking(move || preferences::set_auto_update(&home, enabled))
        .await
        .map_err(|e| e.to_string())?
        .map_err(|e| format!("{e:?}"))
}

#[tauri::command]
async fn set_update_channel(channel: String) -> Result<UpdatePreferenceSaveReply, String> {
    let home = home()?;
    let channel = match channel.as_str() {
        "stable" => preferences::UpdateChannel::Stable,
        "dev" => preferences::UpdateChannel::Dev,
        other => return Err(format!("unknown update channel: {other}")),
    };
    tauri::async_runtime::spawn_blocking(move || preferences::set_update_channel(&home, channel))
        .await
        .map_err(|e| e.to_string())?
        .map_err(|e| format!("{e:?}"))
}

async fn set_preference(
    key: lifecycle::PrefKey,
    enabled: bool,
    session: tauri::State<'_, SessionParts>,
) -> Result<PreferenceSaveReply, String> {
    let home = home()?;
    let coordinator = Arc::clone(&session.coordinator);
    let uncertain_retry = {
        let mut guard = coordinator.lock().unwrap_or_else(|e| e.into_inner());
        let uncertain = matches!(
            guard.state(),
            lifecycle::Lifecycle::PreferenceUncertain { key: k, desired }
                if k == key && desired == enabled
        );
        if uncertain {
            guard
                .try_save_while_uncertain(key, enabled)
                .map_err(lifecycle_err)?;
        } else if matches!(
            guard.state(),
            lifecycle::Lifecycle::PreferenceUncertain { .. }
        ) {
            return Err(lifecycle_err(LifecycleError::PreferenceUncertain));
        } else {
            guard.try_save().map_err(lifecycle_err)?;
        }
        uncertain
    };
    let reply = match tauri::async_runtime::spawn_blocking(move || match key {
        lifecycle::PrefKey::Overlay => preferences::set_use_external_overlay(&home, enabled),
    })
    .await
    {
        Ok(Ok(r)) => r,
        Ok(Err(e)) => {
            let mut guard = coordinator.lock().unwrap_or_else(|e| e.into_inner());
            if uncertain_retry {
                guard.mark_uncertain(key, enabled);
            } else {
                guard.release();
            }
            return Err(format!("{e:?}"));
        }
        Err(e) => {
            let mut guard = coordinator.lock().unwrap_or_else(|e| e.into_inner());
            if uncertain_retry {
                guard.mark_uncertain(key, enabled);
            } else {
                guard.release();
            }
            return Err(e.to_string());
        }
    };
    let mut guard = coordinator.lock().unwrap_or_else(|e| e.into_inner());
    match &reply {
        PreferenceSaveReply::Indeterminate => {
            guard.mark_uncertain(key, enabled);
        }
        PreferenceSaveReply::Saved { .. } | PreferenceSaveReply::Reconciled { .. } => {
            guard.clear_uncertain_on_success();
            guard.release();
        }
        PreferenceSaveReply::NotSaved { .. } => {
            if uncertain_retry {
                guard.mark_uncertain(key, enabled);
            } else {
                guard.release();
            }
        }
    }
    Ok(reply)
}

#[tauri::command]
async fn set_use_external_overlay(
    enabled: bool,
    session: tauri::State<'_, SessionParts>,
) -> Result<PreferenceSaveReply, String> {
    set_preference(lifecycle::PrefKey::Overlay, enabled, session).await
}

/// Runs one save of a launch choice with the lifecycle claimed, so a choice can never change
/// under a launch, a setup or a running game.
async fn save_choice<T: Send + 'static>(
    session: &SessionParts,
    save: impl FnOnce() -> Result<T, String> + Send + 'static,
) -> Result<T, String> {
    let coordinator = Arc::clone(&session.coordinator);
    coordinator.lock().unwrap_or_else(|e| e.into_inner()).try_save().map_err(lifecycle_err)?;
    let result = tauri::async_runtime::spawn_blocking(save).await;
    coordinator.lock().unwrap_or_else(|e| e.into_inner()).release();
    result.map_err(|e| e.to_string())?
}

fn accounts_now(home: &Path) -> Result<accounts::AccountsView, String> {
    let picked = preferences::launch_choices(home).map_err(|e| format!("{e:?}"))?.account;
    Ok(accounts::view(&accounts::read(&launch_data(home)), picked.as_deref()))
}

/// The accounts Prism knows and who a launch would play as. Reads only; never a reason why a
/// read failed (`accounts.rs`, privacy).
#[tauri::command]
async fn accounts() -> Result<accounts::AccountsView, String> {
    let home = home()?;
    tauri::async_runtime::spawn_blocking(move || accounts_now(&home)).await.map_err(|e| e.to_string())?
}

fn pick_now(home: &Path, id: &str) -> Result<accounts::AccountsView, String> {
    let read = accounts::read(&launch_data(home));
    if !accounts::can_pick(&read, id) {
        return Err("account_gone".into());
    }
    preferences::set_account(home, id)?;
    Ok(accounts::view(&read, Some(id)))
}

/// Picks who Cobblify launches as; Prism's own default stays. Refused with "account_gone" for
/// an id that could not be launched now.
#[tauri::command]
async fn pick_account(id: String, session: tauri::State<'_, SessionParts>) -> Result<accounts::AccountsView, String> {
    let home = home()?;
    save_choice(&session, move || pick_now(&home, &id)).await
}

fn game_settings_now(home: &Path) -> Result<game_settings::GameSettings, String> {
    let chosen = preferences::launch_choices(home).map_err(|e| format!("{e:?}"))?.memory_gb;
    Ok(game_settings::view(chosen, ornithe::saved_root(home).as_deref(), &launch_data(home)))
}

/// Memory and full screen as the next launch will have them. Reads only.
#[tauri::command]
async fn game_settings() -> Result<game_settings::GameSettings, String> {
    let home = home()?;
    tauri::async_runtime::spawn_blocking(move || game_settings_now(&home)).await.map_err(|e| e.to_string())?
}

/// Stores the memory choice; it reaches Prism's files at the next launch (`game_settings.rs`).
#[tauri::command]
async fn set_memory(gb: u32, session: tauri::State<'_, SessionParts>) -> Result<game_settings::GameSettings, String> {
    let home = home()?;
    save_choice(&session, move || {
        if !game_settings::in_range(gb) {
            return Err("out_of_range".into());
        }
        preferences::set_memory_gb(&home, gb)?;
        game_settings_now(&home)
    })
    .await
}

/// Refused with "game_running" while the instance's game runs: it writes the file itself.
#[tauri::command]
async fn set_full_screen(on: bool, session: tauri::State<'_, SessionParts>) -> Result<game_settings::GameSettings, String> {
    let home = home()?;
    save_choice(&session, move || {
        let game_dir = ornithe::saved_game_dir(&home).ok_or("not_set_up")?;
        if !proc::java_in_dir_scan(&game_dir).pids.is_empty() {
            return Err("game_running".into());
        }
        game_settings::set_full_screen(&game_dir, on)?;
        game_settings_now(&home)
    })
    .await
}

#[tauri::command]
async fn lobby_state(session: tauri::State<'_, SessionParts>) -> Result<LobbyPoll, String> {
    let home = home()?;
    let lobby = Arc::clone(&session.lobby);
    let progress = Arc::clone(&session.progress);
    tauri::async_runtime::spawn_blocking(move || {
        if progress.lock().unwrap_or_else(|e| e.into_inner()).baseline.is_none() {
            return Ok(LobbyPoll::Unavailable { reason: None });
        }
        let now = SystemTime::now();
        let poll = lobby
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .poll(&home, now);
        Ok(poll)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn acknowledge_lobby_snapshot(
    token: u32,
    generation: u64,
    snapshot: serde_json::Value,
    session: tauri::State<'_, SessionParts>,
) -> Result<(), String> {
    let lobby = Arc::clone(&session.lobby);
    tauri::async_runtime::spawn_blocking(move || {
        lobby
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .acknowledge(token, generation, &snapshot)
            .map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Session-reset reply. Both success variants ALWAYS carry a preference
/// view so the home page can resync its checkboxes atomically; an
/// unreadable file degrades to the same defaults-with-invalid-health view
/// the normal preference read produces.
#[derive(Debug, Clone, Serialize)]
#[serde(tag = "status", rename_all = "snake_case")]
enum ResetReply {
    /// `crashed`: the game that ended left a crash file of this launch.
    Ok { preferences: LaunchPreferencesView, crashed: bool },
    AlreadyReset { preferences: LaunchPreferencesView },
    NotTerminal,
    Busy,
}

fn prefs_view_or_fallback(home: &Path) -> LaunchPreferencesView {
    match preferences::launch_preferences(home) {
        Ok(view) => view,
        Err(e) => LaunchPreferencesView {
            use_external_overlay: true,
            health: preferences::PreferenceHealth::Invalid,
            diagnostic: Some(format!("{e:?}")),
        },
    }
}

/// Whether the reset must prove a terminal first. `Abort` is the forcing
/// admission (D2b): it skips ONLY the not-terminal refusal, and clears the
/// lobby through the abort evidence rule instead of the terminal one.
/// Everything else - serialization, Busy-from-Launching, Idle published
/// last - is identical.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ResetMode {
    Terminal,
    Abort,
}

/// The reset transaction. Locks are taken one at a time; the exclusive
/// `Resetting` lifecycle state is the mutual exclusion for the whole
/// sequence, and Idle is published last. Prism is never quit here: it
/// stays open after a game, as it normally does.
fn reset_session_end_inner(parts: &SessionParts, home: &Path, mode: ResetMode) -> ResetReply {
    let prefs_view = || prefs_view_or_fallback(home);
    match parts
        .coordinator
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .try_begin_reset()
    {
        lifecycle::ResetBegin::AlreadyIdle => {
            return ResetReply::AlreadyReset {
                preferences: prefs_view(),
            };
        }
        lifecycle::ResetBegin::Busy => return ResetReply::Busy,
        lifecycle::ResetBegin::Begun => {}
    }
    let ended = {
        let mut lobby = parts.lobby.lock().unwrap_or_else(|e| e.into_inner());
        if mode == ResetMode::Terminal && lobby.terminal_reason().is_none() {
            drop(lobby);
            parts
                .coordinator
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .abort_reset();
            return ResetReply::NotTerminal;
        }
        let ended = mode == ResetMode::Terminal && lobby.terminal_reason() == Some("game_session_ended");
        match mode {
            ResetMode::Terminal => lobby.clear_for_reset(),
            ResetMode::Abort => lobby.clear_for_abort(),
        }
        ended
    };
    let crashed = {
        let mut progress = parts.progress.lock().unwrap_or_else(|e| e.into_inner());
        // Only a game proven gone can have crashed.
        let crashed = ended
            && progress.baseline.zip(ornithe::saved_game_dir(home)).is_some_and(|(since, dir)| report::crashed(&dir, since));
        if let Some((_, how)) = progress.last.as_mut().filter(|_| crashed) {
            *how = CRASHED;
        }
        progress.baseline = None;
        progress.last_mtime = None;
        progress.steady_polls = 0;
        progress.watch = launch_watch::Watch::default();
        crashed
    };
    parts
        .coordinator
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .finish_reset();
    ResetReply::Ok {
        preferences: prefs_view(),
        crashed,
    }
}

/// Overlay-off exit. The game and Prism are separate processes and survive.
#[tauri::command]
async fn quit_app(app_handle: tauri::AppHandle) {
    app_handle.exit(0);
}

async fn run_reset(session: &tauri::State<'_, SessionParts>, mode: ResetMode) -> Result<ResetReply, String> {
    let home = home()?;
    let parts = SessionParts {
        coordinator: Arc::clone(&session.coordinator),
        lobby: Arc::clone(&session.lobby),
        progress: Arc::clone(&session.progress),
    };
    tauri::async_runtime::spawn_blocking(move || {
        reset_session_end_inner(&parts, &home, mode)
    })
    .await
    .map_err(|e| e.to_string())
}

#[tauri::command]
async fn reset_session_end(session: tauri::State<'_, SessionParts>) -> Result<ResetReply, String> {
    run_reset(&session, ResetMode::Terminal).await
}

/// The forcing abort (D2b): the user cancelling a launch that never proved a
/// terminal. Same wire shape as `reset_session_end`; `not_terminal` is
/// simply never returned here.
#[tauri::command]
async fn abort_launch_session(
    session: tauri::State<'_, SessionParts>,
) -> Result<ResetReply, String> {
    run_reset(&session, ResetMode::Abort).await
}

/// Guard pruning as a pure function over identity checks: only
/// `DefinitelyGone` prunes; `AliveSameIdentity` AND `Indeterminate` (a
/// query the OS refused) conservatively keep blocking.
fn prune_guards(
    guards: Vec<lobby::WriterProof>,
    mut check: impl FnMut(&lobby::WriterProof) -> process_liveness::IdentityCheck,
) -> (Vec<lobby::WriterProof>, bool) {
    let mut remaining = Vec::new();
    for guard in guards {
        match check(&guard) {
            process_liveness::IdentityCheck::DefinitelyGone => {}
            _ => remaining.push(guard),
        }
    }
    let blocked = !remaining.is_empty();
    (remaining, blocked)
}

/// A game log touched at or after the aborted launch's baseline and this
/// recently means a game from that launch is actively booting.
const LOADER_LOG_ACTIVE_WINDOW: std::time::Duration = std::time::Duration::from_secs(15);

/// Post-abort admission decision, pure over one probe result so the whole
/// matrix is testable. There is deliberately NO time-based cooldown layer:
/// the user overturned it (2026-08-21, recorded in TASK.md) - only
/// evidence may refuse a click, never a blind timer. The residual double-
/// launch risk of an unobservable pending launch is accepted.
#[derive(Debug, Clone, PartialEq)]
enum AbortAdmission {
    /// Fail-closed: the route probe could not prove safety.
    Unproven,
    /// Admitted - and the record is deliberately KEPT (see CB-2).
    Admit,
}

fn abort_admission(probe: lobby::AdmissionProbe) -> AbortAdmission {
    match probe {
        lobby::AdmissionProbe::Indeterminate => AbortAdmission::Unproven,
        lobby::AdmissionProbe::Clean => AbortAdmission::Admit,
    }
}

/// Activity probe: MTIME ONLY, no contents are read. A game log touched at
/// or after the aborted launch's baseline and still recent means that
/// launch's game is booting right now.
fn loader_log_active(
    mtime: Option<SystemTime>,
    baseline: SystemTime,
    now: SystemTime,
) -> bool {
    let Some(mtime) = mtime else {
        return false;
    };
    if mtime < baseline {
        return false;
    }
    match now.duration_since(mtime) {
        Ok(age) => age < LOADER_LOG_ACTIVE_WINDOW,
        // A log stamped in the future is fresher than now, not stale.
        Err(_) => true,
    }
}

fn loader_log_mtime(home: &Path) -> Option<SystemTime> {
    let path = ornithe::saved_game_dir(home)?.join("logs/latest.log");
    std::fs::metadata(path).and_then(|m| m.modified()).ok()
}

/// Applies the layered admission for a recorded unproven abort. Returns the
/// rejection message when the launch must be refused; `None` admits.
///
/// A clean probe ADMITS but never clears the record: a point-in-time probe
/// is not proof that the aborted launch produced nothing, so every later
/// preflight repeats the check (binding review condition; the residual
/// itself is contract boundary CB-2).
fn apply_abort_admission(
    parts: &SessionParts,
    probe: impl FnOnce(&lobby::UnprovenAbort) -> lobby::AdmissionProbe,
) -> Option<String> {
    let record = {
        let lobby = parts.lobby.lock().unwrap_or_else(|e| e.into_inner());
        lobby.unproven_abort()?
    };
    match abort_admission(probe(&record)) {
        AbortAdmission::Unproven => Some(
            "Cobblify cannot confirm the cancelled launch has finished - try again in a moment."
                .to_string(),
        ),
        AbortAdmission::Admit => None,
    }
}

/// Production route probe for a recorded abort: the game log's activity (mtime only).
fn route_probe(home: &Path, record: &lobby::UnprovenAbort) -> lobby::AdmissionProbe {
    if loader_log_active(loader_log_mtime(home), record.baseline, SystemTime::now()) {
        lobby::AdmissionProbe::Indeterminate
    } else {
        lobby::AdmissionProbe::Clean
    }
}

/// File-independent guard against relaunching over a writer a session reset
/// released while it was (or might still be) alive.
fn session_guards_block_launch(lobby: &Mutex<LobbySession>) -> bool {
    let guards = lobby.lock().unwrap_or_else(|e| e.into_inner()).session_guards();
    if guards.is_empty() {
        return false;
    }
    let (remaining, blocked) = prune_guards(guards, |g| {
        process_liveness::check_identity(g.pid, g.os_birth_ns)
    });
    lobby
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .set_session_guards(remaining);
    blocked
}

async fn launch_target(
    kind: LaunchKind,
    expected_use_external_overlay: bool,
    expected_account: Option<String>,
    session: tauri::State<'_, SessionParts>,
) -> Result<LaunchReply, String> {
    let home = home()?;
    let coordinator = Arc::clone(&session.coordinator);
    let generation = match coordinator
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .try_launch()
    {
        Ok(g) => g,
        Err(e) => return Ok(lifecycle_to_launch(e)),
    };

    // D2b: while an unproven abort is on record EVERY preflight re-probes
    // the aborted launch's route.
    {
        let parts = SessionParts {
            coordinator: Arc::clone(&session.coordinator),
            lobby: Arc::clone(&session.lobby),
            progress: Arc::clone(&session.progress),
        };
        let probe_home = home.clone();
        if let Some(message) =
            apply_abort_admission(&parts, |record| route_probe(&probe_home, record))
        {
            coordinator
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .release();
            return Ok(launch_rejection_msg("launch_cooldown", message));
        }
    }

    if session_guards_block_launch(&session.lobby) {
        coordinator
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .release();
        let guard_home = home.clone();
        let prefs = tauri::async_runtime::spawn_blocking(move || {
            preferences::launch_preferences(&guard_home)
        })
        .await;
        return match prefs {
            Ok(Ok(view)) => Ok(LaunchReply::PreexistingGame { preferences: view }),
            Ok(Err(e)) => Ok(launch_rejection_msg("preference_error", format!("{e:?}"))),
            Err(e) => Ok(launch_rejection_msg("preference_error", e.to_string())),
        };
    }

    let watch_home = home.clone();
    let attempt = match tauri::async_runtime::spawn_blocking(move || {
        launch::launch_with_preflight(&home, kind, expected_use_external_overlay, expected_account.as_deref(), generation)
    })
    .await
    {
        Ok(a) => a,
        Err(_) => {
            coordinator
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .release();
            return Ok(launch_rejection("native_launch_error"));
        }
    };

    match &attempt.reply {
        LaunchReply::Launched { .. } => {
            if let Some(started) = attempt.started {
                let baseline = started.baseline;
                let mut progress = session.progress.lock().unwrap_or_else(|e| e.into_inner());
                progress.baseline = Some(baseline);
                progress.last = Some((started, NOT_LOADED));
                progress.last_mtime = None;
                progress.steady_polls = 0;
                progress.watch = launch_watch::Watch::prism(&watch_home);
                session
                    .lobby
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .reset_for_launch(generation, baseline);
            }
            coordinator
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .launch_active();
        }
        LaunchReply::PreexistingGame { .. } => {
            coordinator
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .release();
        }
        LaunchReply::Rejected { .. } => {
            coordinator
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .release();
            session
                .lobby
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .clear_baseline();
            session.progress.lock().unwrap_or_else(|e| e.into_inner()).baseline = None;
        }
    }
    Ok(attempt.reply)
}

#[tauri::command(rename_all = "camelCase")]
async fn launch_prism(
    expected_use_external_overlay: bool,
    expected_account: Option<String>,
    session: tauri::State<'_, SessionParts>,
    updater_service: tauri::State<'_, updater::UpdaterService>,
) -> Result<LaunchReply, String> {
    if updater_service.blocks_launch() {
        return Ok(launch_rejection_msg(
            "critical_update_required",
            "Install the required Cobblify update before starting another game.".into(),
        ));
    }
    launch_target(LaunchKind::Prism, expected_use_external_overlay, expected_account, session).await
}

/// Stepped progress for the launch key, and the launch's outcome. Stats the game's log (Fabric's
/// `logs/latest.log` in the Ornithe instance), ignores it unless its mtime is at or after this
/// session's baseline (defeating the stale hard-linked latest.log), reads it, and maps the
/// highest milestone line to a bar stage. Any missing/unreadable log or unset baseline reports
/// the `prism_fired` baseline - never an error. Only milestone and verdict substrings are inspected;
/// full log contents are never returned or logged.
///
/// The outcome (`not_loaded` / `not_started`, see `progress::LoadWatch`) and `loaded` (a fresh
/// lobby.json from this launch's game JVM) ride on the same reply. The stages are the bar
/// only: `settled` is a quiet log, not proof, and the overlay-off quit waits for `loaded`.
fn compute_launch_progress(progress: &mut ProgressState) -> progress::Progress {
    let Ok(home) = home() else {
        return fired_progress(false);
    };
    compute_launch_progress_in(progress, &home, &mut launch_watch::SystemEnv)
}

fn fired_progress(downloading: bool) -> progress::Progress {
    if downloading {
        progress::progress_prism_downloading()
    } else {
        progress::progress_for_prism(progress::Milestone::Fired, false)
    }
}

fn compute_launch_progress_in(
    progress: &mut ProgressState,
    home: &Path,
    env: &mut dyn launch_watch::Env,
) -> progress::Progress {
    let Some(baseline) = progress.baseline else {
        return fired_progress(false);
    };
    let now = env.now();
    // The game JVM first, then the log: lines the game wrote before an exit are on disk
    // when they are read below.
    let crashed = || ornithe::saved_game_dir(home).is_some_and(|dir| report::crashed(&dir, baseline));
    let jvm = progress.watch.observe_game(env, baseline, now, &crashed);
    // The Ornithe instance's game folder, where Fabric writes `logs/latest.log`.
    let path = ornithe::saved_game_dir(home).map(|game_dir| game_dir.join("logs/latest.log"));
    // Re-stat by path every poll: recreation/truncation mid-session is fine.
    let mtime = path
        .as_ref()
        .and_then(|p| std::fs::metadata(p).and_then(|m| m.modified()).ok());
    let fresh_mtime = mtime.filter(|m| *m >= baseline);
    let log = match (&path, fresh_mtime) {
        (Some(p), Some(_)) => Some(std::fs::read_to_string(p).unwrap_or_default()),
        _ => None,
    };
    let loaded = progress.watch.loaded(env, home, baseline, now);
    // Prism before any game: wait while it runs; it closing first ends the launch.
    let client = progress.watch.observe_client(env, log.is_some(), baseline, now);
    let crashed = jvm == progress::GameJvm::Exited && crashed();
    let outcome = progress.watch.verdict(
        log.as_deref()
            .zip(fresh_mtime)
            .map(|(text, modified)| progress::LoaderLog { text, modified }),
        jvm,
        crashed,
        loaded,
        now,
    );
    if let Some((_, how)) = progress.last.as_mut().filter(|_| outcome == Some(progress::Outcome::Crashed)) {
        *how = CRASHED;
    }
    // The made instance's game has started loading: its first launch is under way, and
    // "Downloading Minecraft" is over for good.
    if log.is_some() && progress.watch.first_launch_pending {
        progress.watch.first_launch_pending = false;
        let _ = ornithe::clear_first_launch_pending(home);
    }
    let mut bar = match log {
        None => {
            progress.last_mtime = None;
            progress.steady_polls = 0;
            fired_progress(progress.watch.first_launch_pending)
        }
        Some(log) => {
            let milestone = progress::milestone_from_fabric_log(&log);
            // "Settled" = Cobblify's ready line AND the log mtime held steady two polls
            // running, i.e. the log went quiet. Honest, not a timer.
            let steady = match (progress.last_mtime, mtime) {
                (Some(prev), Some(now)) if prev == now => progress.steady_polls + 1,
                _ => 0,
            };
            progress.steady_polls = steady;
            progress.last_mtime = mtime;
            let settled = milestone == progress::Milestone::Mixing && steady >= 2;
            progress::progress_for_prism(milestone, settled)
        }
    };
    bar.outcome = match outcome {
        None if client.gone && !loaded => progress.watch.end_not_started(),
        other => other,
    };
    bar.waiting = client.waiting && bar.outcome.is_none();
    bar.loaded = progress.watch.is_loaded();
    bar
}

#[tauri::command]
async fn launch_progress(
    session: tauri::State<'_, SessionParts>,
) -> Result<progress::Progress, String> {
    let progress = Arc::clone(&session.progress);
    match tauri::async_runtime::spawn_blocking(move || {
        let mut st = progress.lock().unwrap_or_else(|e| e.into_inner());
        compute_launch_progress(&mut st)
    })
    .await
    {
        Ok(progress) => Ok(progress),
        Err(_) => Ok(fired_progress(false)),
    }
}

/// "Copy report": the last launch's report, on the clipboard (`report.rs`, privacy). Refused
/// with "nothing_to_report" before any launch, and with "player_unknown" when a name could be
/// left in it.
#[tauri::command]
async fn copy_report(app: tauri::AppHandle, session: tauri::State<'_, SessionParts>) -> Result<(), String> {
    let home = home()?;
    let last = session.progress.lock().unwrap_or_else(|e| e.into_inner()).last.clone();
    let version = app.package_info().version.to_string();
    tauri::async_runtime::spawn_blocking(move || {
        let ((started, outcome), game_dir) = last.zip(ornithe::saved_game_dir(&home)).ok_or("nothing_to_report")?;
        let head = report::Head {
            version,
            system: proc::system_name(),
            memory_gb: game_settings_now(&home)?.memory.gb,
            outcome,
            now: SystemTime::now(),
        };
        let now = accounts::own_words(&accounts::read(&launch_data(&home)));
        report::copy(&report::build(&head, &game_dir, started.baseline, started.own, now).ok_or("player_unknown")?)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tree(home: &Path) -> Vec<(String, Vec<u8>)> {
        fn walk(dir: &Path, root: &Path, out: &mut Vec<(String, Vec<u8>)>) {
            let Ok(rd) = std::fs::read_dir(dir) else { return };
            for e in rd {
                let p = e.unwrap().path();
                if p.is_dir() {
                    walk(&p, root, out);
                } else {
                    let rel = p.strip_prefix(root).unwrap().display().to_string();
                    out.push((rel, std::fs::read(&p).unwrap()));
                }
            }
        }
        let mut out = Vec::new();
        walk(home, home, &mut out);
        out.sort();
        out
    }

    /// Review code-1 I2: with two Prisms, the window lists, picks and measures from the one a
    /// launch starts, not from the one discovery finds first. Only Windows can have two.
    #[cfg(windows)]
    #[test]
    fn the_window_shows_the_prism_that_holds_cobblify() {
        let home = tempfile::tempdir().unwrap();
        let portable = home.path().join("Games/Prism");
        std::fs::create_dir_all(portable.join("instances")).unwrap();
        std::fs::write(portable.join("prismlauncher.exe"), b"").unwrap();
        std::fs::write(portable.join("portable.txt"), b"").unwrap();
        std::fs::write(portable.join("prismlauncher.cfg"), "[General]\nMaxMemAlloc=7168\n").unwrap();
        let id = "0123456789abcdef0123456789abcdef";
        let account = format!(r#"{{"type":"MSA","active":true,"profile":{{"id":"{id}","name":"OnlyInPortable"}},"entitlement":{{"ownsMinecraft":true}}}}"#);
        std::fs::write(portable.join("accounts.json"), format!(r#"{{"formatVersion":3,"accounts":[{account}]}}"#)).unwrap();
        let root = ornithe::make_instance(&portable.join("instances")).unwrap();
        let target = ornithe::Target { instance: root.display().to_string(), pins: "p".into(), first_launch_pending: false };
        ornithe::save_target(home.path(), &target).unwrap();

        assert_eq!(prism::prism_exe_for(Some(&root)), portable.join("prismlauncher.exe"));
        let view = accounts_now(home.path()).unwrap();
        assert_eq!(view.accounts.iter().map(|a| a.name.as_str()).collect::<Vec<_>>(), ["OnlyInPortable"]);
        assert_eq!(view.me.as_deref(), Some(id));
        assert_eq!(pick_now(home.path(), id).unwrap().me.as_deref(), Some(id));
        assert_eq!(game_settings_now(home.path()).unwrap().memory.gb, 7);
    }

    fn clear() -> setup::GameScan {
        setup::GameScan { running: false, complete: true }
    }

    /// Round 1 I1: a refresh while a setup run is STOPPED is admitted read-only and
    /// writes nothing - even into a set-up Prism instance whose Cobblify jar is stale (a
    /// writing refresh would replace it).
    #[test]
    fn a_refresh_during_a_prism_setup_stop_writes_nothing() {
        let rig = setup::tests::rig();
        // Prism set up by an older Cobblify (its jar placed and recorded), not signed in.
        let root = ornithe::make_instance(&rig.prism().join("instances")).unwrap();
        let java = rig.prism().join("java/java-runtime-epsilon").join(prism_java::JAVA_BIN);
        std::fs::create_dir_all(java.parent().unwrap()).unwrap();
        std::fs::write(&java, b"").unwrap();
        // its own folder: the shared temp folder is every parallel test's, and two wrote this same name there
        let old_dir = tempfile::tempdir().unwrap();
        let old = ornithe::tests::fake_jar(old_dir.path(), "Cobblify-1.8.9-ornithe-0.8.0.jar", b"old");
        ornithe::place(&root, &ornithe::game_dir(&root), &[], &old).unwrap();
        let target = ornithe::Target {
            instance: root.display().to_string(),
            pins: ornithe::pins_id(&[], ornithe::Os::Mac),
            first_launch_pending: false,
        };
        ornithe::save_target(rig.home.path(), &target).unwrap();

        let coordinator = Arc::clone(&rig.coordinator);
        let home = rig.home.path().to_path_buf();
        let bundle = rig.bundle.path().to_path_buf();
        let data = rig.prism();
        let seen = Arc::new(Mutex::new(None));
        let log = Arc::clone(&seen);
        let world = setup::tests::Fake::new().on_sleep(move |st| {
            if st.sleeps == 1 {
                let before = tree(&home);
                let mode = refresh_admission(&coordinator);
                let res = resources::verify(&bundle).unwrap();
                let game = |_: &Path| clear();
                let probe = PrismProbe { installed: true, os: ornithe::Os::Mac, pins: &[], game: &game };
                let t = prism_status(&res.ornithe, &home, Refresh::ReadOnly, &probe);
                *log.lock().unwrap() = Some((mode, t.state, t.issue, before == tree(&home)));
                prism::tests::write_accounts(&data, prism::tests::SIGNED_IN);
            }
        });
        assert_eq!(rig.run(&world, setup::Kind::Prism), setup::Outcome::Done);
        assert_eq!(
            seen.lock().unwrap().clone(),
            Some((Ok(Refresh::ReadOnly), "ready", None, true)),
            "admitted read-only, reported, nothing written"
        );
        // Outside a setup, the refresh claims (and may write) as before.
        assert_eq!(refresh_admission(&rig.coordinator), Ok(Refresh::Write));
        assert_eq!(
            rig.coordinator.lock().unwrap().try_launch(),
            Err(LifecycleError::Busy),
            "the write refresh holds its claim"
        );
    }

    /// A launch is refused while a setup run is stopped (the launch command's admission).
    #[test]
    fn a_launch_is_refused_while_a_setup_is_stopped() {
        let parts = SessionParts::new();
        let gen = parts
            .coordinator
            .lock()
            .unwrap()
            .try_begin_setup(setup::Kind::Prism)
            .unwrap();
        let refused = parts.coordinator.lock().unwrap().try_launch().unwrap_err();
        assert!(matches!(
            lifecycle_to_launch(refused),
            LaunchReply::Rejected { code: "busy", .. }
        ));
        assert!(parts.coordinator.lock().unwrap().holds_setup(gen), "the setup keeps it");
    }

    fn t(state: &'static str) -> TargetStatus {
        TargetStatus::new("prism", state, format!("prism-{state}"))
    }

    fn agg(target: TargetStatus) -> Status {
        aggregate(Some("0.9.0".into()), target)
    }

    fn prism_view(set_up: bool) -> TargetStatus {
        let mut t = TargetStatus::new(
            "prism",
            if set_up { "ready" } else { "absent" },
            "Prism 1.8.9",
        );
        t.installed = true;
        t.set_up = set_up;
        t
    }

    /// Code review round 1, I2. A refresh admitted (read-only) while a first setup is running
    /// reads Prism before check 6 saves the target; the setup then finishes and publishes its
    /// ready rebuild; the refresh commits last. The cache must keep the setup's status, and
    /// the refresh must answer with that newer status.
    #[test]
    fn a_refresh_that_started_before_setup_finished_cannot_overwrite_it() {
        let status = Mutex::new(Status::error("loading".into()));

        // (1) refresh R starts and records the revision, then reads Prism: not set up yet.
        let since = status_rev(&status);
        let stale = agg(prism_view(false));

        // (3) setup finishes and publishes its rebuild.
        let done = agg(prism_view(true));
        let published = commit_status(&status, done, None);
        assert!(published.rev > since);

        // (4) R resumes and commits its older read.
        let reply = commit_status(&status, stale, Some(since));

        let cached = status.lock().unwrap().clone();
        assert_eq!(cached.state, "ready", "the cache keeps the completed setup");
        assert!(cached.targets.iter().any(|t| t.kind == "prism" && t.set_up));
        assert_eq!(cached.rev, published.rev, "the stale refresh wrote nothing");
        assert_eq!(reply.state, "ready", "the refresh answers with the current status");
        assert!(reply.targets.iter().any(|t| t.kind == "prism" && t.set_up));
        assert_eq!(reply.rev, published.rev);
    }

    /// A refresh with nothing published meanwhile commits as before, and every publish bumps
    /// the revision the frontend orders replies by.
    #[test]
    fn an_uncontested_refresh_commits_and_bumps_the_revision() {
        let status = Mutex::new(Status::error("loading".into()));
        let since = status_rev(&status);
        let next = agg(prism_view(true));
        let reply = commit_status(&status, next, Some(since));
        assert_eq!(reply.rev, since + 1);
        assert_eq!(status.lock().unwrap().rev, since + 1);
        assert_eq!(status.lock().unwrap().state, "ready");
        let json = serde_json::to_value(&reply).unwrap();
        assert_eq!(json["rev"], serde_json::json!(since + 1), "the reply carries rev");
    }

    /// PLAN 2.7, for the one target: a ready target makes the app ready, with its name in
    /// the message.
    #[test]
    fn a_ready_target_makes_the_app_ready() {
        let s = agg(t("ready"));
        assert_eq!(s.state, "ready");
        assert!(s.message.contains("prism-ready"), "{}", s.message);
        assert_eq!(s.targets.len(), 1);
    }

    #[test]
    fn a_blocked_target_is_the_apps_state_and_message() {
        let s = agg(t("blocked"));
        assert_eq!((s.state, s.message.as_str()), ("blocked", "prism-blocked"));
    }

    #[test]
    fn an_error_target_is_the_apps_state_and_message() {
        let s = agg(t("error"));
        assert_eq!((s.state, s.message.as_str()), ("error", "prism-error"));
    }

    /// A Prism user after the update: the app says Prism needs a new setup; without Prism,
    /// to install it; otherwise that setup is needed.
    #[test]
    fn an_absent_target_is_blocked_with_its_issues_message() {
        let mut prism = t("absent");
        prism.issue = Some(issue::PRISM_NEW_SETUP);
        let s = agg(prism);
        assert_eq!(s.state, "blocked");
        assert_eq!(s.message, "Prism needs a new setup.");
        let mut missing = t("absent");
        missing.issue = Some(issue::MISSING_LAUNCHER);
        assert_eq!(agg(missing).message, "Install Prism Launcher to set up Prism.");
        assert_eq!(agg(t("absent")).message, "Setup needed.");
    }

    /// `absent` is a target-level state only. The frontend coerces any unknown top-level
    /// state to `error`, so leaking it would show a spurious failure.
    #[test]
    fn absent_never_reaches_the_top_level() {
        for a in ["ready", "blocked", "absent", "error"] {
            let s = agg(t(a));
            assert!(
                matches!(s.state, "ready" | "blocked" | "error"),
                "{a} produced {}",
                s.state
            );
        }
    }

    #[test]
    fn parse_launcher_kind_rejects_unknown_values() {
        assert!(parse_launcher_kind("prism").is_ok());
        assert!(parse_launcher_kind("other").is_err());
        assert!(parse_launcher_kind("../etc").is_err());
    }

    // ── Prism's status: the Ornithe instance, the migration, the startup refresh ──

    struct PrismRig {
        home: tempfile::TempDir,
        bundle: tempfile::TempDir,
        pins: Vec<ornithe::Pin>,
    }

    impl PrismRig {
        fn new() -> Self {
            let bundle = tempfile::tempdir().unwrap();
            resources::tests::write_bundle(bundle.path(), b"ornithe");
            PrismRig {
                home: tempfile::tempdir().unwrap(),
                bundle,
                pins: vec![ornithe::tests::fake_pin("perf-1.0.jar", b"perf", ornithe::Only::All)],
            }
        }
        fn jar(&self) -> Result<OrnitheJar, String> {
            resources::verify(self.bundle.path()).unwrap().ornithe
        }
        fn status_with(&self, mode: Refresh, installed: bool, running: bool) -> TargetStatus {
            let game = move |_: &Path| setup::GameScan { running, complete: true };
            let probe = PrismProbe { installed, os: ornithe::Os::Mac, pins: &self.pins, game: &game };
            prism_status(&self.jar(), self.home.path(), mode, &probe)
        }
        fn status(&self, mode: Refresh) -> TargetStatus {
            self.status_with(mode, true, false)
        }
        /// A set-up Ornithe instance: its pin in place, an older Cobblify jar recorded.
        fn set_up(&self, pins_id: Option<String>) -> PathBuf {
            let root = ornithe::make_instance(&self.home.path().join("prism/instances")).unwrap();
            let game = ornithe::game_dir(&root);
            let log = std::sync::Mutex::new(Vec::new());
            let fetch = |url: &str| {
                log.lock().unwrap().push(url.to_string());
                Ok(b"perf".to_vec())
            };
            let pins: Vec<&ornithe::Pin> = self.pins.iter().collect();
            ornithe::download(&root, &pins, &fetch).unwrap();
            // its own folder: the shared temp folder is every parallel test's, and two wrote this same name there
            let old_dir = tempfile::tempdir().unwrap();
            let old = ornithe::tests::fake_jar(old_dir.path(), "Cobblify-1.8.9-ornithe-0.8.0.jar", b"old");
            ornithe::place(&root, &game, &pins, &old).unwrap();
            let t = ornithe::Target {
                instance: root.display().to_string(),
                pins: pins_id.unwrap_or_else(|| ornithe::pins_id(&self.pins, ornithe::Os::Mac)),
                first_launch_pending: false,
            };
            ornithe::save_target(self.home.path(), &t).unwrap();
            root
        }
    }

    fn tree_of(dir: &Path) -> Vec<(String, Vec<u8>)> {
        ornithe::tests::tree(dir)
    }

    /// Nothing set up: Prism is offered for setup as is - no pick, no "no compatible instance".
    #[test]
    fn nothing_set_up_offers_prism_without_a_pick() {
        let rig = PrismRig::new();
        let t = rig.status(Refresh::Write);
        assert_eq!(t.state, "absent");
        assert!(!t.set_up);
        assert_eq!(t.issue, None);
        let t = rig.status_with(Refresh::Write, false, false);
        assert_eq!(t.issue, Some(issue::MISSING_LAUNCHER));
    }

    /// A valid Ornithe target with its pins in place: at startup the bundled Cobblify jar
    /// replaces the old one (only Cobblify's files change); read-only, or with its game
    /// open, nothing is written and it is still ready.
    #[test]
    fn a_valid_ornithe_target_gets_the_current_jar_at_startup() {
        let rig = PrismRig::new();
        let root = rig.set_up(None);
        let mods = ornithe::game_dir(&root).join("mods");
        std::fs::write(mods.join("my-mod.jar"), b"mine").unwrap();

        let before = tree_of(&root);
        let t = rig.status(Refresh::ReadOnly);
        assert_eq!((t.state, t.message.as_str()), ("ready", "Prism 1.8.9"));
        assert!(t.set_up);
        let t = rig.status_with(Refresh::Write, true, true);
        assert_eq!(t.state, "ready", "a running game is not written to");
        assert_eq!(tree_of(&root), before);

        let t = rig.status(Refresh::Write);
        assert_eq!(t.state, "ready");
        assert_eq!(t.install_path, Some(mods.join("Cobblify-1.8.9-ornithe-0.8.1.jar")));
        assert_eq!(std::fs::read(mods.join("Cobblify-1.8.9-ornithe-0.8.1.jar")).unwrap(), b"ornithe");
        assert!(!mods.join("Cobblify-1.8.9-ornithe-0.8.0.jar").exists());
        assert_eq!(std::fs::read(mods.join("my-mod.jar")).unwrap(), b"mine");
        assert_eq!(std::fs::read(mods.join("perf-1.0.jar")).unwrap(), b"perf");
    }

    /// A pin change (a launcher with other pins) is never downloaded at startup: the visible
    /// new setup instead, nothing written. A pinned mod gone missing is the same.
    #[test]
    fn a_pin_change_or_a_missing_pin_needs_a_new_setup_and_downloads_nothing() {
        let rig = PrismRig::new();
        let root = rig.set_up(Some("other-pins".into()));
        let before = tree_of(&root);
        let t = rig.status(Refresh::Write);
        assert_eq!(t.issue, Some(issue::PRISM_NEW_SETUP));
        assert!(t.set_up);
        assert_eq!(tree_of(&root), before);

        let rig = PrismRig::new();
        let root = rig.set_up(None);
        std::fs::remove_file(ornithe::game_dir(&root).join("mods/perf-1.0.jar")).unwrap();
        let t = rig.status(Refresh::Write);
        assert_eq!(t.issue, Some(issue::PRISM_NEW_SETUP));
    }

    fn temp_home() -> PathBuf {
        tempfile::tempdir().unwrap().into_path()
    }

    // ── launch progress: the outcome, the first download, Discovered 0 ─────────

    mod progress_reply {
        use super::*;
        use crate::launch_watch::tests::{write_lobby, FakeEnv};
        use std::time::Duration;

        /// The saved Ornithe instance, its first launch pending; returns its game dir.
        fn made_prism(home: &Path) -> PathBuf {
            let inst = ornithe::make_instance(&home.join("prism/instances")).unwrap();
            let target = ornithe::Target {
                instance: inst.display().to_string(),
                pins: "p".into(),
                first_launch_pending: true,
            };
            ornithe::save_target(home, &target).unwrap();
            ornithe::game_dir(&inst)
        }

        #[test]
        fn a_made_instances_first_launch_reports_downloading_until_its_fabric_log_appears() {
            let home = tempfile::tempdir().unwrap();
            let game = made_prism(home.path());
            let baseline = SystemTime::now() - Duration::from_secs(5);
            let mut st = ProgressState {
                baseline: Some(baseline),
                watch: launch_watch::Watch::prism(home.path()),
                ..ProgressState::default()
            };
            let mut env = FakeEnv::new(SystemTime::now());
            let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            assert_eq!((p.stage, p.percent), ("prism_downloading", 22));
            assert!(p.outcome.is_none());
            env.advance(600);
            let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            assert_eq!(p.stage, "prism_downloading", "downloads take as long as they take");
            assert!(p.outcome.is_none(), "no verdict while nothing has started");
            assert!(ornithe::load_target(home.path()).unwrap().first_launch_pending);

            std::fs::create_dir_all(game.join("logs")).unwrap();
            std::fs::write(
                game.join("logs/latest.log"),
                "[12:00:00] [main/INFO]: Loading Minecraft 1.8.9 with Fabric Loader 0.20.1\n",
            )
            .unwrap();
            let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            assert_eq!(p.stage, "prism_attached");
            assert!(
                !ornithe::load_target(home.path()).unwrap().first_launch_pending,
                "cleared once the game started loading"
            );
            // A later launch of the same instance is an ordinary one.
            let mut next = ProgressState {
                baseline: Some(SystemTime::now() + Duration::from_secs(3600)),
                watch: launch_watch::Watch::prism(home.path()),
                ..ProgressState::default()
            };
            let p = compute_launch_progress_in(&mut next, home.path(), &mut env);
            assert_eq!(p.stage, "prism_fired");
        }

        /// A saved Ornithe instance (its first launch done) watched from `baseline`; returns
        /// the state and the instance's game folder.
        fn prism_state(home: &Path, baseline: SystemTime) -> (ProgressState, PathBuf) {
            let inst = ornithe::make_instance(&home.join("prism/instances")).unwrap();
            let target = ornithe::Target {
                instance: inst.display().to_string(),
                pins: "p".into(),
                first_launch_pending: false,
            };
            ornithe::save_target(home, &target).unwrap();
            let st = ProgressState {
                baseline: Some(baseline),
                watch: launch_watch::Watch::prism(home),
                ..ProgressState::default()
            };
            (st, ornithe::game_dir(&inst))
        }

        fn fabric_log(game: &Path, text: &str) {
            std::fs::create_dir_all(game.join("logs")).unwrap();
            std::fs::write(game.join("logs/latest.log"), text).unwrap();
        }

        const FABRIC_READY: &str = "\
[12:00:00] [main/INFO]: Loading Minecraft 1.8.9 with Fabric Loader 0.20.1
[12:00:20] [Render thread/INFO]: Cobblify ready (ornithe)
";

        fn started_at(baseline: SystemTime) -> launch::Started {
            launch::Started { baseline, own: None }
        }

        fn crash_file(game: &Path, at: SystemTime) {
            let dir = game.join("crash-reports");
            std::fs::create_dir_all(&dir).unwrap();
            let file = std::fs::File::create(dir.join("crash-2026-client.txt")).unwrap();
            file.set_modified(at).unwrap();
        }

        #[test]
        fn a_game_that_died_before_loading_crashed_only_with_a_file_of_this_launch() {
            for (age, says) in [(None, progress::Outcome::NotLoaded), (Some(-60), progress::Outcome::NotLoaded), (Some(1), progress::Outcome::Crashed)] {
                let home = tempfile::tempdir().unwrap();
                let baseline = SystemTime::now() - Duration::from_secs(5);
                let (mut st, game) = prism_state(home.path(), baseline);
                st.last = Some((started_at(baseline), NOT_LOADED));
                let mut env = FakeEnv::new(SystemTime::now());
                env.spawn(77, baseline + Duration::from_secs(1));
                if let Some(secs) = age {
                    crash_file(&game, if secs < 0 { baseline - Duration::from_secs(60) } else { baseline + Duration::from_secs(1) });
                }
                assert!(compute_launch_progress_in(&mut st, home.path(), &mut env).outcome.is_none(), "still running");
                env.kill(77);
                env.advance(5);
                let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
                assert_eq!(p.outcome, Some(says), "{age:?}");
                assert_eq!(st.last.as_ref().unwrap().1 == CRASHED, says == progress::Outcome::Crashed);
            }
        }

        /// Review code-2 I1: a game that lives shorter than the time between two scans.
        #[test]
        fn a_game_that_crashed_before_any_scan_saw_it_still_crashed() {
            for with_log in [false, true] {
                let home = tempfile::tempdir().unwrap();
                let baseline = SystemTime::now() - Duration::from_secs(5);
                let (mut st, game) = prism_state(home.path(), baseline);
                st.last = Some((started_at(baseline), NOT_LOADED));
                let mut env = FakeEnv::new(SystemTime::now());
                env.client = Some(true);
                assert!(compute_launch_progress_in(&mut st, home.path(), &mut env).outcome.is_none());
                if with_log {
                    fabric_log(&game, FABRIC_READY);
                }
                std::fs::create_dir_all(&game).unwrap();
                let file = std::fs::File::create(game.join("hs_err_pid123.log")).unwrap();
                file.set_modified(baseline + Duration::from_secs(1)).unwrap();
                env.advance(2);
                let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
                assert_eq!(p.outcome, Some(progress::Outcome::Crashed), "with a log: {with_log}");
                assert_eq!(st.last.unwrap().1, CRASHED);
            }
        }

        #[test]
        fn the_reset_says_when_a_loaded_game_ended_in_a_crash() {
            for (reason, file, says) in [("game_session_ended", true, true), ("game_session_ended", false, false), ("game_session_changed", true, false)] {
                let home = tempfile::tempdir().unwrap();
                let baseline = SystemTime::now() - Duration::from_secs(5);
                let (st, game) = prism_state(home.path(), baseline);
                let parts = SessionParts::new();
                active_with_latch(&parts, 1);
                parts.lobby.lock().unwrap().latch_terminal_for_test(reason);
                *parts.progress.lock().unwrap() = ProgressState { last: Some((started_at(baseline), NOT_LOADED)), ..st };
                if file {
                    crash_file(&game, baseline + Duration::from_secs(1));
                }
                let reply = reset_session_end_inner(&parts, home.path(), ResetMode::Terminal);
                assert!(matches!(reply, ResetReply::Ok { crashed, .. } if crashed == says), "{reason} {file} {reply:?}");
                assert_eq!(serde_json::to_value(&reply).unwrap()["crashed"], says);
                let (started, how) = parts.progress.lock().unwrap().last.clone().unwrap();
                assert_eq!((started.baseline, how), (baseline, if says { CRASHED } else { NOT_LOADED }), "kept for the report");
            }
        }

        #[test]
        fn a_prism_game_that_wrote_lobby_json_is_loaded_and_never_reported_otherwise() {
            let home = tempfile::tempdir().unwrap();
            let baseline = SystemTime::now() - Duration::from_secs(5);
            let (mut st, game) = prism_state(home.path(), baseline);
            let mut env = FakeEnv::new(SystemTime::now());
            let birth = baseline + Duration::from_secs(1);
            env.spawn(77, birth);
            fabric_log(&game, FABRIC_READY);
            compute_launch_progress_in(&mut st, home.path(), &mut env);
            write_lobby(home.path(), 77, birth + Duration::from_millis(400));
            let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            assert!(p.outcome.is_none());
            // The quiet log, the ceiling and even the game's exit change nothing now.
            env.advance(600);
            env.kill(77);
            let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            assert!(p.outcome.is_none());
        }

        /// Code review round 2 I1: `settled` (Cobblify's ready line, then a quiet log) is
        /// cosmetic. It is not Cobblify loading, and the reply says so: the overlay-off quit
        /// waits for `loaded`.
        #[test]
        fn a_settled_prism_bar_alone_is_not_loaded_and_the_reply_says_so() {
            let home = tempfile::tempdir().unwrap();
            let baseline = SystemTime::now() - Duration::from_secs(5);
            let (mut st, game) = prism_state(home.path(), baseline);
            let mut env = FakeEnv::new(SystemTime::now());
            env.spawn(77, baseline + Duration::from_secs(1));
            fabric_log(&game, FABRIC_READY);
            let mut p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            for _ in 0..3 {
                env.advance(1);
                p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            }
            assert_eq!(p.stage, "prism_settled", "the log went quiet after Cobblify's ready line");
            assert!(p.outcome.is_none());
            let wire = serde_json::to_value(&p).unwrap();
            assert_eq!(wire["loaded"], false, "settled alone is not loaded");
            assert_eq!(wire["stage"], "prism_settled");
            // The ceiling still runs after settled: the mod never ticked.
            env.advance(121);
            let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            assert_eq!(p.outcome, Some(progress::Outcome::NotLoaded));
            assert_eq!(serde_json::to_value(&p).unwrap()["loaded"], false);
        }

        /// The reply carries `loaded` once this launch's game wrote a fresh lobby.json, and keeps
        /// it on every later poll (it latches), whatever the stage says.
        #[test]
        fn the_prism_reply_carries_loaded_once_the_game_wrote_lobby_json() {
            let home = tempfile::tempdir().unwrap();
            let baseline = SystemTime::now() - Duration::from_secs(5);
            let (mut st, game) = prism_state(home.path(), baseline);
            let mut env = FakeEnv::new(SystemTime::now());
            let birth = baseline + Duration::from_secs(1);
            env.spawn(77, birth);
            fabric_log(&game, FABRIC_READY);
            let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            assert_eq!(serde_json::to_value(&p).unwrap()["loaded"], false);
            write_lobby(home.path(), 77, birth + Duration::from_millis(400));
            let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            let wire = serde_json::to_value(&p).unwrap();
            assert_eq!(wire["loaded"], true, "a fresh lobby.json from this game: loaded");
            assert!(wire.get("outcome").is_none());
            env.advance(600);
            env.kill(77);
            let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            assert_eq!(serde_json::to_value(&p).unwrap()["loaded"], true, "loaded latches");
        }

        /// Fabric listing zero mods is not shown as loading mods, and once the list is
        /// finished without Cobblify the launch ends as not loaded.
        #[test]
        fn a_fabric_list_of_zero_mods_is_not_shown_as_loading_mods_and_ends_as_not_loaded() {
            let home = tempfile::tempdir().unwrap();
            let baseline = SystemTime::now() - Duration::from_secs(5);
            let (mut st, game) = prism_state(home.path(), baseline);
            let mut env = FakeEnv::new(SystemTime::now());
            env.spawn(77, baseline + Duration::from_secs(1));
            let header = "\
[12:00:00] [main/INFO]: Loading Minecraft 1.8.9 with Fabric Loader 0.20.1
[12:00:01] [main/INFO]: Loading 0 mods:
";
            fabric_log(&game, header);
            let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            assert_eq!(p.stage, "prism_attached");
            assert!(p.outcome.is_none(), "a list still being written decides nothing");
            fabric_log(&game, &format!("{header}[12:00:02] [main/INFO]: next\n"));
            env.advance(1);
            let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            assert_eq!(p.stage, "prism_attached");
            assert_eq!(p.outcome, Some(progress::Outcome::NotLoaded));
            assert_eq!(serde_json::to_value(&p).unwrap()["outcome"], "not_loaded");
        }

        #[test]
        fn no_launch_reports_fired_and_no_outcome() {
            let home = tempfile::tempdir().unwrap();
            let mut st = ProgressState::default();
            let mut env = FakeEnv::new(SystemTime::now());
            let p = compute_launch_progress_in(&mut st, home.path(), &mut env);
            assert_eq!(p.stage, "prism_fired");
            assert!(p.outcome.is_none());
        }
    }

    fn active_with_latch(parts: &SessionParts, generation: u64) {
        let mut c = parts.coordinator.lock().unwrap();
        c.try_launch().unwrap();
        c.launch_active();
        drop(c);
        let mut lobby = parts.lobby.lock().unwrap();
        lobby.reset_for_launch(generation, SystemTime::now());
        lobby.latch_terminal_for_test("game_session_ended");
        drop(lobby);
        parts.progress.lock().unwrap().baseline = Some(SystemTime::now());
    }

    /// L9: `refresh_setup` and `get_launcher` claimed the coordinator and then used `?`
    /// before releasing it. One failing `home()` - or a download page that will not open -
    /// left the lifecycle stuck out of `Idle`, and every later setup, save or launch was
    /// refused as busy until the app was restarted.
    #[test]
    fn a_failing_setup_body_still_releases_the_claim() {
        let coordinator = Mutex::new(Coordinator::default());

        let failed: Result<(), String> =
            with_claim(&coordinator, Coordinator::try_setup, || Err("no home directory".to_string()));

        assert_eq!(failed, Err("no home directory".to_string()));
        assert_eq!(
            coordinator.lock().unwrap().state(),
            lifecycle::Lifecycle::Idle,
            "the claim must be released on the error path"
        );
        assert!(
            coordinator.lock().unwrap().try_setup().is_ok(),
            "the next setup must be admissible"
        );
        coordinator.lock().unwrap().release();

        // And the success path still returns its value and releases.
        assert_eq!(with_claim(&coordinator, Coordinator::try_refresh, || Ok(7)), Ok(7));
        assert_eq!(
            coordinator.lock().unwrap().state(),
            lifecycle::Lifecycle::Idle
        );
    }

    #[test]
    fn reset_when_idle_is_already_reset() {
        let parts = SessionParts::new();
        let reply = reset_session_end_inner(&parts, &temp_home(), ResetMode::Terminal);
        assert!(matches!(reply, ResetReply::AlreadyReset { .. }));
    }

    #[test]
    fn reset_clears_latch_progress_and_publishes_idle_last() {
        let parts = SessionParts::new();
        let home = temp_home();
        active_with_latch(&parts, 1);
        let reply = reset_session_end_inner(&parts, &home, ResetMode::Terminal);
        assert!(matches!(reply, ResetReply::Ok { .. }));
        assert_eq!(parts.lobby.lock().unwrap().terminal_reason(), None);
        assert!(parts.progress.lock().unwrap().baseline.is_none());
        // Fresh launch admissible with a fresh generation.
        let gen = parts.coordinator.lock().unwrap().try_launch().unwrap();
        assert!(gen >= 2);
    }

    #[test]
    fn reset_without_latch_restores_active() {
        let parts = SessionParts::new();
        let home = temp_home();
        {
            let mut c = parts.coordinator.lock().unwrap();
            c.try_launch().unwrap();
            c.launch_active();
        }
        let reply = reset_session_end_inner(&parts, &home, ResetMode::Terminal);
        assert!(matches!(reply, ResetReply::NotTerminal));
        assert_eq!(
            parts.coordinator.lock().unwrap().state(),
            lifecycle::Lifecycle::Active
        );
    }

    #[test]
    fn reset_busy_while_launching() {
        let parts = SessionParts::new();
        parts.coordinator.lock().unwrap().try_launch().unwrap();
        let reply = reset_session_end_inner(&parts, &temp_home(), ResetMode::Terminal);
        assert!(matches!(reply, ResetReply::Busy));
    }

    /// The round-2/round-4 interleaving: after one reset commits, a fresh
    /// launch's state can never be cleared or demoted by another reset.
    #[test]
    fn second_reset_never_touches_a_fresh_launch() {
        let parts = SessionParts::new();
        let home = temp_home();
        active_with_latch(&parts, 1);
        assert!(matches!(
            reset_session_end_inner(&parts, &home, ResetMode::Terminal),
            ResetReply::Ok { .. }
        ));
        // Fresh launch installs its state and is admitted mid-way.
        let gen = parts.coordinator.lock().unwrap().try_launch().unwrap();
        {
            let mut lobby = parts.lobby.lock().unwrap();
            lobby.reset_for_launch(gen, SystemTime::now());
            parts.progress.lock().unwrap().baseline = Some(SystemTime::now());
        }
        // A reset arriving while Launching is refused outright.
        assert!(matches!(
            reset_session_end_inner(&parts, &home, ResetMode::Terminal),
            ResetReply::Busy
        ));
        parts.coordinator.lock().unwrap().launch_active();
        // Active with NO latch: refused, still Active, state intact.
        assert!(matches!(
            reset_session_end_inner(&parts, &home, ResetMode::Terminal),
            ResetReply::NotTerminal
        ));
        assert_eq!(
            parts.coordinator.lock().unwrap().state(),
            lifecycle::Lifecycle::Active
        );
        assert!(parts.lobby.lock().unwrap().has_baseline());
        assert!(parts.progress.lock().unwrap().baseline.is_some());
    }

    /// TWO genuinely concurrent resets on the same SessionParts: exactly
    /// one may perform the transaction; the other must observe `busy` or
    /// `already_reset`, and the end state is a clean Idle.
    #[test]
    fn concurrent_resets_serialize_through_the_resetting_state() {
        for _ in 0..25 {
            let parts = SessionParts::new();
            let home = temp_home();
            active_with_latch(&parts, 1);
            let (a, b) = std::thread::scope(|s| {
                let pa = parts.clone();
                let ha = home.clone();
                let ta = s.spawn(move || reset_session_end_inner(&pa, &ha, ResetMode::Terminal));
                let pb = parts.clone();
                let hb = home.clone();
                let tb = s.spawn(move || reset_session_end_inner(&pb, &hb, ResetMode::Terminal));
                (ta.join().unwrap(), tb.join().unwrap())
            });
            let oks = [&a, &b]
                .iter()
                .filter(|r| matches!(r, ResetReply::Ok { .. }))
                .count();
            assert_eq!(oks, 1, "exactly one reset performs the transaction");
            assert!(
                [&a, &b].iter().all(|r| matches!(
                    r,
                    ResetReply::Ok { .. } | ResetReply::Busy | ResetReply::AlreadyReset { .. }
                )),
                "the loser is busy or already_reset, never not_terminal"
            );
            assert_eq!(
                parts.coordinator.lock().unwrap().state(),
                lifecycle::Lifecycle::Idle
            );
            assert_eq!(parts.lobby.lock().unwrap().terminal_reason(), None);
        }
    }

    /// DETERMINISTIC interleaving: the test holds the lobby lock so reset
    /// A provably sits INSIDE the transaction (state `Resetting`) when
    /// reset B arrives; B must observe `busy`. After A commits, a fresh
    /// launch is admitted with a fresh generation and a late reset can
    /// never demote or clear it - the PLAN Phase 2 sequence end to end.
    #[test]
    fn gated_reset_interleaving_and_fresh_launch_survival() {
        let parts = SessionParts::new();
        let home = temp_home();
        active_with_latch(&parts, 1);
        // Gate: hold the lobby lock; A will block at transaction step 2.
        let lobby_gate = parts.lobby.lock().unwrap();
        let pa = parts.clone();
        let ha = home.clone();
        let a = std::thread::spawn(move || reset_session_end_inner(&pa, &ha, ResetMode::Terminal));
        // Wait until A has claimed the exclusive Resetting state.
        while parts.coordinator.lock().unwrap().state() != lifecycle::Lifecycle::Resetting {
            std::thread::sleep(std::time::Duration::from_millis(2));
        }
        // B arrives while A provably holds the transaction: busy.
        assert!(matches!(
            reset_session_end_inner(&parts, &home, ResetMode::Terminal),
            ResetReply::Busy
        ));
        drop(lobby_gate);
        assert!(matches!(a.join().unwrap(), ResetReply::Ok { .. }));
        assert_eq!(
            parts.coordinator.lock().unwrap().state(),
            lifecycle::Lifecycle::Idle
        );
        // Fresh launch admitted after the commit, with a fresh generation.
        let gen = parts.coordinator.lock().unwrap().try_launch().unwrap();
        assert!(gen >= 2);
        {
            let mut lobby = parts.lobby.lock().unwrap();
            lobby.reset_for_launch(gen, SystemTime::now());
            parts.progress.lock().unwrap().baseline = Some(SystemTime::now());
        }
        // A late reset while Launching is refused and touches nothing.
        assert!(matches!(
            reset_session_end_inner(&parts, &home, ResetMode::Terminal),
            ResetReply::Busy
        ));
        parts.coordinator.lock().unwrap().launch_active();
        // Active with no latch: refused; the fresh session stays intact.
        assert!(matches!(
            reset_session_end_inner(&parts, &home, ResetMode::Terminal),
            ResetReply::NotTerminal
        ));
        assert!(parts.lobby.lock().unwrap().has_baseline());
        assert!(parts.progress.lock().unwrap().baseline.is_some());
    }

    #[test]
    fn prune_guards_retains_indeterminate_and_blocks() {
        use lobby::WriterProof;
        use process_liveness::IdentityCheck;
        let g = |pid: u32| WriterProof { pid, jvm_start_ms: 1, os_birth_ns: 1 };
        // An OS-refused query is NOT death: guard retained, launch blocked.
        let (remaining, blocked) = prune_guards(vec![g(1), g(2)], |guard| {
            if guard.pid == 1 {
                IdentityCheck::Indeterminate
            } else {
                IdentityCheck::DefinitelyGone
            }
        });
        assert!(blocked);
        assert_eq!(remaining.len(), 1);
        assert_eq!(remaining[0].pid, 1);
        let (remaining, blocked) =
            prune_guards(vec![g(3)], |_| IdentityCheck::AliveSameIdentity);
        assert!(blocked);
        assert_eq!(remaining.len(), 1);
    }

    #[test]
    fn reset_success_always_carries_a_preferences_view() {
        let parts = SessionParts::new();
        // Unreadable preference environment: a home whose .cobblify is a
        // FILE, so the locked read fails - the reply still carries a view.
        let base = tempfile::tempdir().unwrap().into_path();
        let home = base.join("home");
        std::fs::create_dir(&home).unwrap();
        std::fs::write(home.join(".cobblify"), "not a dir").unwrap();
        active_with_latch(&parts, 1);
        match reset_session_end_inner(&parts, &home, ResetMode::Terminal) {
            ResetReply::Ok { preferences, .. } => {
                assert_eq!(preferences.use_external_overlay, true);
                assert_eq!(preferences.health, preferences::PreferenceHealth::Invalid);
            }
            other => panic!("expected ok, got {other:?}"),
        }
        match reset_session_end_inner(&parts, &home, ResetMode::Terminal) {
            ResetReply::AlreadyReset { .. } => {}
            other => panic!("expected already_reset, got {other:?}"),
        }
    }

    #[test]
    fn session_guards_prune_dead_and_block_on_alive_or_indeterminate() {
        use lobby::WriterProof;
        let parts = SessionParts::new();
        let pid = std::process::id();
        let birth = process_liveness::process_birth_ns(pid).expect("self birth");
        // A-live (self) plus B-dead (self with reused-pid birth mismatch).
        parts.lobby.lock().unwrap().set_session_guards(vec![
            WriterProof { pid, jvm_start_ms: 1, os_birth_ns: birth },
            WriterProof { pid, jvm_start_ms: 1, os_birth_ns: birth - 1 },
        ]);
        assert!(session_guards_block_launch(&parts.lobby));
        let remaining = parts.lobby.lock().unwrap().session_guards();
        assert_eq!(remaining.len(), 1, "dead guard pruned, live one kept");
        assert_eq!(remaining[0].os_birth_ns, birth);
        // Both definitively gone: guard set empties and launch unblocks.
        parts.lobby.lock().unwrap().set_session_guards(vec![WriterProof {
            pid: 999_999_999,
            jvm_start_ms: 1,
            os_birth_ns: 1,
        }]);
        assert!(!session_guards_block_launch(&parts.lobby));
        assert!(parts.lobby.lock().unwrap().session_guards().is_empty());
    }

    // ── D2b: the forcing abort ──────────────────────────────────────────

    /// The abort twin of `reset_without_latch_restores_active`: the same
    /// Active-with-no-latch session that the terminal reset refuses is
    /// admitted by the abort, which then publishes Idle.
    #[test]
    fn abort_without_latch_begins_from_active_and_publishes_idle() {
        let parts = SessionParts::new();
        let home = temp_home();
        {
            let mut c = parts.coordinator.lock().unwrap();
            c.try_launch().unwrap();
            c.launch_active();
        }
        parts.progress.lock().unwrap().baseline = Some(SystemTime::now());
        let reply = reset_session_end_inner(&parts, &home, ResetMode::Abort);
        assert!(matches!(reply, ResetReply::Ok { .. }));
        assert_eq!(
            parts.coordinator.lock().unwrap().state(),
            lifecycle::Lifecycle::Idle
        );
        assert!(parts.progress.lock().unwrap().baseline.is_none());
    }

    /// Abort keeps every other admission rule: a launch still mid-flight is
    /// Busy, and an Idle app is already reset.
    #[test]
    fn abort_is_busy_from_launching_and_already_reset_from_idle() {
        let parts = SessionParts::new();
        let home = temp_home();
        parts.coordinator.lock().unwrap().try_launch().unwrap();
        assert!(matches!(
            reset_session_end_inner(&parts, &home, ResetMode::Abort),
            ResetReply::Busy
        ));
        let idle = SessionParts::new();
        assert!(matches!(
            reset_session_end_inner(&idle, &home, ResetMode::Abort),
            ResetReply::AlreadyReset { .. }
        ));
    }

    /// The abort runs through the SAME exclusive transaction: a reset that
    /// arrives while an abort provably holds it observes `busy`.
    #[test]
    fn abort_serializes_against_a_concurrent_reset() {
        let parts = SessionParts::new();
        let home = temp_home();
        active_with_latch(&parts, 1);
        let lobby_gate = parts.lobby.lock().unwrap();
        let pa = parts.clone();
        let ha = home.clone();
        let abort =
            std::thread::spawn(move || reset_session_end_inner(&pa, &ha, ResetMode::Abort));
        while parts.coordinator.lock().unwrap().state() != lifecycle::Lifecycle::Resetting {
            std::thread::sleep(std::time::Duration::from_millis(2));
        }
        assert!(matches!(
            reset_session_end_inner(&parts, &home, ResetMode::Terminal),
            ResetReply::Busy
        ));
        drop(lobby_gate);
        assert!(matches!(abort.join().unwrap(), ResetReply::Ok { .. }));
        assert_eq!(
            parts.coordinator.lock().unwrap().state(),
            lifecycle::Lifecycle::Idle
        );
    }

    // ── D2b: layered launch admission ───────────────────────────────────

    fn abort_parts(clock: &lobby::ManualClock) -> SessionParts {
        let mut lobby = LobbySession::default();
        lobby.set_clock(clock.clock());
        // No writer: the "no evidence either way" case.
        lobby.reset_for_launch(1, SystemTime::now());
        lobby.clear_for_abort();
        assert!(lobby.unproven_abort().is_some(), "record stored");
        SessionParts::with_lobby(lobby)
    }

    #[test]
    fn abort_admission_probe_outcomes_are_exact() {
        assert_eq!(
            abort_admission(lobby::AdmissionProbe::Clean),
            AbortAdmission::Admit
        );
        assert_eq!(
            abort_admission(lobby::AdmissionProbe::Indeterminate),
            AbortAdmission::Unproven,
            "uncertainty fails closed"
        );
    }

    #[test]
    fn every_preflight_probes_immediately_without_a_blind_cooldown() {
        let clock = lobby::ManualClock::new();
        let parts = abort_parts(&clock);
        let probed = std::cell::Cell::new(0u32);
        let message = apply_abort_admission(&parts, |_| {
            probed.set(probed.get() + 1);
            lobby::AdmissionProbe::Clean
        });
        assert_eq!(message, None, "clean evidence admits immediately");
        assert_eq!(probed.get(), 1, "the route is probed on the first preflight");
        assert!(parts.lobby.lock().unwrap().unproven_abort().is_some());
    }

    /// The binding review condition: a clean probe ADMITS but NEVER clears
    /// the record, so every later preflight probes again.
    #[test]
    fn a_clean_probe_admits_and_keeps_the_record() {
        let clock = lobby::ManualClock::new();
        let parts = abort_parts(&clock);
        let probed = std::cell::Cell::new(0u32);
        for _ in 0..4 {
            clock.advance(std::time::Duration::from_secs(5));
            let message = apply_abort_admission(&parts, |_| {
                probed.set(probed.get() + 1);
                lobby::AdmissionProbe::Clean
            });
            assert_eq!(message, None, "a clean probe admits");
            assert!(
                parts.lobby.lock().unwrap().unproven_abort().is_some(),
                "a clean probe is never proof: the record survives"
            );
        }
        assert_eq!(probed.get(), 4, "every preflight probes, not just the first");
    }

    #[test]
    fn an_indeterminate_probe_refuses_and_keeps_the_record() {
        let clock = lobby::ManualClock::new();
        let parts = abort_parts(&clock);
        let message = apply_abort_admission(&parts, |_| lobby::AdmissionProbe::Indeterminate);
        assert!(message.is_some(), "fail closed on uncertainty");
        assert!(parts.lobby.lock().unwrap().unproven_abort().is_some());
    }

    /// The loader log probe is mtime-only: a log touched at or after the
    /// aborted launch's baseline and still recent means a game is booting.
    #[test]
    fn the_loader_log_activity_probe_reads_only_mtimes() {
        let baseline = SystemTime::now();
        let now = baseline + std::time::Duration::from_secs(5);
        assert!(!loader_log_active(None, baseline, now), "no log: quiet");
        assert!(
            !loader_log_active(
                Some(baseline - std::time::Duration::from_secs(1)),
                baseline,
                now
            ),
            "a pre-baseline log belongs to an older launch"
        );
        assert!(
            loader_log_active(Some(baseline), baseline, now),
            "touched at the baseline, 5 s ago: actively booting"
        );
        assert!(
            !loader_log_active(
                Some(baseline),
                baseline,
                baseline + LOADER_LOG_ACTIVE_WINDOW
            ),
            "15 s of silence is quiet"
        );
    }

    #[test]
    fn the_prism_route_refuses_while_its_log_is_active_and_admits_when_quiet() {
        let clock = lobby::ManualClock::new();
        let parts = abort_parts(&clock);
        assert!(
            apply_abort_admission(&parts, |_| lobby::AdmissionProbe::Indeterminate).is_some(),
            "an active loader log refuses"
        );
        assert_eq!(
            apply_abort_admission(&parts, |_| lobby::AdmissionProbe::Clean),
            None,
            "a quiet loader log admits"
        );
        assert!(
            parts.lobby.lock().unwrap().unproven_abort().is_some(),
            "the record survives a quiet log too"
        );
    }

}

/// The main window is created hidden (`visible: false`) and the frontend shows it once the
/// island's first frame is drawn, 1.5 s after boot at the latest. If the page never gets that
/// far (a script failure), this shows it anyway, so the app can never run with no window.
const SHOW_WINDOW_SAFETY_NET: std::time::Duration = std::time::Duration::from_secs(3);

fn show_window_safety_net(app: tauri::AppHandle) {
    std::thread::spawn(move || {
        std::thread::sleep(SHOW_WINDOW_SAFETY_NET);
        if let Some(window) = app.get_webview_window("main") {
            if !window.is_visible().unwrap_or(false) {
                let _ = window.show();
            }
        }
    });
}

fn main() {
    tauri::Builder::default()
        .plugin(updater::plugin())
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            if let Some(window) = app.get_webview_window("main") {
                let _ = window.show();
                let _ = window.unminimize();
                let _ = window.set_focus();
            }
        }))
        .setup(|app| {
            let top_inset = 0.0;
            #[cfg(target_os = "macos")]
            let top_inset = {
                let window = app.get_webview_window("main").ok_or("missing main window")?;
                // Measure before changing the style: WKWebView resizes on a later layout pass.
                let content = window.inner_size()?;
                let frame = window.outer_size()?;
                let inset = frame.height.saturating_sub(content.height) as f64 / window.scale_factor()?;
                window.set_title_bar_style(tauri::TitleBarStyle::Overlay)?;
                // From here the page fills the whole frame, title bar included, so the configured
                // sizes are the window's own: 846 x 491, never under 512 x 480.
                window.set_size(content)?;
                let least = app.config().app.windows.first().and_then(|w| w.min_width.zip(w.min_height));
                window.set_min_size(least.map(|(w, h)| tauri::LogicalSize::new(w, h)))?;
                inset
            };
            app.manage(window_chrome::install(&app.get_webview_window("main").ok_or("missing main window")?, top_inset)?);
            let (status, ctx) = start_up(app.handle());
            app.manage(Mutex::new(status));
            app.manage(ctx);
            let parts = SessionParts::new();
            let emitter = app.handle().clone();
            let setup_service = Arc::new(setup::Service::new(
                Arc::clone(&parts.coordinator),
                Box::new(move |snapshot: &setup::Snapshot| {
                    let _ = emitter.emit(setup::EVENT_NAME, snapshot);
                }),
            ));
            app.manage(parts);
            app.manage(setup_service);
            let updater_home = home().map_err(std::io::Error::other)?;
            // Before report_completed_install: it deletes the pending-version marker that
            // tells a 0.17 -> 0.18 update from a fresh install.
            let running = app.package_info().version.to_string();
            let pending = open_info::pending_version(&updater_home);
            app.manage(open_info::capture(&updater_home, &running, pending.as_deref()));
            let updater_service = updater::UpdaterService::new(updater_home, running);
            updater_service.report_completed_install();
            app.manage(updater_service);
            show_window_safety_net(app.handle().clone());
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            window_top_inset,
            status,
            refresh_setup,
            get_launcher,
            open_launcher,
            launch_preferences,
            update_preferences,
            set_use_external_overlay,
            accounts,
            pick_account,
            game_settings,
            set_memory,
            set_full_screen,
            set_auto_update,
            set_update_channel,
            updater::update_status,
            updater::check_for_update,
            updater::start_update,
            updater::pause_update,
            updater::resume_update,
            updater::install_update,
            updater::defer_update,
            lobby_state,
            acknowledge_lobby_snapshot,
            reset_session_end,
            abort_launch_session,
            quit_app,
            launch_prism,
            launch_progress,
            copy_report,
            open_info,
            game_theme,
            begin_setup,
            resume_setup,
            setup_state
        ])
        .run(tauri::generate_context!())
        .expect("failed to start the Cobblify launcher");
}

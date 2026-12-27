//! The setup engine: Prism's setup, started by the player, reported as six checks.
//!
//! `begin_setup` / `resume_setup` claim the lifecycle coordinator (`Lifecycle::Setup`) and
//! run [`run`] on a blocking thread. Every change of state is a [`Snapshot`], stored for
//! `setup_state` and emitted as `setup://progress` (the `updater.rs` pattern).
//!
//! Rules that hold everywhere below:
//!   * A FRESH game scan runs immediately before every write, on a first run and on a resume
//!     alike. A running game is the `game_open` stop; an incomplete scan waits and rescans -
//!     it never proceeds.
//!   * The run owns the coordinator from begin to done/failed, stops included, and every
//!     wake-up re-checks that it still does (`holds_setup(gen)`). A run that lost it - a
//!     stale generation - stops at once and writes nothing more.
//!   * Each check is held to `CHECK_MS` from its start (the prototype's pacing). Stops take
//!     their real time.
//!   * Any error fails the run AT that check; `resume_setup` restarts there. Earlier checks
//!     are not re-run, but the game gate still runs before every write.
//!   * Nothing here reads a process command line or keeps an account value.
//!
//! Prism's six checks (`kind: "prism"`): Cobblify always uses its own
//! Ornithe instance (`ornithe.rs`). Which one is decided when the run begins
//! ([`choose_instance`]): the saved Ornithe target, else the instance Cobblify made (found by
//! its marker), else none -> make one. No other instance is ever written.
//!   1. Cobblify's own files - the bundled Ornithe jar.
//!   2. Find Prism - the app; the chosen instance is re-validated.
//!   3. Signed in - Prism's `accounts.json` (an owning, non-Offline account).
//!      Otherwise STOP `signin` until one is seen (polled every second); then bring the
//!      Cobblify window forward and wait a half-second beat (default 23).
//!   4. The instance is closed - a Java process working inside the instance is STOP
//!      `game_open`. With none yet: label `making_instance`, write "Cobblify 1.8.9 Ornithe"
//!      with Prism's defaults.
//!   5. Java 25 and the mods - Java 25 is always pinned (`prism_java::plan_pinned`, label
//!      `java` only when it downloads); the mods folder is checked for files Cobblify may not
//!      replace (`ornithe::check_mods`); the pinned mods not yet there are downloaded and
//!      verified (label `mods`).
//!   6. Add Cobblify - `ornithe::place` the mods and the Cobblify jar, then save the
//!      Ornithe target (`first_launch_pending` for a new one).

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use serde::Serialize;

use crate::lifecycle::{Coordinator, LifecycleError};
use crate::ornithe::{self, OrnitheJar};
use crate::prism;
use crate::prism_java::{self, JavaEnv};
use crate::resources;

pub use crate::lifecycle::SetupKind as Kind;

pub const EVENT_NAME: &str = "setup://progress";
/// The prototype's per-check minimum (`CHECK_MS`, spec 1.4), so the island visibly builds.
pub const CHECK_MS: Duration = Duration::from_millis(900);
/// Polling for the stops: sign-in, game open.
pub const STOP_POLL: Duration = Duration::from_secs(1);
/// Consecutive inconclusive game scans (one per STOP_POLL) before the check fails with Try again instead of
/// waiting forever: an unreadable process that never goes away must not hang setup. Nothing is written.
pub const UNCERTAIN_SCANS: u32 = 30;
/// The beat after Cobblify comes forward at sign-in, before the next check.
pub const HANDOFF_BEAT: Duration = Duration::from_millis(500);
/// Sign-in must be seen on this many consecutive polls (a half-written file reads as
/// malformed, but a file the client rewrites in two steps should not end the stop early).
const SIGNIN_CONFIRM_POLLS: u32 = 2;
pub const CHECKS: u8 = 6;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Phase {
    Running,
    Stop,
    Failed,
    Done,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Stop {
    Signin,
    GameOpen,
}

/// The long-check labels.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Label {
    MakingInstance,
    Java,
    /// The pinned mods of the Ornithe instance.
    Mods,
}

/// The whole setup state, sent whole every time it changes.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Snapshot {
    pub gen: u64,
    pub kind: Kind,
    /// Checks passed, 0..=6. While check k runs (or is stopped), this is k - 1.
    pub check: u8,
    pub phase: Phase,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub stop: Option<Stop>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub label: Option<Label>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub failed_at: Option<u8>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub message: Option<String>,
}

impl Snapshot {
    fn running(gen: u64, kind: Kind, check: u8) -> Self {
        Snapshot {
            gen,
            kind,
            check,
            phase: Phase::Running,
            stop: None,
            label: None,
            failed_at: None,
            message: None,
        }
    }
}

/// One game-process scan. `complete: false` means "no game found" cannot be trusted.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct GameScan {
    pub running: bool,
    pub complete: bool,
}

/// Everything the engine asks of the machine apart from files: processes, the window, the
/// clock. Injected so tests drive every stop with fake processes and a fake clock.
pub trait World: Send + Sync {
    /// A fresh scan for a game: a Java process working inside `instance` (the instance
    /// folder; `None` before a made instance exists, when nothing can run there).
    fn game_scan(&self, kind: Kind, instance: Option<&Path>) -> GameScan;
    /// Unminimize, show and focus the Cobblify window, and bounce the Dock icon once.
    fn bring_forward(&self);
    fn prism_installed(&self) -> bool;
    /// Java facts and the network, for the instance's Java 25 and its mods.
    fn java(&self) -> &dyn JavaEnv;
    /// The platform the pinned mods are chosen for.
    fn os(&self) -> ornithe::Os {
        ornithe::Os::host()
    }
    /// The pinned mods (`ornithe::PINS`; tests serve their own).
    fn pins(&self) -> Vec<ornithe::Pin> {
        ornithe::PINS.to_vec()
    }
    /// A monotonic clock.
    fn now(&self) -> Duration;
    fn sleep(&self, d: Duration);
}

/// The files a run works on.
#[derive(Debug, Clone)]
pub struct Paths {
    pub home: PathBuf,
    pub resource_dir: PathBuf,
    /// Prism's data directory (`~/Library/Application Support/PrismLauncher`).
    pub prism: PathBuf,
}

/// The Prism instance a run sets up: always Cobblify's own Ornithe instance.
#[derive(Debug, Clone)]
pub enum Instance {
    /// None yet: check 4 makes "Cobblify 1.8.9 Ornithe".
    Make,
    /// Made by Cobblify (its folder) - in this run, or in an earlier one.
    Made(PathBuf),
}

/// Which instance a Prism setup works on: the saved Ornithe target, else the made instance
/// found by its marker, else make one.
pub fn choose_instance(home: &Path, prism_data: &Path) -> Instance {
    if let Some(root) = ornithe::saved_root(home) {
        return Instance::Made(root);
    }
    match ornithe::find_made(&prism::instances_dir(prism_data)) {
        Some(root) => Instance::Made(root),
        None => Instance::Make,
    }
}

/// A claimed run, ready to go.
pub struct Run {
    pub(crate) gen: u64,
    pub(crate) kind: Kind,
    /// The first check to run, 1..=6.
    pub(crate) from: u8,
    pub(crate) instance: Option<Instance>,
}

/// How a run ended.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Outcome {
    Done,
    Failed,
    /// The run no longer owned the coordinator; it stopped without publishing.
    Stale,
}

struct Resume {
    kind: Kind,
    failed_at: u8,
    instance: Option<Instance>,
}

#[derive(Default)]
struct Board {
    latest: Option<Snapshot>,
    resume: Option<Resume>,
}

type Emit = Box<dyn Fn(&Snapshot) + Send + Sync>;

/// Shared between the commands and the running task. Lock order: the coordinator first,
/// then the board - never the reverse.
pub struct Service {
    coordinator: Arc<Mutex<Coordinator>>,
    board: Mutex<Board>,
    emit: Emit,
    check_ms: Duration,
}

pub fn lifecycle_code(e: LifecycleError) -> String {
    match e {
        LifecycleError::Busy => "busy".into(),
        LifecycleError::Active => "active".into(),
        LifecycleError::PreferenceUncertain => "preference_uncertain".into(),
    }
}

impl Service {
    pub fn new(coordinator: Arc<Mutex<Coordinator>>, emit: Emit) -> Self {
        Service {
            coordinator,
            board: Mutex::new(Board::default()),
            emit,
            check_ms: CHECK_MS,
        }
    }

    /// Tests run without the per-check pacing.
    #[cfg(test)]
    pub(crate) fn unpaced(mut self) -> Self {
        self.check_ms = Duration::ZERO;
        self
    }

    /// The current snapshot, or `None` before any setup ran.
    pub fn latest(&self) -> Option<Snapshot> {
        self.board.lock().unwrap_or_else(|e| e.into_inner()).latest.clone()
    }

    /// Claims the coordinator for a fresh run of `kind` from check 1. Refused ("busy",
    /// "active", ...) while anything else - another setup included, stopped or not - holds
    /// it. A fresh begin forgets any earlier failure.
    pub fn begin(&self, kind: Kind, instance: Option<Instance>) -> Result<Run, String> {
        let mut coordinator = self.coordinator.lock().unwrap_or_else(|e| e.into_inner());
        let gen = coordinator.try_begin_setup(kind).map_err(lifecycle_code)?;
        let mut board = self.board.lock().unwrap_or_else(|e| e.into_inner());
        board.resume = None;
        let snap = Snapshot::running(gen, kind, 0);
        board.latest = Some(snap.clone());
        (self.emit)(&snap);
        Ok(Run {
            gen,
            kind,
            from: 1,
            instance,
        })
    }

    /// Claims the coordinator to run `kind` again from the check it failed at. Only a
    /// failed run of that same kind can be resumed.
    pub fn resume(&self, kind: Kind) -> Result<Run, String> {
        let mut coordinator = self.coordinator.lock().unwrap_or_else(|e| e.into_inner());
        let mut board = self.board.lock().unwrap_or_else(|e| e.into_inner());
        if !board.resume.as_ref().is_some_and(|r| r.kind == kind) {
            return Err("nothing_to_resume".into());
        }
        let gen = coordinator.try_begin_setup(kind).map_err(lifecycle_code)?;
        let resume = board.resume.take().expect("checked above");
        let snap = Snapshot::running(gen, kind, resume.failed_at - 1);
        board.latest = Some(snap.clone());
        (self.emit)(&snap);
        Ok(Run {
            gen,
            kind,
            from: resume.failed_at,
            instance: resume.instance,
        })
    }

    fn holds(&self, gen: u64) -> bool {
        self.coordinator
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .holds_setup(gen)
    }

    /// Stores and emits `snap` if its run still owns the coordinator; an unchanged
    /// snapshot is not re-emitted. `false` = stale, dropped.
    pub(crate) fn publish(&self, snap: Snapshot) -> bool {
        let coordinator = self.coordinator.lock().unwrap_or_else(|e| e.into_inner());
        if !coordinator.holds_setup(snap.gen) {
            return false;
        }
        let mut board = self.board.lock().unwrap_or_else(|e| e.into_inner());
        if board.latest.as_ref() != Some(&snap) {
            board.latest = Some(snap.clone());
            (self.emit)(&snap);
        }
        true
    }

    /// Publishes a terminal snapshot and releases the coordinator to Idle, atomically with
    /// respect to every other claim. A failure remembers where to resume.
    fn finish(&self, snap: Snapshot, resume: Option<Resume>) -> bool {
        let mut coordinator = self.coordinator.lock().unwrap_or_else(|e| e.into_inner());
        if !coordinator.holds_setup(snap.gen) {
            return false;
        }
        let mut board = self.board.lock().unwrap_or_else(|e| e.into_inner());
        board.latest = Some(snap.clone());
        board.resume = resume;
        coordinator.finish_setup(snap.gen);
        (self.emit)(&snap);
        true
    }
}

enum Halt {
    Stale,
    Fail(String),
}

type Step = Result<(), Halt>;

fn fail(message: impl Into<String>) -> Halt {
    Halt::Fail(message.into())
}

/// Runs a claimed setup to done, failed or stale. Blocking: call it off the main thread.
pub fn run(service: &Service, world: &dyn World, paths: &Paths, run: Run) -> Outcome {
    let mut runner = Runner {
        svc: service,
        world,
        paths,
        gen: run.gen,
        kind: run.kind,
        passed: run.from.saturating_sub(1),
        ornithe_jar: None,
        instance: run.instance,
    };
    runner.go(run.from)
}

/// [`run`], but a panic inside it can never leave the coordinator claimed: the run is
/// failed at the check it was on (resumable like any failure) and Idle is published.
pub fn run_guarded(service: &Service, world: &dyn World, paths: &Paths, claimed: Run) -> Outcome {
    let gen = claimed.gen;
    let kind = claimed.kind;
    let instance = claimed.instance.clone();
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        run(service, world, paths, claimed)
    })) {
        Ok(outcome) => outcome,
        Err(_) => {
            let at = service
                .latest()
                .filter(|s| s.gen == gen)
                .map(|s| (s.check + 1).min(CHECKS))
                .unwrap_or(1);
            let snap = Snapshot {
                phase: Phase::Failed,
                failed_at: Some(at),
                message: Some("Setup stopped unexpectedly.".into()),
                ..Snapshot::running(gen, kind, at - 1)
            };
            let resume = Resume {
                kind,
                failed_at: at,
                instance,
            };
            if service.finish(snap, Some(resume)) {
                Outcome::Failed
            } else {
                Outcome::Stale
            }
        }
    }
}

struct Runner<'a> {
    svc: &'a Service,
    world: &'a dyn World,
    paths: &'a Paths,
    gen: u64,
    kind: Kind,
    passed: u8,
    ornithe_jar: Option<OrnitheJar>,
    instance: Option<Instance>,
}

impl Runner<'_> {
    fn go(&mut self, from: u8) -> Outcome {
        for k in from.max(1)..=CHECKS {
            self.passed = k - 1;
            if self.show(None, None).is_err() {
                return Outcome::Stale;
            }
            let started = self.world.now();
            let result = self.prism_check(k);
            match result {
                Ok(()) => {}
                Err(Halt::Stale) => return Outcome::Stale,
                Err(Halt::Fail(message)) => return self.fail_at(k, message),
            }
            let spent = self.world.now().saturating_sub(started);
            if spent < self.svc.check_ms {
                self.world.sleep(self.svc.check_ms - spent);
            }
            if !self.svc.holds(self.gen) {
                return Outcome::Stale;
            }
        }
        self.passed = CHECKS;
        let done = Snapshot {
            phase: Phase::Done,
            ..Snapshot::running(self.gen, self.kind, CHECKS)
        };
        if self.svc.finish(done, None) {
            Outcome::Done
        } else {
            Outcome::Stale
        }
    }

    fn fail_at(&mut self, k: u8, message: String) -> Outcome {
        let snap = Snapshot {
            phase: Phase::Failed,
            failed_at: Some(k),
            message: Some(message),
            ..Snapshot::running(self.gen, self.kind, k - 1)
        };
        let resume = Resume {
            kind: self.kind,
            failed_at: k,
            instance: self.instance.clone(),
        };
        if self.svc.finish(snap, Some(resume)) {
            Outcome::Failed
        } else {
            Outcome::Stale
        }
    }

    fn alive(&self) -> Step {
        if self.svc.holds(self.gen) {
            Ok(())
        } else {
            Err(Halt::Stale)
        }
    }

    fn show(&mut self, stop: Option<Stop>, label: Option<Label>) -> Step {
        let snap = Snapshot {
            phase: if stop.is_some() {
                Phase::Stop
            } else {
                Phase::Running
            },
            stop,
            label,
            ..Snapshot::running(self.gen, self.kind, self.passed)
        };
        if self.svc.publish(snap) {
            Ok(())
        } else {
            Err(Halt::Stale)
        }
    }

    // ── shared gates ────────────────────────────────────────────────────────────

    /// The fresh game gate. Returns once a COMPLETE scan finds no game of this client;
    /// `Ok(true)` if it had to wait. A running game shows the `game_open` stop; an
    /// incomplete scan waits and rescans without one.
    fn game_gate(&mut self) -> Result<bool, Halt> {
        let instance = self.instance_root();
        self.game_gate_in(instance)
    }

    /// The game gate for a game working in `instance` (Prism: an instance folder).
    fn game_gate_in(&mut self, instance: Option<PathBuf>) -> Result<bool, Halt> {
        let mut waited = false;
        let mut shown = false;
        let mut uncertain = 0u32;
        loop {
            self.alive()?;
            let scan = self.world.game_scan(self.kind, instance.as_deref());
            if !scan.running && scan.complete {
                if shown {
                    self.show(None, None)?;
                }
                return Ok(waited);
            }
            if scan.running {
                uncertain = 0;
            } else {
                uncertain += 1;
                if uncertain >= UNCERTAIN_SCANS {
                    return Err(fail("Cobblify couldn't check whether a game is running."));
                }
            }
            if scan.running && !shown {
                self.show(Some(Stop::GameOpen), None)?;
                shown = true;
            }
            waited = true;
            self.world.sleep(STOP_POLL);
        }
    }

    /// Check 3's fact: Prism has an online account that owns the game.
    fn signed_in_now(&self) -> bool {
        prism::signed_in(&self.paths.prism)
    }

    /// Check 3: the sign-in stop, then the hand-off (default 23).
    fn wait_signed_in(&mut self) -> Step {
        if self.signed_in_now() {
            return Ok(());
        }
        self.show(Some(Stop::Signin), None)?;
        let mut seen = 0;
        while seen < SIGNIN_CONFIRM_POLLS {
            self.alive()?;
            self.world.sleep(STOP_POLL);
            self.alive()?;
            seen = if self.signed_in_now() { seen + 1 } else { 0 };
        }
        // The hand-off: the client is probably frontmost, with its sign-in window.
        self.world.bring_forward();
        self.world.sleep(HANDOFF_BEAT);
        self.alive()?;
        self.show(None, None)
    }

    // ── Prism ───────────────────────────────────────────────────────────────────

    fn prism_check(&mut self, k: u8) -> Step {
        match k {
            1 => {
                self.ornithe_jar = None;
                self.ornithe_jar().map(|_| ())
            }
            2 => self.find_instance(),
            3 => self.wait_signed_in(),
            4 => self.instance_closed_or_made(),
            5 => self.java_and_mods(),
            6 => self.add_to_instance(),
            _ => Ok(()),
        }
    }

    fn ornithe_jar(&mut self) -> Result<OrnitheJar, Halt> {
        if let Some(jar) = &self.ornithe_jar {
            return Ok(jar.clone());
        }
        let verified = resources::verify(&self.paths.resource_dir).map_err(fail)?;
        let jar = verified.ornithe.map_err(fail)?;
        self.ornithe_jar = Some(jar.clone());
        Ok(jar)
    }

    /// The instance folder a Prism game of the chosen instance would work in.
    fn instance_root(&self) -> Option<PathBuf> {
        match &self.instance {
            Some(Instance::Made(root)) => Some(root.clone()),
            _ => None,
        }
    }

    /// The made instance, re-read now: it must still be Cobblify's Ornithe instance.
    fn recheck(root: &Path) -> Result<PathBuf, Halt> {
        if ornithe::is_ornithe_instance(root) {
            Ok(root.to_path_buf())
        } else {
            Err(fail("Cobblify's Prism instance changed since setup began."))
        }
    }

    /// The instance checks 5 and 6 work on (made by now).
    fn chosen(&self) -> Result<PathBuf, Halt> {
        match &self.instance {
            Some(Instance::Made(root)) => Ok(root.clone()),
            _ => Err(fail("No Prism instance was chosen.")),
        }
    }

    /// The pinned mods for this platform, and their fingerprint.
    fn pins(&self) -> (Vec<ornithe::Pin>, ornithe::Os) {
        (self.world.pins(), self.world.os())
    }

    /// Check 2: Prism is installed, and the instance is still what was chosen (or, when the
    /// run began with nothing decided - or with none made yet - it is decided now).
    fn find_instance(&mut self) -> Step {
        if !self.world.prism_installed() {
            return Err(fail("Prism Launcher is not installed."));
        }
        let next = match self.instance.clone() {
            None | Some(Instance::Make) => choose_instance(&self.paths.home, &self.paths.prism),
            Some(Instance::Made(root)) => Instance::Made(Self::recheck(&root)?),
        };
        self.instance = Some(next);
        Ok(())
    }

    /// Check 4: the instance's game is closed - or, with none yet, "Making a 1.8.9
    /// instance".
    fn instance_closed_or_made(&mut self) -> Step {
        match self.instance.clone() {
            Some(Instance::Make) => {
                // Nothing can run in an instance that does not exist yet; the gate still
                // runs before the write, as everywhere.
                self.game_gate()?;
                self.show(None, Some(Label::MakingInstance))?;
                let instances = prism::instances_dir(&self.paths.prism);
                let root = ornithe::make_instance(&instances).map_err(fail)?;
                // From here a Try again (or a later run, by the marker) goes on with this
                // instance instead of making another.
                self.instance = Some(Instance::Made(root));
                Ok(())
            }
            Some(Instance::Made(_)) => self.game_gate().map(|_| ()),
            None => Err(fail("No Prism instance was chosen.")),
        }
    }

    /// Check 5: Java 25 pinned ("Downloading Java 25" only when it downloads), the mods
    /// folder checked, then the pinned mods not yet there ("Downloading mods").
    fn java_and_mods(&mut self) -> Step {
        let root = self.chosen()?;
        self.java_25(&root)?;
        let jar = self.ornithe_jar()?;
        let (table, os) = self.pins();
        let pins = ornithe::pins_for(&table, os);
        let game = ornithe::game_dir(&root);
        ornithe::check_mods(&root, &game, &pins, &jar).map_err(fail)?;
        let need = ornithe::to_download(&root, &game, &pins);
        if need.is_empty() {
            return Ok(());
        }
        self.game_gate()?;
        self.show(None, Some(Label::Mods))?;
        let world = self.world;
        ornithe::download(&root, &need, &|url| world.java().fetch(url)).map_err(fail)?;
        self.alive()
    }

    fn java_25(&mut self, root: &Path) -> Step {
        let world = self.world;
        let env = world.java();
        let rt = &prism_java::JAVA25;
        match prism_java::plan_pinned(&self.paths.prism, rt) {
            prism_java::Plan::Pin(java) => {
                self.game_gate()?;
                prism_java::pin_strict(root, &java).map_err(fail)
            }
            prism_java::Plan::Download => {
                self.show(None, Some(Label::Java))?;
                let java = prism_java::install_runtime(env, &self.paths.prism, rt).map_err(fail)?;
                self.alive()?;
                self.game_gate()?;
                prism_java::pin_strict(root, &java).map_err(fail)
            }
        }
    }

    /// Check 6: the mods and the Cobblify jar into the instance, then the saved target.
    fn add_to_instance(&mut self) -> Step {
        self.game_gate()?;
        let jar = self.ornithe_jar()?;
        let root = Self::recheck(&self.chosen()?)?;
        let (table, os) = self.pins();
        let pins = ornithe::pins_for(&table, os);
        ornithe::place(&root, &ornithe::game_dir(&root), &pins, &jar).map_err(fail)?;
        // Set up again, the instance keeps its first-launch state; a new one has never
        // been launched.
        let first_launch_pending = ornithe::load_target(&self.paths.home)
            .filter(|prev| Path::new(&prev.instance) == root)
            .map(|prev| prev.first_launch_pending)
            .unwrap_or(true);
        let target = ornithe::Target {
            instance: root.display().to_string(),
            pins: ornithe::pins_id(&table, os),
            first_launch_pending,
        };
        ornithe::save_target(&self.paths.home, &target).map_err(fail)?;
        self.instance = Some(Instance::Made(root));
        Ok(())
    }
}

// ── production World ────────────────────────────────────────────────────────────

/// The real machine. The window hand-off is injected by `main.rs` (it owns the app handle).
pub struct ProdWorld {
    started: Instant,
    bring_forward: Box<dyn Fn() + Send + Sync>,
}

impl ProdWorld {
    pub fn new(bring_forward: Box<dyn Fn() + Send + Sync>) -> Self {
        ProdWorld {
            started: Instant::now(),
            bring_forward,
        }
    }
}

impl World for ProdWorld {
    fn game_scan(&self, _kind: Kind, instance: Option<&Path>) -> GameScan {
        let Some(dir) = instance else {
            return GameScan {
                running: false,
                complete: true,
            };
        };
        let scan = crate::proc::java_in_dir_scan(dir);
        GameScan {
            running: !scan.pids.is_empty(),
            complete: scan.complete,
        }
    }

    fn bring_forward(&self) {
        (self.bring_forward)();
    }

    fn prism_installed(&self) -> bool {
        prism::prism_installed()
    }

    fn java(&self) -> &dyn JavaEnv {
        self
    }

    fn now(&self) -> Duration {
        self.started.elapsed()
    }

    fn sleep(&self, d: Duration) {
        std::thread::sleep(d);
    }
}

impl JavaEnv for ProdWorld {
    fn arch(&self) -> prism_java::Arch {
        prism_java::host_arch()
    }
    fn rosetta(&self) -> bool {
        prism_java::host_rosetta()
    }
    fn fetch(&self, url: &str) -> Result<Vec<u8>, String> {
        prism_java::host_fetch(url)
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use crate::lifecycle::Lifecycle;
    use std::fs;
    use std::path::Path;

    // ── fakes ───────────────────────────────────────────────────────────────────

    pub(crate) struct FakeState {
        pub game_running: bool,
        pub scan_complete: bool,
        pub prism: bool,
        /// The instance folder the last game scan was asked about.
        pub scanned: Option<PathBuf>,
        /// Java: a local "network".
        pub net: std::collections::HashMap<String, Vec<u8>>,
        pub fetches: u32,
        pub now: Duration,
        pub sleeps: u32,
        pub scans: u32,
        pub forwards: u32,
        /// When set, the game runs only in this instance folder (else everywhere scanned).
        pub running_in: Option<PathBuf>,
        /// The platform and pinned mods the Prism path uses.
        pub os: ornithe::Os,
        pub pins: Vec<ornithe::Pin>,
    }

    impl Default for FakeState {
        fn default() -> Self {
            FakeState {
                game_running: false,
                scan_complete: true,
                prism: true,
                scanned: None,
                net: std::collections::HashMap::new(),
                fetches: 0,
                now: Duration::ZERO,
                sleeps: 0,
                scans: 0,
                forwards: 0,
                running_in: None,
                os: ornithe::Os::Mac,
                pins: Vec::new(),
            }
        }
    }

    type Hook = Box<dyn FnMut(&mut FakeState) + Send>;

    pub(crate) struct Fake {
        pub st: Mutex<FakeState>,
        /// Runs after every sleep, with the clock already advanced: the "world" moving on
        /// while setup waits.
        on_sleep: Mutex<Hook>,
    }

    impl Fake {
        pub(crate) fn new() -> Self {
            Fake {
                st: Mutex::new(FakeState::default()),
                on_sleep: Mutex::new(Box::new(|_| {})),
            }
        }

        pub(crate) fn with(self, f: impl FnOnce(&mut FakeState)) -> Self {
            {
                let mut st = self.st.lock().unwrap();
                f(&mut st);
            }
            self
        }

        pub(crate) fn on_sleep(self, hook: impl FnMut(&mut FakeState) + Send + 'static) -> Self {
            *self.on_sleep.lock().unwrap() = Box::new(hook);
            self
        }

        fn state(&self) -> std::sync::MutexGuard<'_, FakeState> {
            self.st.lock().unwrap()
        }
    }

    impl World for Fake {
        fn game_scan(&self, _kind: Kind, instance: Option<&Path>) -> GameScan {
            let mut st = self.state();
            st.scans += 1;
            st.scanned = instance.map(Path::to_path_buf);
            let here = st.running_in.as_deref().is_none_or(|dir| instance == Some(dir));
            GameScan {
                running: st.game_running && here,
                complete: st.scan_complete,
            }
        }
        fn bring_forward(&self) {
            self.state().forwards += 1;
        }
        fn prism_installed(&self) -> bool {
            self.state().prism
        }
        fn java(&self) -> &dyn JavaEnv {
            self
        }
        fn os(&self) -> ornithe::Os {
            self.state().os
        }
        fn pins(&self) -> Vec<ornithe::Pin> {
            self.state().pins.clone()
        }
        fn now(&self) -> Duration {
            self.state().now
        }
        fn sleep(&self, d: Duration) {
            let mut st = self.state();
            st.now += d;
            st.sleeps += 1;
            let mut hook = self.on_sleep.lock().unwrap();
            (*hook)(&mut st);
        }
    }

    impl JavaEnv for Fake {
        fn arch(&self) -> prism_java::Arch {
            prism_java::Arch::Arm64
        }
        fn rosetta(&self) -> bool {
            false
        }
        fn fetch(&self, url: &str) -> Result<Vec<u8>, String> {
            let mut st = self.state();
            st.fetches += 1;
            st.net.get(url).cloned().ok_or_else(|| format!("offline: {url}"))
        }
    }

    pub(crate) struct Rig {
        pub home: tempfile::TempDir,
        pub bundle: tempfile::TempDir,
        pub coordinator: Arc<Mutex<Coordinator>>,
        pub svc: Arc<Service>,
        pub events: Arc<Mutex<Vec<Snapshot>>>,
    }

    impl Rig {
        pub(crate) fn paths(&self) -> Paths {
            Paths {
                home: self.home.path().to_path_buf(),
                resource_dir: self.bundle.path().to_path_buf(),
                prism: self.prism(),
            }
        }

        pub(crate) fn prism(&self) -> PathBuf {
            prism::data_dir(&self.home.path().join("Library/Application Support"))
        }

        pub(crate) fn events(&self) -> Vec<Snapshot> {
            self.events.lock().unwrap().clone()
        }

        pub(crate) fn run(&self, world: &dyn World, kind: Kind) -> Outcome {
            let r = self.svc.begin(kind, None).expect("admitted");
            run(&self.svc, world, &self.paths(), r)
        }

        pub(crate) fn resume(&self, world: &dyn World, kind: Kind) -> Outcome {
            let r = self.svc.resume(kind).expect("resumable");
            run(&self.svc, world, &self.paths(), r)
        }
    }

    /// A machine with no Cobblify files (Prism not signed in) and a verified bundle. Pacing
    /// off unless `paced`.
    pub(crate) fn rig_with(paced: bool) -> Rig {
        let home = tempfile::tempdir().unwrap();
        let bundle = tempfile::tempdir().unwrap();
        resources::tests::write_bundle(bundle.path(), b"ornithe");
        let coordinator = Arc::new(Mutex::new(Coordinator::default()));
        let events = Arc::new(Mutex::new(Vec::new()));
        let sink = Arc::clone(&events);
        let svc = Service::new(
            Arc::clone(&coordinator),
            Box::new(move |s: &Snapshot| sink.lock().unwrap().push(s.clone())),
        );
        let svc = Arc::new(if paced { svc } else { svc.unpaced() });
        Rig {
            home,
            bundle,
            coordinator,
            svc,
            events,
        }
    }

    pub(crate) fn rig() -> Rig {
        rig_with(false)
    }

    fn sorted_tree(root: &Path) -> Vec<(String, Vec<u8>)> {
        fn walk(dir: &Path, root: &Path, out: &mut Vec<(String, Vec<u8>)>) {
            let Ok(rd) = fs::read_dir(dir) else { return };
            for e in rd {
                let p = e.unwrap().path();
                if p.is_dir() {
                    walk(&p, root, out);
                } else {
                    let rel = p.strip_prefix(root).unwrap().display().to_string();
                    out.push((rel, fs::read(&p).unwrap_or_default()));
                }
            }
        }
        let mut out = Vec::new();
        walk(root, root, &mut out);
        out.sort();
        out
    }

    /// Every file under the home, with its bytes: "nothing written" is equality of two.
    pub(crate) fn home_tree(rig: &Rig) -> Vec<(String, Vec<u8>)> {
        sorted_tree(rig.home.path())
    }

    fn stops(events: &[Snapshot]) -> Vec<(u8, Stop)> {
        let mut out: Vec<(u8, Stop)> = events
            .iter()
            .filter_map(|s| s.stop.map(|stop| (s.check, stop)))
            .collect();
        out.dedup();
        out
    }

    // ── the wire shape ──────────────────────────────────────────────────────────

    #[test]
    fn the_snapshot_wire_shape_is_camel_case_with_optional_fields_omitted() {
        let snap = Snapshot {
            phase: Phase::Stop,
            stop: Some(Stop::GameOpen),
            label: Some(Label::MakingInstance),
            ..Snapshot::running(3, Kind::Prism, 3)
        };
        assert_eq!(
            serde_json::to_value(&snap).unwrap(),
            serde_json::json!({"gen": 3, "kind": "prism", "check": 3, "phase": "stop",
                               "stop": "game_open", "label": "making_instance"})
        );
        let failed = Snapshot {
            phase: Phase::Failed,
            failed_at: Some(5),
            message: Some("x".into()),
            ..Snapshot::running(1, Kind::Prism, 4)
        };
        assert_eq!(
            serde_json::to_value(&failed).unwrap(),
            serde_json::json!({"gen": 1, "kind": "prism", "check": 4, "phase": "failed",
                               "failedAt": 5, "message": "x"})
        );
        assert_eq!(serde_json::to_value(Stop::GameOpen).unwrap(), "game_open");
        assert_eq!(serde_json::to_value(Stop::Signin).unwrap(), "signin");
        assert_eq!(serde_json::to_value(Label::MakingInstance).unwrap(), "making_instance");
        assert_eq!(serde_json::to_value(Label::Java).unwrap(), "java");
        assert_eq!(serde_json::to_value(Phase::Done).unwrap(), "done");
    }

    // ── Prism ───────────────────────────────────────────────────────────────────

    /// A player's own vanilla 1.8.9 instance.
    const PLAYER_PACK: &[u8] = br#"{"components":[{"uid":"net.minecraft","version":"1.8.9"}]}"#;
    const ORNITHE_JAR: &str = "Cobblify-1.8.9-ornithe-0.8.1.jar";

    /// The rig, plus Prism signed in.
    fn prism_rig() -> Rig {
        let rig = rig();
        prism::tests::write_accounts(&rig.prism(), prism::tests::SIGNED_IN);
        rig
    }

    /// A player's own instance (never written).
    fn add_player_instance(rig: &Rig, name: &str, last_launch_ms: i64) -> PathBuf {
        let root = rig.prism().join("instances").join(name);
        prism::tests::write_instance(&root, PLAYER_PACK, last_launch_ms);
        root
    }

    /// Two fixture pins, one for every platform and one macOS-only, served by the fake
    /// network.
    fn fixture_pins() -> Vec<ornithe::Pin> {
        vec![
            ornithe::tests::fake_pin("perf-1.0.jar", b"perf", ornithe::Only::All),
            ornithe::tests::fake_pin("maconly-1.0.jar", b"mac", ornithe::Only::Mac),
        ]
    }

    /// A Fake with the fixture pins served, on `os`.
    fn ornithe_world(os: ornithe::Os) -> Fake {
        Fake::new().with(|st| {
            st.os = os;
            st.pins = fixture_pins();
            st.net.insert(st.pins[0].url.to_string(), b"perf".to_vec());
            st.net.insert(st.pins[1].url.to_string(), b"mac".to_vec());
        })
    }

    /// Prism already has `java-runtime-epsilon` (flat, Cobblify's layout).
    fn epsilon_installed(rig: &Rig) -> PathBuf {
        let java = rig.prism().join("java/java-runtime-epsilon").join(prism_java::JAVA_BIN);
        fs::create_dir_all(java.parent().unwrap()).unwrap();
        fs::write(&java, b"").unwrap();
        java
    }

    fn labels(events: &[Snapshot]) -> Vec<(u8, Label)> {
        let mut out: Vec<(u8, Label)> = events
            .iter()
            .filter_map(|s| s.label.map(|l| (s.check, l)))
            .collect();
        out.dedup();
        out
    }

    fn made_root(rig: &Rig) -> PathBuf {
        rig.prism().join("instances").join(ornithe::NAME)
    }

    fn mods_of(root: &Path) -> Vec<String> {
        let mut names: Vec<String> = fs::read_dir(root.join("minecraft/mods"))
            .map(|rd| rd.flatten().map(|e| e.file_name().to_string_lossy().into_owned()).collect())
            .unwrap_or_default();
        names.sort();
        names
    }

    /// The straight run on a Mac: check 4 makes "Cobblify 1.8.9 Ornithe", check 5 pins Java 25
    /// (Prism's own epsilon here) and downloads the pins, check 6 places them with the
    /// Cobblify jar and saves the Ornithe target. A player's own instance is not touched.
    #[test]
    fn a_prism_setup_makes_the_ornithe_instance_with_java_25_and_the_pinned_mods() {
        let rig = prism_rig();
        let player_root = add_player_instance(&rig, "Hypixel", 0);
        let player_before = sorted_tree(&player_root);
        let java = epsilon_installed(&rig);
        let world = ornithe_world(ornithe::Os::Mac);
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Done);

        let root = made_root(&rig);
        assert!(ornithe::is_ornithe_instance(&root));
        let cfg = prism::read_ini(&root.join("instance.cfg")).unwrap();
        assert_eq!(cfg.get("OverrideJavaLocation").map(String::as_str), Some("true"));
        assert_eq!(cfg.get("IgnoreJavaCompatibility").map(String::as_str), Some("true"));
        assert_eq!(cfg.get("JavaPath").map(PathBuf::from), Some(java));
        assert_eq!(
            mods_of(&root),
            vec![ORNITHE_JAR.to_string(), "maconly-1.0.jar".into(), "perf-1.0.jar".into()]
        );
        assert_eq!(fs::read(root.join("minecraft/mods").join(ORNITHE_JAR)).unwrap(), b"ornithe");
        assert_eq!(fs::read(root.join("minecraft/mods/perf-1.0.jar")).unwrap(), b"perf");
        assert_eq!(ornithe::managed(&root).len(), 3);
        assert!(!root.join(ornithe::DOWNLOADS).exists());

        let saved = ornithe::load_target(rig.home.path()).expect("target saved");
        assert_eq!(PathBuf::from(&saved.instance), root);
        assert!(saved.first_launch_pending);
        assert_eq!(saved.pins, ornithe::pins_id(&fixture_pins(), ornithe::Os::Mac));
        assert_eq!(labels(&rig.events()), vec![(3, Label::MakingInstance), (4, Label::Mods)]);
        assert_eq!(world.state().scanned, Some(root.clone()), "the gate looks inside the instance");
        assert_eq!(sorted_tree(&player_root), player_before, "the player's instance is untouched");
    }

    /// Windows: the macOS-only pin is neither downloaded nor placed.
    #[test]
    fn on_windows_the_macos_only_mod_is_left_out() {
        let rig = prism_rig();
        epsilon_installed(&rig);
        let world = ornithe_world(ornithe::Os::Windows);
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Done);
        assert_eq!(mods_of(&made_root(&rig)), vec![ORNITHE_JAR.to_string(), "perf-1.0.jar".into()]);
        assert_eq!(world.state().fetches, 1, "only the all-platform pin");
        let saved = ornithe::load_target(rig.home.path()).unwrap();
        assert_eq!(saved.pins, ornithe::pins_id(&fixture_pins(), ornithe::Os::Windows));
    }

    /// No epsilon: "Downloading Java 25" (Prism meta's java25 chain). A tampered list fails
    /// check 5 with nothing pinned or saved; Try again resumes there with the same instance.
    #[test]
    fn java_25_is_downloaded_when_prism_has_none_and_a_bad_list_fails_cleanly() {
        let rig = prism_rig();
        let java_bytes = b"java 25".to_vec();
        let manifest = serde_json::to_vec(&serde_json::json!({"files": {
            "bin": {"type": "directory"},
            prism_java::JAVA_BIN: {"type": "file", "executable": true, "downloads": {"raw": {
                "url": "https://fixture.invalid/java25", "sha1": prism_java::sha1_hex(&java_bytes),
                "size": java_bytes.len()}}}}}))
        .unwrap();
        let list = serde_json::to_vec(&serde_json::json!({"runtimes": [
            {"name": "java-runtime-epsilon", "runtimeOS": prism_java::Arch::Arm64.runtime_os(),
             "downloadType": "manifest", "url": "https://fixture.invalid/m25.json",
             "checksum": {"type": "sha1", "hash": prism_java::sha1_hex(&manifest)}}]}))
        .unwrap();
        let index = serde_json::to_vec(&serde_json::json!({"versions": [
            {"version": "java25", "sha256": prism_java::sha256_hex(&list)}]}))
        .unwrap();
        let mut tampered = list.clone();
        tampered.push(b' ');
        let world = ornithe_world(ornithe::Os::Mac).with(|st| {
            st.net.insert(prism_java::INDEX_URL.into(), index);
            st.net.insert(prism_java::JAVA25_URL.into(), tampered);
            st.net.insert("https://fixture.invalid/m25.json".into(), manifest);
            st.net.insert("https://fixture.invalid/java25".into(), java_bytes);
        });
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Failed);
        let last = rig.svc.latest().unwrap();
        assert_eq!(last.failed_at, Some(5));
        assert!(last.message.as_deref().unwrap_or("").contains("checksum"));
        let cfg = prism::read_ini(&made_root(&rig).join("instance.cfg")).unwrap();
        assert!(cfg.get("JavaPath").is_none(), "nothing pinned");
        assert!(ornithe::load_target(rig.home.path()).is_none(), "not set up");

        world.st.lock().unwrap().net.insert(prism_java::JAVA25_URL.into(), list);
        let seen = rig.events().len();
        assert_eq!(rig.resume(&world, Kind::Prism), Outcome::Done);
        let resumed = &rig.events()[seen..];
        assert_eq!(resumed[0].check, 4);
        assert_eq!(labels(resumed), vec![(4, Label::Java), (4, Label::Mods)]);
        let java = rig.prism().join("java/java-runtime-epsilon").join(prism_java::JAVA_BIN);
        let cfg = prism::read_ini(&made_root(&rig).join("instance.cfg")).unwrap();
        assert_eq!(cfg.get("JavaPath").map(PathBuf::from), Some(java));
        let instances: Vec<_> = fs::read_dir(rig.prism().join("instances")).unwrap().flatten().collect();
        assert_eq!(instances.len(), 1, "made once");
    }

    /// A bad mod download fails check 5 naming the mod, places nothing; Try again finishes.
    #[test]
    fn a_bad_mod_download_fails_check_5_and_try_again_resumes() {
        let rig = prism_rig();
        epsilon_installed(&rig);
        let world = ornithe_world(ornithe::Os::Mac).with(|st| {
            let url = st.pins[0].url.to_string();
            st.net.insert(url, b"tampered".to_vec());
        });
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Failed);
        let last = rig.svc.latest().unwrap();
        assert_eq!(last.failed_at, Some(5));
        assert!(last.message.as_deref().unwrap_or("").contains("perf-1.0.jar"), "{last:?}");
        assert!(mods_of(&made_root(&rig)).is_empty(), "nothing placed");
        {
            let mut st = world.st.lock().unwrap();
            let url = st.pins[0].url.to_string();
            st.net.insert(url, b"perf".to_vec());
        }
        assert_eq!(rig.resume(&world, Kind::Prism), Outcome::Done);
        assert_eq!(mods_of(&made_root(&rig)).len(), 3);
    }

    /// The saved target, else the made instance found by its marker (a re-run after the
    /// target was lost never makes a second one), else make one.
    #[test]
    fn the_instance_is_the_saved_one_else_the_marked_one_else_made() {
        let rig = prism_rig();
        let home = rig.home.path();
        let instances = rig.prism().join("instances");
        add_player_instance(&rig, "Hypixel", 0);
        assert!(matches!(choose_instance(home, &rig.prism()), Instance::Make));
        let a = ornithe::make_instance(&instances).unwrap();
        assert!(matches!(choose_instance(home, &rig.prism()), Instance::Made(r) if r == a));
        let b = ornithe::make_instance(&instances).unwrap();
        let t = ornithe::Target { instance: b.display().to_string(), pins: "x".into(), first_launch_pending: false };
        ornithe::save_target(home, &t).unwrap();
        assert!(matches!(choose_instance(home, &rig.prism()), Instance::Made(r) if r == b));

        // A whole re-run with the target file gone finds the made instance again.
        let rig = prism_rig();
        epsilon_installed(&rig);
        let world = ornithe_world(ornithe::Os::Mac);
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Done);
        fs::remove_file(rig.home.path().join(".cobblify/launcher-targets.json")).unwrap();
        let fetched = world.state().fetches;
        let seen = rig.events().len();
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Done);
        assert!(labels(&rig.events()[seen..]).is_empty(), "nothing made or downloaded");
        assert_eq!(world.state().fetches, fetched);
        let instances: Vec<_> = fs::read_dir(rig.prism().join("instances")).unwrap().flatten().collect();
        assert_eq!(instances.len(), 1);
        assert!(ornithe::load_target(rig.home.path()).is_some());
    }

    #[test]
    fn a_prism_setup_without_prism_fails_at_check_2() {
        let rig = prism_rig();
        let world = ornithe_world(ornithe::Os::Mac).with(|st| st.prism = false);
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Failed);
        assert_eq!(rig.svc.latest().unwrap().failed_at, Some(2));
        assert!(!rig.prism().join("instances").exists(), "nothing made");
    }

    /// Prism sign-in stop: no owning account -> `signin` at check 3 until one appears, then
    /// Cobblify comes forward, a beat, and on.
    #[test]
    fn the_prism_signin_stop_waits_for_an_account_then_hands_off() {
        let rig = rig();
        epsilon_installed(&rig);
        let data = rig.prism();
        prism::tests::write_accounts(&data, r#"{"formatVersion":3,"accounts":[{"type":"Offline","active":true}]}"#);
        let world = ornithe_world(ornithe::Os::Mac).on_sleep(move |st| {
            if st.sleeps == 3 {
                prism::tests::write_accounts(&data, prism::tests::SIGNED_IN);
            }
        });
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Done);
        assert_eq!(stops(&rig.events()), vec![(2, Stop::Signin)]);
        let st = world.state();
        assert_eq!(st.forwards, 1, "Cobblify comes forward once");
        assert_eq!(st.now, STOP_POLL * 4 + HANDOFF_BEAT);
        assert!(ornithe::load_target(rig.home.path()).is_some());
    }

    /// The made instance's game open: `game_open` at check 4, nothing written while it runs.
    #[test]
    fn the_prism_game_open_stop_waits_for_the_instance_to_close() {
        let rig = prism_rig();
        epsilon_installed(&rig);
        let root = ornithe::make_instance(&rig.prism().join("instances")).unwrap();
        let before = home_tree(&rig);
        let during = Arc::new(Mutex::new(None));
        let probe = Arc::clone(&during);
        let home = rig.home.path().to_path_buf();
        let world = ornithe_world(ornithe::Os::Mac)
            .with(|st| st.game_running = true)
            .on_sleep(move |st| {
                if st.sleeps == 2 {
                    *probe.lock().unwrap() = Some(sorted_tree(&home));
                    st.game_running = false;
                }
            });
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Done);
        assert_eq!(stops(&rig.events()), vec![(3, Stop::GameOpen)]);
        assert_eq!(during.lock().unwrap().clone(), Some(before), "nothing written");
        assert!(root.join("minecraft/mods").join(ORNITHE_JAR).is_file());
    }

    /// Round 2 I1 for Prism: check 5 fails (a Cobblify jar it may not touch), the instance
    /// is started, Try again -> `game_open` at check 5 and nothing written; once it closes,
    /// setup finishes.
    #[test]
    fn a_prism_resume_meets_the_fresh_game_gate_before_any_write() {
        let rig = prism_rig();
        epsilon_installed(&rig);
        let root = ornithe::make_instance(&rig.prism().join("instances")).unwrap();
        let mods = root.join("minecraft/mods");
        fs::create_dir_all(&mods).unwrap();
        fs::write(mods.join("Cobblify-1.8.9-ornithe-0.8.1-dev.jar"), b"dev").unwrap();

        assert_eq!(rig.run(&ornithe_world(ornithe::Os::Mac), Kind::Prism), Outcome::Failed);
        assert_eq!(rig.svc.latest().unwrap().failed_at, Some(5));
        assert!(!mods.join(ORNITHE_JAR).exists(), "nothing added on a block");

        fs::remove_file(mods.join("Cobblify-1.8.9-ornithe-0.8.1-dev.jar")).unwrap();
        let before = home_tree(&rig);
        let during = Arc::new(Mutex::new(None));
        let probe = Arc::clone(&during);
        let home = rig.home.path().to_path_buf();
        let world = ornithe_world(ornithe::Os::Mac)
            .with(|st| st.game_running = true)
            .on_sleep(move |st| {
                if st.sleeps == 2 {
                    *probe.lock().unwrap() = Some(sorted_tree(&home));
                    st.game_running = false;
                }
            });
        let seen = rig.events().len();
        assert_eq!(rig.resume(&world, Kind::Prism), Outcome::Done);
        let resumed = &rig.events()[seen..];
        assert_eq!(resumed[0].check, 4, "resumes at check 5");
        assert_eq!(stops(resumed), vec![(4, Stop::GameOpen)]);
        assert_eq!(during.lock().unwrap().clone(), Some(before), "nothing written while open");
        assert!(mods.join(ORNITHE_JAR).is_file());
        assert_eq!(world.state().scanned, Some(root));
    }

    // ── the engine on the Prism rig: pacing, checks, stops, resume, ownership ───────

    /// The rig, with Prism signed in and its own Java 25 present: a setup that runs straight
    /// through. Pacing off unless `paced`.
    fn ready_prism_rig_with(paced: bool) -> Rig {
        let rig = rig_with(paced);
        prism::tests::write_accounts(&rig.prism(), prism::tests::SIGNED_IN);
        epsilon_installed(&rig);
        rig
    }

    /// Setup finished: the Ornithe target is saved and Cobblify's jar is in its instance.
    fn assert_prism_set_up(rig: &Rig) {
        let saved = ornithe::load_target(rig.home.path()).expect("the Ornithe target is saved");
        let root = PathBuf::from(&saved.instance);
        assert!(ornithe::is_ornithe_instance(&root));
        assert_eq!(
            fs::read(ornithe::game_dir(&root).join("mods").join(ORNITHE_JAR)).unwrap(),
            b"ornithe"
        );
    }

    fn make_ornithe_instance(rig: &Rig) -> PathBuf {
        ornithe::make_instance(&rig.prism().join("instances")).unwrap()
    }

    /// With the instance already made and nothing to download, one snapshot per check and
    /// nothing else: no stop, no label, no hand-off.
    #[test]
    fn a_clean_prism_setup_passes_six_checks_with_one_snapshot_each() {
        let rig = ready_prism_rig_with(false);
        make_ornithe_instance(&rig);
        let world = Fake::new();
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Done);
        assert_prism_set_up(&rig);

        let events = rig.events();
        let checks: Vec<u8> = events.iter().map(|s| s.check).collect();
        assert_eq!(checks, vec![0, 1, 2, 3, 4, 5, 6], "one snapshot per check");
        assert!(events[..6].iter().all(|s| s.phase == Phase::Running));
        assert_eq!(events[6].phase, Phase::Done);
        assert!(events.iter().all(|s| s.gen == events[0].gen && s.kind == Kind::Prism));
        assert_eq!(rig.svc.latest(), Some(events[6].clone()));
        assert_eq!(rig.coordinator.lock().unwrap().state(), Lifecycle::Idle);
        assert_eq!(world.state().forwards, 0, "no stop, no hand-off");
    }

    /// Each check holds to CHECK_MS from its start; the fake clock proves the total.
    #[test]
    fn each_prism_check_is_held_to_the_prototype_pacing() {
        let rig = ready_prism_rig_with(true);
        let world = Fake::new();
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Done);
        let st = world.state();
        assert_eq!(st.now, CHECK_MS * 6, "six checks, none faster than CHECK_MS");
        assert_eq!(st.sleeps, 6);
    }

    #[test]
    fn check_1_fails_on_a_bad_prism_bundle_and_writes_nothing() {
        let rig = ready_prism_rig_with(false);
        fs::write(rig.bundle.path().join(ORNITHE_JAR), b"tampered").unwrap();
        let before = home_tree(&rig);
        assert_eq!(rig.run(&Fake::new(), Kind::Prism), Outcome::Failed);
        let last = rig.svc.latest().unwrap();
        assert_eq!((last.phase, last.failed_at, last.check), (Phase::Failed, Some(1), 0));
        assert!(last.message.is_some());
        assert_eq!(home_tree(&rig), before);
        assert_eq!(rig.coordinator.lock().unwrap().state(), Lifecycle::Idle);
    }

    /// Check 2 fails without Prism; Try again resumes AT check 2 (check 1 is not re-run)
    /// once Prism is installed.
    #[test]
    fn check_2_fails_without_prism_and_resumes_there() {
        let rig = ready_prism_rig_with(false);
        let root = make_ornithe_instance(&rig);
        let world = Fake::new().with(|st| st.prism = false);
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Failed);
        assert_eq!(rig.svc.latest().unwrap().failed_at, Some(2));
        assert!(mods_of(&root).is_empty(), "nothing placed");

        world.st.lock().unwrap().prism = true;
        let before = rig.events().len();
        assert_eq!(rig.resume(&world, Kind::Prism), Outcome::Done);
        let after: Vec<u8> = rig.events()[before..].iter().map(|s| s.check).collect();
        assert_eq!(after, vec![1, 2, 3, 4, 5, 6], "the resume starts at check 2");
        assert_prism_set_up(&rig);
    }

    /// A Prism that was never opened (no accounts file at all) stops at sign-in too.
    #[test]
    fn a_prism_with_no_accounts_file_stops_at_signin() {
        let rig = rig();
        epsilon_installed(&rig);
        assert!(!prism::accounts_json(&rig.prism()).exists());
        let data = rig.prism();
        let world = Fake::new().on_sleep(move |st| {
            if st.sleeps == 2 {
                prism::tests::write_accounts(&data, prism::tests::SIGNED_IN);
            }
        });
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Done);
        assert_eq!(stops(&rig.events()), vec![(2, Stop::Signin)]);
        assert_prism_set_up(&rig);
    }

    /// An incomplete scan never proceeds: it waits and rescans, without a stop.
    #[test]
    fn an_incomplete_prism_scan_waits_and_never_proceeds() {
        let rig = ready_prism_rig_with(false);
        let before = home_tree(&rig);
        let seen = Arc::new(Mutex::new(None));
        let probe = Arc::clone(&seen);
        let home = rig.home.path().to_path_buf();
        let world = Fake::new()
            .with(|st| st.scan_complete = false)
            .on_sleep(move |st| {
                if st.sleeps == 5 {
                    *probe.lock().unwrap() = Some(sorted_tree(&home));
                    st.scan_complete = true;
                }
            });
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Done);
        assert_eq!(seen.lock().unwrap().clone(), Some(before));
        assert!(stops(&rig.events()).is_empty(), "uncertainty is not shown as a game");
        assert_prism_set_up(&rig);
    }

    /// A scan that stays inconclusive fails the check (Try again) instead of hanging, and
    /// writes nothing.
    #[test]
    fn a_prism_scan_that_never_becomes_certain_fails_instead_of_hanging() {
        let rig = ready_prism_rig_with(false);
        let before = home_tree(&rig);
        let world = Fake::new().with(|st| st.scan_complete = false);
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Failed);
        assert_eq!(home_tree(&rig), before, "nothing written");
    }

    /// The gate also runs before check 6's write on a resume.
    #[test]
    fn a_prism_check_6_failure_resumes_and_still_gates_before_writing() {
        let rig = ready_prism_rig_with(false);
        // Cobblify's own folder is a file: the target cannot be saved.
        fs::write(rig.home.path().join(".cobblify"), b"not a folder").unwrap();
        let world = Fake::new();
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Failed);
        assert_eq!(rig.svc.latest().unwrap().failed_at, Some(6));
        fs::remove_file(rig.home.path().join(".cobblify")).unwrap();
        assert!(ornithe::load_target(rig.home.path()).is_none());

        let world = Fake::new()
            .with(|st| st.game_running = true)
            .on_sleep(|st| st.game_running = st.sleeps < 2);
        let seen = rig.events().len();
        assert_eq!(rig.resume(&world, Kind::Prism), Outcome::Done);
        assert_eq!(stops(&rig.events()[seen..]), vec![(5, Stop::GameOpen)]);
        assert_prism_set_up(&rig);
    }

    /// Round 1 I1: while a setup is STOPPED it still owns the coordinator: another setup
    /// and a launch are refused, and the refusal changes nothing.
    #[test]
    fn a_stopped_prism_setup_refuses_other_setups_and_launches() {
        let rig = rig();
        epsilon_installed(&rig);
        let svc = Arc::clone(&rig.svc);
        let coordinator = Arc::clone(&rig.coordinator);
        let data = rig.prism();
        let seen = Arc::new(Mutex::new(Vec::new()));
        let log = Arc::clone(&seen);
        let world = Fake::new().on_sleep(move |st| {
            if st.sleeps == 1 {
                let stopped = svc.latest().unwrap();
                assert_eq!(stopped.stop, Some(Stop::Signin));
                log.lock().unwrap().push(svc.begin(Kind::Prism, None).err());
                log.lock().unwrap().push(
                    coordinator.lock().unwrap().try_launch().err().map(lifecycle_code),
                );
                log.lock().unwrap().push(
                    coordinator.lock().unwrap().try_save().err().map(lifecycle_code),
                );
                log.lock().unwrap().push(svc.resume(Kind::Prism).err());
                prism::tests::write_accounts(&data, prism::tests::SIGNED_IN);
            }
        });
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Done);
        assert_eq!(
            seen.lock().unwrap().clone(),
            vec![
                Some("busy".to_string()),
                Some("busy".to_string()),
                Some("busy".to_string()),
                Some("nothing_to_resume".to_string()),
            ]
        );
        let first = rig.events()[0].gen;
        assert!(rig.events().iter().all(|s| s.gen == first), "the refused begin never published");
        assert_prism_set_up(&rig);
    }

    /// A wake-up from an earlier generation - after that run failed and a resume took a new
    /// generation - is dropped: it publishes nothing and writes nothing.
    #[test]
    fn a_stale_prism_generation_wake_up_is_ignored() {
        let rig = ready_prism_rig_with(false);
        let root = make_ornithe_instance(&rig);
        let mods = root.join("minecraft/mods");
        fs::create_dir_all(&mods).unwrap();
        fs::write(mods.join("Cobblify-1.8.9-ornithe-0.8.1-dev.jar"), b"dev").unwrap();
        assert_eq!(rig.run(&Fake::new(), Kind::Prism), Outcome::Failed);
        assert_eq!(rig.svc.latest().unwrap().failed_at, Some(5));
        let old_gen = rig.svc.latest().unwrap().gen;
        fs::remove_file(mods.join("Cobblify-1.8.9-ornithe-0.8.1-dev.jar")).unwrap();

        let resumed = rig.svc.resume(Kind::Prism).unwrap();
        assert!(resumed.gen > old_gen);
        let latest = rig.svc.latest().unwrap();
        let before = home_tree(&rig);
        let events = rig.events().len();

        // The old run wakes up (as if from a sleep) and tries to carry on at check 5.
        let stale = Run {
            gen: old_gen,
            kind: Kind::Prism,
            from: 5,
            instance: None,
        };
        assert_eq!(run(&rig.svc, &Fake::new(), &rig.paths(), stale), Outcome::Stale);
        assert!(!rig.svc.publish(Snapshot::running(old_gen, Kind::Prism, 5)));
        assert_eq!(home_tree(&rig), before, "the stale run wrote nothing");
        assert_eq!(rig.events().len(), events, "and published nothing");
        assert_eq!(rig.svc.latest(), Some(latest));

        // The live run is unaffected.
        assert_eq!(run(&rig.svc, &Fake::new(), &rig.paths(), resumed), Outcome::Done);
        assert_prism_set_up(&rig);
    }

    /// Failure releases the claim (launches are admitted again) but remembers failedAt; a
    /// fresh begin forgets it.
    #[test]
    fn a_prism_failure_releases_to_idle_and_remembers_where_to_resume() {
        let rig = ready_prism_rig_with(false);
        let world = Fake::new().with(|st| st.prism = false);
        assert_eq!(rig.run(&world, Kind::Prism), Outcome::Failed);
        assert_eq!(rig.coordinator.lock().unwrap().state(), Lifecycle::Idle);
        let gen = rig.coordinator.lock().unwrap().try_launch().unwrap();
        assert!(gen > 0);
        assert_eq!(rig.svc.resume(Kind::Prism).err().as_deref(), Some("busy"));
        rig.coordinator.lock().unwrap().release();
        // Still resumable after the refused attempt.
        let r = rig.svc.resume(Kind::Prism).unwrap();
        assert_eq!(r.from, 2);
        rig.coordinator.lock().unwrap().finish_setup(r.gen);
        // A fresh begin forgets the failure.
        let r = rig.svc.begin(Kind::Prism, None).unwrap();
        rig.coordinator.lock().unwrap().finish_setup(r.gen);
        assert_eq!(rig.svc.resume(Kind::Prism).err().as_deref(), Some("nothing_to_resume"));
    }
}

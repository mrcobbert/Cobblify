//! Typed lobby polling, writer binding, and preflight.

use std::fs;
use std::path::Path;
use std::sync::{Arc, Mutex};
use std::time::{Instant, SystemTime};
/// Only the injected-clock helpers and their tests move time by hand.
#[cfg(test)]
use std::time::Duration;

use serde::Serialize;
use serde_json::Value;

use crate::process_liveness::{
    bound_writer_presence, jvm_start_matches_os_birth, observe_process, os_birth_at_or_after_baseline,
    system_time_to_ns, BoundPresence, EpochNs, Liveness, ProcessObservation,
};

const LIVE_CONTEXTS: &[&str] = &["LOBBY", "QUEUE", "GAME"];
const PLAYER_STATES: &[&str] = &["OK", "NICKED", "NEVER_PLAYED", "ERROR", "LOADING"];
/// Standing in the current game; absent on older mod jars (= ACTIVE). Any other value is malformed.
const PLAYER_PRESENCE: &[&str] = &["ACTIVE", "DISCONNECTED", "ELIMINATED", "MISSING"];
/// Contract versions this launcher admits: v1 (older mod jars; rows are not drawn) and v2.
const CONTRACT_VERSIONS: &[u64] = &[1, 2];

#[derive(Debug, Clone, Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum LobbyPoll {
    Snapshot {
        snapshot: Value,
        token: u32,
    },
    Unavailable {
        #[serde(skip_serializing_if = "Option::is_none")]
        reason: Option<String>,
    },
    SessionEnded {
        reason: &'static str,
    },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WriterProof {
    pub pid: u32,
    pub jvm_start_ms: i64,
    pub os_birth_ns: EpochNs,
}

#[derive(Debug, Clone)]
struct PendingProof {
    generation: u64,
    classification: SnapshotClass,
    writer: WriterProof,
    token: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum SnapshotClass {
    Live,
    NonLive,
}

/// Monotonic clock for the absence machine and the unproven-abort record. Production reads the real clock; tests drive
/// `Manual` deterministically, so no schedule in this file needs a sleep.
#[derive(Clone)]
pub enum Clock {
    System,
    Manual(Arc<Mutex<Instant>>),
}

impl Default for Clock {
    fn default() -> Self {
        Clock::System
    }
}

impl Clock {
    pub fn now(&self) -> Instant {
        match self {
            Clock::System => Instant::now(),
            Clock::Manual(at) => *at.lock().unwrap_or_else(|e| e.into_inner()),
        }
    }
}

/// Test handle for a `Clock::Manual`: hand `clock()` to the session and move
/// time with `advance`.
#[cfg(test)]
pub struct ManualClock(Arc<Mutex<Instant>>);

#[cfg(test)]
impl ManualClock {
    pub fn new() -> Self {
        ManualClock(Arc::new(Mutex::new(Instant::now())))
    }

    pub fn clock(&self) -> Clock {
        Clock::Manual(Arc::clone(&self.0))
    }

    pub fn advance(&self, by: Duration) {
        let mut at = self.0.lock().unwrap_or_else(|e| e.into_inner());
        *at += by;
    }
}

/// One authoritative observation of this session's game process.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Observation {
    Present,
    Absent,
    Indeterminate,
}

/// D4d. The absence machine of the bound-writer path. It latches only on a proven
/// CONSECUTIVE absence
/// that has also held for the grace window: the second consecutive Absent
/// starts the clock, and the latch needs a further Absent at or after the
/// grace. An Indeterminate observation can neither advance a streak nor
/// preserve one, so nothing a refused query touched can ever satisfy the
/// consecutive proof.
#[derive(Default, Debug)]
struct AbsenceMachine {
    streak: u8,
    armed_at: Option<Instant>,
}

impl AbsenceMachine {
    fn clear(&mut self) {
        self.streak = 0;
        self.armed_at = None;
    }

    /// Feeds one observation; true means latch now.
    fn observe(&mut self, observation: Observation, now: Instant) -> bool {
        match observation {
            Observation::Present | Observation::Indeterminate => {
                self.clear();
                false
            }
            Observation::Absent => {
                self.streak = self.streak.saturating_add(1);
                if self.streak == 2 {
                    self.armed_at = Some(now);
                }
                self.armed_at.is_some_and(|at| {
                    now.saturating_duration_since(at).as_millis() >= ABSENCE_GRACE_MS
                })
            }
        }
    }
}

/// Point-in-time answer for launch admission (D2b layer 2): the aborted launch's game log
/// is active (`Indeterminate`, fail closed) or quiet (`Clean`). It never latches anything.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AdmissionProbe {
    Indeterminate,
    Clean,
}

/// A forced abort that produced NO evidence either way: no bound writer. While this is on
/// record every launch preflight re-probes the aborted launch's route. A clean
/// point-in-time probe never clears it - a clean probe is not proof that the aborted launch
/// produced nothing (contract boundary CB-2).
#[derive(Debug, Clone)]
pub struct UnprovenAbort {
    pub baseline: SystemTime,
    pub at: Instant,
}

pub struct LobbySession {
    generation: u64,
    baseline: Option<SystemTime>,
    bound_writer: Option<WriterProof>,
    live_seen: bool,
    pending: Option<PendingProof>,
    absence: AbsenceMachine,
    next_token: u32,
    /// Latched terminal reason — later polls cannot escape session-ended/changed.
    terminal_reason: Option<&'static str>,
    /// The verified-alive writer that displaced the bound one, captured at
    /// the `game_session_changed` latch. Its death was never proven.
    replacement_writer: Option<WriterProof>,
    /// Writers known live (or unproven-dead) when a session reset released
    /// the lifecycle. Launch preflight rejects until every entry is
    /// definitively gone; entries are pruned by identity-aware liveness.
    session_guards: Vec<WriterProof>,
    unproven_abort: Option<UnprovenAbort>,
    clock: Clock,
}

impl Default for LobbySession {
    fn default() -> Self {
        LobbySession {
            generation: 0,
            baseline: None,
            bound_writer: None,
            live_seen: false,
            pending: None,
            absence: AbsenceMachine::default(),
            next_token: 0,
            terminal_reason: None,
            replacement_writer: None,
            session_guards: Vec::new(),
            unproven_abort: None,
            clock: Clock::System,
        }
    }
}

const ABSENCE_GRACE_MS: u128 = 1200;

impl LobbySession {
    pub fn reset_for_launch(&mut self, generation: u64, baseline: SystemTime) {
        self.generation = generation;
        self.baseline = Some(baseline);
        self.bound_writer = None;
        self.live_seen = false;
        self.pending = None;
        self.absence.clear();
        self.terminal_reason = None;
        self.replacement_writer = None;
        // A successful launch means preflight already pruned or rejected.
        // The unproven-abort record deliberately SURVIVES: it is cleared
        // only by conversion to a concrete guard, or by process restart.
        self.session_guards.clear();
    }

    pub fn clear_baseline(&mut self) {
        self.baseline = None;
    }

    pub fn terminal_reason(&self) -> Option<&'static str> {
        self.terminal_reason
    }

    pub fn now(&self) -> Instant {
        self.clock.now()
    }

    /// Everything a reset or abort clears, guards and abort record aside.
    fn clear_state(&mut self) {
        self.baseline = None;
        self.bound_writer = None;
        self.live_seen = false;
        self.pending = None;
        self.absence.clear();
        self.terminal_reason = None;
        self.replacement_writer = None;
    }

    /// Full clear for the session-reset transaction. For a changed session,
    /// the old bound writer's death was never proven and the replacement was
    /// verified live, so BOTH become launch guards; a plain ended session
    /// proved its only writer definitively absent, so no guard remains.
    pub fn clear_for_reset(&mut self) {
        let mut guards = Vec::new();
        if self.terminal_reason == Some("game_session_changed") {
            if let Some(bound) = self.bound_writer.take() {
                guards.push(bound);
            }
            if let Some(replacement) = self.replacement_writer.take() {
                if !guards.iter().any(|g| writers_match(g, &replacement)) {
                    guards.push(replacement);
                }
            }
        }
        self.session_guards = guards;
        self.clear_state();
    }

    /// D2b clear for a FORCED abort, where no terminal was ever proven. Evidence rules: a
    /// bound (or replacement) writer becomes a launch guard (its death was never proven); a
    /// session with no writer at all is no observation in either direction, so it records an
    /// unproven abort and admission stays layered (no probe can see a Prism game without its
    /// writer).
    pub fn clear_for_abort(&mut self) {
        // No baseline means nothing observable could predate this moment.
        let baseline = self.baseline.unwrap_or_else(SystemTime::now);
        let mut guards = Vec::new();
        if let Some(bound) = self.bound_writer.clone() {
            guards.push(bound);
        }
        if let Some(replacement) = self.replacement_writer.clone() {
            if !guards.iter().any(|g| writers_match(g, &replacement)) {
                guards.push(replacement);
            }
        }
        self.unproven_abort = guards.is_empty().then(|| UnprovenAbort {
            baseline,
            at: self.clock.now(),
        });
        self.session_guards = guards;
        self.clear_state();
    }

    pub fn unproven_abort(&self) -> Option<UnprovenAbort> {
        self.unproven_abort.clone()
    }

    pub fn session_guards(&self) -> Vec<WriterProof> {
        self.session_guards.clone()
    }

    pub fn set_session_guards(&mut self, guards: Vec<WriterProof>) {
        self.session_guards = guards;
    }

    #[cfg(test)]
    pub fn set_clock(&mut self, clock: Clock) {
        self.clock = clock;
    }

    #[cfg(test)]
    /// Test seam: binds a writer as if a snapshot from it had been acknowledged, with an
    /// arbitrary OS birth. This is how a test builds the PID-reuse state (L2): the bound
    /// proof carries an older birth than the live process that now owns that pid.
    #[cfg(test)]
    pub fn bind_writer_for_test(&mut self, writer: WriterProof) {
        self.bound_writer = Some(writer);
    }

    pub fn latch_terminal_for_test(&mut self, reason: &'static str) {
        self.terminal_reason = Some(reason);
    }

    #[cfg(test)]
    pub fn has_baseline(&self) -> bool {
        self.baseline.is_some()
    }

    fn latch_terminal(&mut self, reason: &'static str) -> LobbyPoll {
        self.terminal_reason = Some(reason);
        self.pending = None;
        LobbyPoll::SessionEnded { reason }
    }

    pub fn poll(&mut self, home: &Path, now: SystemTime) -> LobbyPoll {
        if let Some(reason) = self.terminal_reason {
            return LobbyPoll::SessionEnded { reason };
        }
        let Some(baseline) = self.baseline else {
            return LobbyPoll::Unavailable { reason: None };
        };
        let baseline_ns = match system_time_to_ns(baseline) {
            Some(v) => v,
            None => return LobbyPoll::Unavailable { reason: None },
        };
        let path = home.join(".cobblify/lobby.json");
        let meta = match fs::metadata(&path) {
            Ok(m) => m,
            Err(_) => {
                if let Some(bound) = self.bound_writer.clone() {
                    return self.poll_bound_presence(&bound, Some("missing_file"));
                }
                return LobbyPoll::Unavailable {
                    reason: Some("missing_file".into()),
                };
            }
        };
        let mtime = match meta.modified() {
            Ok(m) => m,
            Err(_) => return LobbyPoll::Unavailable { reason: None },
        };
        if mtime < baseline {
            return LobbyPoll::Unavailable {
                reason: Some("stale_mtime".into()),
            };
        }
        let text = match fs::read_to_string(&path) {
            Ok(t) => t,
            Err(_) => return LobbyPoll::Unavailable { reason: None },
        };
        let value: Value = match serde_json::from_str(&text) {
            Ok(v) => v,
            Err(_) => {
                return LobbyPoll::Unavailable {
                    reason: Some("malformed".into()),
                };
            }
        };
        let Some(fields) = parse_writer_fields(&value) else {
            return LobbyPoll::Unavailable {
                reason: Some("no_identity".into()),
            };
        };
        let Some(ProcessObservation { birth_ns: os_birth_ns, liveness }) =
            observe_process(fields.pid)
        else {
            if let Some(bound) = self.bound_writer.clone() {
                if bound.pid == fields.pid {
                    return self.poll_bound_presence(&bound, Some("process_unavailable"));
                }
            }
            return LobbyPoll::Unavailable {
                reason: Some("process_unavailable".into()),
            };
        };
        // L2: the bound writer's pid is now owned by a process with a DIFFERENT birth. That is
        // PID reuse - our writer is gone, whatever the new owner is - so the question is the
        // bound writer's presence, answered by the identity check (a birth mismatch is
        // `DefinitelyGone`). Deciding this here, before the baseline and clock checks below,
        // is what lets the absence machine latch: those checks would otherwise answer
        // `predates_baseline`/`jvm_clock` about the stranger for as long as it lives.
        if let Some(bound) = self.bound_writer.clone() {
            if bound.pid == fields.pid && bound.os_birth_ns != os_birth_ns {
                return self.poll_bound_presence(&bound, Some("pid_reused"));
            }
        }
        let writer = WriterProof {
            pid: fields.pid,
            jvm_start_ms: fields.jvm_start_ms,
            os_birth_ns,
        };
        let now_ns = system_time_to_ns(now).unwrap_or(0);
        if !os_birth_at_or_after_baseline(writer.os_birth_ns, baseline_ns) {
            return LobbyPoll::Unavailable {
                reason: Some("predates_baseline".into()),
            };
        }
        if !jvm_start_matches_os_birth(writer.jvm_start_ms, writer.os_birth_ns, now_ns) {
            return LobbyPoll::Unavailable {
                reason: Some("jvm_clock".into()),
            };
        }
        match liveness {
            Liveness::Alive => {
                self.absence.clear();
            }
            Liveness::Dead => {
                if self.bound_writer.as_ref().is_some_and(|b| writers_match(b, &writer)) {
                    return self.handle_absence();
                }
                return LobbyPoll::Unavailable {
                    reason: Some("writer_dead".into()),
                };
            }
            Liveness::Unavailable => {
                if self.bound_writer.as_ref().is_some_and(|b| b.pid == writer.pid) {
                    return self.poll_bound_presence(&writer, Some("process_unavailable"));
                }
                return LobbyPoll::Unavailable {
                    reason: Some("process_unavailable".into()),
                };
            }
        }
        if !validate_snapshot_shape(&value) {
            return LobbyPoll::Unavailable {
                reason: Some("invalid_shape".into()),
            };
        }
        if let Some(bound) = &self.bound_writer {
            if !writers_match(bound, &writer) {
                // `writer` was just observed Alive: capture it so a later
                // session reset can guard against relaunching over it.
                self.replacement_writer = Some(writer);
                return self.latch_terminal("game_session_changed");
            }
        }
        let class = classify(&value);
        let token = self.next_token();
        self.pending = Some(PendingProof {
            generation: self.generation,
            classification: class,
            writer: writer.clone(),
            token,
        });
        LobbyPoll::Snapshot {
            snapshot: value,
            token,
        }
    }

    fn poll_bound_presence(
        &mut self,
        bound: &WriterProof,
        alive_reason: Option<&str>,
    ) -> LobbyPoll {
        match bound_writer_presence(bound.pid, bound.os_birth_ns) {
            BoundPresence::Present => {
                self.observe_bound(Observation::Present);
                LobbyPoll::Unavailable {
                    reason: alive_reason.map(str::to_string),
                }
            }
            BoundPresence::Absent => self.handle_absence(),
            // Not death: an Indeterminate clears the machine outright, so a
            // refused query can never be half of a consecutive proof.
            BoundPresence::Unavailable => {
                self.observe_bound(Observation::Indeterminate);
                LobbyPoll::Unavailable {
                    reason: Some("process_unavailable".into()),
                }
            }
        }
    }

    /// Feeds one observation for the BOUND writer; latching is handled by
    /// the caller for the absent case only.
    fn observe_bound(&mut self, observation: Observation) -> bool {
        let now = self.clock.now();
        self.absence.observe(observation, now)
    }

    fn handle_absence(&mut self) -> LobbyPoll {
        if self.bound_writer.is_none() {
            return LobbyPoll::Unavailable { reason: None };
        }
        if self.observe_bound(Observation::Absent) {
            return self.latch_terminal("game_session_ended");
        }
        LobbyPoll::Unavailable {
            reason: Some("grace".into()),
        }
    }

    fn next_token(&mut self) -> u32 {
        let t = self.next_token.wrapping_add(1);
        if t == 0 {
            self.next_token = 1;
            1
        } else {
            self.next_token = t;
            t
        }
    }

    pub fn acknowledge(
        &mut self,
        token: u32,
        generation: u64,
        snapshot: &Value,
    ) -> Result<(), &'static str> {
        if self.terminal_reason.is_some() {
            return Err("session_terminal");
        }
        let pending = self.pending.as_ref().ok_or("no_pending")?;
        if pending.generation != generation || pending.token != token {
            return Err("stale_token");
        }
        let fields = parse_writer_fields(snapshot).ok_or("no_identity")?;
        let Some(ProcessObservation { birth_ns: os_birth_ns, liveness }) =
            observe_process(fields.pid)
        else {
            return Err("writer_unavailable");
        };
        let writer = WriterProof {
            pid: fields.pid,
            jvm_start_ms: fields.jvm_start_ms,
            os_birth_ns,
        };
        if !writers_match(&writer, &pending.writer) {
            return Err("writer_mismatch");
        }
        match liveness {
            Liveness::Alive => {}
            Liveness::Dead => {
                if self.bound_writer.as_ref().is_some_and(|b| writers_match(b, &writer)) {
                    // Same authoritative death observation the poll path
                    // feeds; the latch itself is taken by the next poll.
                    self.observe_bound(Observation::Absent);
                }
                return Err("writer_dead");
            }
            Liveness::Unavailable => return Err("writer_unavailable"),
        }
        if !validate_snapshot_shape(snapshot) {
            return Err("invalid_shape");
        }
        if let Some(bound) = &self.bound_writer {
            if !writers_match(bound, &writer) {
                self.replacement_writer = Some(writer);
                self.terminal_reason = Some("game_session_changed");
                return Err("session_changed");
            }
        } else {
            self.bound_writer = Some(writer);
        }
        if pending.classification == SnapshotClass::Live {
            self.live_seen = true;
        }
        self.pending = None;
        Ok(())
    }
}

fn writers_match(a: &WriterProof, b: &WriterProof) -> bool {
    a.pid == b.pid && a.jvm_start_ms == b.jvm_start_ms && a.os_birth_ns == b.os_birth_ns
}

struct WriterFields {
    pid: u32,
    jvm_start_ms: i64,
}

/// The mod reads `jvmPid` out of a Java `int`, and `lobby-validator.js` caps it at the
/// same `2^31 - 1`. Accepting more here would let a snapshot the frontend refuses bind a
/// session in the backend - the two validators have to agree on every field.
const MAX_WRITER_PID: u64 = 2_147_483_647;

fn parse_writer_fields(value: &Value) -> Option<WriterFields> {
    let obj = value.as_object()?;
    let pid = obj.get("jvmPid")?.as_u64()?;
    let jvm_start = obj.get("jvmStartTimeMs")?.as_i64()?;
    if pid == 0 || pid > MAX_WRITER_PID || jvm_start <= 0 {
        return None;
    }
    Some(WriterFields {
        pid: pid as u32,
        jvm_start_ms: jvm_start,
    })
}

/// The writer fields `jvmPid` / `jvmStartTimeMs` exactly as the binding path validates
/// them, without touching the process. The launch watch matches them against the game JVM
/// it identified.
pub fn writer_pid_and_start(value: &Value) -> Option<(u32, i64)> {
    parse_writer_fields(value).map(|f| (f.pid, f.jvm_start_ms))
}

pub fn parse_writer_identity(value: &Value) -> Option<WriterProof> {
    verified_writer_from_snapshot(value, SystemTime::now())
}

/// Strict exported-writer predicate for identity-only preflight.
pub fn verified_writer_from_snapshot(value: &Value, now: SystemTime) -> Option<WriterProof> {
    let fields = parse_writer_fields(value)?;
    let ProcessObservation { birth_ns: os_birth_ns, liveness } = observe_process(fields.pid)?;
    let writer = WriterProof {
        pid: fields.pid,
        jvm_start_ms: fields.jvm_start_ms,
        os_birth_ns,
    };
    let now_ns = system_time_to_ns(now).unwrap_or(0);
    if !jvm_start_matches_os_birth(writer.jvm_start_ms, writer.os_birth_ns, now_ns) {
        return None;
    }
    match liveness {
        Liveness::Alive => Some(writer),
        _ => None,
    }
}

/// Read-only preflight: alive writer with valid identity blocks launch.
pub fn preexisting_writer(home: &Path) -> bool {
    let path = home.join(".cobblify/lobby.json");
    let Ok(text) = fs::read_to_string(&path) else {
        return false;
    };
    let Ok(value) = serde_json::from_str::<Value>(&text) else {
        return false;
    };
    verified_writer_from_snapshot(&value, SystemTime::now()).is_some()
}

fn classify(value: &Value) -> SnapshotClass {
    let ctx = value
        .get("context")
        .and_then(|v| v.as_str())
        .unwrap_or("");
    let in_hypixel = value
        .get("inHypixel")
        .and_then(|v| v.as_bool())
        .unwrap_or(false);
    if in_hypixel && LIVE_CONTEXTS.contains(&ctx) {
        SnapshotClass::Live
    } else {
        SnapshotClass::NonLive
    }
}

fn is_safe_int(n: i64) -> bool {
    (-2_147_483_648..=2_147_483_647).contains(&n)
}

fn is_finite_number(v: &Value) -> bool {
    v.as_f64().is_some_and(|f| f.is_finite())
}

/// Fields every contract version shares.
fn valid_common_player(obj: &serde_json::Map<String, Value>) -> bool {
    if !obj.get("name").and_then(|v| v.as_str()).is_some() {
        return false;
    }
    let state = obj.get("state").and_then(|v| v.as_str()).unwrap_or("");
    if !PLAYER_STATES.contains(&state) {
        return false;
    }
    if obj.get("nicked").and_then(|v| v.as_bool()).is_none() {
        return false;
    }
    if !obj.contains_key("realName") {
        return false;
    }
    if let Some(rn) = obj.get("realName") {
        if !rn.is_null() && !rn.is_string() {
            return false;
        }
    }
    if !obj.get("rank").and_then(|v| v.as_str()).is_some() {
        return false;
    }
    for key in ["fkdr", "wlr", "kd"] {
        if !is_finite_number(obj.get(key).unwrap_or(&Value::Null)) {
            return false;
        }
    }
    let fk = obj.get("finalKills").and_then(|v| v.as_i64());
    if !fk.is_some_and(is_safe_int) {
        return false;
    }
    // seraphThreat is retired with Seraph (its API shut down, October 2026): mod jars up to 0.18
    // write it, newer ones may not. Optional now; a present value must still be a safe integer.
    if let Some(threat) = obj.get("seraphThreat") {
        if !threat.as_i64().is_some_and(is_safe_int) {
            return false;
        }
    }
    if let Some(presence) = obj.get("presence") {
        let Some(p) = presence.as_str() else {
            return false;
        };
        if !PLAYER_PRESENCE.contains(&p) {
            return false;
        }
    }
    true
}

/// v1: tags as display-name string lists (older mod jars).
fn valid_player_v1(p: &Value) -> bool {
    let Some(obj) = p.as_object() else {
        return false;
    };
    if !valid_common_player(obj) {
        return false;
    }
    for tag_key in ["seraphTags", "urchinTags"] {
        let Some(tags) = obj.get(tag_key).and_then(|v| v.as_array()) else {
            return false;
        };
        if !tags.iter().all(|t| t.is_string()) {
            return false;
        }
    }
    true
}

/// One exported chip: badge glyph, § colour, label, positive-or-danger.
fn valid_chip(c: &Value) -> bool {
    let Some(obj) = c.as_object() else {
        return false;
    };
    for key in ["code", "color", "label"] {
        if !obj.get(key).and_then(|v| v.as_str()).is_some() {
            return false;
        }
    }
    obj.get("positive").and_then(|v| v.as_bool()).is_some()
}

/// v2: the mod's decisions travel with the row; the launcher draws them.
fn valid_player_v2(p: &Value) -> bool {
    let Some(obj) = p.as_object() else {
        return false;
    };
    if !valid_common_player(obj) {
        return false;
    }
    if !obj.get("rankCodes").and_then(|v| v.as_str()).is_some() {
        return false;
    }
    if !obj.get("mode").and_then(|v| v.as_str()).is_some() {
        return false;
    }
    match obj.get("fkdrTier").and_then(|v| v.as_i64()) {
        Some(t) if (0..=3).contains(&t) => {}
        _ => return false,
    }
    if obj.get("cheater").and_then(|v| v.as_bool()).is_none() {
        return false;
    }
    let Some(badge) = obj.get("badge") else {
        return false;
    };
    if !badge.is_null() && !valid_chip(badge) {
        return false;
    }
    let Some(chips) = obj.get("chips").and_then(|v| v.as_array()) else {
        return false;
    };
    if !chips.iter().all(valid_chip) {
        return false;
    }
    true
}

fn valid_player_for(version: u64) -> fn(&Value) -> bool {
    if version == 2 {
        valid_player_v2
    } else {
        valid_player_v1
    }
}

fn valid_team(t: &Value, valid_player: fn(&Value) -> bool) -> bool {
    let Some(obj) = t.as_object() else {
        return false;
    };
    if !obj.get("name").and_then(|v| v.as_str()).is_some() {
        return false;
    }
    let Some(players) = obj.get("players").and_then(|v| v.as_array()) else {
        return false;
    };
    players.iter().all(valid_player)
}

/// Complete v1 snapshot shape — matches the frontend exporter contract.
fn validate_snapshot_shape(value: &Value) -> bool {
    let Some(obj) = value.as_object() else {
        return false;
    };
    let Some(version) = obj.get("v").and_then(|v| v.as_u64()) else {
        return false;
    };
    if !CONTRACT_VERSIONS.contains(&version) {
        return false;
    }
    let valid_player = valid_player_for(version);
    let seq = obj.get("seq").and_then(|v| v.as_i64());
    if !seq.is_some_and(is_safe_int) {
        return false;
    }
    if parse_writer_fields(value).is_none() {
        return false;
    }
    let ctx = obj.get("context").and_then(|v| v.as_str()).unwrap_or("");
    if !matches!(ctx, "MENU" | "LOBBY" | "QUEUE" | "GAME") {
        return false;
    }
    if obj.get("inHypixel").and_then(|v| v.as_bool()).is_none() {
        return false;
    }
    // Optional, and the exporter omits it entirely when it has nothing to say. PRESENT it
    // must be a real boolean - `null` included - matching `lobby-validator.js`'s
    // `"dashboardEligible" in d && typeof d.dashboardEligible !== "boolean"`.
    if let Some(eligible) = obj.get("dashboardEligible") {
        if !eligible.is_boolean() {
            return false;
        }
    }
    if !obj.contains_key("self") {
        return false;
    }
    if let Some(self_v) = obj.get("self") {
        if !self_v.is_null() && !self_v.is_string() {
            return false;
        }
    }
    if !obj.contains_key("mode") {
        return false;
    }
    if let Some(mode) = obj.get("mode") {
        if !mode.is_null() && !mode.is_string() {
            return false;
        }
    }
    if !obj.contains_key("partyCount") {
        return false;
    }
    if let Some(pc) = obj.get("partyCount") {
        if !pc.is_null() && !pc.as_i64().is_some_and(is_safe_int) {
            return false;
        }
    }
    for key in ["yourParty", "players", "teams"] {
        let Some(arr) = obj.get(key).and_then(|v| v.as_array()) else {
            return false;
        };
        if key == "teams" {
            if !arr.iter().all(|t| valid_team(t, valid_player)) {
                return false;
            }
        } else if !arr.iter().all(valid_player) {
            return false;
        }
    }
    true
}

pub type SharedLobbySession = Mutex<LobbySession>;

#[cfg(test)]
mod tests {
    use super::*;
    use crate::process_liveness;
    use std::time::SystemTime;

    fn write_lobby(dir: &Path, pid: u32, start_ms: i64, ctx: &str, in_hypixel: bool) {
        fs::create_dir_all(dir.join(".cobblify")).unwrap();
        let json = format!(
            "{{\"v\":1,\"seq\":1,\"jvmPid\":{pid},\"jvmStartTimeMs\":{start_ms},\"context\":\"{ctx}\",\"inHypixel\":{in_hypixel},\"self\":null,\"mode\":null,\"partyCount\":null,\"yourParty\":[],\"players\":[],\"teams\":[]}}"
        );
        fs::write(dir.join(".cobblify/lobby.json"), json).unwrap();
    }

    fn spawn_post_baseline_writer() -> (u32, i64, std::process::Child) {
        #[cfg(windows)]
        let mut child = std::process::Command::new("powershell.exe")
            .args(["-NoProfile", "-Command", "Start-Sleep -Seconds 120"])
            .spawn()
            .expect("spawn post-baseline writer stand-in");
        #[cfg(not(windows))]
        let mut child = std::process::Command::new("/bin/sleep")
            .arg("120")
            .spawn()
            .expect("spawn post-baseline writer stand-in");
        let pid = child.id();
        std::thread::sleep(std::time::Duration::from_millis(50));
        let birth_ns = process_liveness::process_birth_ns(pid).expect("child birth");
        let start_ms = ((birth_ns / 1_000_000) + 2) as i64;
        (pid, start_ms, child)
    }

    #[test]
    fn preflight_ignores_dead_writer() {
        let dir = tempfile::tempdir().unwrap();
        write_lobby(dir.path(), 999_999_999, 1_700_000_000_000, "LOBBY", true);
        assert!(!preexisting_writer(dir.path()));
    }

    #[test]
    fn lobby_poll_serializes_snake_case_tags() {
        let ended = serde_json::to_value(LobbyPoll::SessionEnded {
            reason: "game_session_ended",
        })
        .unwrap();
        assert_eq!(ended["kind"], "session_ended");
        let unavailable = serde_json::to_value(LobbyPoll::Unavailable { reason: None }).unwrap();
        assert_eq!(unavailable["kind"], "unavailable");
    }

    #[test]
    fn unavailable_when_no_baseline() {
        let mut session = LobbySession::default();
        let dir = tempfile::tempdir().unwrap();
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(matches!(poll, LobbyPoll::Unavailable { .. }));
    }

    #[test]
    fn acknowledge_consumes_pending_token() {
        let dir = tempfile::tempdir().unwrap();
        let mut session = LobbySession::default();
        let baseline = SystemTime::now();
        session.reset_for_launch(1, baseline);
        let (pid, start_ms, mut child) = spawn_post_baseline_writer();
        write_lobby(dir.path(), pid, start_ms, "MENU", false);
        let poll = session.poll(dir.path(), SystemTime::now());
        let LobbyPoll::Snapshot { snapshot, token } = poll else {
            panic!("expected snapshot for live writer");
        };
        session.acknowledge(token, 1, &snapshot).expect("first ack");
        assert!(session.acknowledge(token, 1, &snapshot).is_err());
        let _ = child.kill();
    }

    #[test]
    fn stale_mtime_before_baseline_is_unavailable() {
        let dir = tempfile::tempdir().unwrap();
        let mut session = LobbySession::default();
        let baseline = SystemTime::now();
        session.reset_for_launch(1, baseline);
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(matches!(poll, LobbyPoll::Unavailable { .. }));
    }

    /// Injected-clock port of the original 2100 ms sleep test; semantics
    /// unchanged: an ALIVE bound writer whose file vanished is never terminal,
    /// however much time passes.
    #[test]
    fn missing_file_after_bind_is_unavailable_not_terminal() {
        let dir = tempfile::tempdir().unwrap();
        let mut session = LobbySession::default();
        let clock = ManualClock::new();
        session.set_clock(clock.clock());
        let baseline = SystemTime::now();
        session.reset_for_launch(1, baseline);
        let (pid, start_ms, mut child) = spawn_post_baseline_writer();
        write_lobby(dir.path(), pid, start_ms, "LOBBY", true);
        let poll = session.poll(dir.path(), SystemTime::now());
        let LobbyPoll::Snapshot { snapshot, token } = poll else {
            panic!("expected snapshot");
        };
        session.acknowledge(token, 1, &snapshot).expect("bind writer");
        fs::remove_file(dir.path().join(".cobblify/lobby.json")).unwrap();
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(matches!(poll, LobbyPoll::Unavailable { .. }));
        clock.advance(Duration::from_millis(2100));
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(matches!(poll, LobbyPoll::Unavailable { .. }));
        let _ = child.kill();
    }

    /// Injected-clock port of the original 2100 ms sleep test, now against
    /// the exact D4d schedule: two consecutive authoritative absences arm the
    /// clock and a further absence at or past the grace latches.
    #[test]
    fn bound_writer_exit_reaches_session_ended_after_grace() {
        let dir = tempfile::tempdir().unwrap();
        let mut session = LobbySession::default();
        let clock = ManualClock::new();
        session.set_clock(clock.clock());
        let baseline = SystemTime::now();
        session.reset_for_launch(1, baseline);
        let (pid, start_ms, mut child) = spawn_post_baseline_writer();
        write_lobby(dir.path(), pid, start_ms, "LOBBY", true);
        let poll = session.poll(dir.path(), SystemTime::now());
        let LobbyPoll::Snapshot { snapshot, token } = poll else {
            panic!("expected snapshot");
        };
        session.acknowledge(token, 1, &snapshot).expect("bind writer");
        let _ = child.kill();
        let _ = child.wait();
        for _ in 0..2 {
            let poll = session.poll(dir.path(), SystemTime::now());
            assert!(matches!(
                poll,
                LobbyPoll::Unavailable {
                    reason: Some(ref r)
                } if r == "grace" || r == "missing_file"
            ));
            clock.advance(Duration::from_millis(250));
        }
        clock.advance(Duration::from_millis(1200));
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(matches!(
            poll,
            LobbyPoll::SessionEnded {
                reason: "game_session_ended"
            }
        ));
        // Terminal state latched — later polls stay terminal.
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(matches!(
            poll,
            LobbyPoll::SessionEnded {
                reason: "game_session_ended"
            }
        ));
    }

    /// L2. The bound writer's pid is now owned by a DIFFERENT process (the game exited and
    /// the OS reused the pid inside the grace, common on Windows). The poll used to answer
    /// `predates_baseline`/`jvm_clock` for that process before ever asking whether the bound
    /// writer is still there, so the absence machine was never fed and the session could
    /// not end while the reusing process lived.
    #[test]
    fn pid_reuse_by_a_live_process_ends_the_session() {
        let dir = tempfile::tempdir().unwrap();
        let mut session = LobbySession::default();
        let clock = ManualClock::new();
        session.set_clock(clock.clock());
        let baseline = SystemTime::now();
        session.reset_for_launch(1, baseline);
        // A live process with a real birth `b` owns the pid ...
        let (pid, start_ms, mut child) = spawn_post_baseline_writer();
        let live_birth = process_liveness::process_birth_ns(pid).expect("child birth");
        // ... but the session bound that pid under an OLDER birth and start time: our
        // writer is gone, and its last lobby.json (still naming its own start time) is
        // what the poll keeps reading.
        let old_start_ms = start_ms - 60_000;
        session.bind_writer_for_test(WriterProof {
            pid,
            jvm_start_ms: old_start_ms,
            os_birth_ns: live_birth - 60_000_000_000,
        });
        write_lobby(dir.path(), pid, old_start_ms, "LOBBY", true);

        for _ in 0..2 {
            let poll = session.poll(dir.path(), SystemTime::now());
            assert!(
                matches!(
                    poll,
                    LobbyPoll::Unavailable { reason: Some(ref r) } if r == "pid_reused" || r == "grace"
                ),
                "expected the presence machine to be fed, got {poll:?}"
            );
            clock.advance(Duration::from_millis(250));
        }
        clock.advance(Duration::from_millis(1200));
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(
            matches!(poll, LobbyPoll::SessionEnded { reason: "game_session_ended" }),
            "expected game_session_ended after the grace, got {poll:?}"
        );
        let _ = child.kill();
        let _ = child.wait();
    }

    /// Negative control for L2: the same pid with the SAME birth is our writer, alive, and
    /// its snapshot is still offered.
    #[test]
    fn a_bound_writer_with_the_same_birth_is_still_our_writer() {
        let dir = tempfile::tempdir().unwrap();
        let mut session = LobbySession::default();
        let baseline = SystemTime::now();
        session.reset_for_launch(1, baseline);
        let (pid, start_ms, mut child) = spawn_post_baseline_writer();
        let live_birth = process_liveness::process_birth_ns(pid).expect("child birth");
        session.bind_writer_for_test(WriterProof {
            pid,
            jvm_start_ms: start_ms,
            os_birth_ns: live_birth,
        });
        write_lobby(dir.path(), pid, start_ms, "LOBBY", true);
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(matches!(poll, LobbyPoll::Snapshot { .. }), "got {poll:?}");
        let _ = child.kill();
        let _ = child.wait();
    }

    #[test]
    fn unverified_replacement_does_not_terminalize_bound_session() {
        let dir = tempfile::tempdir().unwrap();
        let mut session = LobbySession::default();
        let baseline = SystemTime::now();
        session.reset_for_launch(1, baseline);
        let (pid, start_ms, mut child) = spawn_post_baseline_writer();
        write_lobby(dir.path(), pid, start_ms, "LOBBY", true);
        let poll = session.poll(dir.path(), SystemTime::now());
        let LobbyPoll::Snapshot { snapshot, token } = poll else {
            panic!("expected snapshot");
        };
        session.acknowledge(token, 1, &snapshot).expect("bind");
        write_lobby(dir.path(), 999_999_999, 1, "LOBBY", true);
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(matches!(poll, LobbyPoll::Unavailable { .. }));
        let _ = child.kill();
    }

    #[test]
    fn verified_replacement_terminalizes_and_latches() {
        let dir = tempfile::tempdir().unwrap();
        let mut session = LobbySession::default();
        let baseline = SystemTime::now();
        session.reset_for_launch(1, baseline);
        let (pid_a, start_a, mut child_a) = spawn_post_baseline_writer();
        write_lobby(dir.path(), pid_a, start_a, "LOBBY", true);
        let poll = session.poll(dir.path(), SystemTime::now());
        let LobbyPoll::Snapshot { snapshot, token } = poll else {
            panic!("expected snapshot");
        };
        session.acknowledge(token, 1, &snapshot).expect("bind A");
        let (pid_b, start_b, mut child_b) = spawn_post_baseline_writer();
        write_lobby(dir.path(), pid_b, start_b, "LOBBY", true);
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(matches!(
            poll,
            LobbyPoll::SessionEnded {
                reason: "game_session_changed"
            }
        ));
        // Writer A cannot escape terminal state.
        write_lobby(dir.path(), pid_a, start_a, "LOBBY", true);
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(matches!(
            poll,
            LobbyPoll::SessionEnded {
                reason: "game_session_changed"
            }
        ));
        let _ = child_a.kill();
        let _ = child_b.kill();
    }

    /// A changed-session reset must guard BOTH writers: the old bound one
    /// (death never proven) and the verified-live replacement.
    #[test]
    fn changed_session_reset_guards_bound_and_replacement() {
        let dir = tempfile::tempdir().unwrap();
        let mut session = LobbySession::default();
        session.reset_for_launch(1, SystemTime::now());
        let (pid_a, start_a, mut child_a) = spawn_post_baseline_writer();
        write_lobby(dir.path(), pid_a, start_a, "LOBBY", true);
        let LobbyPoll::Snapshot { snapshot, token } = session.poll(dir.path(), SystemTime::now())
        else {
            panic!("expected snapshot");
        };
        session.acknowledge(token, 1, &snapshot).expect("bind A");
        let (pid_b, start_b, mut child_b) = spawn_post_baseline_writer();
        write_lobby(dir.path(), pid_b, start_b, "LOBBY", true);
        assert!(matches!(
            session.poll(dir.path(), SystemTime::now()),
            LobbyPoll::SessionEnded { reason: "game_session_changed" }
        ));
        session.clear_for_reset();
        let guards = session.session_guards();
        assert_eq!(guards.len(), 2, "old bound writer AND replacement guarded");
        assert!(guards.iter().any(|g| g.pid == pid_a));
        assert!(guards.iter().any(|g| g.pid == pid_b));
        assert_eq!(session.terminal_reason(), None, "latch cleared");
        // With no baseline, the next poll is unavailable, not session_ended.
        assert!(matches!(
            session.poll(dir.path(), SystemTime::now()),
            LobbyPoll::Unavailable { .. }
        ));
        let _ = child_a.kill();
        let _ = child_b.kill();
    }

    #[test]
    fn ended_session_reset_leaves_no_guards() {
        let mut session = LobbySession::default();
        session.reset_for_launch(1, SystemTime::now());
        session.latch_terminal_for_test("game_session_ended");
        session.clear_for_reset();
        assert!(session.session_guards().is_empty());
        assert_eq!(session.terminal_reason(), None);
    }

    #[test]
    fn reset_for_launch_clears_stale_guards() {
        let mut session = LobbySession::default();
        session.set_session_guards(vec![WriterProof {
            pid: 1234,
            jvm_start_ms: 1,
            os_birth_ns: 1,
        }]);
        session.reset_for_launch(2, SystemTime::now());
        assert!(session.session_guards().is_empty());
    }

    #[test]
    fn malformed_valid_identity_replacement_is_unavailable_not_terminal() {
        let dir = tempfile::tempdir().unwrap();
        let mut session = LobbySession::default();
        let baseline = SystemTime::now();
        session.reset_for_launch(1, baseline);
        let (pid, start_ms, mut child) = spawn_post_baseline_writer();
        write_lobby(dir.path(), pid, start_ms, "LOBBY", true);
        let poll = session.poll(dir.path(), SystemTime::now());
        let LobbyPoll::Snapshot { snapshot, token } = poll else {
            panic!("expected snapshot");
        };
        session.acknowledge(token, 1, &snapshot).expect("bind");
        // Valid identity but missing required nullable roots.
        let bad = format!(
            "{{\"v\":1,\"seq\":1,\"jvmPid\":{pid},\"jvmStartTimeMs\":{start_ms},\"context\":\"LOBBY\",\"inHypixel\":true}}"
        );
        fs::write(dir.path().join(".cobblify/lobby.json"), bad).unwrap();
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(matches!(poll, LobbyPoll::Unavailable { .. }));
        assert!(session.terminal_reason.is_none());
        let _ = child.kill();
    }

    #[test]
    fn changed_jvm_start_is_session_changed_not_same_writer() {
        let dir = tempfile::tempdir().unwrap();
        let mut session = LobbySession::default();
        let baseline = SystemTime::now();
        session.reset_for_launch(1, baseline);
        let (pid, start_ms, mut child) = spawn_post_baseline_writer();
        write_lobby(dir.path(), pid, start_ms, "LOBBY", true);
        let poll = session.poll(dir.path(), SystemTime::now());
        let LobbyPoll::Snapshot { snapshot, token } = poll else {
            panic!("expected snapshot");
        };
        session.acknowledge(token, 1, &snapshot).expect("bind");
        write_lobby(dir.path(), pid, start_ms + 500, "LOBBY", true);
        let poll = session.poll(dir.path(), SystemTime::now());
        assert!(
            matches!(
                poll,
                LobbyPoll::SessionEnded {
                    reason: "game_session_changed"
                }
            ),
            "expected session_changed, got {poll:?}"
        );
        let _ = child.kill();
    }

    #[test]
    fn preflight_rejects_stale_jvm_start_for_live_pid() {
        let pid = std::process::id();
        let dir = tempfile::tempdir().unwrap();
        write_lobby(dir.path(), pid, 1, "LOBBY", true);
        assert!(!preexisting_writer(dir.path()));
    }

    fn player_json(presence: Option<Value>) -> Value {
        let mut p = serde_json::json!({
            "name": "Alice", "state": "OK", "nicked": false, "realName": null, "rank": "[MVP+]",
            "rankCodes": "§b[MVP§c+§b]", "mode": "Overall",
            "fkdr": 6.8, "wlr": 4.4, "finalKills": 17700, "kd": 3.6, "fkdrTier": 2,
            "cheater": false, "badge": null, "chips": [], "seraphThreat": -1
        });
        if let Some(v) = presence {
            p["presence"] = v;
        }
        p
    }

    fn player_json_v1(presence: Option<Value>) -> Value {
        let mut p = serde_json::json!({
            "name": "Alice", "state": "OK", "nicked": false, "realName": null, "rank": "[MVP+]",
            "fkdr": 6.8, "wlr": 4.4, "finalKills": 17700, "kd": 3.6, "seraphThreat": -1,
            "seraphTags": [], "urchinTags": []
        });
        if let Some(v) = presence {
            p["presence"] = v;
        }
        p
    }

    #[test]
    fn player_presence_is_optional_and_closed() {
        for (valid, mk) in [
            (valid_player_v2 as fn(&Value) -> bool, player_json as fn(Option<Value>) -> Value),
            (valid_player_v1, player_json_v1),
        ] {
            assert!(valid(&mk(None)));
            for ok in ["ACTIVE", "DISCONNECTED", "ELIMINATED", "MISSING"] {
                assert!(valid(&mk(Some(Value::from(ok)))), "{ok}");
            }
            assert!(!valid(&mk(Some(Value::from("DEAD")))));
            assert!(!valid(&mk(Some(Value::from("active")))));
            assert!(!valid(&mk(Some(Value::Null))));
            assert!(!valid(&mk(Some(Value::from(1)))));
        }
        // Shapes do not cross versions.
        assert!(!valid_player_v2(&player_json_v1(None)));
        assert!(!valid_player_v1(&player_json(None)));
    }

    #[test]
    fn incomplete_menu_shape_is_invalid() {
        let value: Value = serde_json::json!({
            "v": 1,
            "seq": 1,
            "jvmPid": 1,
            "jvmStartTimeMs": 1_700_000_000_000i64,
            "context": "MENU",
            "inHypixel": false
        });
        assert!(!validate_snapshot_shape(&value));
    }

    /// The `write_lobby` shape as a value, so a single field can be varied.
    fn snapshot_json(pid: u64) -> Value {
        serde_json::json!({
            "v": 1,
            "seq": 1,
            "jvmPid": pid,
            "jvmStartTimeMs": 1_700_000_000_000i64,
            "context": "LOBBY",
            "inHypixel": true,
            "self": null,
            "mode": null,
            "partyCount": null,
            "yourParty": [],
            "players": [],
            "teams": []
        })
    }

    /// L15: the mod publishes `jvmPid` from a Java `int`, and `lobby-validator.js` caps it
    /// at `2^31 - 1`. This validator accepted anything up to `u32::MAX`, so a snapshot the
    /// frontend refuses could still bind a session here.
    #[test]
    fn a_writer_pid_beyond_the_java_int_range_is_refused() {
        assert!(validate_snapshot_shape(&snapshot_json(2_147_483_647)));
        assert!(!validate_snapshot_shape(&snapshot_json(2_147_483_648)));
        assert!(!validate_snapshot_shape(&snapshot_json(0)));
    }

    /// L15: `lobby-validator.js` rejects a PRESENT `dashboardEligible` that is not a
    /// boolean - `null` included. Absent is fine; the exporter omits it.
    #[test]
    fn a_present_dashboard_eligible_must_be_a_boolean() {
        let with = |v: Value| {
            let mut s = snapshot_json(4242);
            s.as_object_mut()
                .unwrap()
                .insert("dashboardEligible".to_string(), v);
            s
        };
        assert!(
            validate_snapshot_shape(&snapshot_json(4242)),
            "absent is fine"
        );
        assert!(validate_snapshot_shape(&with(Value::Bool(true))));
        assert!(validate_snapshot_shape(&with(Value::Bool(false))));
        assert!(!validate_snapshot_shape(&with(Value::Null)));
        assert!(!validate_snapshot_shape(&with(Value::from("yes"))));
        assert!(!validate_snapshot_shape(&with(Value::from(1))));
    }

    /// A8: the shared fixtures under common/src/test/resources/lobby-contract are the truth
    /// for this validator, the JS validator and the mod's DTO test.
    fn contract_fixtures(sub: &str) -> Vec<(String, Value)> {
        let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../common/src/test/resources/lobby-contract")
            .join(sub);
        let mut out: Vec<(String, Value)> = fs::read_dir(&dir)
            .unwrap_or_else(|e| panic!("fixture dir {}: {e}", dir.display()))
            .map(|e| e.unwrap().path())
            .filter(|p| p.extension().is_some_and(|x| x == "json"))
            .map(|p| {
                let text = fs::read_to_string(&p).unwrap();
                (p.file_name().unwrap().to_string_lossy().into_owned(), serde_json::from_str(&text).unwrap())
            })
            .collect();
        out.sort_by(|a, b| a.0.cmp(&b.0));
        assert!(!out.is_empty(), "no fixtures in {}", dir.display());
        out
    }

    #[test]
    fn every_valid_v2_fixture_is_accepted() {
        for (name, value) in contract_fixtures("valid") {
            assert!(validate_snapshot_shape(&value), "valid/{name} rejected");
            assert_eq!(value.get("v").and_then(|v| v.as_u64()), Some(2), "valid/{name}");
        }
    }

    #[test]
    fn every_invalid_fixture_is_rejected() {
        for (name, value) in contract_fixtures("invalid") {
            assert!(!validate_snapshot_shape(&value), "invalid/{name} accepted");
        }
    }

    #[test]
    fn a_legacy_v1_fixture_still_binds() {
        for (name, value) in contract_fixtures("valid-v1") {
            assert!(validate_snapshot_shape(&value), "valid-v1/{name} rejected");
            assert_eq!(value.get("v").and_then(|v| v.as_u64()), Some(1), "valid-v1/{name}");
        }
    }

    // ── D4d: the exact absence machine ──────────────────────────────────

    fn ms(n: u64) -> Duration {
        Duration::from_millis(n)
    }

    /// Feeds a scripted `(observation, delay-before-it)` sequence and reports
    /// the poll index that latched, if any.
    fn run_machine(script: &[(Observation, u64)]) -> Option<usize> {
        let mut machine = AbsenceMachine::default();
        let base = Instant::now();
        let mut at = base;
        for (index, (observation, delay)) in script.iter().enumerate() {
            at += ms(*delay);
            if machine.observe(*observation, at) {
                return Some(index);
            }
        }
        None
    }

    #[test]
    fn two_consecutive_absences_then_the_grace_latches() {
        use Observation::Absent;
        // A, A (arms), +1.2 s, A -> latch on the third observation.
        assert_eq!(
            run_machine(&[(Absent, 0), (Absent, 250), (Absent, 1200)]),
            Some(2)
        );
        // One millisecond short of the grace is NOT a latch.
        assert_eq!(
            run_machine(&[(Absent, 0), (Absent, 250), (Absent, 1199)]),
            None
        );
    }

    #[test]
    fn a_present_observation_clears_the_absence_streak() {
        use Observation::{Absent, Present};
        assert_eq!(
            run_machine(&[(Absent, 0), (Present, 250), (Absent, 5000)]),
            None,
            "a live writer resets the proof entirely"
        );
    }

    #[test]
    fn an_indeterminate_arms_fresh_at_the_new_streaks_second_absence() {
        use Observation::{Absent, Indeterminate};
        // A, I, A, A: the clock starts at the SECOND A of the new streak,
        // so nothing latches until a further grace elapses.
        assert_eq!(
            run_machine(&[(Absent, 0), (Indeterminate, 250), (Absent, 250), (Absent, 250)]),
            None
        );
        assert_eq!(
            run_machine(&[
                (Absent, 0),
                (Indeterminate, 250),
                (Absent, 250),
                (Absent, 250),
                (Absent, 1200)
            ]),
            Some(4)
        );
    }

    #[test]
    fn an_indeterminate_never_lets_a_stale_clock_survive() {
        use Observation::{Absent, Indeterminate};
        // A, A (arms), I, A, A: the armed clock is discarded, so the 1.2 s
        // that had already elapsed cannot be reused.
        assert_eq!(
            run_machine(&[
                (Absent, 0),
                (Absent, 250),
                (Indeterminate, 1200),
                (Absent, 250),
                (Absent, 250)
            ]),
            None,
            "no stale clock survives an Indeterminate"
        );
    }

    #[test]
    fn indeterminate_alone_never_arms() {
        use Observation::Indeterminate;
        assert_eq!(
            run_machine(&[
                (Indeterminate, 0),
                (Indeterminate, 5000),
                (Indeterminate, 5000)
            ]),
            None
        );
    }

    #[test]
    fn the_absence_streak_saturates_instead_of_wrapping() {
        let mut machine = AbsenceMachine::default();
        let at = Instant::now();
        for _ in 0..300 {
            machine.observe(Observation::Absent, at);
        }
        assert_eq!(machine.streak, u8::MAX);
        assert_eq!(machine.armed_at, Some(at), "armed once, at the second absence");
    }

    // ── D2b: abort evidence ──────────────────────────────────────────────

    #[test]
    fn abort_without_any_evidence_records_an_unproven_abort() {
        let clock = ManualClock::new();
        let baseline = SystemTime::now();
        let mut session = LobbySession::default();
        session.set_clock(clock.clock());
        session.reset_for_launch(1, baseline);
        session.clear_for_abort();
        let record = session.unproven_abort().expect("record stored");
        assert_eq!(record.baseline, baseline);
        assert!(session.session_guards().is_empty());
    }

    #[test]
    fn abort_guards_the_bound_writer_whose_death_was_never_proven() {
        let dir = tempfile::tempdir().unwrap();
        let mut session = LobbySession::default();
        session.reset_for_launch(1, SystemTime::now());
        let (pid, start_ms, mut child) = spawn_post_baseline_writer();
        write_lobby(dir.path(), pid, start_ms, "LOBBY", true);
        let LobbyPoll::Snapshot { snapshot, token } = session.poll(dir.path(), SystemTime::now())
        else { panic!("expected snapshot"); };
        session.acknowledge(token, 1, &snapshot).expect("bind writer");
        session.clear_for_abort();
        let guards = session.session_guards();
        assert_eq!(guards.len(), 1);
        assert_eq!(guards[0].pid, pid);
        assert!(session.unproven_abort().is_none(), "the guarded writer is evidence, not a record");
        let _ = child.kill();
        let _ = child.wait();
    }

    #[test]
    fn a_successful_launch_keeps_the_unproven_abort_record() {
        let clock = ManualClock::new();
        let mut session = LobbySession::default();
        session.set_clock(clock.clock());
        session.reset_for_launch(1, SystemTime::now());
        session.clear_for_abort();
        assert!(session.unproven_abort().is_some());
        session.reset_for_launch(2, SystemTime::now());
        assert!(
            session.unproven_abort().is_some(),
            "only a restart clears the record"
        );
    }
}

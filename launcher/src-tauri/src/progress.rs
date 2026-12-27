//! Stepped launch progress read from the game's log (Fabric's `latest.log` in the Ornithe
//! instance), and the launch's verdict when Cobblify does not load. The stages are cosmetic
//! and fail-soft: every advance is tied to a real milestone line, and the IO layer (in
//! `main.rs` / `launch_watch.rs`) swallows any error into the `prism_fired` baseline rather than
//! surfacing it. This module holds the pure, unit-tested core: line parsing, and the verdict
//! over one poll's facts with the clock passed in.

use std::time::{Duration, SystemTime};

use serde::Serialize;

/// Furthest launch milestone visible in the current session's game log.
/// Ordered low→high; reaching one implies every earlier one is reached too.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug)]
pub enum Milestone {
    /// The launch fired; no milestone line seen yet (or the log is not fresh).
    Fired,
    /// Fabric Loader started.
    Attached,
    /// Fabric listed a non-zero number of mods.
    Discovered,
    /// Cobblify's ready line.
    Mixing,
}

/// Fabric Loader 0.20.1's start line (`Knot.java:130`: "Loading %s %s with Fabric Loader %s").
const FABRIC_START: &str = " with Fabric Loader ";
/// Fabric Loader's mod list header (`FabricLoaderImpl.java:333`: "Loading %d mod%s:%n%s"),
/// followed by one `\t- <id> <version>` line per top-level mod.
const FABRIC_LIST: &str = "Loading ";
/// The Ornithe build's line at OSL's `MinecraftClientEvents.READY` (CONTRACT "Ready log line").
pub const COBBLIFY_READY: &str = "Cobblify ready (ornithe)";

/// N from Fabric's `Loading <N> mod(s):` header line.
fn fabric_list_count(line: &str) -> Option<u64> {
    let (_, rest) = line.split_once(FABRIC_LIST)?;
    let digits = rest.chars().take_while(|c| c.is_ascii_digit()).count();
    let tail = &rest[digits..];
    if digits == 0 || !(tail.starts_with(" mods:") || tail.starts_with(" mod:")) {
        return None;
    }
    Some(rest[..digits].parse().unwrap_or(u64::MAX))
}

/// The Prism (Ornithe) game's `logs/latest.log`: Fabric started (Attached), Fabric listed a
/// non-zero number of mods (Discovered), Cobblify's ready line (Mixing - Fabric does not
/// log mixins at INFO, so the ready line stands in for "Cobblify is applying").
pub fn milestone_from_fabric_log(log: &str) -> Milestone {
    let mut best = Milestone::Fired;
    for line in log.lines() {
        let here = if line.contains(COBBLIFY_READY) {
            Milestone::Mixing
        } else if fabric_list_count(line).is_some_and(|n| n > 0) {
            Milestone::Discovered
        } else if line.contains("Loading Minecraft ") && line.contains(FABRIC_START) {
            Milestone::Attached
        } else {
            continue;
        };
        best = best.max(here);
    }
    best
}

/// Whether Fabric's finished mod list names Cobblify (`bedwarsqol`, top level). `None` until a
/// list has been written whole - a line that is not part of it follows - so a list caught
/// half-flushed is never read as "absent".
pub fn fabric_lists_cobblify(log: &str) -> Option<bool> {
    let mut lines = log.lines();
    while let Some(line) = lines.next() {
        if fabric_list_count(line).is_none() {
            continue;
        }
        let mut listed = false;
        for entry in lines.by_ref() {
            if !(entry.starts_with('\t') || entry.starts_with(' ')) {
                return Some(listed);
            }
            if entry.trim_start().strip_prefix("- ").is_some_and(|rest| {
                rest.split_whitespace().next() == Some("bedwarsqol")
            }) {
                listed = true;
            }
        }
        return None;
    }
    None
}

/// The bar state the UI renders. `stage` is a stable key the frontend maps to
/// its own copy; `percent` is the bar width. `loaded` is the proof that Cobblify
/// loaded in this launch's game (a fresh `lobby.json` from that JVM; it latches) -
/// `settled` is only a quiet log and never implies it; the overlay-off quit waits
/// for `loaded`. `outcome`, once present, ends the launch: the frontend leaves
/// the progress view for that outcome's view.
#[derive(Clone, Serialize)]
pub struct Progress {
    pub stage: &'static str,
    pub percent: u8,
    pub loaded: bool,
    /// No game from this launch yet, CLIENT_WAIT after the click, and Prism still up (an
    /// update or a sign-in in its own window): the bar reads "Waiting for Prism".
    pub waiting: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub outcome: Option<Outcome>,
}

fn stage(stage: &'static str, percent: u8) -> Progress {
    Progress {
        stage,
        percent,
        loaded: false,
        waiting: false,
        outcome: None,
    }
}

/// A Cobblify-made Prism instance's first launch: Prism is downloading Minecraft and the
/// loader (the phase after `prism_fired`, until the game's log appears).
pub fn progress_prism_downloading() -> Progress {
    stage("prism_downloading", 22)
}

/// Map a milestone (plus whether the log has gone quiet after Cobblify's ready line) to the
/// bar state. `settled` is only ever true once that line is in.
pub fn progress_for_prism(milestone: Milestone, settled: bool) -> Progress {
    match milestone {
        Milestone::Fired => stage("prism_fired", 10),
        Milestone::Attached => stage("prism_attached", 35),
        Milestone::Discovered => stage("prism_discovered", 60),
        Milestone::Mixing if settled => stage("prism_settled", 100),
        Milestone::Mixing => stage("prism_mixing", 85),
    }
}

// ── the launch verdict ──────────────────────────────────────────────────────────

/// How a launch ended when it did not end in Cobblify loading.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Outcome {
    /// Minecraft started (or died) without Cobblify loading.
    NotLoaded,
    /// Minecraft died before Cobblify loaded and left a crash file of this launch.
    Crashed,
    /// Prism closed (or never came up) before any game of this launch appeared.
    NotStarted,
}

/// (d) The game JVM has been alive this long with no fresh loader log.
pub const NO_LOADER_LOG_LIMIT: Duration = Duration::from_secs(120);
/// (f) The ceiling: a fresh loader log unchanged this long, and still no `lobby.json`.
pub const QUIET_LOG_CEILING: Duration = Duration::from_secs(120);

/// This launch's game JVM, as one poll saw it.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum GameJvm {
    /// Not identified yet, or nothing can be said this poll.
    NotSeen,
    /// Alive, born at `birth` (the OS's process start time).
    Alive { birth: SystemTime },
    /// Seen, and now proven gone with no replacement.
    Exited,
}

/// The fresh loader log (modified at or after the launch): its text and modification time.
#[derive(Clone, Copy, Debug)]
pub struct LoaderLog<'a> {
    pub text: &'a str,
    pub modified: SystemTime,
}

/// One poll's facts.
#[derive(Clone, Copy, Debug)]
pub struct Facts<'a> {
    pub log: Option<LoaderLog<'a>>,
    pub jvm: GameJvm,
    /// The game left a crash file of this launch (`report::crashed`); it only counts once the
    /// game is gone.
    pub crashed: bool,
    /// A fresh `~/.cobblify/lobby.json` written by this launch's game JVM: Cobblify is in.
    pub loaded: bool,
}

/// The launch's verdict across polls. Loaded and each outcome latch: once Cobblify is in,
/// no later poll can say it did not load, and an outcome never changes. Every timer starts
/// at the loader line's first sighting, the JVM's birth or the log's last change - never at
/// the click, because a first launch downloads for minutes before any of them.
#[derive(Debug, Default)]
pub struct LoadWatch {
    loaded: bool,
    outcome: Option<Outcome>,
}

fn since(earlier: SystemTime, now: SystemTime) -> Duration {
    now.duration_since(earlier).unwrap_or(Duration::ZERO)
}

impl LoadWatch {
    /// Cobblify is known to have loaded in this launch (latched).
    pub fn is_loaded(&self) -> bool {
        self.loaded
    }

    /// Cobblify loaded, or an outcome is decided: nothing more to watch.
    pub fn decided(&self) -> bool {
        self.loaded || self.outcome.is_some()
    }

    /// Ends an undecided launch with `outcome` (latched like every other verdict).
    pub fn end(&mut self, outcome: Outcome) -> Option<Outcome> {
        if !self.decided() {
            self.outcome = Some(outcome);
        }
        self.outcome
    }

    /// Folds one poll's facts in at `now` and returns the outcome, if the launch has one.
    pub fn observe(&mut self, facts: &Facts, now: SystemTime) -> Option<Outcome> {
        if self.loaded {
            return None;
        }
        if self.outcome.is_some() {
            return self.outcome;
        }
        if facts.loaded {
            self.loaded = true;
            return None;
        }
        self.outcome = self.decide(facts, now);
        self.outcome
    }

    fn decide(&mut self, facts: &Facts, now: SystemTime) -> Option<Outcome> {
        // (e) Died before Cobblify loaded.
        if facts.jvm == GameJvm::Exited {
            return Some(if facts.crashed { Outcome::Crashed } else { Outcome::NotLoaded });
        }
        // (a) Fabric's finished mod list has no Cobblify: it will not load, whatever else did.
        // (Listed but broken ends at (e) or (f).)
        if facts.log.is_some_and(|log| fabric_lists_cobblify(log.text) == Some(false)) {
            return Some(Outcome::NotLoaded);
        }
        match (facts.log, facts.jvm) {
            // (d) No loader output from a live game: Fabric never started.
            (None, GameJvm::Alive { birth }) if since(birth, now) >= NO_LOADER_LOG_LIMIT => {
                Some(Outcome::NotLoaded)
            }
            // (f) The ceiling: the loader has gone quiet and Cobblify never reported in (a
            // mod that applied its mixins but never ticks).
            (Some(log), _) if since(log.modified, now) >= QUIET_LOG_CEILING => {
                Some(Outcome::NotLoaded)
            }
            _ => None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Fabric Loader 0.20.1's own lines (verified in its source: `Knot.java:130`
    /// "Loading %s %s with Fabric Loader %s", `FabricLoaderImpl.java:333` "Loading %d mod%s:"
    /// then one `\t- <id> <version>` line per top-level mod), then Cobblify's ready line.
    const FABRIC_RUN: &str = "\
[12:00:00] [main/INFO]: Loading Minecraft 1.8.9 with Fabric Loader 0.20.1
[12:00:01] [main/INFO]: Loading 7 mods:
\t- argentum 1.0.3-beta.8
\t- bedwarsqol 0.19.0
\t- fabricloader 0.20.1
\t- java 25
\t- minecraft 1.8.9
\t- pylon 0.2.8
\t- sarcio 1.2.0-beta.1
[12:00:02] [main/INFO]: SpongePowered MIXIN Subsystem Version=0.8.7 Source=x Service=Knot/Fabric Env=CLIENT
[12:00:20] [Render thread/INFO]: Cobblify ready (ornithe)
";

    #[test]
    fn fabric_signatures_advance_to_cobblifys_ready_line() {
        let attached = "[12:00:00] [main/INFO]: Loading Minecraft 1.8.9 with Fabric Loader 0.20.1\n";
        assert_eq!(milestone_from_fabric_log(""), Milestone::Fired);
        assert_eq!(milestone_from_fabric_log(attached), Milestone::Attached);
        let listed = &FABRIC_RUN[..FABRIC_RUN.find("[12:00:02]").unwrap()];
        assert_eq!(milestone_from_fabric_log(listed), Milestone::Discovered);
        assert_eq!(milestone_from_fabric_log(FABRIC_RUN), Milestone::Mixing);
        assert_eq!(milestone_from_fabric_log("[x] [main/INFO]: Loading 0 mods:\n"), Milestone::Fired);
        // Another loader's start line means nothing: only Fabric's own lines count.
        assert_eq!(
            milestone_from_fabric_log("[12:00:00] [main/INFO]: Loading Minecraft 1.8.9 with Example Loader 1.0\n"),
            Milestone::Fired
        );
        assert!(fabric_lists_cobblify(FABRIC_RUN) == Some(true));
        assert_eq!(progress_for_prism(Milestone::Mixing, true).stage, "prism_settled");
    }

    // ── the launch verdict ─────────────────────────────────────────────────────

    use std::time::{Duration, SystemTime};

    fn t0() -> SystemTime {
        SystemTime::UNIX_EPOCH + Duration::from_secs(1_800_000_000)
    }

    fn at(secs: u64) -> SystemTime {
        t0() + Duration::from_secs(secs)
    }

    fn poll<'a>(text: Option<&'a str>, modified: SystemTime, jvm: GameJvm) -> Facts<'a> {
        Facts {
            log: text.map(|text| LoaderLog { text, modified }),
            jvm,
            crashed: false,
            loaded: false,
        }
    }

    fn alive(birth_secs: u64) -> GameJvm {
        GameJvm::Alive { birth: at(birth_secs) }
    }

    #[test]
    fn a_game_that_left_a_crash_file_crashed_once_it_is_gone() {
        let with = |jvm| Facts { crashed: true, ..poll(None, at(5), jvm) };
        let mut w = LoadWatch::default();
        assert_eq!(w.observe(&with(alive(1)), at(5)), None, "still there");
        assert_eq!(w.observe(&with(GameJvm::NotSeen), at(6)), None, "not known to be gone");
        assert_eq!(w.observe(&with(GameJvm::Exited), at(7)), Some(Outcome::Crashed));
        assert_eq!(w.observe(&poll(None, at(8), GameJvm::Exited), at(8)), Some(Outcome::Crashed), "latched");
        assert_eq!(LoadWatch::default().observe(&poll(None, at(5), GameJvm::Exited), at(5)), Some(Outcome::NotLoaded));
        assert_eq!(serde_json::to_value(Outcome::Crashed).unwrap(), "crashed");
    }

    /// (a) for Prism: Fabric listed its mods - the list finished, a later line follows - and
    /// Cobblify (`bedwarsqol`) is not among them. Decided at once; latched.
    #[test]
    fn a_fabric_game_whose_mod_list_lacks_cobblify_did_not_load() {
        let without = FABRIC_RUN.replace("\t- bedwarsqol 0.19.0\n", "");
        let mut w = LoadWatch::default();
        // A list still being written (no line after it yet) is not decided.
        let cut = &without[..without.find("[12:00:02]").unwrap()];
        assert_eq!(fabric_lists_cobblify(cut), None);
        assert_eq!(w.observe(&poll(Some(cut), at(40), alive(10)), at(40)), None);
        assert_eq!(fabric_lists_cobblify(&without), Some(false));
        assert_eq!(w.observe(&poll(Some(&without), at(41), alive(10)), at(41)), Some(Outcome::NotLoaded));
        let mut loaded = poll(Some(&without), at(41), alive(10));
        loaded.loaded = true;
        assert_eq!(w.observe(&loaded, at(42)), Some(Outcome::NotLoaded));

        // Listed: no verdict from the list; Cobblify's lobby.json decides.
        let mut ok = LoadWatch::default();
        assert_eq!(ok.observe(&poll(Some(FABRIC_RUN), at(40), alive(10)), at(100)), None);
    }

    /// (f) runs from the log's LAST change: a log still being written holds it off.
    #[test]
    fn the_ceiling_restarts_while_the_log_changes() {
        let log = "[12:00:00] [main/INFO]: Loading Minecraft 1.8.9 with Fabric Loader 0.20.1\n";
        let mut w = LoadWatch::default();
        assert_eq!(w.observe(&poll(Some(log), at(100), alive(0)), at(200)), None);
        assert_eq!(w.observe(&poll(Some(log), at(200), alive(0)), at(319)), None);
        assert_eq!(w.observe(&poll(Some(log), at(200), alive(0)), at(320)), Some(Outcome::NotLoaded));
    }

    // ── the verdict's timers on the Prism path (Fabric's log) ───────────────────

    const FABRIC_MIXED: &str = "\
[12:00:00] [main/INFO]: Loading Minecraft 1.8.9 with Fabric Loader 0.20.1
[12:00:15] [Render thread/INFO]: Cobblify ready (ornithe)
";

    #[test]
    fn a_fresh_lobby_json_from_the_prism_game_is_loaded_and_latches() {
        let mut w = LoadWatch::default();
        let mut facts = poll(Some(FABRIC_RUN), at(5), alive(0));
        facts.loaded = true;
        assert_eq!(w.observe(&facts, at(5)), None);
        assert!(w.decided());
        // Nothing later can turn a loaded launch into "didn't load": not an exit, not silence.
        let later = poll(Some("x"), at(5), GameJvm::Exited);
        assert_eq!(w.observe(&later, at(1000)), None);
    }

    /// (d): a live game JVM with no fresh loader log 120 s after its birth: Fabric did not
    /// start. Timed from the birth, not the click.
    #[test]
    fn a_live_prism_game_with_no_loader_log_did_not_load() {
        let mut w = LoadWatch::default();
        // Before the JVM exists (a first launch downloading) nothing runs.
        assert_eq!(w.observe(&poll(None, at(0), GameJvm::NotSeen), at(500)), None);
        assert_eq!(w.observe(&poll(None, at(0), alive(500)), at(619)), None);
        assert_eq!(
            w.observe(&poll(None, at(0), alive(500)), at(620)),
            Some(Outcome::NotLoaded)
        );
    }

    /// (e): the JVM exits before Cobblify loaded, with Fabric's log there.
    #[test]
    fn a_prism_game_that_dies_before_loading_did_not_load() {
        let mut w = LoadWatch::default();
        let log = "[12:00:00] [main/INFO]: Loading Minecraft 1.8.9 with Fabric Loader 0.20.1\n";
        assert_eq!(w.observe(&poll(Some(log), at(2), GameJvm::Exited), at(3)), Some(Outcome::NotLoaded));
        let mut no_log = LoadWatch::default();
        assert_eq!(no_log.observe(&poll(None, at(0), GameJvm::Exited), at(3)), Some(Outcome::NotLoaded));
    }

    /// (f): Cobblify's ready line but no lobby.json - a mod that starts and never ticks.
    /// 120 s after the log last changed.
    #[test]
    fn a_ready_line_without_a_tick_hits_the_ceiling() {
        let mut w = LoadWatch::default();
        assert_eq!(w.observe(&poll(Some(FABRIC_MIXED), at(15), alive(0)), at(16)), None);
        assert_eq!(w.observe(&poll(Some(FABRIC_MIXED), at(15), alive(0)), at(134)), None);
        assert_eq!(
            w.observe(&poll(Some(FABRIC_MIXED), at(15), alive(0)), at(135)),
            Some(Outcome::NotLoaded)
        );
    }

    #[test]
    fn fabric_milestones_take_the_max_regardless_of_line_order() {
        let out_of_order = "\
[12:00:20] [Render thread/INFO]: Cobblify ready (ornithe)
[12:00:01] [main/INFO]: Loading 7 mods:
[12:00:00] [main/INFO]: Loading Minecraft 1.8.9 with Fabric Loader 0.20.1
";
        assert_eq!(milestone_from_fabric_log(out_of_order), Milestone::Mixing);
    }

    #[test]
    fn a_fabric_list_of_zero_mods_is_not_progress() {
        let zero = "\
[12:00:00] [main/INFO]: Loading Minecraft 1.8.9 with Fabric Loader 0.20.1
[12:00:01] [main/INFO]: Loading 0 mods:
";
        assert_eq!(milestone_from_fabric_log(zero), Milestone::Attached);
        assert_eq!(milestone_from_fabric_log("[x] [main/INFO]: Loading 1 mod:\n"), Milestone::Discovered);
        assert_eq!(milestone_from_fabric_log("[x] [main/INFO]: Loading mods:\n"), Milestone::Fired);
    }

    #[test]
    fn the_prism_bar_is_stepped_and_settles_only_once_cobblify_is_ready() {
        assert_eq!(progress_for_prism(Milestone::Fired, false).percent, 10);
        assert_eq!(progress_for_prism(Milestone::Attached, false).percent, 35);
        assert_eq!(progress_for_prism(Milestone::Discovered, false).percent, 60);
        assert_eq!(progress_for_prism(Milestone::Mixing, false).percent, 85);
        assert_eq!(progress_for_prism(Milestone::Mixing, false).stage, "prism_mixing");
        // settled=true only reaches 100 once Cobblify's ready line is in.
        assert_eq!(progress_for_prism(Milestone::Mixing, true).percent, 100);
        assert_eq!(progress_for_prism(Milestone::Mixing, true).stage, "prism_settled");
        // settled has no effect on earlier stages.
        assert_eq!(progress_for_prism(Milestone::Discovered, true).percent, 60);
    }

    #[test]
    fn outcomes_serialize_as_snake_case_and_are_absent_on_plain_progress() {
        assert_eq!(serde_json::to_value(Outcome::NotLoaded).unwrap(), "not_loaded");
        assert_eq!(serde_json::to_value(Outcome::NotStarted).unwrap(), "not_started");
        let plain = serde_json::to_value(progress_for_prism(Milestone::Fired, false)).unwrap();
        assert!(plain.get("outcome").is_none());
        let mut ended = progress_for_prism(Milestone::Mixing, false);
        ended.outcome = Some(Outcome::NotLoaded);
        assert_eq!(serde_json::to_value(ended).unwrap()["outcome"], "not_loaded");
        let dl = progress_prism_downloading();
        assert_eq!((dl.stage, dl.percent), ("prism_downloading", 22));
    }
}

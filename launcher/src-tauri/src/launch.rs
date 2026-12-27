//! Launch routes, preflight, and native dispatch.

use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::SystemTime;

use serde::Serialize;

use crate::lobby::preexisting_writer;
use crate::accounts::{self, Who};
use crate::preferences::{LaunchChoices, LaunchPreferencesView, LockedPrefs};

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LaunchOutcome {
    pub use_external_overlay: bool,
    pub action: LaunchAction,
}

#[derive(Debug, Clone, Copy, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum LaunchAction {
    /// Prism was asked to launch the instance.
    GameLaunchRequested,
}

#[derive(Debug, Clone, Serialize)]
#[serde(tag = "status", rename_all = "snake_case")]
pub enum LaunchReply {
    Launched {
        outcome: LaunchOutcome,
        generation: u64,
    },
    PreexistingGame {
        preferences: LaunchPreferencesView,
    },
    Rejected {
        code: &'static str,
        #[serde(skip_serializing_if = "Option::is_none")]
        preferences: Option<LaunchPreferencesView>,
        #[serde(skip_serializing_if = "Option::is_none")]
        message: Option<String>,
    },
}

/// Internal launch result carrying the pre-dispatch freshness baseline.
pub struct LaunchAttempt {
    pub reply: LaunchReply,
    /// What was started; `None` when nothing was.
    pub started: Option<Started>,
}

/// What a launch leaves for later: when it began, and the names a report about it must not hold.
/// No `Debug`: nothing may print them.
#[derive(Clone)]
pub struct Started {
    pub baseline: SystemTime,
    /// `accounts::own_words` as the launch read them; `None` when it could not.
    pub own: Option<Vec<String>>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LaunchKind {
    Prism,
}

pub struct DispatchResult {
    pub started: Started,
    pub outcome: LaunchOutcome,
}

/// What a launch was asked to be.
pub struct Ask<'a> {
    pub use_external_overlay: bool,
    /// The account the window shows; `None` when it shows nobody.
    pub expected_account: Option<&'a str>,
    pub choices: &'a LaunchChoices,
}

/// Why nothing was started: a code the window knows, and a message where the code is general.
#[derive(Debug, PartialEq, Eq)]
pub struct Refusal {
    pub code: &'static str,
    pub message: Option<String>,
}

impl Refusal {
    fn of(code: &'static str) -> Self {
        Refusal { code, message: None }
    }
}

impl From<String> for Refusal {
    fn from(message: String) -> Self {
        Refusal { code: "native_launch_error", message: Some(message) }
    }
}

impl From<&str> for Refusal {
    fn from(message: &str) -> Self {
        message.to_string().into()
    }
}

/// Where Prism is, injected so that a test never meets the real one.
pub(crate) struct Prism<'a> {
    /// The Prism that holds this instance (Windows can have several, each with its own data).
    pub exe_for: &'a dyn Fn(&Path) -> PathBuf,
    /// That Prism's data folder, with its accounts.
    pub data_for: &'a dyn Fn(&Path) -> PathBuf,
}

pub fn dispatch(home: &Path, kind: LaunchKind, ask: &Ask) -> Result<DispatchResult, Refusal> {
    match kind {
        LaunchKind::Prism => dispatch_prism_with(
            home,
            ask,
            &Prism { exe_for: &|root| crate::prism::prism_exe_for(Some(root)), data_for: &|root| crate::prism::data_for(Some(root)) },
            &mut |cmd| {
                cmd.spawn()
                    .map(|_| ())
                    .map_err(|e| format!("Cannot start Prism Launcher: {e}"))
            },
        ),
    }
}

/// The whole dispatch with Prism's places and the process start injected, so a test can drive
/// it without ever starting a real Prism.
///
/// Who plays and the memory are settled right before the start, from the files as they are
/// now. If either cannot be, nothing starts: never another account, never another amount.
pub(crate) fn dispatch_prism_with(
    home: &Path,
    ask: &Ask,
    prism: &Prism,
    spawn: &mut dyn FnMut(&mut Command) -> Result<(), String>,
) -> Result<DispatchResult, Refusal> {
    let saved = crate::ornithe::load_target(home).ok_or("Set up Prism before launching.")?;
    let root = crate::ornithe::revalidate(&saved)
        .ok_or("Cobblify's Prism instance changed - set up Prism again.")?;
    let instance_id = root
        .file_name()
        .and_then(|n| n.to_str())
        .filter(|n| !n.is_empty())
        .ok_or("Cannot determine the Prism instance id.")?;

    let exe = (prism.exe_for)(&root);
    if !exe.is_file() {
        return Err("Prism Launcher is not installed in its standard location.".into());
    }

    if let Some(gb) = ask.choices.memory_gb {
        // The reason names a folder; the window only says that it could not be set.
        crate::game_settings::apply_memory(&root, gb).map_err(|_| Refusal::of("settings_not_written"))?;
    }

    let read = accounts::read(&(prism.data_for)(&root));
    let (id, profile) = match accounts::who(&read, ask.choices.account.as_deref()) {
        Who::Account { id, profile } => (Some(id), profile),
        Who::Prism => (None, None),
        Who::Gone => return Err(Refusal::of("account_gone")),
        Who::Unreadable => return Err(Refusal::of("accounts_unreadable")),
    };
    if id.as_deref() != ask.expected_account {
        return Err(Refusal::of("account_changed"));
    }

    let baseline = SystemTime::now();
    let mut cmd = Command::new(&exe);
    cmd.args(prism_launch_args(instance_id, profile.as_deref()));
    spawn(&mut cmd)?;
    Ok(DispatchResult {
        started: Started { baseline, own: accounts::own_words(&read) },
        outcome: LaunchOutcome {
            use_external_overlay: ask.use_external_overlay,
            action: LaunchAction::GameLaunchRequested,
        },
    })
}

/// Prism argv shape - one helper for production dispatch and tests. `profile` is the account's
/// name, for this launch only: Prism's own default stays. Never a `--server`: the player joins
/// Hypixel themselves.
pub fn prism_launch_args(instance_id: &str, profile: Option<&str>) -> Vec<String> {
    let mut args = vec!["--launch".to_string(), instance_id.to_string()];
    if let Some(name) = profile {
        args.extend(["--profile".to_string(), name.to_string()]);
    }
    args
}

pub fn launch_with_preflight(
    home: &Path,
    kind: LaunchKind,
    expected_use_external_overlay: bool,
    expected_account: Option<&str>,
    generation: u64,
) -> LaunchAttempt {
    launch_with_preflight_using(home, kind, expected_use_external_overlay, expected_account, generation, &mut dispatch)
}

/// `launch_with_preflight` with the dispatch injected (tests: `dispatch_prism_with`).
pub(crate) fn launch_with_preflight_using(
    home: &Path,
    kind: LaunchKind,
    expected_use_external_overlay: bool,
    expected_account: Option<&str>,
    generation: u64,
    dispatcher: &mut dyn FnMut(&Path, LaunchKind, &Ask) -> Result<DispatchResult, Refusal>,
) -> LaunchAttempt {
    let locked = match LockedPrefs::acquire(home) {
        Ok(l) => l,
        Err(e) => {
            return LaunchAttempt {
                reply: LaunchReply::Rejected {
                    code: "preference_error",
                    preferences: None,
                    message: Some(format!("{e:?}")),
                },
                started: None,
            };
        }
    };
    let prefs = locked.read_view();
    let (strict_overlay, choices) = match locked.read_strict().and_then(|v| Ok((v, locked.read_choices()?))) {
        Ok(read) => read,
        Err(msg) => {
            return LaunchAttempt {
                reply: LaunchReply::Rejected {
                    code: "preference_error",
                    preferences: Some(prefs.clone()),
                    message: Some(msg),
                },
                started: None,
            };
        }
    };
    if strict_overlay != expected_use_external_overlay {
        return LaunchAttempt {
            reply: LaunchReply::Rejected {
                code: "stale_preference",
                preferences: Some(prefs),
                message: None,
            },
            started: None,
        };
    }
    if preexisting_writer(home) {
        return LaunchAttempt {
            reply: LaunchReply::PreexistingGame { preferences: prefs },
            started: None,
        };
    }
    let ask = Ask { use_external_overlay: strict_overlay, expected_account, choices: &choices };
    match dispatcher(home, kind, &ask) {
        Ok(result) => LaunchAttempt {
            reply: LaunchReply::Launched {
                outcome: result.outcome,
                generation,
            },
            started: Some(result.started),
        },
        Err(refusal) => LaunchAttempt {
            reply: LaunchReply::Rejected {
                code: refusal.code,
                preferences: Some(prefs),
                message: refusal.message,
            },
            started: None,
        },
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn launch_reply_serializes_snake_case_tags() {
        use crate::preferences::{LaunchPreferencesView, PreferenceHealth};
        let pre = serde_json::to_value(LaunchReply::PreexistingGame {
            preferences: LaunchPreferencesView {
                use_external_overlay: true,
                health: PreferenceHealth::Valid,
                diagnostic: None,
            },
        })
        .unwrap();
        assert_eq!(pre["status"], "preexisting_game");
        assert_eq!(pre["preferences"]["useExternalOverlay"], true);
        assert!(pre["preferences"].get("autoJoinHypixel").is_none(), "no auto-join on the wire");
        let rejected = serde_json::to_value(LaunchReply::Rejected {
            code: "busy",
            preferences: None,
            message: None,
        })
        .unwrap();
        assert_eq!(rejected["status"], "rejected");
    }

    /// No auto-join: a Prism launch never carries `--server`.
    #[test]
    fn prism_launch_args_never_carry_a_server() {
        assert_eq!(prism_launch_args("instance-1", None), vec!["--launch", "instance-1"]);
        assert_eq!(prism_launch_args("instance-1", Some("--server x")), vec!["--launch", "instance-1", "--profile", "--server x"]);
    }

    const A: &str = "0123456789abcdef0123456789abcdef";
    const B: &str = "fedcba9876543210fedcba9876543210";

    /// A home with a set-up instance and a made-up Prism; `launch` never starts anything.
    struct Rig {
        dir: tempfile::TempDir,
        root: PathBuf,
        cfg: String,
    }

    impl Rig {
        fn new() -> Rig {
            let dir = tempfile::tempdir().unwrap();
            let instances = dir.path().join("prism/instances");
            std::fs::create_dir_all(&instances).unwrap();
            let made = crate::ornithe::make_instance(&instances).unwrap();
            let root = instances.join("cob");
            std::fs::rename(made, &root).unwrap();
            let target = crate::ornithe::Target { instance: root.display().to_string(), pins: String::new(), first_launch_pending: false };
            crate::ornithe::save_target(dir.path(), &target).unwrap();
            std::fs::write(dir.path().join("prism.exe"), b"").unwrap();
            let cfg = std::fs::read_to_string(root.join("instance.cfg")).unwrap();
            Rig { dir, root, cfg }
        }
        fn home(&self) -> &Path {
            self.dir.path()
        }
        fn accounts(&self, list: &[(&str, &str, bool)]) {
            let all: Vec<String> = list
                .iter()
                .map(|(id, name, active)| format!(r#"{{"type":"MSA","active":{active},"profile":{{"id":"{id}","name":"{name}"}},"entitlement":{{"ownsMinecraft":true}}}}"#))
                .collect();
            self.accounts_file(&format!(r#"{{"formatVersion":3,"accounts":[{}]}}"#, all.join(",")));
        }
        fn accounts_file(&self, text: &str) {
            std::fs::write(self.home().join("prism/accounts.json"), text).unwrap();
        }
        fn cfg_now(&self) -> String {
            std::fs::read_to_string(self.root.join("instance.cfg")).unwrap()
        }
        /// The attempt, and the arguments of what it started.
        fn attempt(&self, expected: Option<&str>) -> (LaunchAttempt, Option<Vec<String>>) {
            let mut started = None;
            let exe = self.home().join("prism.exe");
            let data = self.home().join("prism");
            let attempt = launch_with_preflight_using(self.home(), LaunchKind::Prism, true, expected, 1, &mut |home, _, ask| {
                dispatch_prism_with(home, ask, &Prism { exe_for: &|_| exe.clone(), data_for: &|_| data.clone() }, &mut |cmd| {
                    started = Some(cmd.get_args().map(|a| a.to_string_lossy().into_owned()).collect());
                    Ok(())
                })
            });
            (attempt, started)
        }
        /// What was started, or the refusal's code.
        fn launch(&self, expected: Option<&str>) -> Result<Vec<String>, &'static str> {
            let (attempt, started) = self.attempt(expected);
            match attempt.reply {
                LaunchReply::Launched { .. } => Ok(started.expect("started")),
                LaunchReply::Rejected { code, .. } => {
                    assert!(started.is_none() && attempt.started.is_none(), "refused, yet something started");
                    Err(code)
                }
                other => panic!("{other:?}"),
            }
        }
    }

    /// The table of PLAN section 1, never picked.
    #[test]
    fn never_picked_starts_as_the_active_account_or_as_before() {
        let rig = Rig::new();
        assert_eq!(rig.launch(None).unwrap(), ["--launch", "cob"], "no account file");
        rig.accounts(&[]);
        assert_eq!(rig.launch(None).unwrap(), ["--launch", "cob"], "nobody signed in");
        rig.accounts_file("{");
        assert_eq!(rig.launch(None).unwrap(), ["--launch", "cob"], "unreadable");
        rig.accounts_file(r#"{"formatVersion":9,"accounts":[]}"#);
        assert_eq!(rig.launch(None).unwrap(), ["--launch", "cob"], "a format we do not know");
        rig.accounts(&[(A, "One", false), (B, "Two", true)]);
        assert_eq!(rig.launch(Some(B)).unwrap(), ["--launch", "cob", "--profile", "Two"]);
        rig.accounts(&[(A, "One", false), (B, "Two", false)]);
        assert_eq!(rig.launch(Some(A)).unwrap(), ["--launch", "cob", "--profile", "One"]);
        assert_eq!(rig.cfg_now(), rig.cfg, "no choice, so nothing was written for the player");
    }

    /// ... and picked: only a pick found in the file starts anything.
    #[test]
    fn a_pick_starts_as_itself_or_not_at_all() {
        let rig = Rig::new();
        crate::preferences::set_account(rig.home(), B).unwrap();
        assert_eq!(rig.launch(Some(B)), Err("account_gone"), "no account file");
        rig.accounts(&[]);
        assert_eq!(rig.launch(Some(B)), Err("account_gone"), "nobody signed in");
        rig.accounts(&[(A, "One", true)]);
        assert_eq!(rig.launch(Some(B)), Err("account_gone"));
        rig.accounts(&[(A, "Two", true), (B, "Two", false)]);
        assert_eq!(rig.launch(Some(B)), Err("account_gone"), "Prism would take the first with that name");
        for broken in ["{", "", r#"{"formatVersion":9,"accounts":[]}"#] {
            rig.accounts_file(broken);
            assert_eq!(rig.launch(Some(B)), Err("accounts_unreadable"), "{broken:?}");
        }
        rig.accounts(&[(A, "One", true), (B, "New Name", false)]);
        assert_eq!(rig.launch(Some(B)).unwrap(), ["--launch", "cob", "--profile", "New Name"]);
    }

    /// Review code-1 B1: a report names nobody, whatever happened to the accounts since.
    #[test]
    fn a_launch_remembers_the_names_for_its_report() {
        let rig = Rig::new();
        rig.accounts(&[(A, "WoolBridger", true), (B, "Two", false)]);
        let started = rig.attempt(Some(A)).0.started.unwrap();
        for (after, gone) in [(r#"{"formatVersion":3,"accounts":[]}"#, "removed"), ("{", "unreadable")] {
            rig.accounts_file(after);
            let now = accounts::own_words(&accounts::read(&rig.home().join("prism")));
            let own = accounts::ever_own(started.own.clone(), now).unwrap();
            assert!([A, B, "WoolBridger", "Two"].iter().all(|w| own.iter().any(|o| o == w)), "{gone}");
        }
        rig.accounts_file("{");
        let started = rig.attempt(None).0.started.unwrap();
        assert!(accounts::ever_own(started.own.clone(), None).is_none(), "never read: no report");
        assert_eq!(accounts::ever_own(started.own, Some(vec!["Later".into()])).unwrap(), ["Later"]);
    }

    #[test]
    fn another_account_than_the_one_shown_starts_nothing() {
        let rig = Rig::new();
        rig.accounts(&[(A, "One", true), (B, "Two", false)]);
        assert_eq!(rig.launch(Some(B)), Err("account_changed"));
        assert_eq!(rig.launch(None), Err("account_changed"), "the window shows nobody yet");
        rig.accounts_file("{");
        assert_eq!(rig.launch(Some(A)), Err("account_changed"), "Prism would decide, not the face shown");
    }

    #[test]
    fn a_broken_preference_file_is_not_taken_for_nobody_picked() {
        let rig = Rig::new();
        rig.accounts(&[(A, "One", true)]);
        crate::preferences::set_account(rig.home(), B).unwrap();
        std::fs::write(rig.home().join(".cobblify/launcher-preferences.json"), "{").unwrap();
        assert_eq!(rig.launch(Some(A)), Err("preference_error"));
    }

    #[test]
    fn the_chosen_memory_is_written_before_every_launch() {
        let rig = Rig::new();
        crate::preferences::set_memory_gb(rig.home(), 2).unwrap();
        rig.launch(None).unwrap();
        let ours = format!("{}OverrideMemory=true\nMinMemAlloc=512\nMaxMemAlloc=2048\nLowMemWarning=false\n", rig.cfg);
        assert_eq!(rig.cfg_now(), ours);
        std::fs::write(rig.root.join("instance.cfg"), format!("{}MaxMemAlloc=4096\n", rig.cfg)).unwrap();
        rig.launch(None).unwrap();
        assert!(rig.cfg_now().contains("MaxMemAlloc=2048\n") && !rig.cfg_now().contains("4096"));
    }

    /// The game never starts with another amount than the one shown.
    #[cfg(unix)]
    #[test]
    fn memory_that_cannot_be_written_starts_nothing() {
        use std::os::unix::fs::PermissionsExt;
        let rig = Rig::new();
        crate::preferences::set_memory_gb(rig.home(), 2).unwrap();
        let mode = |m| std::fs::set_permissions(&rig.root, std::fs::Permissions::from_mode(m)).unwrap();
        mode(0o555);
        let refused = rig.launch(None);
        mode(0o755);
        assert_eq!(refused, Err("settings_not_written"));
        assert_eq!(rig.cfg_now(), rig.cfg);
    }

    #[test]
    fn game_launch_requested_serializes_snake_case() {
        let v = serde_json::to_value(LaunchAction::GameLaunchRequested).unwrap();
        assert_eq!(v, "game_launch_requested");
    }

    /// Preflight compares the overlay preference against one strict locked
    /// read: a mismatch rejects stale_preference and returns the confirmed
    /// value for resynchronization. The stored 0.17 auto-join key, whatever
    /// it holds, plays no part.
    #[test]
    fn preflight_rejects_a_stale_overlay_and_ignores_the_stored_auto_join_key() {
        let home = tempfile::tempdir().unwrap().into_path();
        let dir = crate::preferences::ensure_cobblify_dir(&home).unwrap();
        std::fs::write(
            dir.join("launcher-preferences.json"),
            r#"{"auto_join_hypixel":false,"use_external_overlay":false}"#,
        )
        .unwrap();

        let overlay_stale = launch_with_preflight(&home, LaunchKind::Prism, true, None, 1);
        match overlay_stale.reply {
            LaunchReply::Rejected { code, preferences, .. } => {
                assert_eq!(code, "stale_preference");
                let prefs = preferences.expect("confirmed values returned");
                assert_eq!(prefs.use_external_overlay, false);
                assert_eq!(prefs.health, crate::preferences::PreferenceHealth::Valid);
            }
            other => panic!("expected rejection, got {other:?}"),
        }
    }
}

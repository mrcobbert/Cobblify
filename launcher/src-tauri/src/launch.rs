//! Launch routes, preflight, and native dispatch.

use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::SystemTime;

use serde::Serialize;

use crate::lobby::preexisting_writer;
use crate::preferences::{LaunchPreferencesView, LockedPrefs};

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
    pub baseline: Option<SystemTime>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LaunchKind {
    /// Prism (the wire name is kept).
    Forge,
}

pub struct DispatchResult {
    pub baseline: SystemTime,
    pub outcome: LaunchOutcome,
}

pub fn dispatch(
    home: &Path,
    kind: LaunchKind,
    use_external_overlay: bool,
) -> Result<DispatchResult, String> {
    match kind {
        LaunchKind::Forge => dispatch_forge(home, use_external_overlay),
    }
}

fn dispatch_forge(home: &Path, use_external_overlay: bool) -> Result<DispatchResult, String> {
    dispatch_forge_with(
        home,
        use_external_overlay,
        // The Prism that holds this instance (Windows can have several, each with its own data).
        &|root| crate::prism::prism_exe_for(Some(root)),
        &mut |cmd| {
            cmd.spawn()
                .map(|_| ())
                .map_err(|e| format!("Cannot start Prism Launcher: {e}"))
        },
    )
}

/// `dispatch_forge` with the Prism executable lookup and the process start injected, so a
/// test can drive the whole dispatch without ever starting a real Prism.
pub(crate) fn dispatch_forge_with(
    home: &Path,
    use_external_overlay: bool,
    exe_for: &dyn Fn(&Path) -> PathBuf,
    spawn: &mut dyn FnMut(&mut Command) -> Result<(), String>,
) -> Result<DispatchResult, String> {
    let saved = crate::ornithe::load_target(home).ok_or("Set up Prism before launching.")?;
    let root = crate::ornithe::revalidate(&saved)
        .ok_or("Cobblify's Prism instance changed - set up Prism again.")?;
    let instance_id = root
        .file_name()
        .and_then(|n| n.to_str())
        .filter(|n| !n.is_empty())
        .ok_or("Cannot determine the Prism instance id.")?;

    let exe = exe_for(&root);
    if !exe.is_file() {
        return Err("Prism Launcher is not installed in its standard location.".to_string());
    }

    let baseline = SystemTime::now();
    let mut cmd = Command::new(&exe);
    for arg in forge_launch_args(instance_id) {
        cmd.arg(arg);
    }
    spawn(&mut cmd)?;
    Ok(DispatchResult {
        baseline,
        outcome: LaunchOutcome {
            use_external_overlay,
            action: LaunchAction::GameLaunchRequested,
        },
    })
}

/// Prism argv shape - one helper for production dispatch and tests. Never a
/// `--server`: the player joins Hypixel themselves.
pub fn forge_launch_args(instance_id: &str) -> Vec<String> {
    vec!["--launch".to_string(), instance_id.to_string()]
}

pub fn launch_with_preflight(
    home: &Path,
    kind: LaunchKind,
    expected_use_external_overlay: bool,
    generation: u64,
) -> LaunchAttempt {
    launch_with_preflight_using(home, kind, expected_use_external_overlay, generation, &mut dispatch)
}

/// `launch_with_preflight` with the dispatch injected (tests: `dispatch_forge_with`).
pub(crate) fn launch_with_preflight_using(
    home: &Path,
    kind: LaunchKind,
    expected_use_external_overlay: bool,
    generation: u64,
    dispatcher: &mut dyn FnMut(&Path, LaunchKind, bool) -> Result<DispatchResult, String>,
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
                baseline: None,
            };
        }
    };
    let prefs = locked.read_view();
    let strict_overlay = match locked.read_strict() {
        Ok(v) => v,
        Err(msg) => {
            return LaunchAttempt {
                reply: LaunchReply::Rejected {
                    code: "preference_error",
                    preferences: Some(prefs.clone()),
                    message: Some(msg),
                },
                baseline: None,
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
            baseline: None,
        };
    }
    if preexisting_writer(home) {
        return LaunchAttempt {
            reply: LaunchReply::PreexistingGame { preferences: prefs },
            baseline: None,
        };
    }
    match dispatcher(home, kind, strict_overlay) {
        Ok(result) => LaunchAttempt {
            reply: LaunchReply::Launched {
                outcome: result.outcome,
                generation,
            },
            baseline: Some(result.baseline),
        },
        Err(message) => LaunchAttempt {
            reply: LaunchReply::Rejected {
                code: "native_launch_error",
                preferences: Some(prefs),
                message: Some(message),
            },
            baseline: None,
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
    fn forge_launch_args_never_carry_a_server() {
        let args = forge_launch_args("instance-1");
        assert_eq!(args, vec!["--launch", "instance-1"]);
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

        let overlay_stale = launch_with_preflight(&home, LaunchKind::Forge, true, 1);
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

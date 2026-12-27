//! A8: files that other programs left on a player's machine - an old Prism instance of the
//! retired Cobblify build with its jar, Lunar Client's own `launcher.json` still naming
//! Cobblify's javaagent, and `~/.weave` with its jars - are never read for a decision and never
//! written. Status, a full setup and a launch of Cobblify's Ornithe instance work exactly as on
//! a machine without them, and old entries in Cobblify's own state files cause no action.
//!
//! This is the one test that names those foreign paths (A2 allowlist, P-D11).

use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use sha2::{Digest, Sha256};

use crate::launch::{self, LaunchAction, LaunchKind, LaunchReply};
use crate::setup::tests::{rig, Fake, Rig};
use crate::setup::{self, Snapshot};
use crate::{aggregate, ornithe, parse_launcher_kind, parse_setup_kind, prism, prism_java};
use crate::{prism_status, resources, theme, PrismProbe, Refresh};

/// The retired Prism instance's pack: Minecraft 1.8.9 with Forge.
const OLD_PACK: &[u8] = br#"{"components":[{"uid":"net.minecraft","version":"1.8.9"},{"uid":"net.minecraftforge","version":"11.15.1.2318"}]}"#;

/// Every file under each of `roots`, by path: its size and SHA-256.
fn fingerprint(roots: &[PathBuf]) -> BTreeMap<String, (u64, String)> {
    fn walk(dir: &Path, out: &mut BTreeMap<String, (u64, String)>) {
        let Ok(entries) = fs::read_dir(dir) else { return };
        for entry in entries.flatten() {
            let path = entry.path();
            if path.is_dir() {
                walk(&path, out);
            } else {
                let bytes = fs::read(&path).unwrap();
                let hash: String = Sha256::digest(&bytes).iter().map(|b| format!("{b:02x}")).collect();
                out.insert(path.display().to_string(), (bytes.len() as u64, hash));
            }
        }
    }
    let mut out = BTreeMap::new();
    for root in roots {
        walk(root, &mut out);
    }
    out
}

/// Prism signed in, with its own Java 25: a setup that runs straight through.
fn ready_prism(rig: &Rig) {
    prism::tests::write_accounts(&rig.prism(), prism::tests::SIGNED_IN);
    let java = rig.prism().join("java/java-runtime-epsilon").join(prism_java::JAVA_BIN);
    fs::create_dir_all(java.parent().unwrap()).unwrap();
    fs::write(&java, b"").unwrap();
}

/// The other programs' files: (a) the retired Prism instance with an old Cobblify jar,
/// (b) Lunar Client's `launcher.json` with Cobblify's javaagent, (c) `~/.weave` and its mods.
/// Returns the folders that hold them.
fn other_programs_files(rig: &Rig) -> Vec<PathBuf> {
    let home = rig.home.path();
    let old_instance = rig.prism().join("instances/Hypixel");
    prism::tests::write_instance(&old_instance, OLD_PACK, 1_700_000_000_000);
    let game = old_instance.join("minecraft");
    fs::create_dir_all(game.join("mods")).unwrap();
    fs::create_dir_all(game.join("config")).unwrap();
    fs::write(game.join("mods/Cobblify-1.8.9-forge-0.18.2.jar"), b"old cobblify build").unwrap();
    fs::write(game.join("mods/OptiFine_1.8.9_HD_U_M5.jar"), b"their mod").unwrap();
    fs::write(game.join("options.txt"), "guiScale:2\nkey_of.key.zoom:46\n").unwrap();
    fs::write(game.join("config/cobblify.json"), b"{\"hud\":true}").unwrap();

    let weave = home.join(".weave");
    fs::create_dir_all(weave.join("mods")).unwrap();
    fs::create_dir_all(weave.join("logs")).unwrap();
    fs::write(weave.join("Weave-Loader-Agent-1.3.3.jar"), b"weave agent").unwrap();
    fs::write(weave.join("Cobblify-Guard.jar"), b"cobblify guard").unwrap();
    fs::write(weave.join("mods/Cobblify-Lunar-0.8.1.jar"), b"old cobblify lunar build").unwrap();
    fs::write(weave.join("mods/OtherWeaveMod-1.0.jar"), b"their weave mod").unwrap();
    fs::write(weave.join("logs/latest.log"), "Attached Weave\n").unwrap();

    let settings = home.join(".lunarclient/settings");
    fs::create_dir_all(&settings).unwrap();
    let agent = format!(
        "-Xmx4G -javaagent:{}={}",
        weave.join("Cobblify-Guard.jar").display(),
        "Weave-Loader-Agent-1.3.3.jar"
    );
    fs::write(
        settings.join("launcher.json"),
        serde_json::to_vec_pretty(&serde_json::json!({"settings": {"jvmArgs": agent, "gameProfile": "p-189"}}))
            .unwrap(),
    )
    .unwrap();

    vec![old_instance, weave, home.join(".lunarclient")]
}

/// Cobblify's own state as the retired launchers left it: (d) `launcher-targets.json` with the
/// old `forge` target and no `ornithe` one, (e) `launcher-preferences.json` with
/// `quit_lunar_after_launch`. Returns the old target entry.
fn old_cobblify_state(rig: &Rig) -> serde_json::Value {
    let dir = rig.home.path().join(".cobblify");
    fs::create_dir_all(&dir).unwrap();
    let forge = serde_json::json!({
        "game_dir": rig.prism().join("instances/Hypixel/minecraft").display().to_string(),
        "validated_by": "marker",
        "marker": "mmc-pack.json",
        "made": false
    });
    fs::write(
        dir.join("launcher-targets.json"),
        serde_json::to_vec_pretty(&serde_json::json!({"forge": forge, "made_pending": null})).unwrap(),
    )
    .unwrap();
    fs::write(
        dir.join("launcher-preferences.json"),
        r#"{"auto_join_hypixel":true,"use_external_overlay":true,"quit_lunar_after_launch":true,"auto_update_enabled":true,"auto_update_prompted":true}"#,
    )
    .unwrap();
    forge
}

/// What the home's status says before anything else ran: (state, issue, message, set up).
fn status_of(rig: &Rig) -> (&'static str, Option<&'static str>, String, bool, &'static str, String) {
    let jar = resources::verify(rig.bundle.path()).unwrap().ornithe;
    let game = |_: &Path| setup::GameScan { running: false, complete: true };
    let probe = PrismProbe { installed: true, os: ornithe::Os::Mac, pins: &[], game: &game };
    let target = prism_status(&jar, rig.home.path(), Refresh::Write, &probe);
    let fact = (target.state, target.issue, target.message.clone(), target.set_up);
    let app = aggregate(Some("0.8.1".into()), target);
    (fact.0, fact.1, fact.2, fact.3, app.state, app.message)
}

/// A launch of the saved instance, preflight included, up to the process start (recorded,
/// never run): the reply, and the program and arguments Prism would have been started with.
fn launch_of(rig: &Rig) -> (LaunchReply, Option<(PathBuf, Vec<String>)>) {
    let exe = rig.home.path().join("fake-prism-exe");
    fs::write(&exe, b"").unwrap();
    let started = Arc::new(Mutex::new(None));
    let record = Arc::clone(&started);
    let attempt = launch::launch_with_preflight_using(
        rig.home.path(),
        LaunchKind::Prism,
        true,
        None,
        1,
        &mut |home, kind, ask| {
            assert_eq!(kind, LaunchKind::Prism);
            let prism = launch::Prism { exe_for: &|_root| exe.clone(), data_for: &|_root| rig.prism() };
            launch::dispatch_prism_with(home, ask, &prism, &mut |cmd| {
                let args = cmd.get_args().map(|a| a.to_string_lossy().into_owned()).collect();
                *record.lock().unwrap() = Some((PathBuf::from(cmd.get_program()), args));
                Ok(())
            })
        },
    );
    let started = started.lock().unwrap().clone();
    (attempt.reply, started)
}

/// Status, setup and launch on `rig`, as the player would go through them.
struct Run {
    before_setup: (&'static str, Option<&'static str>, String, bool, &'static str, String),
    events: Vec<Snapshot>,
    after_setup: (&'static str, Option<&'static str>, String, bool, &'static str, String),
    launch: (LaunchReply, Option<(PathBuf, Vec<String>)>),
}

fn go_through(rig: &Rig) -> Run {
    let before_setup = status_of(rig);
    assert_eq!(rig.run(&Fake::new(), setup::Kind::Prism), setup::Outcome::Done);
    let events = rig.events();
    let after_setup = status_of(rig);
    let launch = launch_of(rig);
    Run { before_setup, events, after_setup, launch }
}

#[test]
fn leftover_files_from_other_clients_are_never_touched() {
    // A home with the other programs' files and Cobblify's old state entries ...
    let with = rig();
    ready_prism(&with);
    let foreign = other_programs_files(&with);
    let old_target = old_cobblify_state(&with);
    let before = fingerprint(&foreign);
    assert!(before.len() >= 11, "the fixture holds every kind of file: {before:?}");

    // ... and the same home without the old state entries.
    let without = rig();
    ready_prism(&without);
    other_programs_files(&without);

    let a = go_through(&with);
    let b = go_through(&without);

    // Every file of another program is still there, byte for byte.
    assert_eq!(fingerprint(&foreign), before, "no file of another program was changed, added or removed");

    // The old entries cause no action: status, setup and launch are the same as without them.
    assert_eq!(a.before_setup, b.before_setup, "status before setup");
    assert_eq!(
        (a.before_setup.0, a.before_setup.1, a.before_setup.2.as_str(), a.before_setup.3),
        ("absent", None, "Set up Prism.", false),
        "the old target is not a set-up Prism"
    );
    assert_eq!(a.events, b.events, "the setup run, snapshot for snapshot");
    assert_eq!(a.after_setup, b.after_setup, "status after setup");
    assert_eq!(a.after_setup.0, "ready");

    let (reply, started) = &a.launch;
    assert!(
        matches!(reply, LaunchReply::Launched { outcome, .. } if matches!(outcome.action, LaunchAction::GameLaunchRequested)),
        "{reply:?}"
    );
    let (program, args) = started.clone().expect("Prism would have been started");
    assert_eq!(program, with.home.path().join("fake-prism-exe"));
    assert_eq!(args, vec!["--launch".to_string(), ornithe::NAME.to_string()], "the Ornithe instance, nothing else");
    assert!(matches!(b.launch.0, LaunchReply::Launched { .. }));
    assert_eq!(b.launch.1.as_ref().map(|(_, args)| args.clone()), Some(args));

    // Setup made and set up Cobblify's own instance, beside the old one.
    let saved = ornithe::load_target(with.home.path()).expect("the Ornithe target is saved");
    assert_eq!(PathBuf::from(&saved.instance), with.prism().join("instances").join(ornithe::NAME));

    // Cobblify's own state may be rewritten; the old entry is only kept as it was.
    let targets: serde_json::Value =
        serde_json::from_slice(&fs::read(with.home.path().join(".cobblify/launcher-targets.json")).unwrap()).unwrap();
    assert_eq!(targets["forge"], old_target);
    let prefs = crate::preferences::launch_preferences(with.home.path()).unwrap();
    assert_eq!(prefs.health, crate::preferences::PreferenceHealth::Valid, "the old preference key never makes the file invalid");

    // The retired client kinds are no command's argument any more.
    assert!(parse_setup_kind("lunar").is_err());
    assert!(parse_launcher_kind("lunar").is_err());
    assert_eq!(theme::config_path("lunar", None), None);
    assert!(parse_setup_kind("forge").is_err());
    assert!(parse_launcher_kind("forge").is_err());
    assert_eq!(theme::config_path("forge", Some("/i/.minecraft")), None);
}

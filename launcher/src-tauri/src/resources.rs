//! Verification of the jar bundled into the app against the injected manifest.
//!
//! The packaging scripts write `manifest.json` next to the jar when they inject the
//! token-baked build. A development build has no manifest and no jar; that is reported as a
//! normal error state, never a panic.
//!
//! Verification is two layers, and the split is load-bearing (PLAN 2.2):
//!
//!   * GLOBAL, fail-closed, aborts everything: unreadable or unparseable manifest, a missing
//!     or unknown key, a declared filename that is not a safe leaf, or a `.jar` in the
//!     directory that the manifest does not declare.
//!   * PER TARGET: the declared jar's own file-exists + SHA-256 check produces its own
//!     `Result`, reported in `Resources` rather than aborting the manifest.
//!
//! Declaration and verification are DIFFERENT steps. A name is *declared* - and so
//! allow-listed by `reject_unexpected_jars` - when it is paired with a non-empty digest
//! and passes the leaf checks. Whether its bytes match that digest is a per-target
//! question. Conflating the two would turn a hash-failed Ornithe jar into an "unexpected"
//! jar and abort globally.

use std::fs;
use std::path::{Component, Path, PathBuf};

use serde::Deserialize;
use sha2::{Digest, Sha256};

/// The wire shape, exactly as the packaging scripts write it: the Ornithe jar, its digest and
/// the mod version, all required. `deny_unknown_fields` rejects anything else, the keys of
/// earlier bundles included (the manifest ships inside the same app as the launcher, so no
/// older bundle is ever read).
#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields)]
struct RawManifest {
    ornithe_jar: String,
    ornithe_sha256: String,
    mod_version: String,
}

/// The declared Ornithe resource: a safe leaf name paired with a non-empty digest. Its
/// existence says nothing about whether the bytes match.
#[derive(Debug, Clone)]
pub struct OrnitheRes {
    pub jar: String,
    pub sha256: String,
}

#[derive(Debug)]
pub struct Manifest {
    pub mod_version: String,
    pub ornithe: OrnitheRes,
}

#[derive(Debug, Clone)]
pub struct OrnitheJar {
    pub src: PathBuf,
    pub name: String,
    pub sha256: String,
}

#[derive(Debug)]
pub struct Resources {
    pub manifest: Manifest,
    /// The jar's own result: `Err` = declared but missing or with the wrong bytes.
    pub ornithe: Result<OrnitheJar, String>,
}

/// What a friend is told when the bundled build is missing, incomplete or tampered with.
/// Every such failure has the same remedy for them - get a clean copy - and none of the
/// internal detail is anything they can act on. A debug build has no non-test reader for
/// it, which is the whole point of the split.
#[cfg_attr(debug_assertions, allow(dead_code))]
const INCOMPLETE_COPY: &str = "This copy is incomplete. Re-download Cobblify.";

/// Debug builds keep the exact path and OS error: that detail is the whole value of the
/// message to whoever is developing or packaging the app.
#[cfg(debug_assertions)]
fn bundle_error(detail: String) -> String {
    detail
}

/// Release builds - the only builds a friend ever runs - get the actionable sentence
/// instead. The detail would name a path on the owner's machine and ask them to "fix" it.
#[cfg(not(debug_assertions))]
fn bundle_error(_detail: String) -> String {
    INCOMPLETE_COPY.to_string()
}

/// Windows keeps a reserved device basename reserved even when it is followed by one or
/// more extensions: `NUL.txt` and `NUL.tar.gz` both address the device, per Microsoft's
/// file-naming documentation. So the comparison is against the text before the FIRST
/// period, not the stem. Enforced on every build host, because a macOS-packaged bundle
/// must not be able to carry a name that becomes a device on a friend's Windows machine.
const RESERVED_DEVICES: [&str; 22] = [
    "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7",
    "COM8", "COM9", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8",
    "LPT9",
];

/// A manifest filename must be ONE safe relative file name. This is a security boundary,
/// not packaging polish: `verify` joins these strings onto the resource directory and
/// opens the result.
///
/// Three independent checks, because none alone is sufficient:
///   1. structural - exactly one `Normal` component, so `a/b.jar`, `..\x.jar`, `/x.jar`,
///      `\\srv\s\x.jar` and the drive-relative `C:payload.jar` are all rejected (a bare
///      `..` or `.` is not `Normal` at all);
///   2. grammar - the same ASCII set `app-inject-lib.sh` already enforces when WRITING
///      the manifest, which admits no separator, no colon and no NTFS stream syntax;
///   3. device - see `RESERVED_DEVICES`.
fn safe_leaf(name: &str) -> Result<(), String> {
    let bad = |why: &str| Err(format!("manifest names {name}, which {why}."));

    let mut components = Path::new(name).components();
    match (components.next(), components.next()) {
        (Some(Component::Normal(_)), None) => {}
        _ => return bad("is not a single plain file name"),
    }

    let stem_ok = name.len() > 4
        && name.ends_with(".jar")
        && name[..name.len() - 4]
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'+' | b'-'))
        && !name[..name.len() - 4].is_empty();
    if !stem_ok {
        return bad("is not an ASCII .jar file name");
    }

    let head = name.split('.').next().unwrap_or("");
    if RESERVED_DEVICES
        .iter()
        .any(|d| head.eq_ignore_ascii_case(d))
    {
        return bad("is a reserved Windows device name");
    }
    Ok(())
}

/// Our releases are named `<prefix>-<major>.<minor>.<patch>.jar` (the Ornithe build:
/// `Cobblify-1.8.9-ornithe-<version>.jar`, CONTRACT "Release jar"); the shape is checked
/// where the name enters the launcher.
fn is_release_jar_name(name: &str) -> bool {
    let Some(stem) = name.strip_suffix(".jar") else {
        return false;
    };
    let Some((prefix, version)) = stem.rsplit_once('-') else {
        return false;
    };
    let parts: Vec<&str> = version.split('.').collect();
    !prefix.is_empty()
        && parts.len() == 3
        && parts
            .iter()
            .all(|p| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()))
}

/// The Ornithe pair: a release-shaped name and a digest, neither empty. Half a record must
/// never be usable: a name without a digest would enter the allow list and never be hashed.
fn fold_ornithe(jar: String, sha256: String) -> Result<OrnitheRes, String> {
    if jar.trim().is_empty() || sha256.trim().is_empty() {
        return Err("manifest declares an empty ornithe_jar or ornithe_sha256.".to_string());
    }
    if !is_release_jar_name(&jar) {
        return Err(format!(
            "manifest declares ornithe_jar {jar}, which is not named <prefix>-<major>.<minor>.<patch>.jar."
        ));
    }
    Ok(OrnitheRes { jar, sha256 })
}

/// Fails closed on anything GLOBAL: a missing manifest, a missing or unknown key, an unsafe
/// name, a half-declared Ornithe pair, or an undeclared jar sitting in the directory. The
/// jar's byte failures are reported inside `Resources`, not here.
pub fn verify(dir: &Path) -> Result<Resources, String> {
    verify_detailed(dir).map_err(bundle_error)
}

fn verify_detailed(dir: &Path) -> Result<Resources, String> {
    let manifest_path = dir.join("manifest.json");
    let raw = fs::read(&manifest_path).map_err(|e| {
        format!(
            "No bundled Cobblify build found ({}: {e}).",
            manifest_path.display()
        )
    })?;
    let raw: RawManifest = serde_json::from_slice(&raw)
        .map_err(|e| format!("{} is not a valid manifest: {e}", manifest_path.display()))?;

    let ornithe = fold_ornithe(raw.ornithe_jar, raw.ornithe_sha256)?;
    safe_leaf(&ornithe.jar)?;

    let manifest = Manifest {
        mod_version: raw.mod_version,
        ornithe,
    };

    // Global: every jar present must be the one this manifest DECLARES. Runs before the
    // hashing, so a declared-but-corrupt jar is never mistaken for a stranger.
    reject_unexpected_jars(dir, &manifest)?;

    let ornithe = verify_ornithe(dir, &manifest.ornithe);

    Ok(Resources { manifest, ornithe })
}

fn verify_ornithe(dir: &Path, f: &OrnitheRes) -> Result<OrnitheJar, String> {
    let src = dir.join(&f.jar);
    check_hash(&src, &f.sha256)?;
    Ok(OrnitheJar {
        src,
        name: f.jar.clone(),
        sha256: f.sha256.clone(),
    })
}

pub fn sha256_file(path: &Path) -> Result<String, String> {
    let bytes = fs::read(path).map_err(|e| format!("Cannot read {}: {e}", path.display()))?;
    Ok(hex(&Sha256::digest(&bytes)))
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().fold(String::new(), |mut acc, b| {
        use std::fmt::Write;
        let _ = write!(acc, "{b:02x}");
        acc
    })
}

fn check_hash(path: &Path, expected: &str) -> Result<(), String> {
    let actual = sha256_file(path)?;
    if actual.eq_ignore_ascii_case(expected) {
        Ok(())
    } else {
        Err(format!(
            "{} does not match the manifest (expected {expected}, found {actual}).",
            path.display()
        ))
    }
}

fn reject_unexpected_jars(dir: &Path, manifest: &Manifest) -> Result<(), String> {
    let entries = fs::read_dir(dir).map_err(|e| format!("Cannot read {}: {e}", dir.display()))?;
    for entry in entries {
        let entry = entry.map_err(|e| format!("Cannot read {}: {e}", dir.display()))?;
        let name = entry.file_name().to_string_lossy().into_owned();
        if !name.ends_with(".jar") {
            continue;
        }
        if name != manifest.ornithe.jar {
            return Err(format!(
                "Unexpected jar {name} in the bundled resources. Refusing to install."
            ));
        }
    }
    Ok(())
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    const ORNITHE: &str = "Cobblify-1.8.9-ornithe-0.8.1.jar";

    fn sha(bytes: &[u8]) -> String {
        hex(&Sha256::digest(bytes))
    }

    /// A manifest with `body` as its JSON object's contents.
    fn write_manifest(dir: &Path, body: &str) {
        fs::write(dir.join("manifest.json"), format!("{{{body}}}")).unwrap();
    }

    /// The bundle the packaging scripts write: the Ornithe jar and its manifest. `pub(crate)`
    /// so the setup and status tests can build a real, verifiable bundle instead of a
    /// hand-made `Resources`.
    pub(crate) fn write_bundle(dir: &Path, ornithe_bytes: &[u8]) {
        fs::write(dir.join(ORNITHE), ornithe_bytes).unwrap();
        write_manifest(
            dir,
            &format!(
                r#""ornithe_jar":"{ORNITHE}","ornithe_sha256":"{}","mod_version":"0.8.1""#,
                sha(ornithe_bytes)
            ),
        );
    }

    // The detail assertions below go through `verify_detailed`, because `verify` deliberately
    // discards that detail in a release build and `cargo test --release` would fail otherwise.

    #[test]
    fn missing_manifest_is_a_clean_error() {
        let dir = tempfile::tempdir().unwrap();
        let err = verify_detailed(dir.path()).unwrap_err();
        assert!(err.contains("No bundled Cobblify build found"), "{err}");
    }

    #[test]
    fn matching_bundle_verifies() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        let res = verify(dir.path()).unwrap();
        assert_eq!(res.manifest.mod_version, "0.8.1");
        let jar = res.ornithe.unwrap();
        assert_eq!(jar.name, ORNITHE);
        assert_eq!(jar.src, dir.path().join(ORNITHE));
    }

    #[test]
    fn hash_mismatch_fails_the_target_not_the_bundle() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        fs::write(dir.path().join(ORNITHE), b"tampered").unwrap();
        let res = verify_detailed(dir.path()).unwrap();
        assert!(res.ornithe.unwrap_err().contains("does not match the manifest"));
    }

    /// Round-4 B2: a DECLARED jar whose bytes are wrong is a per-target failure, never an
    /// "unexpected" jar.
    #[test]
    fn a_declared_but_corrupt_ornithe_jar_is_not_an_unexpected_jar() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        fs::write(dir.path().join(ORNITHE), b"tampered").unwrap();
        // The whole bundle still verifies; only the jar carries the error.
        let res = verify_detailed(dir.path()).expect("must not abort globally");
        assert!(res.ornithe.is_err());
    }

    #[test]
    fn extra_jar_fails_closed() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        fs::write(dir.path().join("Something-Else.jar"), b"x").unwrap();
        let err = verify_detailed(dir.path()).unwrap_err();
        assert!(err.contains("Unexpected jar"), "{err}");
    }

    /// Only the declared Ornithe jar is allowed: another release of it beside it (an
    /// upgrade that left the old one) is unexpected.
    #[test]
    fn an_undeclared_ornithe_jar_is_still_rejected() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        fs::write(dir.path().join("Cobblify-1.8.9-ornithe-0.8.0.jar"), b"older").unwrap();
        let err = verify_detailed(dir.path()).unwrap_err();
        assert!(err.contains("Unexpected jar"), "{err}");
    }

    #[test]
    fn missing_jar_fails_its_own_target() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        fs::remove_file(dir.path().join(ORNITHE)).unwrap();
        let res = verify_detailed(dir.path()).unwrap();
        assert!(res.ornithe.unwrap_err().contains("Cannot read"));
    }

    /// A manifest naming a jar beyond the Ornithe one carries unknown keys, so is refused whole.
    #[test]
    fn a_manifest_with_an_extra_jar_is_refused() {
        let dir = tempfile::tempdir().unwrap();
        fs::write(dir.path().join(ORNITHE), b"ornithe").unwrap();
        write_manifest(
            dir.path(),
            &format!(
                r#""ornithe_jar":"{ORNITHE}","ornithe_sha256":"{}","mod_version":"0.8.1","extra_jar":"Cobblify-1.8.9-extra-0.8.1.jar","extra_sha256":"ff""#,
                sha(b"ornithe")
            ),
        );
        let err = verify_detailed(dir.path()).unwrap_err();
        assert!(err.contains("extra_jar"), "{err}");
    }

    /// The mod and agent keys of earlier bundles are gone too: a manifest still carrying them
    /// is refused whole, and one carrying only them (no Ornithe jar) is refused as well.
    #[test]
    fn a_manifest_with_the_old_mod_and_agent_keys_is_refused() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        write_manifest(
            dir.path(),
            &format!(
                r#""ornithe_jar":"{ORNITHE}","ornithe_sha256":"{}","mod_version":"0.8.1","mod_jar":"Mod-0.8.1.jar","agent_jar":"Agent-1.3.3.jar","mod_sha256":"aa","agent_sha256":"bb""#,
                sha(b"ornithe")
            ),
        );
        let err = verify_detailed(dir.path()).unwrap_err();
        assert!(err.contains("not a valid manifest") && err.contains("mod_jar"), "{err}");

        write_manifest(
            dir.path(),
            r#""mod_jar":"Mod-0.8.1.jar","agent_jar":"Agent-1.3.3.jar","mod_version":"0.8.1","mod_sha256":"aa","agent_sha256":"bb""#,
        );
        let err = verify_detailed(dir.path()).unwrap_err();
        assert!(err.contains("not a valid manifest"), "{err}");
    }

    // ── the Ornithe pair invariant (round-1 B2, round-3 I1) ──────────────────────

    /// Both keys are required: a manifest missing either, or with either empty, is refused.
    #[test]
    fn ornithe_pair_is_all_or_nothing() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        for body in [
            r#""ornithe_sha256":"ff","mod_version":"0.8.1""#.to_string(),
            format!(r#""ornithe_jar":"{ORNITHE}","mod_version":"0.8.1""#),
        ] {
            write_manifest(dir.path(), &body);
            let err = verify_detailed(dir.path()).unwrap_err();
            assert!(err.contains("missing field"), "{body}: {err}");
        }
        assert!(fold_ornithe(ORNITHE.into(), "ff".into()).is_ok());
        assert!(fold_ornithe(String::new(), "ff".into()).is_err());
        assert!(fold_ornithe(ORNITHE.into(), String::new()).is_err());
    }

    /// L10: the jar name's release prefix is what the mods-folder checks judge Cobblify jars
    /// by. A name without a dashed version is refused where it enters the launcher.
    #[test]
    fn a_ornithe_jar_without_a_dashed_version_is_refused() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        write_manifest(dir.path(), r#""ornithe_jar":"Cobblify.jar","ornithe_sha256":"ff","mod_version":"0.8.1""#);
        let err = verify_detailed(dir.path()).unwrap_err();
        assert!(
            err.contains("<prefix>-<major>.<minor>.<patch>.jar"),
            "the error must name the rule: {err}"
        );
    }

    #[test]
    fn a_dashed_release_name_is_the_shape_the_manifest_wants() {
        assert!(fold_ornithe(ORNITHE.into(), "ff".into()).is_ok());
        assert!(fold_ornithe("Cobblify-0.8.1.jar".into(), "ff".into()).is_ok());
        // A dash, but no version after it.
        assert!(fold_ornithe("Cobblify-dev.jar".into(), "ff".into()).is_err());
        // A version, but nothing before the dash.
        assert!(fold_ornithe("-0.8.1.jar".into(), "ff".into()).is_err());
        // Two-part versions are not the shape either.
        assert!(fold_ornithe("Cobblify-0.8.jar".into(), "ff".into()).is_err());
    }

    /// An explicit `null` is not a jar: with both keys required, a null on either side (or
    /// both) is refused, never read as "no jar".
    #[test]
    fn explicit_null_ornithe_keys_are_refused() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        for body in [
            r#""ornithe_jar":null,"ornithe_sha256":null,"mod_version":"0.8.1""#.to_string(),
            format!(r#""ornithe_jar":"{ORNITHE}","ornithe_sha256":null,"mod_version":"0.8.1""#),
        ] {
            write_manifest(dir.path(), &body);
            let err = verify_detailed(dir.path()).unwrap_err();
            assert!(err.contains("not a valid manifest"), "{body}: {err}");
        }
    }

    /// A one-sided null pair fails closed (round-3 I1).
    #[test]
    fn a_one_sided_null_ornithe_pair_fails_closed() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        write_manifest(dir.path(), r#""ornithe_jar":null,"ornithe_sha256":"abc","mod_version":"0.8.1""#);
        let err = verify_detailed(dir.path()).unwrap_err();
        assert!(err.contains("not a valid manifest"), "{err}");
    }

    #[test]
    fn an_unknown_manifest_key_still_fails_closed() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        write_manifest(
            dir.path(),
            &format!(
                r#""ornithe_jar":"{ORNITHE}","ornithe_sha256":"{}","mod_version":"0.8.1","surprise":"x""#,
                sha(b"ornithe")
            ),
        );
        let err = verify_detailed(dir.path()).unwrap_err();
        assert!(err.contains("not a valid manifest"), "{err}");
    }

    // ── safe leaf names (round-2 I3, round-4 B1) ───────────────────────────────

    /// These strings are joined onto the resource directory and opened, so this is a
    /// security boundary. Every rejected form here defeats one specific escape.
    #[test]
    fn safe_leaf_rejects_every_path_escape() {
        for bad in [
            "a/b.jar",
            "a\\b.jar",
            "../x.jar",
            "..\\x.jar",
            "/x.jar",
            "\\\\srv\\share\\x.jar",
            // Drive-relative: no separator and no "..", but Windows resolves it against
            // the drive's current directory. This is why the grammar check exists.
            "C:payload.jar",
            "",
            ".",
            "..",
            "x.txt",
            ".jar",
            "spa ce.jar",
            "quo\"te.jar",
        ] {
            assert!(safe_leaf(bad).is_err(), "must reject {bad:?}");
        }
    }

    /// Round-4 B1: a reserved device stays reserved behind ANY number of extensions, so
    /// the comparison is against the text before the FIRST period. Stripping only the
    /// last one would let `NUL.payload.jar` through.
    #[test]
    fn safe_leaf_rejects_windows_devices_including_compound_extensions() {
        for bad in [
            "NUL.jar",
            "nul.jar",
            "con.jar",
            "COM1.jar",
            "Lpt9.jar",
            "aux.jar",
            "PRN.jar",
            "NUL.payload.jar",
            "com1.extra.jar",
        ] {
            assert!(safe_leaf(bad).is_err(), "must reject {bad:?}");
        }
    }

    #[test]
    fn safe_leaf_accepts_the_names_we_actually_ship() {
        // Interior periods are normal for our own names - the device check must split at
        // the first period without rejecting these.
        for good in [
            "Cobblify-1.8.9-ornithe-0.9.0.jar",
            "conform.jar", // starts with "con" but is not "CON"
            "nuls.jar",
        ] {
            assert!(safe_leaf(good).is_ok(), "must accept {good:?}");
        }
    }

    #[test]
    fn an_unsafe_manifest_name_fails_closed_before_any_read() {
        let dir = tempfile::tempdir().unwrap();
        write_bundle(dir.path(), b"ornithe");
        write_manifest(
            dir.path(),
            &format!(r#""ornithe_jar":"../Cobblify-0.8.1.jar","ornithe_sha256":"{}","mod_version":"0.8.1""#, sha(b"ornithe")),
        );
        let err = verify_detailed(dir.path()).unwrap_err();
        assert!(err.contains("single plain file name"), "{err}");
    }

    /// A friend must never be shown a path from the owner's machine, and a developer must
    /// never lose it. Written to pass under both `cargo test` and `cargo test --release`,
    /// so the release branch is actually exercised rather than argued about.
    #[test]
    fn a_release_build_shows_the_friend_facing_message_only() {
        let detail = "/Users/owner/Cobblify.app/Contents/Resources/resources/manifest.json: \
                      No such file or directory (os error 2)"
            .to_string();
        let shown = bundle_error(detail.clone());
        if cfg!(debug_assertions) {
            assert_eq!(shown, detail, "a debug build must keep the exact detail");
        } else {
            assert_eq!(shown, INCOMPLETE_COPY);
            assert!(
                !shown.contains('/'),
                "a release build must not leak a path: {shown}"
            );
            assert!(!shown.contains("os error"), "{shown}");
        }
    }

    /// Not a unit test: launcher/tools/test-injection.sh runs it with `--ignored --exact`
    /// to put the real reader on the resources directory the shell injection wrote, so a
    /// bundle the packaging accepts but the launcher refuses cannot pass that script.
    ///
    /// `COBBLIFY_VERIFY_RESOURCES_DIR` names the directory. `COBBLIFY_VERIFY_EXPECT` is `ok`
    /// (the default: `verify` and the jar's own check both succeed, and the version and jar
    /// name match `COBBLIFY_VERIFY_VERSION` / `COBBLIFY_VERIFY_JAR` when set) or `refused`
    /// (`verify` fails, with `COBBLIFY_VERIFY_ERROR` in the message when set).
    #[test]
    #[ignore = "run by launcher/tools/test-injection.sh with COBBLIFY_VERIFY_RESOURCES_DIR set"]
    fn verifies_the_directory_named_by_env() {
        let dir = std::env::var_os("COBBLIFY_VERIFY_RESOURCES_DIR")
            .expect("COBBLIFY_VERIFY_RESOURCES_DIR must name the injected resources directory");
        let dir = Path::new(&dir);
        let want = |key: &str| std::env::var(key).ok().filter(|v| !v.is_empty());
        match want("COBBLIFY_VERIFY_EXPECT").as_deref().unwrap_or("ok") {
            "ok" => {
                let res = verify(dir)
                    .unwrap_or_else(|e| panic!("the reader refused {}: {e}", dir.display()));
                let jar = res
                    .ornithe
                    .unwrap_or_else(|e| panic!("the reader refused the injected jar: {e}"));
                if let Some(v) = want("COBBLIFY_VERIFY_VERSION") {
                    assert_eq!(res.manifest.mod_version, v);
                }
                if let Some(name) = want("COBBLIFY_VERIFY_JAR") {
                    assert_eq!(jar.name, name);
                }
                assert_eq!(jar.src, dir.join(&jar.name));
                println!(
                    "verified {} at {} (mod_version {})",
                    jar.name,
                    dir.display(),
                    res.manifest.mod_version
                );
            }
            "refused" => {
                let err = match verify(dir) {
                    Ok(res) => panic!("the reader ACCEPTED {}: {res:?}", dir.display()),
                    Err(e) => e,
                };
                if let Some(needle) = want("COBBLIFY_VERIFY_ERROR") {
                    assert!(err.contains(&needle), "expected {needle:?} in: {err}");
                }
                println!("refused {}: {err}", dir.display());
            }
            other => panic!("COBBLIFY_VERIFY_EXPECT must be ok or refused, not {other:?}"),
        }
    }

    /// The whole point of the split: the error a friend actually reaches on a partial
    /// download carries no internal detail in a release build.
    #[test]
    fn a_missing_manifest_reaches_the_friend_facing_message() {
        let dir = tempfile::tempdir().unwrap();
        let err = verify(dir.path()).unwrap_err();
        if cfg!(debug_assertions) {
            assert!(err.contains("No bundled Cobblify build found"), "{err}");
        } else {
            assert_eq!(err, INCOMPLETE_COPY);
        }
    }
}

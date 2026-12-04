//! Atomic, idempotent installation of a verified jar.
//!
//! Unconditional by design on macOS (original TASK.md expected outcome 4): there is no
//! detect-and-skip, so a stale or corrupt install self-heals. Writes go to a temporary file
//! in the SAME directory as the destination, are hash-checked, and only then `rename()`d
//! into place - a running game may be lazily reading classes out of the jar we are
//! replacing, and a truncating write would corrupt it (acceptance criterion 11).
//!
//! Windows exception (Windows-port PLAN Phase 3): `rename()` over a file the running game
//! holds open FAILS on Windows, so a destination whose hash already equals the manifest is
//! skipped - not a blind skip, a hash-verified identity. Any mismatch still takes the full
//! staging path, and a mismatched-but-locked jar still errors, correctly: the game must be
//! closed to update.
//!
//! The install is split into `stage_verified` + `commit` (PLAN 2.6) so a caller can do work
//! BETWEEN the two - `ornithe::place` stages every file first and removes the files they
//! replace before the renames, so a failed stage can never cost the player a file.
//! `Ok(None)` remains WINDOWS-ONLY, because the non-Windows path deliberately stages even
//! over a hash-equal destination so a tampered source is caught (see
//! `corrupt_source_leaves_the_previous_jar_intact`).

use std::fs;
use std::path::{Path, PathBuf};

use crate::resources::sha256_file;

/// A jar copied into place beside its destination and hash-verified, not yet visible under
/// its real name. Dropping one without committing removes the temp file, which is what
/// preserves the old guarantee that a failed install leaves nothing behind.
#[derive(Debug)]
pub struct StagedJar {
    tmp: PathBuf,
    dest: PathBuf,
    committed: bool,
}

impl Drop for StagedJar {
    fn drop(&mut self) {
        if !self.committed {
            // Leave the previous known-good jar in place.
            let _ = fs::remove_file(&self.tmp);
        }
    }
}

fn tmp_for(dest: &Path) -> Result<PathBuf, String> {
    let name = dest
        .file_name()
        .ok_or_else(|| format!("{} has no file name", dest.display()))?
        .to_string_lossy()
        .into_owned();
    Ok(dest.with_file_name(format!(".{name}.cobblify-tmp")))
}

/// Copies `src` beside `dest`, hashes the COPY, and hands back a committable handle.
///
/// `Ok(None)` means no commit is needed because the destination is already byte-identical
/// to what we would write. That case is Windows-only, by design - see the module header.
/// It does NOT mean "there is nothing left to do": the caller still has to clear stale
/// peers in that situation, which is the single most likely real upgrade (PLAN 2.6,
/// round-3 B2).
pub fn stage_verified(
    src: &Path,
    dest: &Path,
    expected_sha256: &str,
) -> Result<Option<StagedJar>, String> {
    let tmp = tmp_for(dest)?;

    // Windows: skip on hash-verified identity (see module doc). The crash-
    // leftover temp is cleared FIRST, and only NotFound is ignored - any
    // other failure (locked, read-only) must surface, or the leftover would
    // become permanent-but-silent behind the skip.
    #[cfg(windows)]
    {
        match fs::remove_file(&tmp) {
            Ok(()) => {}
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
            Err(e) => {
                return Err(format!(
                    "Cannot clear the stale temp file {}: {e}. Delete it, then reopen Cobblify.",
                    tmp.display()
                ))
            }
        }
        if let Ok(actual) = sha256_file(dest) {
            if actual.eq_ignore_ascii_case(expected_sha256) {
                return Ok(None);
            }
        }
    }

    let staged = StagedJar {
        tmp: tmp.clone(),
        dest: dest.to_path_buf(),
        committed: false,
    };

    fs::copy(src, &tmp)
        .map_err(|e| format!("Cannot stage {} at {}: {e}", src.display(), tmp.display()))?;
    let actual = sha256_file(&tmp)?;
    if !actual.eq_ignore_ascii_case(expected_sha256) {
        let name = dest.file_name().unwrap_or_default().to_string_lossy();
        return Err(format!(
            "Staged copy of {name} is corrupt (expected {expected_sha256}, found {actual})."
        ));
    }
    Ok(Some(staged))
}

/// The atomic rename. On failure the `Drop` above clears the temp file.
pub fn commit(mut staged: StagedJar) -> Result<(), String> {
    fs::rename(&staged.tmp, &staged.dest)
        .map_err(|e| format!("Cannot install {}: {e}", staged.dest.display()))?;
    staged.committed = true;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use sha2::{Digest, Sha256};

    fn sha(bytes: &[u8]) -> String {
        Sha256::digest(bytes)
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect()
    }

    // ── the staged install through its user: Cobblify's jar into the Ornithe instance ──

    const JAR: &str = "Cobblify-1.8.9-ornithe-0.8.1.jar";

    /// An instance folder with its game folder, and Cobblify's jar (`bytes`) in a bundle.
    fn ornithe_target(bytes: &[u8]) -> (tempfile::TempDir, PathBuf, PathBuf, crate::ornithe::OrnitheJar) {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path().join("instance");
        fs::create_dir_all(&root).unwrap();
        let game = root.join("minecraft");
        let bundle = dir.path().join("bundle");
        fs::create_dir_all(&bundle).unwrap();
        let jar = crate::ornithe::tests::fake_jar(&bundle, JAR, bytes);
        (dir, root, game, jar)
    }

    fn place_jar(root: &Path, game: &Path, jar: &crate::ornithe::OrnitheJar) -> Result<(), String> {
        crate::ornithe::place(root, game, &[], jar)
    }

    #[test]
    fn installs_the_jar_and_is_idempotent() {
        let (_dir, root, game, jar) = ornithe_target(b"mod");
        place_jar(&root, &game, &jar).unwrap();
        place_jar(&root, &game, &jar).unwrap();

        let mods = game.join("mods");
        assert_eq!(fs::read(mods.join(JAR)).unwrap(), b"mod");
        // No temp files left behind.
        let leftovers: Vec<_> = fs::read_dir(&mods)
            .unwrap()
            .map(|e| e.unwrap().file_name().to_string_lossy().into_owned())
            .filter(|n| n.contains("cobblify-tmp"))
            .collect();
        assert!(leftovers.is_empty(), "{leftovers:?}");
    }

    #[test]
    fn overwrites_a_stale_copy_at_our_name() {
        let (_dir, root, game, jar) = ornithe_target(b"new mod");
        fs::create_dir_all(game.join("mods")).unwrap();
        fs::write(game.join("mods").join(JAR), b"stale").unwrap();

        place_jar(&root, &game, &jar).unwrap();
        assert_eq!(fs::read(game.join("mods").join(JAR)).unwrap(), b"new mod");
    }

    /// Mac semantics: the install is unconditional, so a hash-equal destination plus a
    /// tampered source must still stage, fail the hash, and leave the previous jar. On
    /// Windows the same input legitimately SKIPS (hash-verified identity); the Windows twin
    /// below covers the staging boundary with a non-matching destination instead.
    ///
    /// This is the regression that pins `Ok(None)` to Windows only (round-3 I2).
    #[cfg(not(windows))]
    #[test]
    fn corrupt_source_leaves_the_previous_jar_intact() {
        let (_dir, root, game, jar) = ornithe_target(b"mod");
        place_jar(&root, &game, &jar).unwrap();

        // A bundle whose bytes no longer match the manifest.
        fs::write(&jar.src, b"tampered").unwrap();
        let err = place_jar(&root, &game, &jar).unwrap_err();
        assert!(err.contains("is corrupt"), "{err}");

        assert_eq!(fs::read(game.join("mods").join(JAR)).unwrap(), b"mod");
        assert!(!game.join("mods").join(format!(".{JAR}.cobblify-tmp")).exists());
    }

    #[cfg(windows)]
    #[test]
    fn corrupt_source_with_a_stale_destination_still_errors_and_keeps_it() {
        // The manifest expects "new mod" but the source bytes are tampered; the stale
        // destination cannot hash-match, so staging must run and fail.
        let (_dir, root, game, jar) = ornithe_target(b"new mod");
        fs::write(&jar.src, b"tampered").unwrap();
        fs::create_dir_all(game.join("mods")).unwrap();
        fs::write(game.join("mods").join(JAR), b"stale").unwrap();

        let err = place_jar(&root, &game, &jar).unwrap_err();
        assert!(err.contains("is corrupt"), "{err}");
        assert_eq!(fs::read(game.join("mods").join(JAR)).unwrap(), b"stale");
        assert!(!game.join("mods").join(format!(".{JAR}.cobblify-tmp")).exists());
    }

    #[cfg(windows)]
    #[test]
    fn hash_equal_destination_is_skipped_untouched() {
        let (_dir, root, game, jar) = ornithe_target(b"mod");
        place_jar(&root, &game, &jar).unwrap();

        let dest = game.join("mods").join(JAR);
        let before = fs::metadata(&dest).unwrap().modified().unwrap();
        place_jar(&root, &game, &jar).unwrap();
        assert_eq!(fs::read(&dest).unwrap(), b"mod");
        assert_eq!(
            fs::metadata(&dest).unwrap().modified().unwrap(),
            before,
            "a hash-equal destination must not be rewritten"
        );
    }

    #[cfg(windows)]
    #[test]
    fn removable_crash_leftover_is_cleaned_on_the_skip_path() {
        let (_dir, root, game, jar) = ornithe_target(b"mod");
        place_jar(&root, &game, &jar).unwrap();

        let tmp = game.join("mods").join(format!(".{JAR}.cobblify-tmp"));
        fs::write(&tmp, b"crash leftover").unwrap();
        place_jar(&root, &game, &jar).unwrap();
        assert!(!tmp.exists(), "the leftover must be cleared before the skip");
    }

    #[cfg(windows)]
    #[test]
    fn undeletable_crash_leftover_fails_loudly_not_silently() {
        use std::os::windows::fs::OpenOptionsExt;

        let (_dir, root, game, jar) = ornithe_target(b"mod");
        place_jar(&root, &game, &jar).unwrap();

        let tmp = game.join("mods").join(format!(".{JAR}.cobblify-tmp"));
        fs::write(&tmp, b"crash leftover").unwrap();
        // A read-only attribute no longer blocks deletion (modern Rust uses POSIX delete
        // semantics on Windows 10+ and clears it - measured on the CI runner), so simulate
        // the REAL undeletable case: a handle held open with no share access, like a file
        // another process owns.
        let lock = fs::OpenOptions::new()
            .read(true)
            .share_mode(0)
            .open(&tmp)
            .unwrap();

        let err = place_jar(&root, &game, &jar).unwrap_err();
        assert!(err.contains("cobblify-tmp"), "{err}");
        drop(lock);
    }

    /// A bundle that fails its hash check must not cost the player the jar they already
    /// have: the release it would replace stays.
    #[test]
    fn a_corrupt_bundle_deletes_nothing() {
        let (dir, root, game, _) = ornithe_target(b"new mod");
        let bundle = dir.path().join("bundle");
        let old = crate::ornithe::tests::fake_jar(&bundle, "Cobblify-1.8.9-ornithe-0.8.0.jar", b"previous release");
        place_jar(&root, &game, &old).unwrap();
        let new = crate::ornithe::tests::fake_jar(&bundle, JAR, b"new mod");
        fs::write(&new.src, b"tampered").unwrap();

        let err = place_jar(&root, &game, &new).unwrap_err();

        assert!(err.contains("is corrupt"), "{err}");
        assert_eq!(fs::read(game.join("mods").join(&old.name)).unwrap(), b"previous release");
        assert!(!game.join("mods").join(JAR).exists());
    }

    // ── the split primitive itself (PLAN 2.6, round-3 I2) ──────────────────────

    /// A staged jar that is never committed must leave nothing behind - this is the
    /// guarantee the old combined function gave via its error branch, now carried by
    /// `Drop`.
    #[test]
    fn a_dropped_stage_removes_its_temp_file() {
        let src = tempfile::tempdir().unwrap();
        let dst = tempfile::tempdir().unwrap();
        let s = src.path().join("x.jar");
        fs::write(&s, b"payload").unwrap();
        let dest = dst.path().join("x.jar");

        let tmp = {
            let staged = stage_verified(&s, &dest, &sha(b"payload")).unwrap().unwrap();
            let tmp = staged.tmp.clone();
            assert!(tmp.exists(), "the stage must exist before the drop");
            tmp
        };
        assert!(!tmp.exists(), "dropping without committing must clean up");
        assert!(!dest.exists(), "and must not create the destination");
    }

    #[test]
    fn stage_then_commit_installs_and_clears_the_temp() {
        let src = tempfile::tempdir().unwrap();
        let dst = tempfile::tempdir().unwrap();
        let s = src.path().join("x.jar");
        fs::write(&s, b"payload").unwrap();
        let dest = dst.path().join("x.jar");

        let staged = stage_verified(&s, &dest, &sha(b"payload")).unwrap().unwrap();
        let tmp = staged.tmp.clone();
        commit(staged).unwrap();

        assert_eq!(fs::read(&dest).unwrap(), b"payload");
        assert!(!tmp.exists());
    }

    #[test]
    fn a_corrupt_source_never_yields_a_stage() {
        let src = tempfile::tempdir().unwrap();
        let dst = tempfile::tempdir().unwrap();
        let s = src.path().join("x.jar");
        fs::write(&s, b"tampered").unwrap();
        let dest = dst.path().join("x.jar");

        let err = stage_verified(&s, &dest, &sha(b"payload")).unwrap_err();
        assert!(err.contains("is corrupt"), "{err}");
        assert!(!dest.exists());
        assert!(!dst.path().join(".x.jar.cobblify-tmp").exists());
    }

    /// Round-3 I2: `Ok(None)` is Windows-only. Off Windows a hash-equal destination must
    /// still stage, which is what makes the tampered-source regression above possible.
    #[test]
    fn hash_equal_destination_staging_is_platform_specific() {
        let src = tempfile::tempdir().unwrap();
        let dst = tempfile::tempdir().unwrap();
        let s = src.path().join("x.jar");
        fs::write(&s, b"payload").unwrap();
        let dest = dst.path().join("x.jar");
        fs::write(&dest, b"payload").unwrap();

        let staged = stage_verified(&s, &dest, &sha(b"payload")).unwrap();
        if cfg!(windows) {
            assert!(staged.is_none(), "windows skips a hash-equal destination");
        } else {
            assert!(staged.is_some(), "other platforms always stage");
        }
    }
}

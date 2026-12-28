//! The two game settings the launcher has: memory (Prism's, for Cobblify's instance only) and
//! full screen (the game's own `options.txt`).
//!
//! Memory: nothing is written until the player chooses an amount; until then the window shows
//! what the instance would get anyway. Once chosen, [`apply_memory`] puts four lines into the
//! instance's `instance.cfg` before every launch, because a Prism that is open may have put its
//! own back. Prism's global settings are only read. (Known exception: Prism's own settings
//! window for this instance, if open during a launch, wins for that launch.)
//!
//! Full screen: the `fullscreen:` line is the only truth; the game changes it too (F11), and
//! writes the whole file when it closes, so it is never changed while a game runs.

use std::path::Path;

use serde::Serialize;

use crate::prism;

const GB: u64 = 1024 * 1024 * 1024;
const MIN_GB: u32 = 2;
const MAX_GB: u32 = 8;
/// The recommended amount: Prism's own default, until one real game is measured (gate G5).
const MARK_GB: u32 = 4;
/// ... and on computers with less than 16 GB.
const MARK_SMALL_GB: u32 = 3;
/// What the game starts with; it grows to the chosen amount as it needs to.
const START_MB: u32 = 512;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
pub struct Memory {
    /// What the next launch gets, in whole GB.
    pub gb: u32,
    pub min: u32,
    pub max: u32,
    /// The recommended amount.
    pub mark: u32,
    /// The computer's memory.
    pub total: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct GameSettings {
    pub memory: Memory,
    /// `None` while Cobblify has no instance.
    pub full_screen: Option<bool>,
}

/// The slider for a computer with `bytes` of memory: 2 GB to half of it, 8 GB at most.
fn range(bytes: u64) -> Memory {
    let total = ((bytes + GB / 2) / GB) as u32;
    let max = (total / 2).clamp(MIN_GB, MAX_GB);
    let mark = if total < 16 { MARK_SMALL_GB } else { MARK_GB }.min(max);
    Memory { gb: mark, min: MIN_GB, max, mark, total }
}

/// Prism's own default maximum in MB (`SysInfo.cpp`, `defaultMaxJvmMem`).
fn prism_default_mb(bytes: u64) -> u64 {
    let mib = bytes / (1024 * 1024);
    if mib < 6144 { mib * 2 / 3 } else { 4096 }
}

/// The memory shown: the player's choice, else what Prism would give the instance now.
fn memory(chosen: Option<u32>, bytes: u64, instance: Option<&Path>, prism_data: &Path) -> Memory {
    let range = range(bytes);
    let gb = chosen.map(|gb| gb.clamp(range.min, range.max)).unwrap_or_else(|| {
        let max_of = |ini: &std::collections::HashMap<String, String>| ini.get("MaxMemAlloc").and_then(|v| v.trim().parse::<u64>().ok());
        let own = instance
            .and_then(|root| prism::read_ini(&root.join(prism::INSTANCE_CFG)))
            .filter(|ini| ini.get("OverrideMemory").is_some_and(|v| crate::prism_java::qt_bool(v)))
            .and_then(|ini| max_of(&ini));
        let global = || prism::read_ini(&prism_data.join(prism::GLOBAL_CFG)).and_then(|ini| max_of(&ini));
        let mb = own.or_else(global).unwrap_or_else(|| prism_default_mb(bytes));
        (mb.saturating_add(512) / 1024).clamp(1, 1024) as u32
    });
    Memory { gb, ..range }
}

pub fn view(chosen: Option<u32>, instance: Option<&Path>, prism_data: &Path) -> GameSettings {
    GameSettings {
        memory: memory(chosen, crate::proc::computer_memory(), instance, prism_data),
        full_screen: instance.map(|root| full_screen(&crate::ornithe::game_dir(root))),
    }
}

/// Whether the slider can stand at `gb` on this computer.
pub fn in_range(gb: u32) -> bool {
    let r = range(crate::proc::computer_memory());
    (r.min..=r.max).contains(&gb)
}

/// Gives the instance the chosen amount. Nothing is written when it already has it.
pub fn apply_memory(instance: &Path, chosen: u32) -> Result<(), String> {
    apply_memory_of(instance, chosen, crate::proc::computer_memory())
}

fn apply_memory_of(instance: &Path, chosen: u32, bytes: u64) -> Result<(), String> {
    let range = range(bytes);
    let max = (chosen.clamp(range.min, range.max) * 1024).to_string();
    let min = START_MB.to_string();
    // Without the last line Prism can stop a launch with a question, in a window behind ours.
    let lines = [("OverrideMemory", "true"), ("MinMemAlloc", &min), ("MaxMemAlloc", &max), ("LowMemWarning", "false")];
    let cfg = instance.join(prism::INSTANCE_CFG);
    let now = prism::read_ini(&cfg).ok_or("Cannot read the instance's settings.")?;
    if lines.iter().all(|(k, v)| now.get(*k).map(String::as_str) == Some(*v)) {
        return Ok(());
    }
    prism::set_ini_keys(&cfg, &lines)
}

const OPTIONS: &str = "options.txt";
const FULL_SCREEN: &[u8] = b"fullscreen:";

fn full_screen(game_dir: &Path) -> bool {
    // The game reads the lines in order, so the last one counts.
    std::fs::read(game_dir.join(OPTIONS)).is_ok_and(|all| {
        all.split(|b| *b == b'\n')
            .filter_map(|line| line.strip_prefix(FULL_SCREEN))
            .next_back()
            .is_some_and(|v| v.trim_ascii() == b"true")
    })
}

/// Sets the `fullscreen:` line and no other byte. Without a file one with only that line is
/// made; the game fills in the rest. The caller makes sure that no game runs.
pub fn set_full_screen(game_dir: &Path, on: bool) -> Result<(), String> {
    let path = game_dir.join(OPTIONS);
    let all = match std::fs::read(&path) {
        Ok(all) => all,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            std::fs::create_dir_all(game_dir).map_err(|e| format!("Cannot make the game's folder: {e}"))?;
            Vec::new()
        }
        Err(e) => return Err(format!("Cannot read the game's settings: {e}")),
    };
    let value: &[u8] = if on { b"true" } else { b"false" };
    let mut out = Vec::with_capacity(all.len() + 20);
    let mut found = false;
    for line in all.split_inclusive(|b| *b == b'\n') {
        if line.starts_with(FULL_SCREEN) {
            found = true;
            out.extend_from_slice(FULL_SCREEN);
            out.extend_from_slice(value);
            out.extend_from_slice(ending(line));
        } else {
            out.extend_from_slice(line);
        }
    }
    if !found {
        let crlf = all.windows(2).any(|w| w == b"\r\n");
        let newline: &[u8] = if crlf { b"\r\n" } else { b"\n" };
        let open_end = !all.is_empty() && !all.ends_with(b"\n");
        if open_end {
            out.extend_from_slice(newline);
        }
        out.extend_from_slice(FULL_SCREEN);
        out.extend_from_slice(value);
        if !open_end {
            out.extend_from_slice(newline);
        }
    }
    if out == all {
        return Ok(());
    }
    prism::write_atomic(&path, &out)
}

fn ending(line: &[u8]) -> &[u8] {
    if line.ends_with(b"\r\n") {
        b"\r\n"
    } else if line.ends_with(b"\n") {
        b"\n"
    } else {
        b""
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;

    #[test]
    fn the_slider_goes_to_half_the_memory_and_8_gb_at_most() {
        let of = |gb: u64| {
            let r = range(gb * GB);
            (r.min, r.max, r.mark)
        };
        assert_eq!(of(4), (2, 2, 2));
        assert_eq!(of(8), (2, 4, 3));
        assert_eq!(of(16), (2, 8, 4));
        assert_eq!(of(64), (2, 8, 4));
        // Windows counts a little less than what is built in.
        assert_eq!(range(16 * GB - 200 * 1024 * 1024).total, 16);
        assert_eq!(of(0), (2, 2, 2));
    }

    #[test]
    fn until_a_choice_it_shows_what_prism_would_give() {
        let data = tempfile::tempdir().unwrap();
        let root = data.path().join("instances/x");
        fs::create_dir_all(&root).unwrap();
        let shown = |chosen, gb: u64| memory(chosen, gb * GB, Some(&root), data.path()).gb;
        assert_eq!(shown(None, 16), 4, "Prism's default");
        assert_eq!(memory(None, 5 * GB, None, data.path()).gb, 3, "two thirds under 6 GB");
        fs::write(data.path().join(prism::GLOBAL_CFG), "[General]\nMaxMemAlloc=6144\n").unwrap();
        assert_eq!(shown(None, 16), 6);
        fs::write(root.join(prism::INSTANCE_CFG), "[General]\nOverrideMemory=false\nMaxMemAlloc=2048\n").unwrap();
        assert_eq!(shown(None, 16), 6, "the instance's own is switched off");
        fs::write(root.join(prism::INSTANCE_CFG), "[General]\nOverrideMemory=true\nMaxMemAlloc=12288\n").unwrap();
        assert_eq!(shown(None, 16), 12, "told as it is, also beyond the slider");
        assert_eq!(shown(Some(5), 16), 5);
        assert_eq!(shown(Some(8), 8), 4, "a choice from before memory was taken out");
    }

    #[test]
    fn the_choice_changes_its_four_lines_and_no_other_byte() {
        let dir = tempfile::tempdir().unwrap();
        let cfg = dir.path().join(prism::INSTANCE_CFG);
        let before = "[General]\r\nConfigVersion=1.3\r\nMaxMemAlloc=9999\r\nodd key = \"a;b\" \r\n;note\r\nJvmArgs=-Dx=y\r\n\r\n[UI]\r\nMaxMemAlloc=1\r\nlast=no newline";
        fs::write(&cfg, before).unwrap();
        apply_memory_of(dir.path(), 6, 16 * GB).unwrap();
        let after = "[General]\r\nConfigVersion=1.3\r\nMaxMemAlloc=6144\r\nodd key = \"a;b\" \r\n;note\r\nJvmArgs=-Dx=y\r\nOverrideMemory=true\r\nMinMemAlloc=512\r\nLowMemWarning=false\r\n\r\n[UI]\r\nMaxMemAlloc=1\r\nlast=no newline";
        assert_eq!(fs::read_to_string(&cfg).unwrap(), after);

        // Already right: the file is not even touched.
        let stamp = fs::metadata(&cfg).unwrap().modified().unwrap();
        apply_memory_of(dir.path(), 6, 16 * GB).unwrap();
        assert_eq!(fs::metadata(&cfg).unwrap().modified().unwrap(), stamp);

        // A Prism that was open put its old values back: the next launch writes ours again.
        fs::write(&cfg, before).unwrap();
        apply_memory_of(dir.path(), 6, 16 * GB).unwrap();
        assert_eq!(fs::read_to_string(&cfg).unwrap(), after);
    }

    #[test]
    fn an_instance_without_settings_is_an_error() {
        assert!(apply_memory_of(tempfile::tempdir().unwrap().path(), 4, 16 * GB).is_err());
    }

    #[test]
    fn full_screen_changes_its_line_and_no_other_byte() {
        let dir = tempfile::tempdir().unwrap();
        let game = dir.path().join("minecraft");
        let path = game.join(OPTIONS);
        assert!(!full_screen(&game));
        set_full_screen(&game, true).unwrap();
        assert_eq!(fs::read(&path).unwrap(), b"fullscreen:true\n");
        assert!(full_screen(&game));

        for (before, after) in [
            (&b"fov:0.5\r\nfullscreen:false\r\nlastServer:caf\xe9\r\n"[..], &b"fov:0.5\r\nfullscreen:true\r\nlastServer:caf\xe9\r\n"[..]),
            (b"fov:0.5\nfullscreen:false", b"fov:0.5\nfullscreen:true"),
            (b"fov:0.5\nlang:en_US", b"fov:0.5\nlang:en_US\nfullscreen:true"),
            (b"a:1\r\n", b"a:1\r\nfullscreen:true\r\n"),
            (b"fullscreen:false\nx:1\nfullscreen:false\n", b"fullscreen:true\nx:1\nfullscreen:true\n"),
            (b"key_fullscreen:87\n", b"key_fullscreen:87\nfullscreen:true\n"),
        ] {
            fs::write(&path, before).unwrap();
            assert!(!full_screen(&game));
            set_full_screen(&game, true).unwrap();
            assert_eq!(fs::read(&path).unwrap(), after, "{}", String::from_utf8_lossy(before));
            assert!(full_screen(&game));
        }
        assert_eq!(fs::read_dir(&game).unwrap().count(), 1, "no temp file left");
    }
}

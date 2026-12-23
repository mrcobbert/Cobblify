//! Quiet: Spotify drops to a fifth of its level and comes back to the exact old one, whatever happens in between.
//!
//! The operating systems keep a lowered level after everybody has gone, so the old level is written to a small record file
//! **before** anything is lowered, and an entry leaves the record only **after** its level was put back. Every running helper
//! shares that record, so two games agree on it. Two real file locks, which the system frees when a process dies, guard it:
//! `quiet.lock` around each whole step, and `quiet.owner`, held by the helper that switched quiet on. An active record whose
//! owner lock is free means that helper was killed, and any other helper then puts the levels back.

use std::fs::{self, File, OpenOptions, TryLockError};
use std::io;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

/// Levels are in hundredths of a percent: 10,000 is full.
pub type Level = u32;
pub const FULL: Level = 10_000;
/// A level this close to the one we set is still ours (Spotify on macOS may report one percent less than it was given).
const NEAR: Level = 200;
/// How long a step waits for another helper's step.
const LOCK_WAIT: Duration = Duration::from_millis(1000);
pub const LOCK_WAIT_AT_END: Duration = Duration::from_millis(300);

/// One sound session of Spotify. `id` survives a restart of Spotify, `instance` does not.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Session {
    pub id: u64,
    pub instance: u64,
    pub level: Level,
}

/// Whether a level was set for certain.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Set {
    Done,
    /// Sent, but nobody answered, or it failed.
    Unsure,
}

/// Spotify's levels, as this system offers them.
pub trait Volumes {
    fn sessions(&mut self) -> Vec<Session>;
    fn set(&mut self, instance: u64, level: Level) -> Set;
    /// The game is gone: answer fast from now on.
    fn hurry(&mut self) {}
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Entry {
    id: u64,
    instance: u64,
    old: Level,
    low: Level,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
struct Record {
    active: bool,
    entries: Vec<Entry>,
}

impl Record {
    fn text(&self) -> String {
        let mut s = format!("cobblify-quiet 1 {}\n", u8::from(self.active));
        for e in &self.entries {
            s += &format!("{:016x} {:016x} {} {}\n", e.id, e.instance, e.old, e.low);
        }
        s
    }

    /// Nothing at all for a text this program did not write.
    fn parse(s: &str) -> Option<Record> {
        let mut lines = s.lines();
        let active = match lines.next()? {
            "cobblify-quiet 1 1" => true,
            "cobblify-quiet 1 0" => false,
            _ => return None,
        };
        let mut entries = Vec::new();
        for line in lines {
            let f: Vec<&str> = line.split(' ').collect();
            let [id, instance, old, low] = f[..] else {
                return None;
            };
            let e = Entry {
                id: u64::from_str_radix(id, 16).ok()?,
                instance: u64::from_str_radix(instance, 16).ok()?,
                old: old.parse().ok().filter(|v| *v <= FULL)?,
                low: low.parse().ok().filter(|v| *v <= FULL)?,
            };
            entries.push(e);
        }
        Some(Record { active, entries })
    }

    /// The entry of a session: by its instance, else by its id among the entries whose own session is gone.
    fn find(&self, s: &Session, all: &[Session]) -> Option<usize> {
        self.entries.iter().position(|e| e.instance == s.instance).or_else(|| {
            self.entries.iter().position(|e| e.id == s.id && !all.iter().any(|o| o.instance == e.instance))
        })
    }
}

fn near(a: Level, b: Level) -> bool {
    a.abs_diff(b) <= NEAR
}

/// A fifth of the level, never silence.
pub fn low(old: Level) -> Level {
    if old == 0 {
        0
    } else {
        ((old + 2) / 5).max(100).min(old)
    }
}

/// Quiet as one helper sees it.
pub struct Quiet {
    dir: PathBuf,
    owner: Option<File>,
    wait: Duration,
    /// The game is gone: whatever step is running stops where it is, as if it was killed there, and [`Quiet::end`] follows.
    ending: &'static AtomicBool,
    ended: bool,
    /// Tests stop a step at any point, as a killed process would.
    #[cfg(test)]
    die_after: Option<u32>,
}

impl Quiet {
    pub fn new(dir: &Path, ending: &'static AtomicBool) -> Quiet {
        Quiet {
            dir: dir.to_path_buf(),
            owner: None,
            wait: LOCK_WAIT,
            ending,
            ended: false,
            #[cfg(test)]
            die_after: None,
        }
    }

    fn record_file(&self) -> PathBuf {
        self.dir.join("quiet")
    }

    /// Something may have to be put back, or quiet is on.
    pub fn pending(&self) -> bool {
        self.owner.is_some() || self.record_file().exists()
    }

    fn load(&self) -> Record {
        fs::read_to_string(self.record_file()).ok().and_then(|s| Record::parse(&s)).unwrap_or_default()
    }

    fn save(&mut self, r: &Record) -> io::Result<()> {
        self.step()?;
        let file = self.record_file();
        if !r.active && r.entries.is_empty() {
            return match fs::remove_file(&file) {
                Err(e) if e.kind() != io::ErrorKind::NotFound => Err(e),
                _ => Ok(()),
            };
        }
        let temp = self.dir.join("quiet.new");
        fs::write(&temp, r.text())?;
        fs::rename(&temp, &file)
    }

    fn put(&mut self, v: &mut dyn Volumes, instance: u64, level: Level) -> io::Result<Set> {
        self.step()?;
        Ok(v.set(instance, level))
    }

    fn go_on(&self) -> io::Result<()> {
        if self.ending.load(Ordering::Relaxed) && !self.ended {
            return Err(io::ErrorKind::Interrupted.into());
        }
        Ok(())
    }

    fn look(&self, v: &mut dyn Volumes) -> io::Result<Vec<Session>> {
        self.go_on()?;
        Ok(v.sessions())
    }

    fn step(&mut self) -> io::Result<()> {
        self.go_on()?;
        #[cfg(test)]
        if let Some(left) = &mut self.die_after {
            if *left == 0 {
                return Err(io::Error::other("killed"));
            }
            *left -= 1;
        }
        Ok(())
    }

    fn open(&self, name: &str) -> io::Result<File> {
        OpenOptions::new().create(true).truncate(false).write(true).open(self.dir.join(name))
    }

    /// The lock of one whole step. It is freed when the file is dropped, or by the system.
    fn lock(&self) -> io::Result<File> {
        let file = self.open("quiet.lock")?;
        let start = Instant::now();
        loop {
            self.go_on()?;
            match file.try_lock() {
                Ok(()) => return Ok(file),
                Err(TryLockError::WouldBlock) if start.elapsed() < self.wait => {
                    std::thread::sleep(Duration::from_millis(5));
                }
                Err(TryLockError::WouldBlock) => return Err(io::ErrorKind::WouldBlock.into()),
                Err(TryLockError::Error(e)) => return Err(e),
            }
        }
    }

    /// Takes the owner lock if nobody living has it.
    fn own(&mut self) -> bool {
        if self.owner.is_none() {
            self.owner = self.open("quiet.owner").ok().filter(|f| f.try_lock().is_ok());
        }
        self.owner.is_some()
    }

    /// Quiet is on, for this helper or another living one.
    pub fn is_on(&self) -> bool {
        self.load().active
    }

    pub fn on(&mut self, v: &mut dyn Volumes) -> io::Result<()> {
        let _step = self.lock()?;
        let mut r = self.load();
        let mine = self.owner.is_some();
        // Without the owner lock another living helper still holds it, and looks after an active record.
        let owned = self.own();
        if r.active && (mine || !owned) {
            return Ok(());
        }
        r.active = true;
        self.lower(v, r, false)
    }

    /// Records, then lowers, every session that is not at our level yet. `only_new`: leave alone a session the player moved
    /// while quiet was on.
    fn lower(&mut self, v: &mut dyn Volumes, mut r: Record, only_new: bool) -> io::Result<()> {
        let all = self.look(v)?;
        let (mut todo, before) = (Vec::new(), r.clone());
        for s in &all {
            if only_new && r.entries.iter().any(|e| e.instance == s.instance) {
                continue;
            }
            let fresh = Entry { id: s.id, instance: s.instance, old: s.level, low: low(s.level) };
            match r.find(s, &all) {
                // Still at the level we set (Windows remembers it across a restart of Spotify): the old one stands.
                Some(i) if near(s.level, r.entries[i].low) => r.entries[i].instance = s.instance,
                Some(i) => {
                    r.entries[i] = fresh;
                    todo.push(fresh);
                }
                None => {
                    r.entries.push(fresh);
                    todo.push(fresh);
                }
            }
        }
        if !only_new || r != before {
            self.save(&r)?;
        }
        for e in todo {
            self.put(v, e.instance, e.low)?;
        }
        Ok(())
    }

    pub fn off(&mut self, v: &mut dyn Volumes) -> io::Result<()> {
        let _step = self.lock()?;
        self.restore(v)
    }

    /// Puts back every session that is still at our level, and forgets those the player moved.
    fn restore(&mut self, v: &mut dyn Volumes) -> io::Result<()> {
        let mut r = self.load();
        if r.active {
            r.active = false;
            self.save(&r)?;
        }
        if !r.entries.is_empty() {
            let all = self.look(v)?;
            let before = r.entries.len();
            for s in &all {
                let Some(i) = r.find(s, &all) else {
                    continue;
                };
                let e = r.entries[i];
                if !near(s.level, e.low) || self.put(v, s.instance, e.old)? == Set::Done {
                    r.entries.remove(i);
                }
            }
            if r.entries.len() != before || r.entries.is_empty() {
                self.save(&r)?;
            }
        }
        self.owner = None;
        Ok(())
    }

    /// The player's own level for all of Spotify; ends quiet there. The record is told first: a session that does not take the
    /// level now, or is not there, is owed the new one.
    pub fn volume(&mut self, v: &mut dyn Volumes, level: Level) -> io::Result<()> {
        let _step = self.lock()?;
        let mut r = self.load();
        let level = level.min(FULL);
        r.active = false;
        r.entries.iter_mut().for_each(|e| e.old = level);
        self.save(&r)?;
        let all = self.look(v)?;
        for s in &all {
            let done = self.put(v, s.instance, level)? == Set::Done;
            if let Some(i) = r.find(s, &all).filter(|_| done) {
                r.entries.remove(i);
            }
        }
        self.save(&r)?;
        self.owner = None;
        Ok(())
    }

    /// Once a second: looks after quiet while it is on, and after what a killed helper left behind.
    pub fn tick(&mut self, v: &mut dyn Volumes) -> io::Result<()> {
        if !self.pending() {
            return Ok(());
        }
        let _step = self.lock()?;
        let r = self.load();
        if !r.active {
            return self.restore(v); // ended by another helper, or levels still owed
        }
        if self.owner.is_some() {
            return self.lower(v, r, true); // a new output, or Spotify started again
        }
        if self.own() {
            return self.restore(v); // its owner was killed
        }
        Ok(())
    }

    /// The game is gone. Only the helper that holds quiet puts it back; levels that are still owed belong to everybody.
    pub fn end(&mut self, v: &mut dyn Volumes) -> io::Result<()> {
        self.ended = true;
        if self.owner.is_none() && (!self.pending() || self.is_on()) {
            return Ok(());
        }
        self.wait = LOCK_WAIT_AT_END;
        v.hurry();
        self.off(v)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicU32;

    static NEVER: AtomicBool = AtomicBool::new(false);
    static NOW: AtomicBool = AtomicBool::new(true);

    #[derive(Default)]
    struct Fake(Vec<Session>, bool);

    impl Fake {
        fn of(levels: &[Level]) -> Fake {
            let at = |(i, l): (usize, &Level)| Session { id: 100 + i as u64, instance: 200 + i as u64, level: *l };
            Fake(levels.iter().enumerate().map(at).collect(), false)
        }

        fn levels(&self) -> Vec<Level> {
            self.0.iter().map(|s| s.level).collect()
        }
    }

    impl Volumes for Fake {
        fn sessions(&mut self) -> Vec<Session> {
            self.0.clone()
        }

        fn set(&mut self, instance: u64, level: Level) -> Set {
            if self.1 {
                return Set::Unsure;
            }
            match self.0.iter_mut().find(|s| s.instance == instance) {
                Some(s) => {
                    s.level = level;
                    Set::Done
                }
                None => Set::Unsure,
            }
        }
    }

    struct Dir(PathBuf);

    impl Dir {
        fn new() -> Dir {
            static N: AtomicU32 = AtomicU32::new(0);
            let name = format!("cobblify-quiet-{}-{}", std::process::id(), N.fetch_add(1, Ordering::Relaxed));
            let d = std::env::temp_dir().join(name);
            fs::create_dir_all(&d).unwrap();
            Dir(d)
        }

        fn quiet(&self) -> Quiet {
            Quiet::new(&self.0, &NEVER)
        }

        fn clean(&self) -> bool {
            !self.0.join("quiet").exists()
        }
    }

    impl Drop for Dir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn a_fifth_and_never_silence() {
        assert_eq!(low(10_000), 2_000);
        assert_eq!(low(2_500), 500);
        assert_eq!(low(300), 100);
        assert_eq!(low(50), 50);
        assert_eq!(low(0), 0);
    }

    #[test]
    fn each_session_returns_to_its_own_level() {
        let (d, mut v) = (Dir::new(), Fake::of(&[10_000, 5_000, 0, 5_371]));
        let mut q = d.quiet();
        q.on(&mut v).unwrap();
        assert!(q.is_on());
        assert_eq!(v.levels(), [2_000, 1_000, 0, 1_074]);
        q.on(&mut v).unwrap();
        assert_eq!(v.levels(), [2_000, 1_000, 0, 1_074], "twice is once");
        q.off(&mut v).unwrap();
        assert_eq!(v.levels(), [10_000, 5_000, 0, 5_371]);
        assert!(!q.is_on() && d.clean());
    }

    #[test]
    fn a_level_the_player_moved_is_left_alone() {
        let (d, mut v) = (Dir::new(), Fake::of(&[10_000, 8_000]));
        let mut q = d.quiet();
        q.on(&mut v).unwrap();
        v.0[0].level = 6_000;
        q.tick(&mut v).unwrap();
        assert_eq!(v.levels(), [6_000, 1_600]);
        q.off(&mut v).unwrap();
        assert_eq!(v.levels(), [6_000, 8_000]);
        assert!(d.clean());
    }

    #[test]
    fn one_percent_less_than_asked_is_still_ours() {
        let (d, mut v) = (Dir::new(), Fake::of(&[10_000]));
        let mut q = d.quiet();
        q.on(&mut v).unwrap();
        v.0[0].level -= 100;
        q.off(&mut v).unwrap();
        assert_eq!(v.levels(), [10_000]);
    }

    #[test]
    fn the_slider_ends_quiet_at_its_own_level() {
        let (d, mut v) = (Dir::new(), Fake::of(&[10_000, 5_000]));
        let mut q = d.quiet();
        q.on(&mut v).unwrap();
        q.volume(&mut v, 4_000).unwrap();
        assert_eq!(v.levels(), [4_000, 4_000]);
        assert!(!q.is_on() && d.clean());
        q.end(&mut v).unwrap();
        assert_eq!(v.levels(), [4_000, 4_000]);
    }

    /// Code review 2, I1: the slider's level does not arrive. It is tried again, and the low level never stays.
    #[test]
    fn a_slider_that_fails_still_ends_quiet() {
        let (d, mut v) = (Dir::new(), Fake::of(&[10_000]));
        let mut q = d.quiet();
        q.on(&mut v).unwrap();
        v.1 = true; // Spotify does not take it
        q.volume(&mut v, 6_000).unwrap();
        assert_eq!(v.levels(), [2_000]);
        assert!(!q.is_on() && !d.clean(), "still owed");
        v.1 = false;
        q.tick(&mut v).unwrap();
        assert_eq!(v.levels(), [6_000], "the player's level, not the old one");
        assert!(d.clean());

        // nor can Spotify be seen at that moment
        q.on(&mut v).unwrap();
        let gone = v.0.remove(0);
        q.volume(&mut v, 4_000).unwrap();
        v.0.push(gone);
        q.end(&mut v).unwrap();
        assert_eq!(v.levels(), [4_000]);
        assert!(d.clean());
    }

    #[test]
    fn a_new_output_is_lowered_and_a_removed_one_comes_back_later() {
        let (d, mut v) = (Dir::new(), Fake::of(&[10_000]));
        let mut q = d.quiet();
        q.on(&mut v).unwrap();
        v.0.push(Session { id: 7, instance: 8, level: 6_000 });
        q.tick(&mut v).unwrap();
        assert_eq!(v.levels(), [2_000, 1_200]);
        let gone = v.0.remove(0);
        q.off(&mut v).unwrap();
        assert_eq!(v.levels(), [6_000]);
        assert!(!d.clean(), "the absent one is still owed");
        v.0.push(gone);
        d.quiet().tick(&mut v).unwrap();
        assert_eq!(v.levels(), [6_000, 10_000]);
        assert!(d.clean());
    }

    #[test]
    fn spotify_restarted_while_quiet_keeps_its_old_level() {
        let (d, mut v) = (Dir::new(), Fake::of(&[9_000]));
        let mut q = d.quiet();
        q.on(&mut v).unwrap();
        v.0[0].instance = 999; // Windows gives the new session the level it remembers
        q.tick(&mut v).unwrap();
        q.off(&mut v).unwrap();
        assert_eq!(v.levels(), [9_000]);

        q.on(&mut v).unwrap();
        v.0[0] = Session { id: v.0[0].id, instance: 1_000, level: 7_000 };
        q.tick(&mut v).unwrap();
        assert_eq!(v.levels(), [1_400], "it came back loud: lowered from there");
        q.off(&mut v).unwrap();
        assert_eq!(v.levels(), [7_000]);
    }

    #[test]
    fn quiet_again_while_a_level_is_owed_does_not_take_the_low_level_for_the_old_one() {
        let (d, mut v) = (Dir::new(), Fake::of(&[10_000]));
        let mut q = d.quiet();
        q.on(&mut v).unwrap();
        v.1 = true; // Spotify does not answer
        q.off(&mut v).unwrap();
        assert_eq!(v.levels(), [2_000]);
        v.1 = false;
        q.on(&mut v).unwrap();
        assert_eq!(v.levels(), [2_000]);
        q.off(&mut v).unwrap();
        assert_eq!(v.levels(), [10_000]);
        assert!(d.clean());
    }

    #[test]
    fn two_games_share_one_quiet() {
        let (d, mut v) = (Dir::new(), Fake::of(&[10_000]));
        let (mut a, mut b) = (d.quiet(), d.quiet());
        a.on(&mut v).unwrap();
        b.on(&mut v).unwrap();
        b.tick(&mut v).unwrap();
        assert_eq!(v.levels(), [2_000], "a living owner's quiet is left alone");
        b.end(&mut v).unwrap();
        assert_eq!(v.levels(), [2_000], "the other game closing changes nothing");
        b.off(&mut v).unwrap();
        assert_eq!(v.levels(), [10_000]);
        b.on(&mut v).unwrap();
        assert_eq!(v.levels(), [2_000], "on again before the first one noticed");
        a.tick(&mut v).unwrap();
        assert_eq!(v.levels(), [2_000]);
        a.end(&mut v).unwrap();
        assert_eq!(v.levels(), [10_000]);
        assert!(d.clean());
    }

    /// Stops the program after every possible step of every command, then lets another helper look after it.
    #[test]
    fn killed_at_any_point_the_level_comes_back() {
        for scene in 0..4 {
            for kill in 0..12 {
                let (d, mut v) = (Dir::new(), Fake::of(&[10_000, 5_000]));
                let mut q = d.quiet();
                if scene > 0 {
                    q.on(&mut v).unwrap();
                }
                if scene == 3 {
                    v.0.push(Session { id: 7, instance: 8, level: 3_000 });
                }
                let count = v.0.len();
                q.die_after = Some(kill);
                let _ = match scene {
                    0 => q.on(&mut v),
                    1 => q.off(&mut v),
                    2 => q.end(&mut v),
                    _ => q.tick(&mut v),
                };
                drop(q);
                let mut other = d.quiet();
                other.tick(&mut v).unwrap();
                other.tick(&mut v).unwrap();
                assert_eq!(v.levels(), [10_000, 5_000, 3_000][..count], "scene {scene}, killed after {kill}");
                assert!(d.clean(), "scene {scene}, killed after {kill}");
            }
        }
    }

    /// The game goes while a command is running: it stops at any step, and the same helper's end puts everything back.
    #[test]
    fn stopped_at_any_point_the_end_puts_it_back() {
        for scene in 0..4 {
            for stop in 0..12 {
                let (d, mut v) = (Dir::new(), Fake::of(&[10_000, 5_000]));
                let mut q = d.quiet();
                match scene {
                    0 => {}
                    3 => {
                        // levels that a killed helper owes, and Spotify is back
                        q.on(&mut v).unwrap();
                        q = d.quiet();
                    }
                    _ => q.on(&mut v).unwrap(),
                }
                q.die_after = Some(stop);
                let _ = match scene {
                    0 => q.on(&mut v),
                    1 => q.off(&mut v),
                    _ => q.tick(&mut v),
                };
                q.die_after = None;
                q.end(&mut v).unwrap();
                assert_eq!(v.levels(), [10_000, 5_000], "scene {scene}, stopped after {stop}");
                assert!(d.clean(), "scene {scene}, stopped after {stop}");
            }
        }
    }

    /// The slider, stopped or killed at any step: the old levels or the player's, never the low ones.
    #[test]
    fn a_slider_cut_short_never_leaves_it_low() {
        for killed in [false, true] {
            for stop in 0..8 {
                let (d, mut v) = (Dir::new(), Fake::of(&[10_000, 5_000]));
                let mut q = d.quiet();
                q.on(&mut v).unwrap();
                q.die_after = Some(stop);
                let _ = q.volume(&mut v, 4_000);
                q.die_after = None;
                if killed {
                    q = d.quiet();
                    q.tick(&mut v).unwrap();
                } else {
                    q.end(&mut v).unwrap();
                }
                let want = if stop == 0 { [10_000, 5_000] } else { [4_000, 4_000] };
                assert_eq!(v.levels(), want, "stopped after {stop}, killed {killed}");
                assert!(d.clean(), "stopped after {stop}, killed {killed}");
            }
        }
    }

    #[test]
    fn once_the_game_is_gone_only_the_end_does_anything() {
        let (d, mut v) = (Dir::new(), Fake::of(&[10_000]));
        let mut q = d.quiet();
        q.on(&mut v).unwrap();
        q.ending = &NOW;
        let start = Instant::now();
        let other = d.quiet();
        let held = other.lock().unwrap();
        assert!(q.off(&mut v).is_err() && q.tick(&mut v).is_err() && q.volume(&mut v, 4_000).is_err() && q.on(&mut v).is_err());
        assert!(start.elapsed() < LOCK_WAIT, "nor waits for another helper");
        assert_eq!(v.levels(), [2_000]);
        drop(held);
        q.end(&mut v).unwrap();
        assert_eq!(v.levels(), [10_000]);
        assert!(d.clean());
    }

    #[test]
    fn a_broken_record_is_nothing() {
        let (d, mut v) = (Dir::new(), Fake::of(&[7_000]));
        for text in ["", "junk", "cobblify-quiet 1 1\nx y 1 2\n", "cobblify-quiet 1 1\n1 2 99999 1\n", "cobblify-quiet 2 1\n"] {
            fs::write(d.0.join("quiet"), text).unwrap();
            let mut q = d.quiet();
            q.tick(&mut v).unwrap();
            assert_eq!(v.levels(), [7_000]);
            q.on(&mut v).unwrap();
            q.off(&mut v).unwrap();
            assert_eq!(v.levels(), [7_000]);
            assert!(d.clean());
        }
    }

    #[test]
    fn a_record_reads_back() {
        let r = Record { active: true, entries: vec![Entry { id: u64::MAX, instance: 0, old: FULL, low: 2_000 }] };
        assert_eq!(Record::parse(&r.text()), Some(r));
    }
}

//! A Spotify made of files, for tests of the real program (`tests/process.rs`, `tests/quiet_processes.rs`). Only built with the
//! `stand-in` feature, which no release build has.
//!
//! In the folder named by `COBBLIFY_FAKE_SPOTIFY`: `level-<n>` holds one session's level, `slow` makes every song call take ten
//! seconds, `slow-volume` makes every volume call take as long as the longest one on a Mac, `pressed` collects the buttons.

use crate::engine::Player;
use crate::line::Button;
use crate::out::{State, Track};
use crate::quiet::{Level, Session, Set, Volumes};
use std::fs;
use std::io::Write;
use std::path::PathBuf;
use std::time::Duration;

const LIMIT: Duration = Duration::from_millis(400);
const LIMIT_AT_END: Duration = Duration::from_millis(300);

pub fn folder() -> Option<PathBuf> {
    std::env::var_os("COBBLIFY_FAKE_SPOTIFY").map(PathBuf::from)
}

pub struct FakePlayer(pub PathBuf);

impl Player for FakePlayer {
    type News = ();

    fn news(&mut self, (): ()) {}

    fn press(&mut self, button: Button) {
        if let Ok(mut f) = fs::OpenOptions::new().create(true).append(true).open(self.0.join("pressed")) {
            let _ = writeln!(f, "{button:?}");
        }
    }

    fn read(&mut self) -> Track {
        if self.0.join("slow").exists() {
            std::thread::sleep(Duration::from_secs(10));
        }
        Track { state: State::Playing, title: "Marker title".into(), artist: "Marker artist".into(), duration: 60_000, toggle: true, next: true, ..Track::default() }
    }

    fn wait(&self) -> Duration {
        Duration::from_millis(200)
    }
}

pub struct FakeVolumes {
    pub dir: PathBuf,
    pub limit: Duration,
}

impl FakeVolumes {
    pub fn new(dir: PathBuf) -> FakeVolumes {
        FakeVolumes { dir, limit: LIMIT }
    }

    fn answer(&self) {
        if self.dir.join("slow-volume").exists() {
            std::thread::sleep(self.limit);
        }
    }
}

impl Volumes for FakeVolumes {
    fn sessions(&mut self) -> Vec<Session> {
        self.answer();
        let level = |n: u64| fs::read_to_string(self.dir.join(format!("level-{n}"))).ok()?.trim().parse::<Level>().ok();
        (1..=4).filter_map(|n| Some(Session { id: n, instance: n, level: level(n)? })).collect()
    }

    fn set(&mut self, instance: u64, level: Level) -> Set {
        // As a sound system does it: whole or not at all, also when this process is killed.
        self.answer();
        let temp = self.dir.join(format!("new-{}", std::process::id()));
        let file = self.dir.join(format!("level-{instance}"));
        match fs::write(&temp, level.to_string()).and_then(|()| fs::rename(&temp, &file)) {
            Ok(()) => Set::Done,
            Err(_) => Set::Unsure,
        }
    }

    fn hurry(&mut self) {
        self.limit = LIMIT_AT_END;
    }
}

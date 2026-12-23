//! The real program, with a Spotify made of files (`src/fake.rs`) and a home folder of its own.
#![allow(dead_code)]

use std::io::{BufRead, BufReader, Write};
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::mpsc::{channel, Receiver};
use std::time::{Duration, Instant};

pub struct World(pub PathBuf);

impl World {
    pub fn new(levels: &[u32]) -> World {
        static N: AtomicU32 = AtomicU32::new(0);
        let name = format!("cobblify-media-{}-{}", std::process::id(), N.fetch_add(1, Ordering::Relaxed));
        let w = World(std::env::temp_dir().join(name));
        std::fs::create_dir_all(w.0.join(".cobblify/media")).unwrap();
        for (i, l) in levels.iter().enumerate() {
            std::fs::write(w.0.join(format!("level-{}", i + 1)), l.to_string()).unwrap();
        }
        w
    }

    pub fn levels(&self) -> Vec<u32> {
        (1..=4).filter_map(|n| std::fs::read_to_string(self.0.join(format!("level-{n}"))).ok()?.parse().ok()).collect()
    }

    pub fn record(&self) -> bool {
        self.0.join(".cobblify/media/quiet").exists()
    }

    pub fn command(&self, program: &Path, args: &[&str]) -> Command {
        let mut c = Command::new(program);
        c.args(args).env("HOME", &self.0).env("USERPROFILE", &self.0).env("COBBLIFY_FAKE_SPOTIFY", &self.0);
        c.stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::null());
        c
    }

    pub fn helper(&self, args: &[&str]) -> Helper {
        Helper::of(self.command(Path::new(env!("CARGO_BIN_EXE_cobblify-media")), args))
    }
}

impl Drop for World {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

pub struct Helper {
    pub child: Child,
    pub input: Option<ChildStdin>,
    pub lines: Receiver<String>,
}

impl Helper {
    pub fn of(mut c: Command) -> Helper {
        let mut child = c.spawn().unwrap();
        let (tx, lines) = channel();
        let out = child.stdout.take().unwrap();
        std::thread::spawn(move || {
            for l in BufReader::new(out).lines().map_while(Result::ok) {
                let _ = tx.send(l);
            }
        });
        Helper { input: child.stdin.take(), child, lines }
    }

    pub fn say(&mut self, line: &str) {
        self.say_raw(&format!("{line}\n"));
    }

    pub fn say_raw(&mut self, text: &str) {
        let _ = self.input.as_mut().unwrap().write_all(text.as_bytes());
    }

    pub fn line_with(&self, part: &str) -> String {
        let start = Instant::now();
        loop {
            let left = Duration::from_secs(12).saturating_sub(start.elapsed());
            let l = self.lines.recv_timeout(left).unwrap_or_else(|_| panic!("no line with {part}"));
            if l.contains(part) {
                return l;
            }
        }
    }

    /// How long the program took to go.
    pub fn gone(&mut self) -> Duration {
        let start = Instant::now();
        while self.child.try_wait().unwrap().is_none() {
            assert!(start.elapsed() < Duration::from_secs(15), "still there");
            std::thread::sleep(Duration::from_millis(5));
        }
        start.elapsed()
    }

    pub fn kill(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

pub fn until(what: &str, limit: Duration, mut done: impl FnMut() -> bool) {
    let start = Instant::now();
    while !done() {
        assert!(start.elapsed() < limit, "{what}");
        std::thread::sleep(Duration::from_millis(5));
    }
}

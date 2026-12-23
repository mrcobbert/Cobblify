//! The helper's threads. The song and the volume have a worker each, so a slow song call never holds up quiet's end.
//!
//! The end: standard input closes, the game's process is gone, or a signal asks. Then only the volume worker is asked to put
//! quiet back, and the process exits after [`END`] whatever anything else is doing. So the volume worker waits for nothing but
//! volume calls and quiet's own lock, and drops whatever it is doing once the end has come.

use crate::line::{Button, Command, Lines};
use crate::out::{Out, Track};
use crate::quiet::{Level, Quiet, Volumes};
use std::io::{Read, Stdout};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{self, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

pub const PROTOCOL: u32 = 1;
pub const END: Duration = Duration::from_millis(1500);
const ALIVE: Duration = Duration::from_secs(5);
/// A worker that has not come round for this long is stuck; the heartbeat stops, and the mod starts a new helper.
const STUCK: Duration = Duration::from_secs(20);
/// How long `--restore` waits for Spotify.
const RESTORE: Duration = Duration::from_secs(600);

/// Spotify's song and buttons on this system. Lives on one thread.
pub trait Player {
    /// What the system says when the song changed.
    type News: Send + 'static;
    /// After news, wait this long for the rest of it.
    const SETTLE: Duration = Duration::ZERO;
    fn news(&mut self, news: Self::News);
    fn press(&mut self, button: Button);
    /// The player is in a menu: the system's permission question may come up now.
    fn ask(&mut self) {}
    fn read(&mut self) -> Track;
    /// How long until the song should be read again without news.
    fn wait(&self) -> Duration;
}

pub enum ToSong<N> {
    Press(Button),
    Ask,
    News(N),
}

enum ToVolume {
    Set(Level),
    Quiet(bool),
    End(Sender<()>),
}

pub type Output = Arc<Out<Stdout>>;

pub fn output() -> Output {
    Arc::new(Out::new(std::io::stdout()))
}

/// Exits at once, without waiting for anything a stuck thread may hold. Every line was flushed already.
pub fn quit(code: i32) -> ! {
    #[cfg(unix)]
    {
        extern "C" {
            fn _exit(code: i32) -> !;
        }
        unsafe { _exit(code) }
    }
    #[cfg(windows)]
    crate::win::terminate(code)
}

/// The end has come. Set before the volume worker is asked, so it does not start another call first.
pub static ENDING: AtomicBool = AtomicBool::new(false);
static TO_VOLUME: OnceLock<Mutex<Sender<ToVolume>>> = OnceLock::new();

fn to_volume(m: ToVolume) {
    if let Some(tx) = TO_VOLUME.get() {
        let _ = tx.lock().unwrap_or_else(|e| e.into_inner()).send(m);
    }
}

/// Puts quiet back and exits. Any thread may call it; the first call decides.
pub fn end() -> ! {
    static ONCE: Mutex<()> = Mutex::new(());
    let _only_once = ONCE.lock().unwrap_or_else(|e| e.into_inner());
    let (done, wait) = mpsc::channel();
    ENDING.store(true, Ordering::Relaxed);
    to_volume(ToVolume::End(done));
    let _ = wait.recv_timeout(END);
    quit(0)
}

/// The helper's own folder, where quiet's record lives.
pub fn folder() -> PathBuf {
    let home = std::env::var_os(if cfg!(windows) { "USERPROFILE" } else { "HOME" }).unwrap_or_default();
    let dir = PathBuf::from(home).join(".cobblify").join("media");
    let _ = std::fs::create_dir_all(&dir);
    dir
}

fn spawn(name: &str, f: impl FnOnce() + Send + 'static) {
    // Without a thread there is no helper: the mod sees the exit and starts another.
    if std::thread::Builder::new().name(name.into()).spawn(f).is_err() {
        quit(1);
    }
}

fn millis(since: Instant) -> u64 {
    since.elapsed().as_millis() as u64
}

/// Reads commands until the game closes the pipe.
fn read_commands(mut song: impl FnMut(Command) + Send + 'static) {
    spawn("input", move || {
        let (mut lines, mut buf, mut input) = (Lines::default(), [0u8; 256], std::io::stdin());
        loop {
            match input.read(&mut buf) {
                Ok(n) if n > 0 => lines.feed(&buf[..n], |c| match c {
                    Command::Press(_) | Command::Ask => song(c),
                    Command::Volume(v) => to_volume(ToVolume::Set(Level::from(v) * 100)),
                    Command::Quiet(on) => to_volume(ToVolume::Quiet(on)),
                }),
                Err(e) if e.kind() == std::io::ErrorKind::Interrupted => {}
                _ => end(),
            }
        }
    });
}

/// The volume worker. `finished` is asked after each round; true ends the program (`--restore`).
fn volume_worker<V: Volumes>(
    volumes: impl FnOnce() -> V + Send + 'static,
    say: Option<Sender<(i32, bool)>>,
    beat: Arc<AtomicU64>,
    start: Instant,
    finished: impl Fn(&Quiet) -> bool + Send + 'static,
) {
    let (tx, rx) = mpsc::channel();
    let _ = TO_VOLUME.set(Mutex::new(tx));
    spawn("volume", move || {
        let mut v = volumes();
        let mut quiet = Quiet::new(&folder(), &ENDING);
        loop {
            // A step that could not run (another helper is busy, the disk is full) changes nothing and is tried again.
            let _ = quiet.tick(&mut v);
            if finished(&quiet) {
                quit(0);
            }
            if let Some(say) = say.as_ref().filter(|_| !ENDING.load(Ordering::Relaxed)) {
                let loudest = v.sessions().iter().map(|s| s.level).max();
                let _ = say.send((loudest.map_or(-1, |l| ((l + 50) / 100) as i32), quiet.is_on()));
            }
            beat.store(millis(start), Ordering::Relaxed);
            let wait = if quiet.pending() { 1000 } else { 2000 };
            let mut next = match rx.recv_timeout(Duration::from_millis(wait)) {
                Ok(m) => Some(m),
                Err(RecvTimeoutError::Timeout) => None,
                Err(RecvTimeoutError::Disconnected) => return,
            };
            while let Some(m) = next {
                next = rx.try_recv().ok();
                match m {
                    ToVolume::Set(_) if matches!(next, Some(ToVolume::Set(_))) => {} // only the last of a drag
                    ToVolume::Set(level) => drop(quiet.volume(&mut v, level)),
                    ToVolume::Quiet(true) => drop(quiet.on(&mut v)),
                    ToVolume::Quiet(false) => drop(quiet.off(&mut v)),
                    ToVolume::End(done) => {
                        let _ = quiet.end(&mut v);
                        let _ = done.send(());
                        return;
                    }
                }
            }
        }
    });
}

/// Starts everything. The caller's thread is free afterwards (macOS needs it for Spotify's broadcast).
pub fn run<P, V>(
    out: &Output,
    player: impl FnOnce(Sender<ToSong<P::News>>) -> P + Send + 'static,
    volumes: impl FnOnce() -> V + Send + 'static,
) -> Sender<ToSong<P::News>>
where
    P: Player,
    V: Volumes,
{
    let start = Instant::now();
    out.say(&format!("{{\"ready\":true,\"protocol\":{PROTOCOL}}}"));
    let beats = [Arc::new(AtomicU64::new(0)), Arc::new(AtomicU64::new(0))];

    // Writing has a thread of its own: a pipe that nobody empties must not hold up the volume worker.
    let (levels, to_say) = mpsc::channel();
    let say = out.clone();
    spawn("levels", move || to_say.iter().for_each(|(level, quiet)| say.volume(level, quiet)));
    volume_worker(volumes, Some(levels), beats[0].clone(), start, |_| false);

    let (tx, rx) = mpsc::channel::<ToSong<P::News>>();
    let (say, beat, news) = (out.clone(), beats[1].clone(), tx.clone());
    spawn("song", move || {
        let mut p = player(news);
        loop {
            say.song(p.read());
            beat.store(millis(start), Ordering::Relaxed);
            let mut next = match rx.recv_timeout(p.wait()) {
                Ok(m) => Some(m),
                Err(RecvTimeoutError::Timeout) => None,
                Err(RecvTimeoutError::Disconnected) => return,
            };
            if matches!(next, Some(ToSong::News(_))) {
                std::thread::sleep(P::SETTLE);
            }
            // Everything that is there already, then one look: presses do not wait for a look each.
            while let Some(m) = next {
                match m {
                    ToSong::Press(b) => p.press(b),
                    ToSong::Ask => p.ask(),
                    ToSong::News(n) => p.news(n),
                }
                next = rx.try_recv().ok();
            }
        }
    });

    let presses = tx.clone();
    read_commands(move |c| match c {
        Command::Press(b) => drop(presses.send(ToSong::Press(b))),
        _ => drop(presses.send(ToSong::Ask)),
    });

    let say = out.clone();
    spawn("alive", move || loop {
        std::thread::sleep(ALIVE);
        if beats.iter().all(|b| millis(start).saturating_sub(b.load(Ordering::Relaxed)) < STUCK.as_millis() as u64) {
            say.say("{\"alive\":true}");
        }
    });
    tx
}

/// `--restore`: puts back what a killed helper left, then exits; waits for Spotify for a while.
pub fn restore<V: Volumes>(volumes: impl FnOnce() -> V + Send + 'static) {
    let start = Instant::now();
    volume_worker(volumes, None, Arc::default(), start, move |q| !q.pending() || start.elapsed() > RESTORE);
    read_commands(|_| {});
}

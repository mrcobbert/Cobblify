//! `--probe`: the owner's test against a live Spotify. Prints codes, numbers and yes or no, never a title or an artist,
//! because the result is handed to someone else.

use super::volume::WinVolumes;
use super::{code, player, start_com};
use crate::engine;
use crate::line::Button;
use crate::out::State;
use crate::quiet::{Quiet, Volumes};
use std::fmt::Display;
use std::io::{BufRead, BufReader, Write};
use std::process::{Command, Stdio};
use std::sync::mpsc;
use std::time::{Duration, Instant};
use windows::Media::Control::GlobalSystemMediaTransportControlsSession as Session;

fn say(line: &str, value: impl Display) {
    println!("{line}: {value}");
}

fn yes(b: bool) -> &'static str {
    if b { "yes" } else { "no" }
}

fn until(limit: Duration, mut done: impl FnMut() -> bool) -> Option<u128> {
    let start = Instant::now();
    while start.elapsed() < limit {
        if done() {
            return Some(start.elapsed().as_millis());
        }
        std::thread::sleep(Duration::from_millis(50));
    }
    None
}

fn title(s: &Session) -> String {
    player::read(s).map(|r| r.track.title).unwrap_or_default()
}

fn button(what: &str, s: &Session, b: Button, mut changed: impl FnMut() -> bool) {
    let sent = match player::press(s, b) {
        Ok(true) => "accepted".into(),
        Ok(false) => "refused".into(),
        Err(e) => code(&e),
    };
    match until(Duration::from_secs(4), &mut changed) {
        Some(ms) => say(what, format!("{sent}, changed yes, {ms} ms")),
        None => say(what, format!("{sent}, changed no")),
    }
}

/// Quiet on the real mixer: this program's own rule first, then the program as the game runs it, killed while quiet.
fn volume() {
    let mut v = WinVolumes::new();
    if let Err(e) = v.look() {
        say("5 volume", code(&e));
        return;
    }
    let mut levels = move || v.sessions().iter().map(|s| s.level).collect::<Vec<_>>();
    say("5 volume sessions", format!("{:?}", levels()));
    let mut v = WinVolumes::new();
    let mut quiet = Quiet::new(&engine::folder(), &engine::ENDING);
    let on = quiet.on(&mut v).is_ok();
    std::thread::sleep(Duration::from_millis(1500));
    say("5 quiet on", format!("{}, {:?}", yes(on), levels()));
    let off = quiet.off(&mut v).is_ok();
    say("5 quiet off", format!("{}, {:?}", yes(off), levels()));
    drop(quiet);

    let Ok(me) = std::env::current_exe() else {
        return;
    };
    let start = |arg: Option<&str>| Command::new(&me).args(arg).stdin(Stdio::piped()).stdout(Stdio::piped()).spawn();
    let old = levels();
    let mut child = match start(None) {
        Ok(c) => c,
        Err(e) => {
            say("5 the program itself", e.kind());
            return;
        }
    };
    let out = child.stdout.take();
    let lines = std::thread::spawn(move || {
        let all: Vec<String> = out.map(|o| BufReader::new(o).lines().map_while(Result::ok).collect()).unwrap_or_default();
        let with = |part: &str| all.iter().filter(|l| l.contains(part)).count();
        format!("ready {}, song lines {}, cover lines {}", with("\"ready\""), with("\"state\":\"p"), with("\"part\""))
    });
    std::thread::sleep(Duration::from_millis(2500));
    if let Some(i) = &mut child.stdin {
        let _ = i.write_all(b"quiet on\n");
    }
    let low = until(Duration::from_secs(3), || levels() != old);
    let _ = child.kill();
    let _ = child.wait();
    say("5 the program itself", lines.join().unwrap_or_default());
    say("5 killed while quiet", format!("{}, {:?}", yes(low.is_some()), levels()));
    if let Ok(mut c) = start(Some("--restore")) {
        let back = until(Duration::from_secs(5), || levels() == old);
        let gone = until(Duration::from_secs(5), || c.try_wait().is_ok_and(|s| s.is_some()));
        let _ = c.kill();
        say("5 put back by the next start", format!("{}, {:?}, finished {}", yes(back.is_some()), levels(), yes(gone.is_some())));
    }
}

/// Exit code 0: every step ran.
pub fn run() -> i32 {
    start_com();
    let manager = match player::manager() {
        Ok(m) => m,
        Err(e) => {
            say("1 media sessions", code(&e));
            println!("STOP: Windows offers no media sessions here");
            return 3;
        }
    };
    say("1 media sessions", "ok");
    let session = match player::spotify(&manager) {
        Ok(Some(s)) => s,
        other => {
            say("2 Spotify found", other.err().map_or("no".into(), |e| code(&e)));
            println!("STOP: Open Spotify, play a song, and start this test again.");
            println!("If it is playing: Spotify > Settings > Display > \"Show desktop overlay when using media keys\" must be on.");
            return 4;
        }
    };
    let id = session.SourceAppUserModelId().map(|i| i.to_string_lossy()).unwrap_or_default();
    say("2 Spotify found", if id.ends_with(".exe") { "yes, spotify.com build" } else { "yes, Microsoft Store build" });

    match player::read(&session) {
        Ok(r) => {
            let t = &r.track;
            say("3 song", format!("{:?}, title {}, artist {}, album {}", t.state, yes(!t.title.is_empty()), yes(!t.artist.is_empty()), yes(!r.album.is_empty())));
            say("3 time", format!("{} of {} ms", t.position, t.duration));
            say("3 buttons on", format!("previous {}, play {}, next {}", yes(t.previous), yes(t.toggle), yes(t.next)));
        }
        Err(e) => say("3 song", code(&e)),
    }
    match player::picture(&session) {
        Ok(p) => {
            say("4 cover", format!("{} x {}, Spotify's card {}", p.width, p.height, yes(p.is_card())));
            say("4 cover layout", p.layout());
        }
        Err(e) => say("4 cover", code(&e)),
    }

    volume();

    let cover = |s: &Session| player::picture(s).ok().and_then(|p| p.small()).map(|c| player::fingerprint(&c));
    let (first, old_cover) = (title(&session), cover(&session));
    button("6 next", &session, Button::Next, || { let t = title(&session); !t.is_empty() && t != first });
    match until(Duration::from_secs(4), || cover(&session).is_some_and(|c| Some(c) != old_cover)) {
        Some(ms) => say("6 new cover after the new title", format!("{ms} ms")),
        None => say("6 new cover after the new title", "none in 4 s (the same album?)"),
    }
    let second = title(&session);
    button("6 previous", &session, Button::Previous, || { let t = title(&session); !t.is_empty() && t != second });
    let state = || player::read(&session).map(|r| r.track.state).unwrap_or(State::None);
    let was = state();
    button("6 play / pause", &session, Button::Toggle, || state() != was);
    let paused = state();
    button("6 play / pause back", &session, Button::Toggle, || state() != paused);

    let (tx, rx) = mpsc::channel();
    if let Err(e) = player::listen(&session, move || { let _ = tx.send(()); }) {
        say("7 news", code(&e));
    }
    std::thread::sleep(Duration::from_millis(1500));
    while rx.try_recv().is_ok() {}
    let before = title(&session);
    println!(">> Now skip one song in Spotify itself, any way you like. Waiting up to 60 seconds.");
    match until(Duration::from_secs(60), || rx.try_recv().is_ok() && title(&session) != before) {
        Some(_) => say("7 news after your skip", "yes"),
        None => say("7 news after your skip", "none in 60 s"),
    }
    println!("DONE");
    0
}

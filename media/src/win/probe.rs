//! `--probe`: the owner's test against a live Spotify. Prints codes, numbers and yes or no, never a title or an artist,
//! because the result is handed to someone else.

use super::volume::WinVolumes;
use super::{code, player, start_com};
use crate::line::Button;
use crate::out::State;
use crate::quiet::{low, Volumes};
use std::fmt::Display;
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
        Ok(p) => say("4 cover", format!("{} x {}, Spotify's card {}", p.width, p.height, yes(p.is_card()))),
        Err(e) => say("4 cover", code(&e)),
    }

    let mut v = WinVolumes::new();
    if let Err(e) = v.look() {
        say("5 volume", code(&e));
    }
    let old = v.sessions();
    say("5 volume sessions", format!("{:?}", old.iter().map(|s| s.level).collect::<Vec<_>>()));
    let set: Vec<_> = old.iter().map(|s| v.set(s.instance, low(s.level))).collect();
    std::thread::sleep(Duration::from_millis(1500));
    let quiet: Vec<_> = v.sessions().iter().map(|s| s.level).collect();
    let back: Vec<_> = old.iter().map(|s| v.set(s.instance, s.level)).collect();
    let end: Vec<_> = v.sessions().iter().map(|s| s.level).collect();
    say("5 volume to a fifth", format!("{set:?}, read {quiet:?}"));
    say("5 volume back", format!("{back:?}, read {end:?}"));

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

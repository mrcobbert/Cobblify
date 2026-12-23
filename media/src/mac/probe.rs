//! `--probe`: the owner's test against a live Spotify. Prints codes, numbers and yes or no, never a title, an artist or an
//! address, because the result is handed to someone else.

use super::broadcast::{self, Broadcast};
use super::events::{Play, Spotify, NOT_ALLOWED, WOULD_ASK};
use super::own;
use std::sync::mpsc;
use std::time::{Duration, Instant};

fn say(line: &str, value: impl std::fmt::Display) {
    println!("{line}: {value}");
}

fn yes(b: bool) -> &'static str {
    if b { "yes" } else { "no" }
}

fn code<T>(r: &Result<T, i32>) -> String {
    match r {
        Ok(_) => "ok".into(),
        Err(e) => format!("error {e}"),
    }
}

/// Waits until `done` says so, up to `limit`; the milliseconds it took.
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

fn changed(what: &str, sent: Result<(), i32>, took: Option<u128>) {
    match took {
        Some(ms) => say(what, format!("{}, changed yes, {ms} ms", code(&sent))),
        None => say(what, format!("{}, changed no", code(&sent))),
    }
}

/// `full`: all steps. Otherwise only lines 1 to 3 without asking (the check of a changed helper). Exit code 0: every step ran.
pub fn run(full: bool, restarted: bool) -> i32 {
    say("1 replaced itself at start", yes(restarted));
    say("1 own responsible process", yes(own::is_own()));
    if !own::is_own() {
        println!("STOP: nothing was sent to Spotify");
        return 3;
    }
    let Some(spotify) = Spotify::find() else {
        println!("STOP: Spotify is not open. Open it, play a song, and start this test again");
        return 4;
    };
    steps(&spotify, full)
}

pub fn steps(spotify: &Spotify, full: bool) -> i32 {
    let before = spotify.permission(false);
    say("2 permission before", before);
    if !full {
        return 0;
    }
    if before == WOULD_ASK {
        println!(">> A question appears now. If it names \"Cobblify Music Helper\", press Allow. Any other name: Don't Allow.");
    }
    let after = if before == WOULD_ASK { spotify.permission(true) } else { before };
    say("3 permission after", after);
    if after != 0 {
        println!("{}", if after == NOT_ALLOWED { "STOP: not allowed" } else { "STOP: no permission" });
        return 5;
    }

    let (title, artist, id) = (spotify.title(), spotify.artist(), spotify.id());
    let has = |r: &Result<String, i32>| r.as_ref().is_ok_and(|t| !t.is_empty());
    say("4 current song read at start", format!("title {}, artist {}, id {}", yes(has(&title)), yes(has(&artist)), yes(has(&id))));
    if let Err(e) = &title {
        say("4 title error", e);
    }
    let kind = id.as_deref().unwrap_or("").split(':').nth(1).unwrap_or("none").to_string();
    say("4 kind", if ["track", "episode", "ad", "local"].contains(&kind.as_str()) { kind.as_str() } else { "other" });
    say("4 state", format!("{:?}", spotify.play()));
    let duration = spotify.duration();
    say("4 duration", match duration {
        Ok(d) if d > 10_000.0 => "in milliseconds".into(),
        Ok(d) if d > 0.0 => "in seconds".into(),
        other => format!("{other:?}"),
    });
    say("4 position read", code(&spotify.position()));
    match spotify.art() {
        Ok(a) if a.is_empty() => say("4b artwork address", "empty"),
        Ok(a) => {
            let scheme = a.split("://").next().filter(|s| s.len() < 8).unwrap_or("none");
            let host = a.split("://").nth(1).and_then(|r| r.split('/').next()).unwrap_or("none");
            say("4b artwork address", format!("yes, {scheme}, host {host}"));
        }
        Err(e) => say("4b artwork address", format!("error {e}")),
    }

    match spotify.volume() {
        Err(e) => say("5b volume", format!("cannot be read, error {e}")),
        Ok(old) => {
            let quiet = (u32::from(old) * 20 + 50) / 100;
            let quiet = if old > 0 { quiet.max(1) } else { 0 } as u8;
            let set = spotify.set_volume(quiet, true);
            std::thread::sleep(Duration::from_millis(1500));
            let low = spotify.volume();
            let back = spotify.set_volume(old, true);
            std::thread::sleep(Duration::from_millis(300));
            let end = spotify.volume();
            say("5b volume", format!("was {old}; set {quiet} {}, read {low:?}; set {old} {}, read {end:?}", code(&set), code(&back)));
        }
    }

    let wait = Duration::from_secs(4);
    let now = || spotify.id().unwrap_or_default();
    let start = now();
    let r = spotify.next();
    changed("5 next", r, until(wait, || { let n = now(); !n.is_empty() && n != start }));
    std::thread::sleep(Duration::from_millis(800));
    let second = now();
    let r = spotify.previous();
    changed("5 previous", r, until(wait, || { let n = now(); !n.is_empty() && n != second }));
    let state = spotify.play().unwrap_or(Play::Stopped);
    let r = spotify.toggle();
    changed("5 play / pause", r, until(wait, || spotify.play().is_ok_and(|p| p != state)));
    let paused = spotify.play().unwrap_or(Play::Stopped);
    let r = spotify.toggle();
    changed("5 play / pause back", r, until(wait, || spotify.play().is_ok_and(|p| p != paused)));

    let (tx, rx) = mpsc::channel::<Broadcast>();
    broadcast::listen(move |b| {
        let _ = tx.send(b);
    });
    broadcast::run(0.5);
    while rx.try_recv().is_ok() {}
    println!(">> Now skip one song in Spotify itself, any way you like. Waiting up to 60 seconds.");
    let start = Instant::now();
    let mut got = None;
    while got.is_none() && start.elapsed() < Duration::from_secs(60) {
        broadcast::run(0.25);
        got = rx.try_recv().ok();
    }
    match got {
        None => say("6 broadcast after your skip", "none in 60 s"),
        Some(b) => {
            say("6 broadcast after your skip", "yes");
            say("6 fields", b.fields.join(", "));
            say("6 title and artist present", format!("{}, {}", yes(!b.title.is_empty()), yes(!b.artist.is_empty())));
            say("6 duration", if b.duration > 10_000.0 { "in milliseconds" } else if b.duration > 0.0 { "in seconds" } else { "none" });
        }
    }
    println!("DONE");
    0
}

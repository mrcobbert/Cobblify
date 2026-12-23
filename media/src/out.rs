//! What the helper says: one JSON line each, never over 4 KB, and a song line only when something changed.

use std::io::Write;
use std::sync::Mutex;
use std::time::Instant;

/// The longest title, artist or address, in characters.
const FIELD: usize = 256;
/// A position further off than this from where the last line led is said again (somebody moved in the song).
const DRIFT_MS: u64 = 1500;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum State {
    Playing,
    Paused,
    #[default]
    None,
}

/// Whether macOS lets this program control Spotify.
#[cfg_attr(windows, allow(dead_code))] // only macOS has one
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum Permission {
    #[default]
    NoneNeeded,
    Granted,
    Undecided,
    Denied,
    Unavailable,
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Track {
    pub state: State,
    pub title: String,
    pub artist: String,
    /// Milliseconds, both.
    pub position: u64,
    pub duration: u64,
    pub previous: bool,
    pub toggle: bool,
    pub next: bool,
    pub permission: Permission,
    /// The cover's address (macOS).
    pub art: String,
}

/// A JSON string of at most [`FIELD`] characters. Control characters are left out.
pub fn quoted(s: &str) -> String {
    let mut out = String::from("\"");
    for c in s.chars().filter(|c| !c.is_control()).take(FIELD) {
        if c == '"' || c == '\\' {
            out.push('\\');
        }
        out.push(c);
    }
    out.push('"');
    out
}

fn line(t: &Track, position: u64, volume: i32, quiet: bool) -> String {
    let state = match t.state {
        State::Playing => "playing",
        State::Paused => "paused",
        State::None => "none",
    };
    let permission = match t.permission {
        Permission::NoneNeeded => "none-needed",
        Permission::Granted => "granted",
        Permission::Undecided => "undecided",
        Permission::Denied => "denied",
        Permission::Unavailable => "unavailable",
    };
    // An address that has to be cut is no address.
    let art = if t.art.chars().count() > FIELD { "" } else { &t.art };
    format!(
        "{{\"state\":\"{state}\",\"title\":{},\"artist\":{},\"position\":{position},\"duration\":{},\"volume\":{volume},\"quiet\":{quiet},\
         \"previous\":{},\"toggle\":{},\"next\":{},\"permission\":\"{permission}\",\"art\":{}}}",
        quoted(&t.title),
        quoted(&t.artist),
        t.duration,
        t.previous,
        t.toggle,
        t.next,
        quoted(art),
    )
}

struct Said {
    track: Track,
    volume: i32,
    quiet: bool,
    at: Instant,
}

#[derive(Default)]
struct Now {
    track: Track,
    /// When `track.position` was true.
    at: Option<Instant>,
    volume: Option<(i32, bool)>,
    said: Option<Said>,
}

/// Standard output, shared by the threads.
pub struct Out<W: Write> {
    now: Mutex<(Now, W)>,
}

impl<W: Write> Out<W> {
    pub fn new(to: W) -> Out<W> {
        Out { now: Mutex::new((Now::default(), to)) }
    }

    pub fn say(&self, line: &str) {
        let mut g = self.now.lock().unwrap_or_else(|e| e.into_inner());
        write(&mut g.1, line);
    }

    /// The song as read just now.
    pub fn song(&self, track: Track) {
        let mut g = self.now.lock().unwrap_or_else(|e| e.into_inner());
        g.0.track = track;
        g.0.at = Some(Instant::now());
        tell(&mut g);
    }

    /// Spotify's level in percent, -1 when unknown.
    pub fn volume(&self, level: i32, quiet: bool) {
        let mut g = self.now.lock().unwrap_or_else(|e| e.into_inner());
        g.0.volume = Some((level, quiet));
        tell(&mut g);
    }
}

fn write<W: Write>(to: &mut W, line: &str) {
    // Nobody reads any more: the end of standard input ends this program.
    let _ = to.write_all(format!("{line}\n").as_bytes()).and_then(|()| to.flush());
}

fn moved(t: &Track, at: Instant) -> u64 {
    if t.state == State::Playing { t.position + at.elapsed().as_millis() as u64 } else { t.position }
}

fn tell<W: Write>(g: &mut (Now, W)) {
    let (now, to) = g;
    let Some(at) = now.at else {
        return;
    };
    let (volume, quiet) = now.volume.unwrap_or((-1, false));
    let position = moved(&now.track, at);
    if let Some(s) = &now.said {
        let same = Track { position: 0, ..s.track.clone() } == Track { position: 0, ..now.track.clone() };
        if same && s.volume == volume && s.quiet == quiet && moved(&s.track, s.at).abs_diff(position) <= DRIFT_MS {
            return;
        }
    }
    write(to, &line(&now.track, position, volume, quiet));
    now.said = Some(Said { track: Track { position, ..now.track.clone() }, volume, quiet, at: Instant::now() });
}

#[cfg(test)]
mod tests {
    use super::*;

    fn song(title: &str) -> Track {
        Track { state: State::Playing, title: title.into(), artist: "a".into(), position: 1000, duration: 5000, next: true, ..Track::default() }
    }

    fn lines(o: &Out<Vec<u8>>) -> Vec<String> {
        String::from_utf8(o.now.lock().unwrap().1.clone()).unwrap().lines().map(String::from).collect()
    }

    #[test]
    fn strings_stay_strings() {
        assert_eq!(quoted("a\"b\\c"), r#""a\"b\\c""#);
        assert_eq!(quoted("a\nb\u{0}c\u{7f}d\u{85}e"), "\"abcde\"");
        assert_eq!(quoted("夜に駆ける 🎵"), "\"夜に駆ける 🎵\"");
        assert_eq!(quoted(&"é".repeat(300)).chars().count(), 258);
    }

    #[test]
    fn the_worst_line_is_under_four_kilobytes() {
        let t = Track { artist: "\\".repeat(999), art: "🎵".repeat(256), ..song(&"🎵".repeat(999)) };
        let l = line(&t, u64::MAX, 100, true);
        assert!(l.len() < 4096, "{}", l.len());
        assert!(line(&Track { art: "x".repeat(257), ..song("") }, 0, 1, false).ends_with("\"art\":\"\"}"));
    }

    #[test]
    fn the_whole_line() {
        let o = Out::new(Vec::new());
        o.volume(70, false);
        assert!(lines(&o).is_empty(), "no song read yet");
        o.song(Track { state: State::Paused, ..song("T") });
        assert_eq!(
            lines(&o),
            [r#"{"state":"paused","title":"T","artist":"a","position":1000,"duration":5000,"volume":70,"quiet":false,"previous":false,"toggle":false,"next":true,"permission":"none-needed","art":""}"#]
        );
    }

    #[test]
    fn only_changes_are_said() {
        let o = Out::new(Vec::new());
        o.song(song("T"));
        o.song(song("T"));
        assert_eq!(lines(&o).len(), 1);
        o.volume(70, false);
        o.volume(70, false);
        assert_eq!(lines(&o).len(), 2);
        o.volume(14, true);
        assert_eq!(lines(&o).len(), 3);
        o.song(Track { position: 9000, ..song("T") });
        assert_eq!(lines(&o).len(), 4, "moved in the song");
        o.song(Track { position: 9000, state: State::Paused, ..song("T") });
        o.song(song("U"));
        assert_eq!(lines(&o).len(), 6);
    }
}

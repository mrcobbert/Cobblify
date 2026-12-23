//! Spotify on macOS as the engine sees it: the song from Apple events when the player allowed them, else from Spotify's own
//! broadcast (which has no cover, and nothing to control).

use super::broadcast::Broadcast;
use super::events::{Play, Spotify, NOT_ALLOWED, WOULD_ASK};
use super::own;
use crate::engine::{Player, ToSong};
use crate::line::Button;
use crate::out::{Permission, State, Track};
use crate::quiet::{Level, Session, Set, Volumes};
use std::sync::mpsc::Sender;
use std::time::{Duration, Instant};

pub enum News {
    Broadcast(Broadcast),
    /// The player answered the system's question.
    Answered,
}

pub struct MacPlayer {
    news: Sender<ToSong<News>>,
    /// The game said a question is welcome; forgotten when Spotify closes.
    ask: bool,
    /// The question is on screen.
    asking: bool,
    heard: Option<(Broadcast, Instant)>,
    last: Track,
    /// Reads that failed in a row.
    failed: u32,
    /// The last look got a song from Spotify itself.
    settled: bool,
}

impl MacPlayer {
    pub fn new(news: Sender<ToSong<News>>) -> MacPlayer {
        MacPlayer { news, ask: false, asking: false, heard: None, last: Track::default(), failed: 0, settled: false }
    }

    fn permission(&mut self, s: &Spotify) -> Permission {
        if !own::is_own() {
            return Permission::Unavailable;
        }
        match s.permission(false) {
            0 => Permission::Granted,
            NOT_ALLOWED => Permission::Denied,
            WOULD_ASK => {
                if std::mem::take(&mut self.ask) && !std::mem::replace(&mut self.asking, true) {
                    let tx = self.news.clone();
                    // The question stays up until it is answered; the song goes on meanwhile.
                    std::thread::spawn(move || {
                        if let Some(s) = Spotify::find() {
                            s.permission(true);
                        }
                        let _ = tx.send(ToSong::News(News::Answered));
                    });
                }
                Permission::Undecided
            }
            _ => Permission::Undecided, // Spotify is just starting or closing
        }
    }

    fn from_broadcast(&self, permission: Permission) -> Track {
        let Some((b, at)) = &self.heard else {
            return Track { permission, ..Track::default() };
        };
        let state = match b.state.as_str() {
            "Playing" => State::Playing,
            "Paused" => State::Paused,
            _ => return Track { permission, ..Track::default() },
        };
        let mut position = (b.position.max(0.0) * 1000.0) as u64;
        if state == State::Playing {
            position += at.elapsed().as_millis() as u64;
        }
        let duration = b.duration.max(0.0) as u64;
        Track {
            state,
            title: b.title.clone(),
            artist: if b.artist.trim().is_empty() { b.album.clone() } else { b.artist.clone() },
            position: position.min(duration),
            duration,
            permission,
            ..Track::default()
        }
    }

    fn ask_spotify(s: &Spotify) -> Result<Track, i32> {
        let state = match s.play()? {
            Play::Playing => State::Playing,
            Play::Paused => State::Paused,
            Play::Stopped => return Ok(Track { permission: Permission::Granted, ..Track::default() }),
        };
        let id = s.id()?;
        let ad = id.starts_with("spotify:ad:");
        let duration = s.duration()?.max(0.0) as u64;
        let mut artist = s.artist()?;
        if artist.trim().is_empty() {
            artist = s.album().unwrap_or_default(); // a podcast's show
        }
        Ok(Track {
            state,
            title: s.title()?,
            artist,
            position: ((s.position()?.max(0.0) * 1000.0) as u64).min(duration),
            duration,
            previous: !ad,
            toggle: true,
            next: !ad,
            permission: Permission::Granted,
            art: s.art().unwrap_or_default(),
        })
    }
}

impl Player for MacPlayer {
    type News = News;

    fn news(&mut self, news: News) {
        match news {
            News::Broadcast(b) => self.heard = Some((b, Instant::now())),
            News::Answered => self.asking = false,
        }
    }

    fn ask(&mut self) {
        self.ask = true;
    }

    fn press(&mut self, button: Button) {
        let Some(s) = Spotify::find() else {
            return;
        };
        let _ = match button {
            Button::Previous => s.previous(),
            Button::Toggle => s.toggle(),
            Button::Next => s.next(),
        };
    }

    fn read(&mut self) -> Track {
        self.settled = false;
        let Some(s) = Spotify::find() else {
            // Anybody can send a broadcast: without the app there is no song.
            self.heard = None;
            self.ask = false;
            self.last = Track::default();
            return Track::default();
        };
        let permission = self.permission(&s);
        if permission != Permission::Granted {
            return self.from_broadcast(permission);
        }
        match Self::ask_spotify(&s) {
            Ok(t) => {
                self.failed = 0;
                self.settled = t.state != State::None;
                self.last = t.clone();
                t
            }
            // Between two songs a read can fail; a Spotify that never answers has no song.
            Err(_) => {
                self.failed += 1;
                if self.failed > 3 {
                    self.last = Track { permission, ..Track::default() };
                }
                self.last.clone()
            }
        }
    }

    fn wait(&self) -> Duration {
        // Until there is a song it looks often, so Spotify opened, or opened again, shows at once.
        Duration::from_secs(if self.settled { 5 } else { 1 })
    }
}

/// Spotify's own volume: one level for the whole app.
pub struct MacVolumes {
    /// What Spotify said last, or was told last: for an end at which it does not answer in time.
    known: Option<Level>,
    /// Spotify takes one percent less than it is given (12 became 11 and 59 became 58, 2026-12-23), so it is given this much
    /// more; else every quiet would cost one percent. Its answers show whether a later version still does.
    more: u8,
    /// What it was given, until its next answer.
    given: Option<u8>,
    end: bool,
}

impl Default for MacVolumes {
    fn default() -> MacVolumes {
        MacVolumes { known: None, more: 1, given: None, end: false }
    }
}

const ONLY: u64 = 1;

impl MacVolumes {
    /// The app, if it may be asked. At the end there is no time to look that up: an event that is not allowed just fails.
    fn allowed(&self, s: &Spotify) -> bool {
        self.end || s.permission(false) == 0
    }
}

impl Volumes for MacVolumes {
    fn sessions(&mut self) -> Vec<Session> {
        let Some(s) = Spotify::find().map(|s| s.hurried(self.end)) else {
            self.known = None;
            return Vec::new();
        };
        let level = if self.allowed(&s) { s.volume().ok().map(|v| Level::from(v) * 100) } else { None };
        if let (Some(level), Some(given)) = (level, self.given.take()) {
            let read = (level / 100) as u8;
            if (1..100).contains(&given) && (read == given || read + 1 == given) {
                self.more = given - read;
            }
        }
        self.known = level.or(self.known);
        let level = if self.end { self.known } else { level };
        level.map(|level| Session { id: ONLY, instance: ONLY, level }).into_iter().collect()
    }

    fn set(&mut self, _: u64, level: Level) -> Set {
        let Some(s) = Spotify::find().map(|s| s.hurried(self.end)).filter(|s| self.allowed(s)) else {
            return Set::Unsure;
        };
        self.known = Some(level);
        let percent = match ((level + 50) / 100) as u8 {
            0 => 0,
            p => (p + self.more).min(100),
        };
        self.given = Some(percent);
        // At the end it is sent first of all, in case no answer comes before this program is gone.
        if self.end {
            let _ = s.set_volume(percent, false);
        }
        match s.set_volume(percent, true) {
            Ok(()) => Set::Done,
            Err(_) => Set::Unsure,
        }
    }

    fn hurry(&mut self) {
        self.end = true;
    }
}

//! Spotify's song and buttons through the system's media session (what the volume flyout shows).

use super::{start_com, wait};
use crate::cover::{self, Picture};
use crate::engine::{Output, Player, ToSong};
use crate::line::Button;
use crate::out::{State, Track};
use crate::select::{is_spotify_app, LastSong};
use std::hash::{DefaultHasher, Hash, Hasher};
use std::sync::mpsc::Sender;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use windows::core::{Error, Result};
use windows::Foundation::TypedEventHandler;
use windows::Graphics::Imaging::{BitmapAlphaMode, BitmapDecoder, BitmapPixelFormat, BitmapTransform, ColorManagementMode, ExifOrientationMode};
use windows::Media::Control::{
    GlobalSystemMediaTransportControlsSession as Session, GlobalSystemMediaTransportControlsSessionManager as Manager,
    GlobalSystemMediaTransportControlsSessionPlaybackStatus as Status,
};
use windows::Win32::Foundation::E_INVALIDARG;

/// Looked at again this often without news.
const RESCAN: Duration = Duration::from_secs(2);
/// Spotify hands over the new cover a little after the new title.
const COVER_AT: [Duration; 3] = [Duration::from_millis(300), Duration::from_millis(1000), Duration::from_millis(3000)];
const COVER_BYTES: u64 = 4 << 20;
const COVER_SIDE: u32 = 1024;
/// Windows counts time from 1601, in tenths of a microsecond.
const TICKS_TO_UNIX: i64 = 116_444_736_000_000_000;

pub fn manager() -> Result<Manager> {
    wait(Manager::RequestAsync()?)
}

/// Spotify's session. Only the identifier of any other program's session is looked at.
pub fn spotify(manager: &Manager) -> Result<Option<Session>> {
    let mut found = None;
    for s in manager.GetSessions()? {
        if !is_spotify_app(&s.SourceAppUserModelId()?.to_string_lossy()) {
            continue;
        }
        let playing = s.GetPlaybackInfo().and_then(|i| i.PlaybackStatus()).is_ok_and(|p| p == Status::Playing);
        if playing || found.is_none() {
            found = Some(s);
        }
        if playing {
            break;
        }
    }
    Ok(found)
}

fn now() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| (d.as_nanos() / 100) as i64) + TICKS_TO_UNIX
}

/// Milliseconds into the song: the position was true at `updated`.
fn position(at: i64, updated: i64, now: i64, end: i64, playing: bool) -> u64 {
    let since = now - updated;
    let moved = if playing && (0..=end).contains(&since) { since } else { 0 };
    ((at + moved).clamp(0, end.max(0)) / 10_000) as u64
}

pub struct Read {
    pub track: Track,
    pub album: String,
    /// Between two songs: neither playing nor paused.
    changing: bool,
}

pub fn read(s: &Session) -> Result<Read> {
    let info = s.GetPlaybackInfo()?;
    let status = info.PlaybackStatus()?;
    let changing = matches!(status, Status::Changing | Status::Opened);
    let state = match status {
        Status::Playing => State::Playing,
        Status::Paused | Status::Changing | Status::Opened => State::Paused,
        _ => State::None,
    };
    let m = wait(s.TryGetMediaPropertiesAsync()?)?;
    let title = m.Title()?.to_string_lossy();
    let album = m.AlbumTitle().map(|t| t.to_string_lossy()).unwrap_or_default();
    if state == State::None || title.trim().is_empty() {
        return Ok(Read { track: Track::default(), album, changing });
    }
    let mut artist = m.Artist()?.to_string_lossy();
    if artist.trim().is_empty() {
        artist = album.clone(); // a podcast's show
    }
    let time = s.GetTimelineProperties()?;
    let end = time.EndTime()?.Duration;
    let at = position(time.Position()?.Duration, time.LastUpdatedTime()?.UniversalTime, now(), end, state == State::Playing);
    let c = info.Controls()?;
    let track = Track {
        state,
        title,
        artist,
        position: at,
        duration: (end.max(0) / 10_000) as u64,
        previous: c.IsPreviousEnabled()?,
        toggle: c.IsPlayPauseToggleEnabled()? || c.IsPlayEnabled()? || c.IsPauseEnabled()?,
        next: c.IsNextEnabled()?,
        ..Track::default()
    };
    Ok(Read { track, album, changing })
}

pub fn press(s: &Session, button: Button) -> Result<bool> {
    wait(match button {
        Button::Previous => s.TrySkipPreviousAsync()?,
        Button::Toggle => s.TryTogglePlayPauseAsync()?,
        Button::Next => s.TrySkipNextAsync()?,
    })
}

/// The cover as Windows has it, decoded by Windows itself; refused by its size before a pixel is decoded.
pub fn picture(s: &Session) -> Result<Picture> {
    let stream = wait(wait(s.TryGetMediaPropertiesAsync()?)?.Thumbnail()?.OpenReadAsync()?)?;
    if stream.Size()? > COVER_BYTES {
        return Err(Error::from_hresult(E_INVALIDARG));
    }
    let decoder = wait(BitmapDecoder::CreateAsync(&stream)?)?;
    let (width, height) = (decoder.PixelWidth()?, decoder.PixelHeight()?);
    if width == 0 || height == 0 || width > COVER_SIDE || height > COVER_SIDE {
        return Err(Error::from_hresult(E_INVALIDARG));
    }
    let pixels = wait(decoder.GetPixelDataTransformedAsync(
        BitmapPixelFormat::Rgba8,
        BitmapAlphaMode::Straight,
        &BitmapTransform::new()?,
        ExifOrientationMode::IgnoreExifOrientation,
        ColorManagementMode::DoNotColorManage,
    )?)?;
    Ok(Picture { width: width as usize, height: height as usize, rgba: pixels.DetachPixelData()?.to_vec() })
}

pub fn fingerprint(rgb: &[u8]) -> u64 {
    let mut h = DefaultHasher::new();
    rgb.hash(&mut h);
    h.finish()
}

/// Calls `f` whenever the session says that something changed.
pub fn listen(s: &Session, f: impl Fn() + Send + Clone + 'static) -> Result<()> {
    let g = f.clone();
    s.MediaPropertiesChanged(&TypedEventHandler::new(move |_, _| {
        g();
        Ok(())
    }))?;
    let g = f.clone();
    s.PlaybackInfoChanged(&TypedEventHandler::new(move |_, _| {
        g();
        Ok(())
    }))?;
    s.TimelinePropertiesChanged(&TypedEventHandler::new(move |_, _| {
        f();
        Ok(())
    }))?;
    Ok(())
}

/// The cover of the song that is on: which tries are left, and what was said last.
struct Cover {
    since: Instant,
    tries: usize,
    said: bool,
    album: String,
}

pub struct WinPlayer {
    news: Sender<ToSong<()>>,
    say: Output,
    /// One for the program's life: asking again and again leaks inside Windows.
    manager: Option<Manager>,
    session: Option<Session>,
    song: (String, String),
    shown: LastSong,
    cover: Option<Cover>,
    last: Option<(u64, String)>,
    number: u32,
}

impl WinPlayer {
    pub fn new(news: Sender<ToSong<()>>, say: Output) -> WinPlayer {
        start_com();
        WinPlayer { news, say, manager: None, session: None, song: Default::default(), shown: LastSong::default(), cover: None, last: None, number: 0 }
    }

    fn find(&mut self) -> Result<Option<Session>> {
        if self.manager.is_none() {
            let m = manager()?;
            let tx = self.news.clone();
            m.SessionsChanged(&TypedEventHandler::new(move |_, _| {
                let _ = tx.send(ToSong::News(()));
                Ok(())
            }))?;
            self.manager = Some(m);
        }
        let now = spotify(self.manager.as_ref().unwrap())?;
        if now != self.session {
            if let Some(s) = &now {
                let tx = self.news.clone();
                listen(s, move || {
                    let _ = tx.send(ToSong::News(()));
                })?;
            }
            self.session = now.clone();
        }
        Ok(now)
    }

    /// Says the cover once it is this song's. Until it differs from the last song's it may be the old one, unless the album
    /// is the same; after the last try it is taken as it is.
    fn cover(&mut self, s: &Session) {
        let Some(c) = &mut self.cover else {
            return;
        };
        if c.said || c.tries >= COVER_AT.len() || c.since.elapsed() < COVER_AT[c.tries] {
            return;
        }
        c.tries += 1;
        let Some(rgb) = picture(s).ok().and_then(|p| p.small()) else {
            return;
        };
        let print = fingerprint(&rgb);
        let same = self.last.as_ref().is_some_and(|(p, album)| *p == print && (*album != c.album || album.is_empty()));
        if same && c.tries < COVER_AT.len() {
            return;
        }
        c.said = true;
        self.last = Some((print, c.album.clone()));
        self.number += 1;
        cover::say(&self.say, self.number, &rgb);
    }
}

impl Player for WinPlayer {
    type News = ();

    /// Windows sends several at once; one look answers them all.
    const SETTLE: Duration = Duration::from_millis(30);

    fn news(&mut self, (): ()) {}

    fn press(&mut self, button: Button) {
        if let Some(s) = &self.session {
            let _ = press(s, button);
        }
    }

    fn read(&mut self) -> Track {
        let Ok(Some(s)) = self.find() else {
            self.song = Default::default();
            self.shown = LastSong::default();
            self.cover = None;
            return Track::default(); // Spotify is closed
        };
        let Ok(mut r) = read(&s) else {
            return self.shown.of(None, Instant::now());
        };
        if r.changing && r.track.state != State::None && self.shown.state() != State::None {
            r.track.state = self.shown.state();
        }
        let song = (r.track.title.clone(), r.track.artist.clone());
        if r.track.state == State::None {
            self.cover = None;
        } else if song != self.song || self.cover.is_none() {
            self.cover = Some(Cover { since: Instant::now(), tries: 0, said: false, album: r.album });
        } else {
            self.cover(&s);
        }
        self.song = song;
        self.shown.of(Some(r.track), Instant::now())
    }

    fn wait(&self) -> Duration {
        if self.shown.waiting() {
            return Duration::from_millis(200);
        }
        match &self.cover {
            Some(c) if !c.said && c.tries < COVER_AT.len() => {
                COVER_AT[c.tries].saturating_sub(c.since.elapsed()).max(Duration::from_millis(10)).min(RESCAN)
            }
            _ => RESCAN,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::position;

    #[test]
    fn a_position_is_as_old_as_its_time() {
        let s = 10_000_000;
        assert_eq!(position(30 * s, 100 * s, 105 * s, 200 * s, true), 35_000);
        assert_eq!(position(30 * s, 100 * s, 105 * s, 200 * s, false), 30_000);
        assert_eq!(position(198 * s, 100 * s, 105 * s, 200 * s, true), 200_000, "never past the end");
        assert_eq!(position(30 * s, 0, i64::MAX / 2, 200 * s, true), 30_000, "no time given");
        assert_eq!(position(30 * s, 110 * s, 105 * s, 200 * s, true), 30_000, "a time to come");
        assert_eq!(position(-5, 0, 0, -9, true), 0);
    }
}

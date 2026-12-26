//! Which programs are Spotify, on Windows. Exact names only: a browser that plays Spotify's web page is not, and no other
//! program's song is ever read. And which song is shown while Windows is between two.

use crate::out::{State, Track};
use std::time::{Duration, Instant};

/// How long the last song stays when Windows says that there is none, as it may for a moment between two songs.
const KEEP: Duration = Duration::from_secs(1);

#[derive(Default)]
pub struct LastSong {
    song: Track,
    read: Option<Instant>,
    lost: Option<Instant>,
}

impl LastSong {
    /// The song to show, given what Windows says now.
    pub fn of(&mut self, now: Option<Track>, at: Instant) -> Track {
        if let Some(t) = now.filter(|t| t.state != State::None) {
            *self = LastSong { song: t.clone(), read: Some(at), lost: None };
            return t;
        }
        let lost = *self.lost.get_or_insert(at);
        if at.duration_since(lost) >= KEEP {
            self.song = Track::default();
        }
        let mut t = self.song.clone();
        if let (State::Playing, Some(read)) = (t.state, self.read) {
            t.position = (t.position + at.duration_since(read).as_millis() as u64).min(t.duration);
        }
        t
    }

    /// Playing, paused, or no song at all.
    #[cfg_attr(not(windows), allow(dead_code))]
    pub fn state(&self) -> State {
        self.song.state
    }

    /// A song is shown that Windows does not name any more: look again soon.
    pub fn waiting(&self) -> bool {
        self.lost.is_some() && self.song.state != State::None
    }
}

/// The app identifier of a media session: spotify.com's build, or the Microsoft Store's.
pub fn is_spotify_app(id: &str) -> bool {
    id.eq_ignore_ascii_case("Spotify.exe") || id.starts_with("SpotifyAB.SpotifyMusic_")
}

/// The full path of the program behind a sound session.
pub fn is_spotify_program(path: &str) -> bool {
    path.rsplit(['\\', '/']).next().is_some_and(|name| name.eq_ignore_ascii_case("Spotify.exe"))
}

/// A steady number for a session's name; the name itself holds the user's folder and is never written down.
pub fn hash(text: &[u16]) -> u64 {
    text.iter().flat_map(|u| u.to_le_bytes()).fold(0xCBF2_9CE4_8422_2325, |h, b| (h ^ u64::from(b)).wrapping_mul(0x100_0000_01B3))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_spotify() {
        for id in ["Spotify.exe", "spotify.exe", "SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify"] {
            assert!(is_spotify_app(id), "{id}");
        }
        for id in ["", "Chrome", "chrome.exe", "msedge.exe", "Chrome._crx_spotify", "NotSpotify.exe", "Spotify.exe.evil.exe", "SpotifyMusic_", "open.spotify.com", "Spotify"] {
            assert!(!is_spotify_app(id), "{id}");
        }
    }

    #[test]
    fn only_spotifys_sound() {
        for p in ["C:\\Users\\a\\AppData\\Roaming\\Spotify\\Spotify.exe", "C:\\Program Files\\WindowsApps\\SpotifyAB.SpotifyMusic_1\\spotify.exe"] {
            assert!(is_spotify_program(p), "{p}");
        }
        for p in ["", "C:\\Spotify\\chrome.exe", "C:\\Spotify.exe\\javaw.exe", "C:\\x\\NotSpotify.exe"] {
            assert!(!is_spotify_program(p), "{p}");
        }
    }

    #[test]
    fn between_two_songs_the_last_one_stays_for_a_moment() {
        let start = Instant::now();
        let at = |ms: u64| start + Duration::from_millis(ms);
        let song = |title: &str| Track { state: State::Playing, title: title.into(), position: 1_000, duration: 1_400, ..Track::default() };
        let mut last = LastSong::default();
        assert_eq!(last.of(None, at(0)), Track::default());
        assert!(!last.waiting());
        assert_eq!(last.of(Some(song("a")), at(100)), song("a"));
        // an error, or a song without a name
        assert_eq!(last.of(None, at(300)), Track { position: 1_200, ..song("a") });
        assert!(last.waiting());
        assert_eq!(last.of(Some(Track::default()), at(1_299)), Track { position: 1_400, ..song("a") }, "never past the end");
        assert_eq!(last.of(Some(song("b")), at(1_299)), song("b"));
        assert!(!last.waiting());
        assert_eq!(last.of(None, at(2_000)).title, "b");
        assert_eq!(last.of(None, at(3_000)), Track::default(), "a second later there is none");
        assert!(!last.waiting());
        assert_eq!(last.of(None, at(3_100)), Track::default());
    }

    #[test]
    fn a_steady_number() {
        assert_eq!(hash(&[]), 0xCBF2_9CE4_8422_2325);
        // FNV-1a over the bytes 61 00, worked out apart from this code.
        assert_eq!(hash(&[0x61]), 0x089B_E207_B544_F1E4);
        assert_ne!(hash(&[1, 2]), hash(&[2, 1]));
    }
}

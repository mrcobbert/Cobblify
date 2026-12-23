//! Which programs are Spotify, on Windows. Exact names only: a browser that plays Spotify's web page is not, and no other
//! program's song is ever read.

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
    fn a_steady_number() {
        assert_eq!(hash(&[]), 0xCBF2_9CE4_8422_2325);
        // FNV-1a over the bytes 61 00, worked out apart from this code.
        assert_eq!(hash(&[0x61]), 0x089B_E207_B544_F1E4);
        assert_ne!(hash(&[1, 2]), hash(&[2, 1]));
    }
}

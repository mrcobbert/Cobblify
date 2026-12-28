//! The game's own accent and font, so the launcher looks like the client you play (0.18
//! decision 8). Read-only: the mod owns `cobblify.json`.
//!
//! - Prism (kind "prism"): `<instance game dir>/config/cobblify.json` of Cobblify's
//!   Ornithe instance (`ornithe::saved_game_dir`).
//!
//! Tokens are passed through as written, lowercased; the frontend maps them to colours with a
//! table checked against `GuiTheme.Accent`. An accent can also be a colour the player mixed,
//! `#rrggbb` (`GuiTheme.hexToken`). Anything missing or malformed reads as "no preference" and
//! the launcher uses its default.

use serde::Serialize;
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize)]
pub struct GameTheme {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub accent: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub font: Option<String>,
}

/// Where the config of `kind` ("prism") lives, if it can be known.
pub fn config_path(kind: &str, game_dir: Option<&str>) -> Option<PathBuf> {
    match kind {
        "prism" => game_dir.map(|dir| Path::new(dir).join("config").join("cobblify.json")),
        _ => None,
    }
}

fn token(value: Option<&serde_json::Value>) -> Option<String> {
    let t = value?.as_str()?.trim().to_ascii_lowercase();
    let ok = !t.is_empty()
        && t.len() <= 32
        && t.bytes().all(|b| b.is_ascii_lowercase() || b == b'-');
    ok.then_some(t)
}

/// A mixed colour: exactly `#` and six hex digits, lowercased.
fn picked_colour(value: Option<&serde_json::Value>) -> Option<String> {
    let t = value?.as_str()?.trim().to_ascii_lowercase();
    let digits = t.strip_prefix('#')?;
    (digits.len() == 6 && digits.bytes().all(|b| b.is_ascii_hexdigit())).then_some(t)
}

pub fn read(path: &Path) -> GameTheme {
    let Ok(raw) = fs::read(path) else {
        return GameTheme::default();
    };
    let Ok(doc) = serde_json::from_slice::<serde_json::Value>(&raw) else {
        return GameTheme::default();
    };
    let font = token(doc.get("guiFont")).filter(|f| f == "minecraft" || f == "modern");
    GameTheme {
        accent: picked_colour(doc.get("guiAccent")).or_else(|| token(doc.get("guiAccent"))),
        font,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_file(contents: &str) -> PathBuf {
        // a folder of its own (a clock-named one collided between parallel tests); left for the OS to clear
        let dir = tempfile::tempdir().unwrap().keep();
        let path = dir.join("cobblify.json");
        fs::write(&path, contents).unwrap();
        path
    }

    #[test]
    fn a_missing_file_has_no_preference() {
        assert_eq!(read(Path::new("/nonexistent/cobblify.json")), GameTheme::default());
    }

    #[test]
    fn an_invalid_file_has_no_preference() {
        assert_eq!(read(&temp_file("{not json")), GameTheme::default());
        assert_eq!(read(&temp_file("[1,2]")), GameTheme::default());
    }

    #[test]
    fn reads_accent_and_font() {
        let t = read(&temp_file(r#"{"guiAccent":" Pale-Blue ","guiFont":"minecraft","other":1}"#));
        assert_eq!(t.accent.as_deref(), Some("pale-blue"));
        assert_eq!(t.font.as_deref(), Some("minecraft"));
    }

    #[test]
    fn rejects_odd_values() {
        let t = read(&temp_file(r#"{"guiAccent":"<script>","guiFont":"comic"}"#));
        assert_eq!(t, GameTheme::default());
        let t = read(&temp_file(r#"{"guiAccent":42}"#));
        assert_eq!(t.accent, None);
    }

    #[test]
    fn a_mixed_colour_is_an_accent() {
        let accent = |v: &str| read(&temp_file(&format!(r#"{{"guiAccent":"{v}","guiFont":"{v}"}}"#)));
        assert_eq!(accent("#12ab9f").accent.as_deref(), Some("#12ab9f"));
        assert_eq!(accent(" #12AB9F ").accent.as_deref(), Some("#12ab9f"));
        assert_eq!(accent("#12ab9f").font, None, "a font is never a colour");
        for bad in ["#12ab9", "#12ab9f0", "12ab9f", "#12ab9g", "#", "##12ab9", "#12ab9f;", "url(#a)", "#１２ab9f"] {
            assert_eq!(accent(bad), GameTheme::default(), "{bad}");
        }
    }

    #[test]
    fn unknown_tokens_pass_through_for_the_frontend_to_default() {
        assert_eq!(read(&temp_file(r#"{"guiAccent":"ultraviolet"}"#)).accent.as_deref(), Some("ultraviolet"));
    }

    #[test]
    fn config_paths() {
        assert_eq!(config_path("prism", Some("/i/.minecraft")), Some(PathBuf::from("/i/.minecraft/config/cobblify.json")));
        assert_eq!(config_path("prism", None), None);
        assert_eq!(config_path("other", Some("/i/.minecraft")), None);
    }
}

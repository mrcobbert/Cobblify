//! The macOS half: Spotify's broadcast and Apple events to the running Spotify app.

pub mod broadcast;
pub mod cf;
pub mod events;
pub mod own;
pub mod parent;
pub mod player;
pub mod probe;
#[cfg(feature = "stand-in")]
#[allow(dead_code)]
pub mod stand_in;

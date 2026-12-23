//! cobblify-media: tells the mod which song the Spotify desktop app plays, and presses its buttons.
//!
//! Started by the mod with fixed arguments; talks over standard input and output only. It opens no port, uses no network and
//! never writes a song's title anywhere but to the mod.

#[cfg(target_os = "macos")]
mod mac;

use std::process::ExitCode;

#[cfg(target_os = "macos")]
fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let restarted = args.iter().any(|a| a == mac::own::MARK);
    // First of all, while there is one thread and nothing was read: the permission must be this program's own.
    if !mac::own::is_own() && !restarted {
        mac::own::restart_as_own(&args);
    }
    match args.first().map(String::as_str) {
        Some("--probe") => ExitCode::from(mac::probe::run(true, restarted)),
        Some("--probe-permission") => ExitCode::from(mac::probe::run(false, restarted)),
        _ => ExitCode::from(2),
    }
}

#[cfg(not(target_os = "macos"))]
fn main() -> ExitCode {
    ExitCode::from(2)
}

//! cobblify-media: tells the mod which song the Spotify desktop app plays, presses its buttons and sets its volume.
//!
//! Started by the mod with fixed arguments; talks over standard input and output only. It opens no port, uses no network and
//! never writes a song's title anywhere but to the mod.
//!
//! No argument: run. `--ask` (macOS): also ask for the permission, once. `--restore`: put back what a killed helper left of
//! quiet, then exit. `--probe`: the hands-on test.

#[cfg(any(windows, test))]
mod cover;
mod engine;
#[cfg(feature = "stand-in")]
mod fake;
mod line;
#[cfg(target_os = "macos")]
mod mac;
mod out;
mod quiet;
#[cfg(any(windows, test))]
mod select;
#[cfg(windows)]
mod win;

#[cfg(target_os = "macos")]
fn main() {
    use mac::player::{MacPlayer, MacVolumes, News};

    let args: Vec<String> = std::env::args().skip(1).collect();
    let restarted = args.iter().any(|a| a == mac::own::MARK);
    // First of all, while there is one thread and nothing was read: the permission must be this program's own.
    if !mac::own::is_own() && !restarted {
        mac::own::restart_as_own(&args);
    }
    let what = args.first().map(String::as_str).filter(|a| *a != mac::own::MARK);
    match what {
        Some("--probe") => std::process::exit(mac::probe::run(true, restarted)),
        Some("--probe-permission") => std::process::exit(mac::probe::run(false, restarted)),
        None | Some("--ask" | "--restore") => {}
        Some(_) => std::process::exit(2),
    }

    mac::parent::hold_signals();
    mac::parent::watch(engine::end);
    #[cfg(feature = "stand-in")]
    if fake_run(what) {
        loop {
            std::thread::park();
        }
    }
    if what == Some("--restore") {
        engine::restore(MacVolumes::default);
        loop {
            std::thread::park();
        }
    }
    let ask = what == Some("--ask");
    let song = engine::run(&engine::output(), move |news| MacPlayer::new(news, ask), MacVolumes::default);
    let song = std::sync::Mutex::new(song);
    mac::broadcast::listen(move |b| {
        let _ = song.lock().unwrap_or_else(|e| e.into_inner()).send(engine::ToSong::News(News::Broadcast(b)));
    });
    loop {
        mac::broadcast::run(3600.0);
    }
}

#[cfg(windows)]
fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let what = args.first().map(String::as_str);
    win::only_system_libraries();
    match what {
        Some("--probe") => std::process::exit(win::probe::run()),
        None | Some("--restore") => {}
        Some(_) => std::process::exit(2),
    }

    win::parent::watch(engine::end);
    #[cfg(feature = "stand-in")]
    if fake_run(what) {
        loop {
            std::thread::park();
        }
    }
    if what == Some("--restore") {
        engine::restore(win::volume::WinVolumes::new);
    } else {
        let out = engine::output();
        let say = out.clone();
        engine::run(&out, move |news| win::player::WinPlayer::new(news, say), win::volume::WinVolumes::new);
    }
    loop {
        std::thread::park();
    }
}

#[cfg(feature = "stand-in")]
fn fake_run(what: Option<&str>) -> bool {
    let Some(dir) = fake::folder() else {
        return false;
    };
    let volumes = dir.clone();
    if what == Some("--restore") {
        engine::restore(move || fake::FakeVolumes::new(volumes));
    } else {
        engine::run(&engine::output(), move |_| fake::FakePlayer(dir), move || fake::FakeVolumes::new(volumes));
    }
    true
}

#[cfg(not(any(target_os = "macos", windows)))]
fn main() {
    std::process::exit(2);
}

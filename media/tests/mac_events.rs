//! The Apple event code against a stand-in Spotify in the same process (macOS). First it must become its own responsible
//! process, as the helper does, or nothing is sent at all.

#[cfg(target_os = "macos")]
#[allow(dead_code)]
#[path = "../src/engine.rs"]
mod engine;
#[cfg(target_os = "macos")]
#[allow(dead_code)]
#[path = "../src/line.rs"]
mod line;
#[cfg(target_os = "macos")]
#[allow(dead_code)]
#[path = "../src/mac/mod.rs"]
mod mac;
#[cfg(target_os = "macos")]
#[allow(dead_code)]
#[path = "../src/out.rs"]
mod out;
#[cfg(target_os = "macos")]
#[allow(dead_code)]
#[path = "../src/quiet.rs"]
mod quiet;

#[cfg(target_os = "macos")]
const ROLE: &str = "COBBLIFY_TEST_ROLE";

#[cfg(target_os = "macos")]
fn role(name: &str) -> std::process::Command {
    let mut c = std::process::Command::new(std::env::current_exe().unwrap());
    c.env(ROLE, name);
    c
}

/// Once the program that everything was charged to has closed, the system calls every process below it "its own", and no
/// permission works. So a helper that believes the system and skips its restart has no buttons (seen 2026-12-23).
#[cfg(target_os = "macos")]
fn closed_launcher(args: &[String]) {
    use mac::own;
    let me = std::process::id() as i32;
    match std::env::var(ROLE).unwrap().as_str() {
        "launcher" => {
            own::begin(args);
            role("game").spawn().unwrap();
        }
        "game" => {
            // Until the launcher has closed.
            while own::responsible(me) != Some(me) {
                std::thread::sleep(std::time::Duration::from_millis(20));
            }
            role("helper").status().unwrap();
        }
        _ => {
            if !args.iter().any(|a| a == own::MARK) {
                assert_eq!(own::responsible(me), Some(me));
                println!("the system said own");
                assert!(!own::is_own());
            }
            own::begin(args);
            assert!(own::is_own());
            // A plain child is charged to the one this process really belongs to.
            let mut child = std::process::Command::new("/bin/sleep").arg("5").spawn().unwrap();
            let charged = own::responsible(child.id() as i32);
            let _ = child.kill();
            assert_eq!(charged, Some(me));
            println!("really own");
        }
    }
}

#[cfg(target_os = "macos")]
fn main() {
    use mac::events::Play;
    use mac::{broadcast, own, probe, stand_in};

    let args: Vec<String> = std::env::args().skip(1).collect();
    if std::env::var(ROLE).is_ok() {
        return closed_launcher(&args);
    }
    let pid_before = std::env::var("COBBLIFY_TEST_PID").ok();
    if pid_before.is_none() {
        assert!(!own::is_own(), "never before the restart, whatever the system says");
        std::env::set_var("COBBLIFY_TEST_PID", std::process::id().to_string());
        own::begin(&[]);
        panic!("the restart did not work");
    }
    assert!(own::begin(&args), "the second start");
    assert_eq!(pid_before.unwrap(), std::process::id().to_string(), "the pid stays");
    assert_eq!(std::env::args().filter(|a| a == own::MARK).count(), 1);
    assert!(own::is_own());

    // The launcher starts the game and closes; then the game starts the helper.
    let out = role("launcher").stdout(std::process::Stdio::piped()).spawn().unwrap().wait_with_output().unwrap();
    assert_eq!(String::from_utf8_lossy(&out.stdout), "the system said own\nreally own\n");

    let s = stand_in::install();
    assert_eq!(s.title().as_deref(), Ok("One \u{a7}c \"q\""));
    assert_eq!(s.artist().as_deref(), Ok("Björk"));
    assert_eq!(s.id().as_deref(), Ok("spotify:track:a"));
    assert_eq!(s.art().as_deref(), Ok("https://i.scdn.co/image/x"));
    assert_eq!(s.duration(), Ok(238_720.0));
    assert_eq!(s.position(), Ok(12.5));
    assert_eq!(s.play(), Ok(Play::Playing));
    assert_eq!(s.volume(), Ok(73));

    s.set_volume(15, true).unwrap();
    assert_eq!(s.volume(), Ok(15));
    s.set_volume(200, true).unwrap();
    assert_eq!(s.volume(), Ok(100), "never above 100");

    s.next().unwrap();
    assert_eq!(s.title().as_deref(), Ok("夜に駆ける"));
    s.previous().unwrap();
    assert_eq!(s.id().as_deref(), Ok("spotify:track:a"));
    s.toggle().unwrap();
    assert_eq!(s.play(), Ok(Play::Paused));

    stand_in::STATE.lock().unwrap().fail = true;
    assert_eq!(s.title(), Err(-1728), "Spotify's own error comes back as one");
    stand_in::STATE.lock().unwrap().fail = false;

    as_the_engine_sees_it();

    // The owner's test, all of it: a fake skip arrives as a broadcast while it waits for one.
    std::thread::spawn(|| loop {
        std::thread::sleep(std::time::Duration::from_millis(1000));
        broadcast::send_fake("Playing", "Marker title", 238_720.0);
    });
    let started = std::time::Instant::now();
    assert_eq!(probe::steps(&s, true), 0);
    assert!(started.elapsed().as_secs() < 30, "the broadcast arrived");
    println!("mac_events: ok");
}

#[cfg(target_os = "macos")]
fn as_the_engine_sees_it() {
    use engine::Player;
    use mac::events::Play;
    use mac::player::{look_at_permission, MacPlayer, MacVolumes, News};
    use mac::stand_in::STATE;
    use out::{Permission, State, Track};
    use quiet::{Set, Volumes};

    let (tx, rx) = std::sync::mpsc::channel();
    let mut p = MacPlayer::new(tx);
    let first = Track {
        state: State::Paused,
        title: "One \u{a7}c \"q\"".into(),
        artist: "Björk".into(),
        position: 12_500,
        duration: 238_720,
        previous: true,
        toggle: true,
        next: true,
        permission: Permission::Granted,
        art: "https://i.scdn.co/image/x".into(),
    };
    assert_eq!(p.read().permission, Permission::Unavailable, "the system has not answered yet");
    assert!(look_at_permission());
    assert!(!look_at_permission(), "nothing new");
    assert_eq!(p.read(), first);
    p.press(line::Button::Next);
    assert_eq!(p.read().title, "夜に駆ける");
    p.press(line::Button::Toggle);
    assert_eq!(p.read().state, State::Playing);
    p.press(line::Button::Previous);

    // A read that fails between two songs keeps the last one; a Spotify that never answers has none.
    let last = p.read();
    STATE.lock().unwrap().fail = true;
    assert_eq!((p.read(), p.read(), p.read()), (last.clone(), last.clone(), last));
    assert_eq!(p.read().state, State::None);
    STATE.lock().unwrap().fail = false;
    assert_eq!(p.read().state, State::Playing);
    STATE.lock().unwrap().play = Play::Stopped;
    assert_eq!(p.read().state, State::Paused, "a song is loaded");
    STATE.lock().unwrap().empty = true;
    assert_eq!(p.read().state, State::None);
    STATE.lock().unwrap().empty = false;
    STATE.lock().unwrap().play = Play::Playing;

    // Spotify is quit and opened again: gone at the next look, back at the next look, and it looks every second meanwhile.
    let second = std::time::Duration::from_secs(1);
    let last = p.read();
    assert!(p.wait() > second);
    STATE.lock().unwrap().closed = true;
    assert_eq!((p.read(), p.wait()), (Track::default(), second));
    STATE.lock().unwrap().closed = false;
    STATE.lock().unwrap().permission = -600; // it is just starting, which says nothing about the permission
    assert!(!look_at_permission());
    assert_eq!(p.read(), last);
    STATE.lock().unwrap().permission = 0;

    // Not decided yet: the song comes from the broadcast, and the question changes nothing about it.
    STATE.lock().unwrap().permission = mac::events::WOULD_ASK;
    assert!(look_at_permission());
    let heard = || mac::broadcast::Broadcast {
        state: "Playing".into(),
        title: "From the broadcast".into(),
        artist: "Björk".into(),
        album: "Debut".into(),
        duration: 60_000.0,
        position: 1.0,
        fields: Vec::new(),
    };
    // A song that played before this program listened is not known; the mod then shows that the permission is missing.
    assert_eq!(p.read(), Track { permission: Permission::Undecided, ..Track::default() });
    STATE.lock().unwrap().closed = true;
    p.news(News::Broadcast(heard()));
    assert_eq!(p.read(), Track::default(), "anybody can send one");
    STATE.lock().unwrap().closed = false; // the system lists it a moment later
    let t = p.read();
    assert_eq!((t.title.as_str(), t.permission, t.next, p.wait()), ("From the broadcast", Permission::Undecided, false, second));
    p.ask();
    STATE.lock().unwrap().closed = true;
    p.read();
    STATE.lock().unwrap().closed = false;
    p.read();
    assert_eq!(STATE.lock().unwrap().asked, 0, "Spotify was quit: the question could come up in play");
    p.ask();
    assert_eq!(p.read().title, "From the broadcast");
    let Ok(engine::ToSong::News(answered)) = rx.recv_timeout(std::time::Duration::from_secs(5)) else {
        panic!("no answer");
    };
    assert!(matches!(answered, News::Answered));
    p.news(answered);
    assert_eq!(p.read(), last, "allowed: song and buttons at once");
    assert_eq!(STATE.lock().unwrap().asked, 1);

    // The owner's Spotify takes one percent less than it is given; one that does not must come out right as well.
    for less in [true, false] {
        STATE.lock().unwrap().less = less;
        for start in [59, 100, 1, 0, 3] {
            STATE.lock().unwrap().volume = start;
            let dir = std::env::temp_dir().join(format!("cobblify-mac-{}", std::process::id()));
            std::fs::create_dir_all(&dir).unwrap();
            let mut v = MacVolumes::default();
            let mut q = quiet::Quiet::new(&dir, &engine::ENDING);
            for _ in 0..10 {
                q.on(&mut v).unwrap();
                q.tick(&mut v).unwrap();
                v.sessions(); // the level for the card
                q.off(&mut v).unwrap();
            }
            let end = STATE.lock().unwrap().volume;
            assert_eq!(end, start, "ten times quiet, less {less}");
            q.volume(&mut v, 3_000).unwrap(); // from silence, this answer is the first that tells
            v.sessions();
            q.volume(&mut v, 4_000).unwrap();
            assert_eq!(v.sessions()[0].level, 4_000, "the slider, less {less}");
            std::fs::remove_dir_all(&dir).unwrap();
        }
    }

    let mut v = MacVolumes::default();
    assert_eq!(v.set(1, 7_000), Set::Done);
    assert_eq!(v.sessions()[0].level, 7_100, "not known yet that this one is exact");
    assert_eq!(v.set(1, 7_000), Set::Done);
    assert_eq!(v.sessions()[0].level, 7_000);
    // Lowered, and Spotify answers nothing from then on: at the end the level it was given counts, or nothing would be put back.
    assert_eq!(v.set(1, 1_400), Set::Done);
    STATE.lock().unwrap().fail = true;
    assert!(v.sessions().is_empty(), "in play an unknown level is no level");
    v.hurry();
    assert_eq!(v.sessions()[0].level, 1_400);
    STATE.lock().unwrap().fail = false;
    assert_eq!(v.set(1, 9_000), Set::Done);
    assert_eq!(STATE.lock().unwrap().volume, 90);
}

#[cfg(not(target_os = "macos"))]
fn main() {}

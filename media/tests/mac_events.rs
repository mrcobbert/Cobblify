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
fn main() {
    use mac::events::Play;
    use mac::{broadcast, own, probe, stand_in};

    let pid_before = std::env::var("COBBLIFY_TEST_PID").ok();
    if pid_before.is_none() {
        assert!(!own::is_own() || std::env::args().any(|a| a == own::MARK), "run it from a shell or cargo");
        std::env::set_var("COBBLIFY_TEST_PID", std::process::id().to_string());
        own::restart_as_own(&[]);
        panic!("the restart did not work");
    }
    assert_eq!(pid_before.unwrap(), std::process::id().to_string(), "the pid stays");
    assert_eq!(std::env::args().filter(|a| a == own::MARK).count(), 1);
    assert!(own::is_own());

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
    use mac::player::{MacPlayer, MacVolumes};
    use mac::stand_in::STATE;
    use out::{Permission, State, Track};
    use quiet::{Set, Volumes};

    let (tx, _rx) = std::sync::mpsc::channel();
    let mut p = MacPlayer::new(tx, true);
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
    assert_eq!(p.read().state, State::None);
    STATE.lock().unwrap().play = Play::Playing;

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

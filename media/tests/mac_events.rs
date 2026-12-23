//! The Apple event code against a stand-in Spotify in the same process (macOS). First it must become its own responsible
//! process, as the helper does, or nothing is sent at all.

#[cfg(target_os = "macos")]
#[allow(dead_code)]
#[path = "../src/mac/mod.rs"]
mod mac;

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

    s.set_volume(15).unwrap();
    assert_eq!(s.volume(), Ok(15));
    s.set_volume(200).unwrap();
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

#[cfg(not(target_os = "macos"))]
fn main() {}

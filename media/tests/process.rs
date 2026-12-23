//! The program's life: it answers, and it is gone within two seconds of the game, with quiet put back, however the game ends.
#![cfg(feature = "stand-in")]

mod common;

use common::{until, Helper, World};
use std::process::{Command, Stdio};
use std::time::Duration;

const SOON: Duration = Duration::from_secs(5);
const TWO: Duration = Duration::from_secs(2);

/// Not a test: the "game" of the tests below. It starts the program on its own pipes and waits to be killed.
#[test]
#[ignore]
fn game() {
    if std::env::var_os("COBBLIFY_FAKE_SPOTIFY").is_none() {
        return;
    }
    let mut c = Command::new(env!("CARGO_BIN_EXE_cobblify-media"));
    let _child = c.stdin(Stdio::inherit()).stdout(Stdio::inherit()).spawn().unwrap();
    std::thread::sleep(Duration::from_secs(60));
}

fn as_game(w: &World) -> Helper {
    Helper::of(w.command(&std::env::current_exe().unwrap(), &["game", "--exact", "--ignored", "--nocapture"]))
}

/// The pipe's end reaches this test only when the program itself is gone.
fn closed(h: &Helper) -> Duration {
    let start = std::time::Instant::now();
    loop {
        match h.lines.recv_timeout(Duration::from_secs(15)) {
            Ok(_) => {}
            Err(std::sync::mpsc::RecvTimeoutError::Disconnected) => return start.elapsed(),
            Err(e) => panic!("still there: {e}"),
        }
    }
}

#[test]
fn it_tells_the_song_and_obeys() {
    let w = World::new(&[7_000]);
    let mut h = w.helper(&[]);
    assert_eq!(h.lines.recv_timeout(SOON).unwrap(), r#"{"ready":true,"protocol":1}"#);
    let song = h.line_with("\"volume\":70");
    assert!(song.contains(r#""state":"playing","title":"Marker title","artist":"Marker artist""#), "{song}");
    h.say("next\nopen something\nNEXT\ntoggle");
    until("pressed", SOON, || std::fs::read_to_string(w.0.join("pressed")).is_ok_and(|s| s == "Next\nToggle\n"));
    h.say("volume 35");
    h.line_with("\"volume\":35");
    h.say("quiet on");
    assert!(h.line_with("\"quiet\":true").contains("\"volume\":7,"));
    h.say("quiet off");
    h.line_with("\"volume\":35");
    h.line_with("{\"alive\":true}");
    h.input = None;
    assert!(h.gone() < TWO);
    assert_eq!(w.levels(), [3_500]);
}

#[test]
fn unknown_arguments_do_nothing() {
    let w = World::new(&[]);
    assert_eq!(w.helper(&["--run-this"]).child.wait().unwrap().code(), Some(2));
}

#[test]
fn a_hundred_megabytes_of_junk_do_nothing() {
    let w = World::new(&[7_000]);
    let mut h = w.helper(&[]);
    h.line_with("ready");
    let junk = "next".repeat(262_144);
    for _ in 0..100 {
        h.say_raw(&junk);
    }
    h.say("\ntoggle");
    until("the line after it", SOON, || std::fs::read_to_string(w.0.join("pressed")).is_ok_and(|s| s == "Toggle\n"));
}

#[test]
fn quick_presses_do_not_wait_for_a_look_each() {
    let w = World::new(&[7_000]);
    let mut h = w.helper(&[]);
    h.line_with("Marker title");
    std::fs::write(w.0.join("slow"), "").unwrap(); // a look takes ten seconds
    std::thread::sleep(Duration::from_millis(400));
    h.say("next\nnext\nprevious");
    std::fs::remove_file(w.0.join("slow")).unwrap();
    until("all three after one look", Duration::from_secs(12), || {
        std::fs::read_to_string(w.0.join("pressed")).is_ok_and(|s| s == "Next\nNext\nPrevious\n")
    });
}

#[test]
fn the_pipe_closes_while_quiet() {
    let w = World::new(&[10_000, 5_000]);
    let mut h = w.helper(&[]);
    h.say("quiet on");
    until("quiet", SOON, || w.levels() == [2_000, 1_000]);
    h.input = None;
    assert!(h.gone() < TWO);
    assert_eq!(w.levels(), [10_000, 5_000]);
    assert!(!w.record());
}

/// Plan review 2, B1: a song call that hangs must not keep the volume down.
#[test]
fn the_pipe_closes_while_a_song_call_hangs() {
    let w = World::new(&[10_000]);
    let mut h = w.helper(&[]);
    h.line_with("Marker title");
    std::fs::write(w.0.join("slow"), "").unwrap();
    std::thread::sleep(Duration::from_millis(400));
    h.say("quiet on");
    until("quiet", SOON, || w.levels() == [2_000]);
    h.input = None;
    assert!(h.gone() < TWO);
    assert_eq!(w.levels(), [10_000]);
}

/// Code review 1, B1: the end may come at any moment of the volume worker's round, with every one of its calls as slow as it can
/// get. The level is back before the process goes.
#[test]
fn the_pipe_closes_at_any_moment_while_volume_calls_are_slow() {
    let all: Vec<_> = (0..16)
        .map(|i| {
            std::thread::spawn(move || {
                let w = World::new(&[10_000]);
                let mut h = w.helper(&[]);
                h.say("quiet on");
                until("quiet", SOON, || w.levels() == [2_000]);
                std::fs::write(w.0.join("slow-volume"), "").unwrap();
                std::thread::sleep(Duration::from_millis(1_000 + 200 * i));
                h.input = None;
                (i, h.gone(), w.levels(), w.record())
            })
        })
        .collect();
    let all: Vec<_> = all.into_iter().map(|t| t.join().unwrap()).collect();
    for (i, took, levels, record) in &all {
        assert!(*took < TWO && levels == &[10_000] && !record, "moment {i}: {all:?}");
    }
}

#[test]
fn the_game_is_killed_and_somebody_still_holds_the_pipe() {
    for slow in [false, true] {
        let w = World::new(&[10_000]);
        let mut game = as_game(&w);
        game.line_with("Marker title");
        if slow {
            std::fs::write(w.0.join("slow"), "").unwrap();
            std::thread::sleep(Duration::from_millis(400));
        }
        game.say("quiet on");
        until("quiet", SOON, || w.levels() == [2_000]);
        game.kill();
        let took = closed(&game);
        assert!(took < TWO, "{took:?}, slow {slow}");
        assert_eq!(w.levels(), [10_000], "slow {slow}");
        assert!(!w.record());
    }
}

#[test]
fn the_program_itself_is_killed_and_the_next_start_puts_it_back() {
    let w = World::new(&[9_000]);
    for args in [&["--restore"][..], &[]] {
        let mut h = w.helper(&[]);
        h.say("quiet on");
        until("quiet", SOON, || w.levels() == [1_800]);
        h.kill();
        assert_eq!(w.levels(), [1_800]);
        let mut next = w.helper(args);
        until("back", SOON, || w.levels() == [9_000]);
        if !args.is_empty() {
            assert!(next.gone() < SOON, "nothing left to do");
        }
        until("forgotten", SOON, || !w.record());
        next.kill();
    }
}

#[test]
fn restore_waits_for_spotify_and_goes_with_the_game() {
    let w = World::new(&[9_000]);
    let mut h = w.helper(&[]);
    h.say("quiet on");
    until("quiet", SOON, || w.levels() == [1_800]);
    h.kill();
    let level = w.0.join("level-1");
    std::fs::remove_file(&level).unwrap();
    let mut next = w.helper(&["--restore"]);
    std::thread::sleep(Duration::from_millis(1_500));
    assert!(next.child.try_wait().unwrap().is_none(), "it waits");
    next.input = None;
    assert!(next.gone() < TWO);
    assert!(w.record(), "still owed");
    let mut last = w.helper(&["--restore"]);
    std::fs::write(&level, "1800").unwrap();
    assert!(last.gone() < SOON);
    assert_eq!(w.levels(), [9_000]);
}

#[cfg(unix)]
#[test]
fn signals_that_ask_it_to_go() {
    use std::os::unix::process::CommandExt;
    extern "C" {
        #[link_name = "signal"]
        fn on_signal(number: i32, handler: usize) -> usize;
    }
    for signal in ["HUP", "INT", "TERM"] {
        let w = World::new(&[10_000]);
        let mut c = w.command(std::path::Path::new(env!("CARGO_BIN_EXE_cobblify-media")), &[]);
        // A shell that runs the tests in the background makes them ignore INT, and that is inherited.
        unsafe {
            c.pre_exec(|| {
                for s in [1, 2, 15] {
                    on_signal(s, 0);
                }
                Ok(())
            });
        }
        let mut h = Helper::of(c);
        h.say("quiet on");
        until("quiet", SOON, || w.levels() == [2_000]);
        let pid = h.child.id().to_string();
        assert!(Command::new("/bin/kill").args([&format!("-{signal}"), &pid]).status().unwrap().success());
        assert!(h.gone() < TWO);
        assert_eq!(w.levels(), [10_000], "{signal}");
    }
}

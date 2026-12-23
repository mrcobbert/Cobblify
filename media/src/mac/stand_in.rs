//! A stand-in Spotify inside the test process: macOS lets a program send Apple events to itself without a permission. It answers the
//! same properties and commands, so everything but Spotify itself is exercised (`tests/mac_events.rs`). Test only.

use super::events::*;
use std::ffi::c_void;
use std::sync::Mutex;

/// `Spotify::find` finds this process.
pub static INSTALLED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

pub struct State {
    pub play: Play,
    pub song: usize,
    pub volume: i32,
    pub fail: bool,
    /// Takes one percent less than it is given, as Spotify does.
    pub less: bool,
    /// It was quit.
    pub closed: bool,
    /// No song is loaded.
    pub empty: bool,
    /// What the system says of the permission; the question is answered with yes.
    pub permission: i32,
    pub asked: u32,
}

pub static STATE: Mutex<State> = Mutex::new(State { play: Play::Playing, song: 0, volume: 73, fail: false, less: false, closed: false, empty: false, permission: 0, asked: 0 });
pub const SONGS: [(&str, &str, &str); 3] = [("One \u{a7}c \"q\"", "Björk", "a"), ("夜に駆ける", "YOASOBI", "b"), ("", "", "c")];

type Handler = extern "C" fn(*const Desc, *mut Desc, *mut c_void) -> i16;

extern "C" {
    fn AEInstallEventHandler(class: u32, id: u32, h: Handler, context: *mut c_void, system: u8) -> i16;
    fn AEGetParamDesc(event: *const Desc, key: u32, want: u32, out: *mut Desc) -> i16;
}

const SEEK: u32 = code(b"seld");
const FROM: u32 = code(b"from");

fn part(d: &Owned, key: u32, want: u32) -> Option<Owned> {
    let mut out = Owned(Desc::null());
    (unsafe { AEGetParamDesc(&d.0, key, want, &mut out.0) } == 0).then_some(out)
}

/// The property asked for, and whether it hangs under the current track.
fn asked(event: *const Desc) -> Option<(u32, bool)> {
    let mut o = Owned(Desc::null());
    if unsafe { AEGetParamDesc(event, DIRECT, code(b"reco"), &mut o.0) } != 0 {
        return None;
    }
    let mut v = [0u8; 4];
    raw(&o, SEEK, TYPE_TYPE, &mut v)?;
    let track = part(&o, FROM, code(b"reco")).and_then(|f| {
        let mut t = [0u8; 4];
        raw(&f, SEEK, TYPE_TYPE, &mut t)?;
        Some(u32::from_ne_bytes(t) == code(b"pTrk"))
    });
    Some((u32::from_ne_bytes(v), track.unwrap_or(false)))
}

fn answer(reply: *mut Desc, kind: u32, bytes: &[u8]) -> i16 {
    unsafe { AEPutParamPtr(reply, DIRECT, kind, bytes.as_ptr().cast(), bytes.len() as isize) }
}

extern "C" fn get(event: *const Desc, reply: *mut Desc, _: *mut c_void) -> i16 {
    let s = STATE.lock().unwrap();
    if s.fail {
        return -1728;
    }
    let song = SONGS[s.song];
    match asked(event) {
        Some((p, false)) if p == code(b"pVol") => answer(reply, TYPE_INT, &s.volume.to_ne_bytes()),
        Some((p, false)) if p == code(b"pPos") => answer(reply, TYPE_DOUBLE, &12.5f64.to_ne_bytes()),
        Some((p, false)) if p == code(b"pPlS") => {
            let v = match s.play {
                Play::Playing => code(b"kPSP"),
                Play::Paused => code(b"kPSp"),
                Play::Stopped => code(b"kPSS"),
            };
            answer(reply, TYPE_ENUM, &v.to_ne_bytes())
        }
        Some((_, true)) if s.empty => -1728,
        Some((p, true)) if p == code(b"pnam") => answer(reply, TYPE_UTF8, song.0.as_bytes()),
        Some((p, true)) if p == code(b"pArt") => answer(reply, TYPE_UTF8, song.1.as_bytes()),
        Some((p, true)) if p == code(b"ID  ") => answer(reply, TYPE_UTF8, format!("spotify:track:{}", song.2).as_bytes()),
        Some((p, true)) if p == code(b"pDur") => answer(reply, TYPE_INT, &238_720i32.to_ne_bytes()),
        Some((p, true)) if p == code(b"aUrl") => answer(reply, TYPE_UTF8, b"https://i.scdn.co/image/x"),
        _ => -1728,
    }
}

extern "C" fn set(event: *const Desc, _: *mut Desc, _: *mut c_void) -> i16 {
    let (mut v, mut actual, mut size) = (0i32, 0u32, 0isize);
    let e = unsafe { AEGetParamPtr(event, DATA, TYPE_INT, &mut actual, (&mut v as *mut i32).cast(), 4, &mut size) };
    if e != 0 || asked(event) != Some((code(b"pVol"), false)) {
        return -1728;
    }
    let mut s = STATE.lock().unwrap();
    s.volume = if s.less && v < 100 { (v - 1).max(0) } else { v };
    0
}

extern "C" fn command(_: *const Desc, _: *mut Desc, which: *mut c_void) -> i16 {
    let mut s = STATE.lock().unwrap();
    match which as usize {
        0 => s.song = (s.song + 1) % SONGS.len(),
        1 => s.song = (s.song + SONGS.len() - 1) % SONGS.len(),
        _ => s.play = if s.play == Play::Playing { Play::Paused } else { Play::Playing },
    }
    0
}

/// Answers as Spotify in this process, and returns the way to it.
pub fn install() -> Spotify {
    unsafe {
        assert_eq!(AEInstallEventHandler(CORE, code(b"getd"), get, std::ptr::null_mut(), 0), 0);
        assert_eq!(AEInstallEventHandler(CORE, code(b"setd"), set, std::ptr::null_mut(), 0), 0);
        for (i, id) in [b"Next", b"Prev", b"PlPs"].iter().enumerate() {
            assert_eq!(AEInstallEventHandler(SPOTIFY, code(id), command, i as *mut c_void, 0), 0);
        }
    }
    INSTALLED.store(true, std::sync::atomic::Ordering::Relaxed);
    Spotify::find().unwrap()
}

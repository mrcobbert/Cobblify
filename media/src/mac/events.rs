//! Raw Apple events to the running Spotify app: never a script, never by name, so a closed Spotify is never opened.
//! Every event leaves through [`Spotify::send`], which refuses unless this process is its own responsible process.

use super::{cf, own};
use std::ffi::{c_int, c_void};

pub const BUNDLE_ID: &str = "com.spotify.client";

/// In the system's sixtieths of a second.
const TICKS: i64 = 60;
/// Nobody waits for the answer.
const NO_REPLY: i32 = 0x01;
const NEVER_ASK: i32 = 0x0002_0000;
const NEVER_INTERACT: i32 = 0x10;
const WAIT_REPLY: i32 = 0x03;

pub const NOT_ALLOWED: i32 = -1743;
pub const WOULD_ASK: i32 = -1744;
/// Our own code: this process is not its own responsible process, so nothing was sent.
pub const NOT_OWN: i32 = -1;

pub(super) const fn code(s: &[u8; 4]) -> u32 {
    u32::from_be_bytes(*s)
}

const TYPE_PID: u32 = code(b"kpid");
const TYPE_NULL: u32 = code(b"null");
pub(super) const TYPE_TYPE: u32 = code(b"type");
const TYPE_OBJECT: u32 = code(b"obj ");
pub(super) const TYPE_INT: u32 = code(b"long");
pub(super) const TYPE_DOUBLE: u32 = code(b"doub");
pub(super) const TYPE_UTF8: u32 = code(b"utf8");
pub(super) const TYPE_ENUM: u32 = code(b"enum");
const ANY: u32 = code(b"****");
pub(super) const DIRECT: u32 = code(b"----");
pub(super) const DATA: u32 = code(b"data");
const ERROR: u32 = code(b"errn");
pub(super) const CORE: u32 = code(b"core");
pub(super) const SPOTIFY: u32 = code(b"spfy");
const PROPERTY: u32 = code(b"prop");

#[repr(C, packed(2))]
#[derive(Clone, Copy)]
pub(super) struct Desc {
    pub(super) kind: u32,
    pub(super) data: *mut c_void,
}

impl Desc {
    pub(super) const fn null() -> Desc {
        Desc { kind: TYPE_NULL, data: std::ptr::null_mut() }
    }
}

#[link(name = "CoreServices", kind = "framework")]
extern "C" {
    fn AECreateDesc(kind: u32, data: *const c_void, size: isize, out: *mut Desc) -> i16;
    fn AEDisposeDesc(d: *mut Desc) -> i16;
    fn AECreateAppleEvent(class: u32, id: u32, target: *const Desc, ret: i16, tx: i32, out: *mut Desc) -> i16;
    fn AEPutParamDesc(event: *mut Desc, key: u32, d: *const Desc) -> i16;
    pub(super) fn AEPutParamPtr(event: *mut Desc, key: u32, kind: u32, data: *const c_void, size: isize) -> i16;
    pub(super) fn AEGetParamPtr(
        event: *const Desc,
        key: u32,
        want: u32,
        actual: *mut u32,
        out: *mut c_void,
        max: isize,
        size: *mut isize,
    ) -> i16;
    fn AESendMessage(event: *const Desc, reply: *mut Desc, mode: i32, timeout: i64) -> i32;
    fn CreateObjSpecifier(class: u32, from: *mut Desc, form: u32, key: *mut Desc, dispose: u8, out: *mut Desc) -> i16;
    fn AEDeterminePermissionToAutomateTarget(target: *const Desc, class: u32, id: u32, ask: u8) -> i32;
}

/// A descriptor disposed with its owner.
pub(super) struct Owned(pub(super) Desc);

impl Owned {
    fn new(kind: u32, bytes: &[u8]) -> Result<Owned, i32> {
        let mut d = Desc::null();
        match unsafe { AECreateDesc(kind, bytes.as_ptr().cast(), bytes.len() as isize, &mut d) } {
            0 => Ok(Owned(d)),
            e => Err(e.into()),
        }
    }
}

impl Drop for Owned {
    fn drop(&mut self) {
        unsafe {
            AEDisposeDesc(&mut self.0);
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Play {
    Stopped,
    Playing,
    Paused,
}

/// How long the volume worker waits for one answer, in ticks: 0.4 s, and 0.3 s once the game is gone.
const HURRIED: i64 = 2 * TICKS / 5;
const HURRIED_AT_END: i64 = 3 * TICKS / 10;
/// At the end: the call that was running, another helper's step, one read and one set. All of it fits.
const _: () = {
    let calls = (HURRIED + 2 * HURRIED_AT_END) * 1000 / TICKS;
    assert!(calls as u128 + crate::quiet::LOCK_WAIT_AT_END.as_millis() < crate::engine::END.as_millis());
};

/// The running Spotify app.
pub struct Spotify {
    target: Owned,
    /// The longest wait for one answer, in ticks.
    limit: i64,
}

impl Spotify {
    /// The app, if it is running now.
    pub fn find() -> Option<Spotify> {
        #[cfg(feature = "stand-in")]
        if super::stand_in::INSTALLED.load(std::sync::atomic::Ordering::Relaxed) {
            let closed = super::stand_in::STATE.lock().unwrap().closed;
            return if closed { None } else { Spotify::at(std::process::id() as c_int) };
        }
        Spotify::at(cf::running_app(BUNDLE_ID)?)
    }

    pub(super) fn at(pid: c_int) -> Option<Spotify> {
        Some(Spotify { target: Owned::new(TYPE_PID, &pid.to_ne_bytes()).ok()?, limit: 2 * TICKS })
    }

    /// For the volume worker, and faster still once the game is gone.
    pub fn hurried(mut self, end: bool) -> Spotify {
        self.limit = if end { HURRIED_AT_END } else { HURRIED };
        self
    }

    /// 0 allowed, [`WOULD_ASK`], [`NOT_ALLOWED`], [`NOT_OWN`] or the system's code (-600: Spotify just closed). With `ask`, the system may show its question, and
    /// this call waits for the answer.
    pub fn permission(&self, ask: bool) -> i32 {
        if !own::is_own() {
            return NOT_OWN;
        }
        #[cfg(feature = "stand-in")]
        {
            let mut s = super::stand_in::STATE.lock().unwrap();
            if s.permission != 0 {
                let said = s.permission;
                if ask {
                    s.asked += 1;
                    s.permission = 0;
                    return 0;
                }
                return said;
            }
        }
        unsafe { AEDeterminePermissionToAutomateTarget(&self.target.0, ANY, ANY, ask.into()) }
    }

    /// The one way out for an Apple event.
    fn send(&self, event: &Owned, wait: bool) -> Result<Owned, i32> {
        if !own::is_own() {
            return Err(NOT_OWN);
        }
        let mut reply = Owned(Desc::null());
        let mode = NEVER_INTERACT | NEVER_ASK | if wait { WAIT_REPLY } else { NO_REPLY };
        let e = unsafe { AESendMessage(&event.0, &mut reply.0, mode, self.limit) };
        if e != 0 {
            return Err(e);
        }
        match int(&reply, ERROR) {
            Some(e) if e != 0 => Err(e),
            _ => Ok(reply),
        }
    }

    fn event(&self, class: u32, id: u32) -> Result<Owned, i32> {
        let mut e = Owned(Desc::null());
        match unsafe { AECreateAppleEvent(class, id, &self.target.0, -1, 0, &mut e.0) } {
            0 => Ok(e),
            err => Err(err.into()),
        }
    }

    /// `a` of the app, or `b` of `a` of the app.
    fn property(path: &[&[u8; 4]]) -> Result<Owned, i32> {
        let mut from = Owned(Desc::null());
        for name in path {
            let mut key = Owned::new(TYPE_TYPE, &code(name).to_ne_bytes())?;
            let mut out = Owned(Desc::null());
            let e = unsafe { CreateObjSpecifier(PROPERTY, &mut from.0, PROPERTY, &mut key.0, 0, &mut out.0) };
            if e != 0 {
                return Err(e.into());
            }
            from = out;
        }
        debug_assert!({ from.0.kind } == TYPE_OBJECT);
        Ok(from)
    }

    fn get(&self, path: &[&[u8; 4]]) -> Result<Owned, i32> {
        let mut e = self.event(CORE, code(b"getd"))?;
        let what = Self::property(path)?;
        match unsafe { AEPutParamDesc(&mut e.0, DIRECT, &what.0) } {
            0 => self.send(&e, true),
            err => Err(err.into()),
        }
    }

    fn text(&self, path: &[&[u8; 4]]) -> Result<String, i32> {
        Ok(text(&self.get(path)?, DIRECT).unwrap_or_default())
    }

    pub fn play(&self) -> Result<Play, i32> {
        let r = self.get(&[b"pPlS"])?;
        let mut v = [0u8; 4];
        let n = raw(&r, DIRECT, TYPE_ENUM, &mut v);
        Ok(match (n, u32::from_ne_bytes(v)) {
            (Some(4), v) if v == code(b"kPSP") => Play::Playing,
            (Some(4), v) if v == code(b"kPSp") => Play::Paused,
            _ => Play::Stopped,
        })
    }

    pub fn title(&self) -> Result<String, i32> {
        self.text(&[b"pTrk", b"pnam"])
    }

    pub fn artist(&self) -> Result<String, i32> {
        self.text(&[b"pTrk", b"pArt"])
    }

    pub fn album(&self) -> Result<String, i32> {
        self.text(&[b"pTrk", b"pAlb"])
    }

    pub fn id(&self) -> Result<String, i32> {
        self.text(&[b"pTrk", b"ID  "])
    }

    pub fn art(&self) -> Result<String, i32> {
        self.text(&[b"pTrk", b"aUrl"])
    }

    /// As Spotify sends it: its dictionary says seconds, reports say milliseconds.
    pub fn duration(&self) -> Result<f64, i32> {
        Ok(double(&self.get(&[b"pTrk", b"pDur"])?, DIRECT).unwrap_or(0.0))
    }

    /// Seconds.
    pub fn position(&self) -> Result<f64, i32> {
        Ok(double(&self.get(&[b"pPos"])?, DIRECT).unwrap_or(0.0))
    }

    pub fn volume(&self) -> Result<u8, i32> {
        let r = self.get(&[b"pVol"])?;
        Ok(int(&r, DIRECT).unwrap_or(0).clamp(0, 100) as u8)
    }

    /// With `wait`, Ok means Spotify has done it; without, only that it was sent.
    pub fn set_volume(&self, level: u8, wait: bool) -> Result<(), i32> {
        let mut e = self.event(CORE, code(b"setd"))?;
        let what = Self::property(&[b"pVol"])?;
        let level = i32::from(level.min(100));
        let err = unsafe {
            match AEPutParamDesc(&mut e.0, DIRECT, &what.0) {
                0 => AEPutParamPtr(&mut e.0, DATA, TYPE_INT, (&level as *const i32).cast(), 4),
                err => err,
            }
        };
        if err != 0 {
            return Err(err.into());
        }
        self.send(&e, wait).map(|_| ())
    }

    fn press(&self, id: &[u8; 4]) -> Result<(), i32> {
        self.send(&self.event(SPOTIFY, code(id))?, true).map(|_| ())
    }

    pub fn next(&self) -> Result<(), i32> {
        self.press(b"Next")
    }

    pub fn previous(&self) -> Result<(), i32> {
        self.press(b"Prev")
    }

    pub fn toggle(&self) -> Result<(), i32> {
        self.press(b"PlPs")
    }
}

/// Copies parameter `key` as `want` into `out`; how many bytes it has, when it fits.
pub(super) fn raw(d: &Owned, key: u32, want: u32, out: &mut [u8]) -> Option<usize> {
    let (mut actual, mut size) = (0u32, 0isize);
    let e = unsafe {
        AEGetParamPtr(&d.0, key, want, &mut actual, out.as_mut_ptr().cast(), out.len() as isize, &mut size)
    };
    (e == 0 && size >= 0 && size as usize <= out.len()).then_some(size as usize)
}

fn int(d: &Owned, key: u32) -> Option<i32> {
    let mut v = [0u8; 4];
    raw(d, key, TYPE_INT, &mut v).filter(|n| *n == 4).map(|_| i32::from_ne_bytes(v))
}

fn double(d: &Owned, key: u32) -> Option<f64> {
    let mut v = [0u8; 8];
    raw(d, key, TYPE_DOUBLE, &mut v).filter(|n| *n == 8).map(|_| f64::from_ne_bytes(v)).filter(|v| v.is_finite())
}

fn text(d: &Owned, key: u32) -> Option<String> {
    let mut v = vec![0u8; 16_384];
    let n = raw(d, key, TYPE_UTF8, &mut v)?;
    v.truncate(n);
    Some(String::from_utf8_lossy(&v).into_owned())
}

#[cfg(test)]
mod tests {
    #[allow(unused_imports)]
    use super::*;

    #[test]
    fn a_descriptor_has_the_systems_layout() {
        assert_eq!(std::mem::size_of::<Desc>(), 12);
    }

    #[test]
    fn a_nested_property_is_an_object() {
        let p = Spotify::property(&[b"pTrk", b"pnam"]).unwrap();
        assert_eq!({ p.0.kind }, TYPE_OBJECT);
    }

    /// `cargo test` was never restarted by [`own::begin`].
    #[test]
    fn nothing_is_sent_or_asked_by_a_process_that_is_not_its_own() {
        assert!(!own::is_own());
        let me = Spotify::at(std::process::id() as c_int).unwrap();
        assert_eq!(me.permission(true), NOT_OWN);
        assert_eq!(me.next(), Err(NOT_OWN));
        assert_eq!(me.set_volume(20, true), Err(NOT_OWN));
        assert_eq!(me.volume(), Err(NOT_OWN));
    }
}

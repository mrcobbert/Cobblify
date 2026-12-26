//! Spotify's own "song changed" broadcast. It needs no permission. Any local program can send a fake one, so its text is
//! treated like any stranger's text, and the caller ignores it while no Spotify app runs.

use super::cf;
use std::ffi::{c_long, c_void};
use std::sync::OnceLock;

const NAME: &str = "com.spotify.client.PlaybackStateChanged";
const DELIVER_IMMEDIATELY: c_long = 4;

#[derive(Debug, Clone, PartialEq)]
pub struct Broadcast {
    /// `Playing`, `Paused` or `Stopped`.
    pub state: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    /// As sent (milliseconds in current versions).
    pub duration: f64,
    /// Seconds.
    pub position: f64,
    /// The field names (the test mode shows them).
    pub fields: Vec<String>,
}

type Callback = extern "C" fn(cf::CFTypeRef, *mut c_void, cf::CFTypeRef, *const c_void, cf::CFTypeRef);

#[link(name = "CoreFoundation", kind = "framework")]
extern "C" {
    fn CFNotificationCenterGetDistributedCenter() -> cf::CFTypeRef;
    fn CFNotificationCenterAddObserver(
        center: cf::CFTypeRef,
        observer: *const c_void,
        callback: Callback,
        name: cf::CFTypeRef,
        object: *const c_void,
        behavior: c_long,
    );
    fn CFRunLoopRunInMode(mode: cf::CFTypeRef, seconds: f64, return_after: u8) -> i32;
    static kCFRunLoopDefaultMode: cf::CFTypeRef;
}

type Listener = Box<dyn Fn(Broadcast) + Send + Sync>;
static LISTENER: OnceLock<Listener> = OnceLock::new();

extern "C" fn received(_: cf::CFTypeRef, _: *mut c_void, _: cf::CFTypeRef, _: *const c_void, info: cf::CFTypeRef) {
    let Some(listener) = LISTENER.get() else {
        return;
    };
    let text = |key| cf::string(cf::get(info, key)).unwrap_or_default();
    let number = |key| cf::number(cf::get(info, key)).filter(|v| v.is_finite()).unwrap_or(0.0);
    listener(Broadcast {
        state: text("Player State"),
        title: text("Name"),
        artist: text("Artist"),
        album: text("Album"),
        duration: number("Duration"),
        position: number("Playback Position"),
        fields: cf::keys(info),
    });
}

/// Starts listening, once a process; delivery happens inside [`run`] on this same thread.
pub fn listen(to: impl Fn(Broadcast) + Send + Sync + 'static) {
    if LISTENER.set(Box::new(to)).is_err() {
        return;
    }
    let name = cf::Text::new(NAME);
    unsafe {
        CFNotificationCenterAddObserver(
            CFNotificationCenterGetDistributedCenter(),
            std::ptr::null(),
            received,
            name.0,
            std::ptr::null(),
            DELIVER_IMMEDIATELY,
        );
    }
}

/// Runs this thread's loop for so long.
pub fn run(seconds: f64) {
    unsafe {
        CFRunLoopRunInMode(kCFRunLoopDefaultMode, seconds, 0);
    }
}

/// Sends a broadcast as Spotify does (test only).
#[cfg(feature = "stand-in")]
#[allow(dead_code)]
pub fn send_fake(state: &str, title: &str, duration_ms: f64) {
    use cf::CFTypeRef;
    extern "C" {
        fn CFDictionaryCreateMutable(a: CFTypeRef, n: c_long, k: *const c_void, v: *const c_void) -> *mut c_void;
        fn CFDictionarySetValue(d: *mut c_void, k: CFTypeRef, v: CFTypeRef);
        fn CFNumberCreate(a: CFTypeRef, kind: c_long, v: *const c_void) -> CFTypeRef;
        fn CFNotificationCenterPostNotificationWithOptions(c: CFTypeRef, n: CFTypeRef, o: *const c_void, d: CFTypeRef, f: usize);
        static kCFTypeDictionaryKeyCallBacks: c_void;
        static kCFTypeDictionaryValueCallBacks: c_void;
    }
    unsafe {
        let null = std::ptr::null();
        let d = CFDictionaryCreateMutable(null, 0, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
        for (k, v) in [("Player State", state), ("Name", title), ("Artist", "Björk"), ("Album", "Debut")] {
            CFDictionarySetValue(d, cf::Text::new(k).0, cf::Text::new(v).0);
        }
        let n = CFNumberCreate(null, 6, (&duration_ms as *const f64).cast());
        CFDictionarySetValue(d, cf::Text::new("Duration").0, n);
        let center = CFNotificationCenterGetDistributedCenter();
        CFNotificationCenterPostNotificationWithOptions(center, cf::Text::new(NAME).0, null, d, 1);
    }
}

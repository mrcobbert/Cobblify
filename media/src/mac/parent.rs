//! Knowing that the game is gone, also when a copy of the pipe lives on in another program, and when a signal comes.

use std::ffi::c_int;
use std::time::Duration;

const SIG_BLOCK: c_int = 1;
/// SIGHUP, SIGINT and SIGTERM, as bits of the system's set.
const ASKED_TO_GO: u32 = 1 << 0 | 1 << 1 | 1 << 14;

extern "C" {
    fn getppid() -> c_int;
    fn pthread_sigmask(how: c_int, set: *const u32, old: *mut u32) -> c_int;
    fn sigwait(set: *const u32, signal: *mut c_int) -> c_int;
}

/// Before any thread starts: signals that ask this program to go are waited for, so quiet is put back first.
pub fn hold_signals() {
    unsafe {
        pthread_sigmask(SIG_BLOCK, &ASKED_TO_GO, std::ptr::null_mut());
    }
}

pub fn watch(gone: fn() -> !) {
    let parent = unsafe { getppid() };
    std::thread::spawn(move || loop {
        // 1 is launchd, which takes over the children of a dead process.
        if parent == 1 || unsafe { getppid() } != parent {
            gone();
        }
        std::thread::sleep(Duration::from_millis(400));
    });
    std::thread::spawn(move || {
        let mut signal = 0;
        if unsafe { sigwait(&ASKED_TO_GO, &mut signal) } == 0 {
            gone();
        }
    });
}

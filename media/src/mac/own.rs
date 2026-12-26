//! Makes this program its own "responsible process", so that the Automation permission belongs to it and to nothing that
//! started it (Prism, the launcher, a terminal).
//!
//! macOS charges a permission to the responsible process, which a child inherits from its parent. The program therefore
//! replaces itself in place (`POSIX_SPAWN_SETEXEC`: same pid, same pipes) with the disclaim attribute set, always: once the
//! launcher that started the game has closed, the system calls every process below it "its own", which is not true and
//! gets no permission. After that the system is asked too ([`is_own`]): no Apple event is sent while either says no.

use std::ffi::{c_char, c_int, c_void, CString};
use std::os::unix::ffi::OsStrExt;
use std::sync::atomic::{AtomicBool, Ordering};

const RTLD_DEFAULT: *mut c_void = -2isize as *mut c_void;
const POSIX_SPAWN_SETEXEC: i16 = 0x0040;
/// The argument that marks the second start.
pub const MARK: &str = "--self";

type SpawnAttr = *mut c_void;

extern "C" {
    fn dlsym(handle: *mut c_void, name: *const c_char) -> *mut c_void;
    fn posix_spawnattr_init(attr: *mut SpawnAttr) -> c_int;
    fn posix_spawnattr_setflags(attr: *mut SpawnAttr, flags: i16) -> c_int;
    fn posix_spawnattr_destroy(attr: *mut SpawnAttr) -> c_int;
    fn posix_spawn(
        pid: *mut c_int,
        path: *const c_char,
        actions: *const c_void,
        attr: *const SpawnAttr,
        argv: *const *const c_char,
        envp: *const *const c_char,
    ) -> c_int;
    fn _NSGetEnviron() -> *const *const *const c_char;
}

fn lookup(name: &str) -> Option<*mut c_void> {
    let name = CString::new(name).ok()?;
    let p = unsafe { dlsym(RTLD_DEFAULT, name.as_ptr()) };
    (!p.is_null()).then_some(p)
}

/// This is the second start.
static RESTARTED: AtomicBool = AtomicBool::new(false);

/// Who the system charges this process's permissions to. Not to be believed for "itself", see above.
pub fn responsible(pid: c_int) -> Option<c_int> {
    let p = lookup("responsibility_get_pid_responsible_for_pid")?;
    let responsible: extern "C" fn(c_int) -> c_int = unsafe { std::mem::transmute(p) };
    Some(responsible(pid))
}

/// It was restarted as its own responsible process, and the system agrees. A missing system call counts as no.
pub fn is_own() -> bool {
    let me = std::process::id() as c_int;
    RESTARTED.load(Ordering::Relaxed) && responsible(me) == Some(me)
}

/// First of all in the program: restarts it, or notes that this is the second start. False: it could not be restarted.
pub fn begin(args: &[String]) -> bool {
    if args.iter().any(|a| a == MARK) {
        RESTARTED.store(true, Ordering::Relaxed);
        return true;
    }
    restart_as_own(args);
    false
}

/// Replaces this process with a fresh copy of itself that is its own responsible process. Returns only when that was not
/// possible. Call before any thread starts and before anything is read from standard input.
fn restart_as_own(args: &[String]) {
    let Some(p) = lookup("responsibility_spawnattrs_setdisclaim") else {
        return;
    };
    let disclaim: extern "C" fn(*mut SpawnAttr, c_int) -> c_int = unsafe { std::mem::transmute(p) };
    let Ok(exe) = std::env::current_exe() else {
        return;
    };
    let Ok(exe) = CString::new(exe.as_os_str().as_bytes()) else {
        return;
    };
    let mut owned = vec![exe.clone()];
    for a in args.iter().map(String::as_str).chain([MARK]) {
        let Ok(a) = CString::new(a) else {
            return;
        };
        owned.push(a);
    }
    let mut argv: Vec<*const c_char> = owned.iter().map(|a| a.as_ptr()).collect();
    argv.push(std::ptr::null());
    unsafe {
        let mut attr: SpawnAttr = std::ptr::null_mut();
        if posix_spawnattr_init(&mut attr) != 0 {
            return;
        }
        if posix_spawnattr_setflags(&mut attr, POSIX_SPAWN_SETEXEC) == 0 && disclaim(&mut attr, 1) == 0 {
            let mut pid: c_int = 0;
            // With SETEXEC this call does not return when it works.
            posix_spawn(&mut pid, exe.as_ptr(), std::ptr::null(), &attr, argv.as_ptr(), *_NSGetEnviron());
        }
        posix_spawnattr_destroy(&mut attr);
    }
}

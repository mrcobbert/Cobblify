//! The Windows half: the system's media session for the song, the volume mixer for the level.

pub mod parent;
pub mod player;
pub mod probe;
pub mod volume;

use std::time::{Duration, Instant};
use windows::core::{Error, RuntimeType, HRESULT};
use windows::Win32::Foundation::E_ABORT;
use windows::Win32::System::Com::{CoInitializeEx, COINIT_MULTITHREADED};
use windows::Win32::System::LibraryLoader::{SetDefaultDllDirectories, LOAD_LIBRARY_SEARCH_SYSTEM32};
use windows::Win32::System::Threading::{GetCurrentProcess, TerminateProcess};
use windows_future::{AsyncStatus, IAsyncOperation};

/// The longest wait for one answer of the system.
const LIMIT: Duration = Duration::from_secs(3);

/// First of all: a library is only ever loaded from the system folder.
pub fn only_system_libraries() {
    unsafe {
        let _ = SetDefaultDllDirectories(LOAD_LIBRARY_SEARCH_SYSTEM32);
    }
}

pub fn start_com() {
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
    }
}

pub fn terminate(code: i32) -> ! {
    unsafe {
        let _ = TerminateProcess(GetCurrentProcess(), code as u32);
    }
    std::process::exit(code)
}

/// The answer of the system, or an error after [`LIMIT`].
pub fn wait<T: RuntimeType + 'static>(op: IAsyncOperation<T>) -> windows::core::Result<T> {
    let start = Instant::now();
    while op.Status()? == AsyncStatus::Started {
        if start.elapsed() > LIMIT {
            let _ = op.Cancel();
            return Err(Error::from_hresult(E_ABORT));
        }
        std::thread::sleep(Duration::from_millis(3));
    }
    op.GetResults()
}

pub fn code(e: &Error) -> String {
    let HRESULT(c) = e.code();
    format!("error {c:#010x}")
}

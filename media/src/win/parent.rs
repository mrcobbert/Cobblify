//! Knowing that the game is gone, also when a copy of the pipe lives on in another program.

use windows::Win32::Foundation::{CloseHandle, FILETIME, HANDLE};
use windows::Win32::System::Diagnostics::ToolHelp::{
    CreateToolhelp32Snapshot, Process32FirstW, Process32NextW, PROCESSENTRY32W, TH32CS_SNAPPROCESS,
};
use windows::Win32::System::Threading::{
    GetCurrentProcess, GetProcessTimes, OpenProcess, WaitForSingleObject, INFINITE, PROCESS_QUERY_LIMITED_INFORMATION, PROCESS_SYNCHRONIZE,
};

fn parent_id() -> Option<u32> {
    let me = std::process::id();
    unsafe {
        let all = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0).ok()?;
        let mut e = PROCESSENTRY32W { dwSize: size_of::<PROCESSENTRY32W>() as u32, ..Default::default() };
        let mut found = None;
        let mut more = Process32FirstW(all, &mut e).is_ok();
        while more && found.is_none() {
            if e.th32ProcessID == me {
                found = Some(e.th32ParentProcessID);
            }
            more = Process32NextW(all, &mut e).is_ok();
        }
        let _ = CloseHandle(all);
        found
    }
}

fn started(process: HANDLE) -> Option<u64> {
    let mut t = [FILETIME::default(); 4];
    let [start, exit, kernel, user] = &mut t;
    unsafe { GetProcessTimes(process, start, exit, kernel, user).ok()? };
    Some(u64::from(start.dwHighDateTime) << 32 | u64::from(start.dwLowDateTime))
}

pub fn watch(gone: fn() -> !) {
    std::thread::spawn(move || unsafe {
        let parent = parent_id().and_then(|id| OpenProcess(PROCESS_SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION, false, id).ok());
        let Some(parent) = parent else {
            gone(); // it has gone already
        };
        // Windows uses process numbers again: a "parent" younger than this program is a stranger.
        if started(parent).zip(started(GetCurrentProcess())).is_some_and(|(p, me)| p > me) {
            gone();
        }
        WaitForSingleObject(parent, INFINITE);
        gone();
    });
}

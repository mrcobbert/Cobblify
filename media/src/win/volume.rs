//! Spotify's level in the Windows volume mixer: one per sound session, on every output that is in use.

use super::start_com;
use crate::quiet::{Level, Session, Set, Volumes, FULL};
use crate::select::{hash, is_spotify_program};
use windows::core::{Interface, PWSTR};
use windows::Win32::Foundation::{CloseHandle, S_OK};
use windows::Win32::Media::Audio::{
    eRender, AudioSessionStateExpired, IAudioSessionControl2, IAudioSessionManager2, IMMDeviceEnumerator, ISimpleAudioVolume,
    MMDeviceEnumerator, DEVICE_STATE_ACTIVE,
};
use windows::Win32::System::Com::{CoCreateInstance, CoTaskMemFree, CLSCTX_ALL};
use windows::Win32::System::Threading::{OpenProcess, QueryFullProcessImageNameW, PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION};

pub struct WinVolumes {
    found: Vec<(Session, ISimpleAudioVolume)>,
}

impl WinVolumes {
    pub fn new() -> WinVolumes {
        start_com();
        WinVolumes { found: Vec::new() }
    }

    /// Looks at every sound session; a part that fails is skipped.
    pub fn look(&mut self) -> windows::core::Result<()> {
        self.found.clear();
        unsafe {
            let devices: IMMDeviceEnumerator = CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)?;
            let active = devices.EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE)?;
            for d in 0..active.GetCount()? {
                let Ok(manager) = active.Item(d).and_then(|d| d.Activate::<IAudioSessionManager2>(CLSCTX_ALL, None)) else {
                    continue;
                };
                let Ok(sessions) = manager.GetSessionEnumerator() else {
                    continue;
                };
                for s in 0..sessions.GetCount().unwrap_or(0) {
                    let Ok(control) = sessions.GetSession(s).and_then(|c| c.cast::<IAudioSessionControl2>()) else {
                        continue;
                    };
                    if let Some(one) = spotify(&control) {
                        self.found.push(one);
                    }
                }
            }
        }
        Ok(())
    }
}

unsafe fn spotify(control: &IAudioSessionControl2) -> Option<(Session, ISimpleAudioVolume)> {
    if control.IsSystemSoundsSession() == S_OK || control.GetState().ok()? == AudioSessionStateExpired {
        return None;
    }
    if !program(control.GetProcessId().ok()?).is_some_and(|p| is_spotify_program(&p)) {
        return None;
    }
    let volume: ISimpleAudioVolume = control.cast().ok()?;
    let level = (volume.GetMasterVolume().ok()?.clamp(0.0, 1.0) * FULL as f32).round() as Level;
    let session = Session { id: number(control.GetSessionIdentifier().ok()?), instance: number(control.GetSessionInstanceIdentifier().ok()?), level };
    Some((session, volume))
}

/// The path of a running program.
fn program(id: u32) -> Option<String> {
    let mut path = [0u16; 1024];
    let mut n = path.len() as u32;
    unsafe {
        let p = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, id).ok()?;
        let r = QueryFullProcessImageNameW(p, PROCESS_NAME_WIN32, PWSTR(path.as_mut_ptr()), &mut n);
        let _ = CloseHandle(p);
        r.ok()?;
    }
    Some(String::from_utf16_lossy(&path[..n as usize]))
}

unsafe fn number(name: PWSTR) -> u64 {
    let h = hash(name.as_wide());
    CoTaskMemFree(Some(name.0.cast()));
    h
}

impl Volumes for WinVolumes {
    fn sessions(&mut self) -> Vec<Session> {
        let _ = self.look();
        self.found.iter().map(|(s, _)| *s).collect()
    }

    fn set(&mut self, instance: u64, level: Level) -> Set {
        let Some((_, v)) = self.found.iter().find(|(s, _)| s.instance == instance) else {
            return Set::Unsure;
        };
        let level = (level.min(FULL) as f32 / FULL as f32).clamp(0.0, 1.0);
        match unsafe { v.SetMasterVolume(level, std::ptr::null()) } {
            Ok(()) => Set::Done,
            Err(_) => Set::Unsure,
        }
    }
}

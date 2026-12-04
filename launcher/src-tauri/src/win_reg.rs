//! Read-only registry lookups (Windows): where an installer recorded a folder. Nothing here
//! ever writes the registry. Every failure (a missing key, a wrong type, access denied)
//! reads as nothing found.

use std::ffi::OsString;
use std::os::windows::ffi::{OsStrExt, OsStringExt};

use windows_sys::Win32::System::Registry::{RegGetValueW, HKEY, RRF_RT_REG_SZ, RRF_SUBKEY_WOW6464KEY};

pub use windows_sys::Win32::System::Registry::HKEY_CURRENT_USER;

const ERROR_SUCCESS: u32 = 0;

fn wide(s: &str) -> Vec<u16> {
    std::ffi::OsStr::new(s).encode_wide().chain(std::iter::once(0)).collect()
}

/// A `REG_SZ` value, read from the 64-bit view.
pub fn string(root: HKEY, subkey: &str, value: &str) -> Option<String> {
    let subkey = wide(subkey);
    let value = wide(value);
    let flags = RRF_RT_REG_SZ | RRF_SUBKEY_WOW6464KEY;
    let mut bytes: u32 = 0;
    // SAFETY: valid NUL-terminated strings; a null buffer asks for the size only.
    let rc = unsafe {
        RegGetValueW(root, subkey.as_ptr(), value.as_ptr(), flags, std::ptr::null_mut(), std::ptr::null_mut(), &mut bytes)
    };
    if rc != ERROR_SUCCESS || bytes == 0 || bytes > 64 * 1024 {
        return None;
    }
    let mut buf = vec![0u16; (bytes as usize).div_ceil(2) + 1];
    let mut len = (buf.len() * 2) as u32;
    // SAFETY: `buf` holds `len` bytes.
    let rc = unsafe {
        RegGetValueW(root, subkey.as_ptr(), value.as_ptr(), flags, std::ptr::null_mut(), buf.as_mut_ptr().cast(), &mut len)
    };
    if rc != ERROR_SUCCESS {
        return None;
    }
    let units = (len as usize / 2).min(buf.len());
    let text = &buf[..units];
    let end = text.iter().position(|&c| c == 0).unwrap_or(text.len());
    let s = OsString::from_wide(&text[..end]).to_string_lossy().trim().to_string();
    (!s.is_empty()).then_some(s)
}

#[cfg(test)]
mod tests {
    use super::*;
    use windows_sys::Win32::System::Registry::HKEY_LOCAL_MACHINE;

    /// Every Windows install has this; reading it proves the call works end to end.
    #[test]
    fn reads_a_value_that_always_exists() {
        let root = string(
            HKEY_LOCAL_MACHINE,
            r"SOFTWARE\Microsoft\Windows NT\CurrentVersion",
            "SystemRoot",
        )
        .expect("SystemRoot");
        assert!(root.to_ascii_lowercase().ends_with("windows"), "{root}");
    }

    #[test]
    fn anything_missing_reads_as_nothing() {
        assert_eq!(string(HKEY_CURRENT_USER, r"Software\Cobblify\No\Such\Key", "X"), None);
        assert_eq!(string(HKEY_LOCAL_MACHINE, r"SOFTWARE\Microsoft\Windows NT\CurrentVersion", "NoSuchValue"), None);
        // A DWORD value is not a string.
        assert_eq!(string(HKEY_LOCAL_MACHINE, r"SOFTWARE\Microsoft\Windows NT\CurrentVersion", "InstallDate"), None);
    }
}

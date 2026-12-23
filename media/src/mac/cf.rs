//! The few CoreFoundation and Objective-C calls the helper needs, declared by hand (no crates on macOS).

use std::ffi::{c_char, c_int, c_long, c_void, CString};

pub type CFTypeRef = *const c_void;

const UTF8: u32 = 0x0800_0100;
const NUMBER_SINT64: c_long = 4;
const NUMBER_FLOAT64: c_long = 6;

#[link(name = "CoreFoundation", kind = "framework")]
extern "C" {
    fn CFRelease(cf: CFTypeRef);
    fn CFGetTypeID(cf: CFTypeRef) -> usize;
    fn CFStringGetTypeID() -> usize;
    fn CFNumberGetTypeID() -> usize;
    fn CFStringCreateWithBytes(alloc: CFTypeRef, bytes: *const u8, len: c_long, enc: u32, bom: u8) -> CFTypeRef;
    fn CFStringGetLength(s: CFTypeRef) -> c_long;
    fn CFStringGetMaximumSizeForEncoding(len: c_long, enc: u32) -> c_long;
    fn CFStringGetCString(s: CFTypeRef, buf: *mut c_char, size: c_long, enc: u32) -> u8;
    fn CFNumberGetValue(n: CFTypeRef, kind: c_long, out: *mut c_void) -> u8;
    fn CFDictionaryGetValue(d: CFTypeRef, key: CFTypeRef) -> CFTypeRef;
    fn CFDictionaryGetCount(d: CFTypeRef) -> c_long;
    fn CFDictionaryGetKeysAndValues(d: CFTypeRef, keys: *mut CFTypeRef, values: *mut CFTypeRef);
}

/// A CFString made here and released with it.
pub struct Text(pub CFTypeRef);

impl Text {
    pub fn new(s: &str) -> Text {
        Text(unsafe { CFStringCreateWithBytes(std::ptr::null(), s.as_ptr(), s.len() as c_long, UTF8, 0) })
    }
}

impl Drop for Text {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe { CFRelease(self.0) }
        }
    }
}

pub fn string(v: CFTypeRef) -> Option<String> {
    unsafe {
        if v.is_null() || CFGetTypeID(v) != CFStringGetTypeID() {
            return None;
        }
        let max = CFStringGetMaximumSizeForEncoding(CFStringGetLength(v), UTF8) + 1;
        // Anyone can post the broadcast this text comes from: no field is worth more than 64 KB.
        if !(1..=65_536).contains(&max) {
            return None;
        }
        let mut buf = vec![0u8; max as usize];
        if CFStringGetCString(v, buf.as_mut_ptr().cast(), max, UTF8) == 0 {
            return None;
        }
        let end = buf.iter().position(|b| *b == 0)?;
        buf.truncate(end);
        String::from_utf8(buf).ok()
    }
}

pub fn number(v: CFTypeRef) -> Option<f64> {
    unsafe {
        if v.is_null() || CFGetTypeID(v) != CFNumberGetTypeID() {
            return None;
        }
        let mut d = 0f64;
        if CFNumberGetValue(v, NUMBER_FLOAT64, (&mut d as *mut f64).cast()) != 0 {
            return Some(d);
        }
        let mut i = 0i64;
        CFNumberGetValue(v, NUMBER_SINT64, (&mut i as *mut i64).cast());
        Some(i as f64)
    }
}

pub fn get(dict: CFTypeRef, key: &str) -> CFTypeRef {
    if dict.is_null() {
        return std::ptr::null();
    }
    let key = Text::new(key);
    unsafe { CFDictionaryGetValue(dict, key.0) }
}

/// The names of a dictionary's text keys, sorted (the test mode prints them; never a value).
pub fn keys(dict: CFTypeRef) -> Vec<String> {
    if dict.is_null() {
        return Vec::new();
    }
    unsafe {
        let n = CFDictionaryGetCount(dict).clamp(0, 64) as usize;
        if n as c_long != CFDictionaryGetCount(dict) {
            return Vec::new();
        }
        let mut k = vec![std::ptr::null(); n];
        CFDictionaryGetKeysAndValues(dict, k.as_mut_ptr(), std::ptr::null_mut());
        let mut out: Vec<String> = k.into_iter().filter_map(string).collect();
        out.sort();
        out
    }
}

#[link(name = "objc")]
extern "C" {
    fn objc_getClass(name: *const c_char) -> *mut c_void;
    fn sel_registerName(name: *const c_char) -> *mut c_void;
    fn objc_msgSend();
    fn objc_autoreleasePoolPush() -> *mut c_void;
    fn objc_autoreleasePoolPop(pool: *mut c_void);
}

#[link(name = "AppKit", kind = "framework")]
extern "C" {}

/// The pid of the running app with this bundle id, if there is one.
pub fn running_app(bundle_id: &str) -> Option<c_int> {
    let class = CString::new("NSRunningApplication").ok()?;
    let find = CString::new("runningApplicationsWithBundleIdentifier:").ok()?;
    let first = CString::new("firstObject").ok()?;
    let pid = CString::new("processIdentifier").ok()?;
    let id = Text::new(bundle_id);
    unsafe {
        let pool = objc_autoreleasePoolPush();
        let send: *const c_void = objc_msgSend as *const c_void;
        let with: extern "C" fn(*mut c_void, *mut c_void, CFTypeRef) -> *mut c_void = std::mem::transmute(send);
        let plain: extern "C" fn(*mut c_void, *mut c_void) -> *mut c_void = std::mem::transmute(send);
        let int: extern "C" fn(*mut c_void, *mut c_void) -> c_int = std::mem::transmute(send);
        let mut found = None;
        let class = objc_getClass(class.as_ptr());
        if !class.is_null() {
            let list = with(class, sel_registerName(find.as_ptr()), id.0);
            let app = plain(list, sel_registerName(first.as_ptr()));
            if !app.is_null() {
                let p = int(app, sel_registerName(pid.as_ptr()));
                found = (p > 0).then_some(p);
            }
        }
        objc_autoreleasePoolPop(pool);
        found
    }
}

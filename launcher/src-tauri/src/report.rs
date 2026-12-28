//! Whether Minecraft crashed, and the report "Copy report" puts on the clipboard.
//!
//! PRIVACY: Minecraft 1.8.9 writes the login token into its log, and logs and crash files hold
//! chat, server addresses, folder names and the command line. So **no line of any file is ever
//! copied**. The report is a form: each line read is matched against one of the strict grammars
//! below, and only the matched parts (a mod's id, an error's class name, a code location) are
//! written out again. Free text, an error's message included, has no field to land in. What
//! does not match is dropped. As a last step the names and ids of the player's own accounts are
//! replaced, in case a mod is named like one.

use std::fmt::Write as _;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

const MAX_MODS: usize = 60;
const MAX_ERRORS: usize = 6;
const MAX_FRAMES: usize = 60;
const MAX_REPORT: usize = 40 * 1024;
/// Read from each end of a log, at most: its mod list is at the start, its end at the end.
const MAX_READ: u64 = 2 * 1024 * 1024;

/// The files a crash of the game left behind in its folder at or after `since`, newest first.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct CrashFiles {
    /// Minecraft's own `crash-reports/crash-*.txt`.
    pub game: Option<PathBuf>,
    /// Java's own `hs_err_pid*.log`.
    pub java: Option<PathBuf>,
}

pub fn crash_files(game_dir: &Path, since: SystemTime) -> CrashFiles {
    CrashFiles {
        game: newest(&game_dir.join("crash-reports"), "crash-", ".txt", since),
        java: newest(game_dir, "hs_err_pid", ".log", since),
    }
}

/// A crash is only ever claimed for a file it left.
pub fn crashed(game_dir: &Path, since: SystemTime) -> bool {
    crash_files(game_dir, since) != CrashFiles::default()
}

fn newest(dir: &Path, start: &str, end: &str, since: SystemTime) -> Option<PathBuf> {
    std::fs::read_dir(dir)
        .ok()?
        .flatten()
        .filter(|e| e.file_name().to_str().is_some_and(|n| n.starts_with(start) && n.ends_with(end)))
        .filter_map(|e| Some((e.metadata().ok().filter(|m| m.is_file())?.modified().ok()?, e.path())))
        .filter(|(at, _)| *at >= since)
        .max()
        .map(|(_, path)| path)
}

/// Our own facts, for the head of the report.
pub struct Head {
    pub version: String,
    /// The system's name and version.
    pub system: String,
    pub memory_gb: u32,
    /// "Minecraft crashed" or "Cobblify didn't load".
    pub outcome: &'static str,
    pub now: SystemTime,
}

/// The report for the launch that started at `since`. Taken out are the names and ids of the
/// accounts that launch read (`at_launch`), of those there are `now`, and the player the game's own
/// log names. `at_launch` is `None` when the launch did not know who plays; if the log does not say
/// it either there is no report, since a name could be left in it.
pub fn build(head: &Head, game_dir: &Path, since: SystemTime, at_launch: Option<Vec<String>>, now: Vec<String>) -> Option<String> {
    let files = crash_files(game_dir, since);
    let log = Some(game_dir.join("logs/latest.log"))
        .filter(|p| std::fs::metadata(p).and_then(|m| m.modified()).is_ok_and(|at| at >= since));
    let text = |path: &Option<PathBuf>| path.as_deref().map(read_ends).unwrap_or_default();
    let log = text(&log);
    let players = players(&log);
    if at_launch.is_none() && players.is_empty() {
        return None;
    }
    let own: Vec<String> = at_launch.into_iter().flatten().chain(now).chain(players).collect();
    Some(form(head, &log, &text(&files.game), &text(&files.java), &own))
}

/// Who plays, as Minecraft itself says when it starts. Only ever used to take the name out.
fn players(log: &str) -> Vec<String> {
    log.lines()
        .filter_map(|l| l.split_once("Setting user: "))
        .map(|(_, name)| name.trim().to_string())
        .filter(|name| !name.is_empty())
        .take(8)
        .collect()
}

/// The start and the end of a file, decoded leniently.
fn read_ends(path: &Path) -> String {
    let read = || -> std::io::Result<Vec<u8>> {
        let mut file = File::open(path)?;
        let len = file.metadata()?.len();
        let mut bytes = Vec::new();
        file.by_ref().take(MAX_READ).read_to_end(&mut bytes)?;
        if len > MAX_READ {
            file.seek(SeekFrom::Start(len.saturating_sub(MAX_READ).max(MAX_READ)))?;
            bytes.push(b'\n');
            file.take(MAX_READ).read_to_end(&mut bytes)?;
        }
        Ok(bytes)
    };
    String::from_utf8_lossy(&read().unwrap_or_default()).into_owned()
}

fn form(head: &Head, log: &str, game: &str, java: &str, own: &[String]) -> String {
    let mut out = String::new();
    let _ = writeln!(out, "Cobblify report\n{}\n", head.outcome);
    let _ = writeln!(out, "Cobblify {}", clean(&head.version));
    let _ = writeln!(out, "{}", clean(&head.system));
    let _ = writeln!(out, "Java 25, {} GB", head.memory_gb);
    let _ = writeln!(out, "{}", utc(head.now));

    let known: Vec<&str> = KNOWN.iter().filter(|(marker, _)| [log, game, java].iter().any(|t| t.contains(marker))).map(|(_, say)| *say).collect();
    section(&mut out, "Known problems", known.into_iter().map(str::to_string));
    section(&mut out, "Java crash", native(java));

    section(&mut out, "Mods", mods(log));

    // The crash report's own error first, then the last ones of the log.
    let mut errors = errors(game);
    errors.truncate(MAX_ERRORS);
    let mut from_log: Vec<Error> = self::errors(log).into_iter().filter(|e| !errors.contains(e)).collect();
    from_log.dedup();
    let skip = from_log.len().saturating_sub(MAX_ERRORS - errors.len());
    errors.extend(from_log.drain(skip..));
    section(&mut out, "Errors", errors.into_iter().map(|e| e.frames.iter().fold(e.class, |all, f| all + "\n  at " + f)));

    let mut out = without(out, own);
    if out.len() > MAX_REPORT {
        // All of it is ASCII (`clean` and the grammars), so any byte is a boundary. The errors
        // are last: they are the only part that can be this long.
        out.truncate(MAX_REPORT);
        out.truncate(out.rfind('\n').map_or(0, |i| i + 1));
    }
    out
}

fn section(out: &mut String, title: &str, lines: impl IntoIterator<Item = String>) {
    let mut lines = lines.into_iter().peekable();
    if lines.peek().is_some() {
        let _ = writeln!(out, "\n{title}");
        lines.for_each(|line| {
            let _ = writeln!(out, "{line}");
        });
    }
}

/// Our own values, held to plain characters all the same.
fn clean(v: &str) -> String {
    v.chars().filter(|c| c.is_ascii_alphanumeric() || " .+-_()".contains(*c)).take(60).collect()
}

/// Every own name and id, whatever its case, wherever it stands.
fn without(text: String, own: &[String]) -> String {
    own.iter().filter(|o| o.len() >= 3 && o.is_ascii()).fold(text, |text, o| {
        let (lower, o) = (text.to_ascii_lowercase(), o.to_ascii_lowercase());
        let mut out = String::with_capacity(text.len());
        let mut at = 0;
        while let Some(i) = lower[at..].find(&o) {
            out.push_str(&text[at..at + i]);
            out.push_str("[player]");
            at += i + o.len();
        }
        out + &text[at..]
    })
}

/// `2026-12-27 03:04 UTC`.
fn utc(at: SystemTime) -> String {
    let secs = at.duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0) as i64;
    // Days to a date, by Howard Hinnant's civil_from_days.
    let z = secs / 86_400 + 719_468;
    let era = z / 146_097;
    let doe = z % 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let (day, month) = (doy - (153 * mp + 2) / 5 + 1, if mp < 10 { mp + 3 } else { mp - 9 });
    let year = yoe + era * 400 + i64::from(month <= 2);
    format!("{year}-{month:02}-{day:02} {:02}:{:02} UTC", secs / 3600 % 24, secs / 60 % 60)
}

/// A fixed marker in any line, and what we say about it. The line itself is never written.
const KNOWN: [(&str, &str); 9] = [
    ("java.lang.OutOfMemoryError", "Minecraft ran out of memory."),
    ("UnsupportedClassVersionError", "A mod needs a newer Java."),
    ("Incompatible mods found", "The mods don't fit together."),
    ("which is missing!", "A mod needs another mod that is missing."),
    ("MixinApplyError", "A mod could not change the game (mixin)."),
    ("Mixin apply failed", "A mod could not change the game (mixin failed)."),
    ("Pixel format not accelerated", "The graphics driver is missing or too old."),
    ("does not appear to support OpenGL", "The graphics driver has no OpenGL."),
    ("There is insufficient memory for the Java Runtime Environment", "The computer ran out of memory."),
];

// ── the grammars ────────────────────────────────────────────────────────────────

/// The mod list Fabric logs: `Loading 7 mods:`, then `\t- id version` and, for a mod inside
/// another, `\t   |-- id version`.
fn mods(log: &str) -> Vec<String> {
    let mut lines = log.lines().skip_while(|l| !is_list_head(l));
    lines.next();
    lines
        .take_while(|l| l.starts_with(['\t', ' ']))
        .filter_map(|l| {
            let (lead, rest) = l.split_once("- ")?;
            if !lead.chars().all(|c| " \t|\\-".contains(c)) {
                return None;
            }
            let mut words = rest.split_whitespace();
            let (id, version) = (words.next()?, words.next()?);
            (is_mod_id(id) && is_version(version)).then(|| format!("{id} {version}"))
        })
        .take(MAX_MODS)
        .collect()
}

fn is_list_head(line: &str) -> bool {
    line.split_once("Loading ").is_some_and(|(_, rest)| {
        let tail = rest.trim_start_matches(|c: char| c.is_ascii_digit());
        tail.len() < rest.len() && (tail.starts_with(" mods:") || tail.starts_with(" mod:"))
    })
}

fn is_mod_id(id: &str) -> bool {
    (2..=64).contains(&id.len())
        && id.starts_with(|c: char| c.is_ascii_lowercase())
        && id.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_' || b == b'-')
}

fn is_version(v: &str) -> bool {
    (1..=40).contains(&v.len()) && v.bytes().all(|b| b.is_ascii_alphanumeric() || b".+-".contains(&b))
}

#[derive(Debug, PartialEq, Eq)]
struct Error {
    class: String,
    frames: Vec<String>,
}

/// Every error with its code locations, in the order they stand.
fn errors(text: &str) -> Vec<Error> {
    let mut all: Vec<Error> = Vec::new();
    // Whether the lines still belong to the last error: its message may have more lines, but
    // after its first location the next line that is none ends it.
    let mut open = false;
    for line in text.lines() {
        if let Some(class) = error_class(line) {
            all.push(Error { class, frames: Vec::new() });
            open = true;
        } else if let Some(last) = all.last_mut().filter(|_| open) {
            match frame(line) {
                Some(f) if last.frames.len() < MAX_FRAMES => last.frames.push(f),
                Some(_) => {}
                None => open = last.frames.is_empty() || line.trim_start().starts_with("at "),
            }
        }
    }
    all
}

/// The class of `java.lang.RuntimeException: message`, also after `Caused by: `. Never the message.
fn error_class(line: &str) -> Option<String> {
    let line = line.strip_prefix("Caused by: ").unwrap_or(line);
    let end = line.find([':', ' ', '\t']).unwrap_or(line.len());
    let (class, rest) = line.split_at(end);
    let ends = ["Exception", "Error", "Throwable"].iter().any(|e| class.ends_with(e));
    (ends && (rest.is_empty() || rest.starts_with(':')) && class.contains('.') && is_java_name(class)).then(|| class.to_string())
}

/// `\tat knot//net.minecraft.Foo.bar(Foo.java:12) ~[...]` as `net.minecraft.Foo.bar(Foo.java:12)`.
fn frame(line: &str) -> Option<String> {
    let line = line.strip_prefix(['\t', ' '])?.trim_start().strip_prefix("at ")?;
    let (name, rest) = line.split_once('(')?;
    let (place, _) = rest.split_once(')')?;
    // The class loader and the module stand before the name; they are not written.
    let name = name.rsplit('/').next()?;
    if !name.contains('.') || !is_java_name(name) {
        return None;
    }
    let place = match place {
        "Native Method" | "Unknown Source" | "SourceFile" => place.to_string(),
        _ => {
            let (file, number) = place.split_once(':')?;
            let stem = file.strip_suffix(".java").or((file == "SourceFile").then_some(file))?;
            if !is_java_name(stem) || stem.contains('.') || !(1..=6).contains(&number.len()) || !number.bytes().all(|b| b.is_ascii_digit()) {
                return None;
            }
            place.to_string()
        }
    };
    Some(format!("{name}({place})"))
}

/// Dotted Java names; the last part may be `<init>` or `<clinit>`.
fn is_java_name(name: &str) -> bool {
    let word = |w: &str| {
        !w.is_empty()
            && !w.starts_with(|c: char| c.is_ascii_digit())
            && w.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'$')
    };
    let (path, last) = name.rsplit_once('.').map_or((None, name), |(p, l)| (Some(p), l));
    name.len() <= 200 && (word(last) || matches!(last, "<init>" | "<clinit>")) && path.is_none_or(|p| p.split('.').all(word))
}

const SIGNALS: [&str; 10] = [
    "SIGSEGV", "SIGBUS", "SIGILL", "SIGABRT", "SIGFPE", "SIGTRAP",
    "EXCEPTION_ACCESS_VIOLATION", "EXCEPTION_ILLEGAL_INSTRUCTION", "EXCEPTION_STACK_OVERFLOW", "EXCEPTION_IN_PAGE_ERROR",
];

/// From the head of Java's own crash file: the signal, and where it hit.
fn native(java: &str) -> Vec<String> {
    let head: Vec<&str> = java.lines().take(60).take_while(|l| l.starts_with('#') || l.is_empty()).collect();
    let signal = head.iter().find_map(|l| {
        let word = l.trim_start_matches(['#', ' ']).split([' ', '(']).next()?;
        SIGNALS.iter().find(|s| **s == word).map(|s| s.to_string())
    });
    let place = head.iter().skip_while(|l| !l.contains("Problematic frame:")).nth(1).and_then(|l| {
        let rest = l.trim_start_matches(['#', ' ']);
        if let Some((_, inside)) = rest.split_once('[') {
            // `C  [libGLcore.dylib+0x1234]`
            let (lib, offset) = inside.split_once(']')?.0.split_once("+0x")?;
            let named = [".dll", ".dylib", ".so"].iter().any(|e| lib.to_ascii_lowercase().ends_with(e));
            let ok = named && lib.len() <= 80 && lib.bytes().all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b));
            return (ok && offset.len() <= 16 && offset.bytes().all(|b| b.is_ascii_hexdigit())).then(|| format!("{lib}+0x{offset}"));
        }
        // `j  net.minecraft.Foo.bar(I)V+12`
        rest.split_whitespace().find_map(|w| w.split_once('(').map(|(name, _)| name)).filter(|n| n.contains('.') && is_java_name(n)).map(str::to_string)
    });
    signal.into_iter().chain(place).collect()
}

// ── the clipboard ───────────────────────────────────────────────────────────────

/// Puts `text` (ASCII) on the clipboard through the system's own program. The window cannot:
/// WebKit refuses a clipboard write that comes after waiting for an answer.
pub fn copy(text: &str) -> Result<(), String> {
    use std::io::Write as _;
    use std::process::{Command, Stdio};
    #[cfg(not(windows))]
    let (mut cmd, text) = (Command::new("/usr/bin/pbcopy"), text);
    #[cfg(windows)]
    let (mut cmd, text) = {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        let root = std::env::var_os("SystemRoot").map(PathBuf::from).unwrap_or_else(|| PathBuf::from(r"C:\Windows"));
        let mut cmd = Command::new(root.join(r"System32\clip.exe"));
        cmd.creation_flags(CREATE_NO_WINDOW);
        // Plain ASCII as it is: a byte order mark would be pasted along as an invisible character.
        (cmd, text.replace('\n', "\r\n"))
    };
    let mut child = cmd
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Cannot copy: {e}"))?;
    // Dropped at the end of the statement, which tells the program that this was all.
    let written = child.stdin.take().ok_or("Cannot copy.")?.write_all(text.as_bytes());
    let status = child.wait().map_err(|e| format!("Cannot copy: {e}"))?;
    written.map_err(|e| format!("Cannot copy: {e}"))?;
    if status.success() { Ok(()) } else { Err("Cannot copy.".into()) }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::time::Duration;

    fn head() -> Head {
        Head {
            version: "0.21.0".into(),
            system: "macOS 27.0".into(),
            memory_gb: 4,
            outcome: "Minecraft crashed",
            now: UNIX_EPOCH + Duration::from_secs(1_798_340_592),
        }
    }

    /// A log with a marker everywhere free text can stand.
    const LOG: &str = "\
[12:00:00] [main/INFO]: Loading Minecraft 1.8.9 with Fabric Loader 0.20.1
[12:00:01] [main/INFO]: Loading 9 mods:
\t- argentum 1.0.3-beta.8
\t- bedwarsqol 0.21.0
\t   |-- inner_mod 2.0+build.4
\t   \\-- other-inner 1.0 via MARKER
\t- MARKER 1.0
\t- evil MARKER/../../x
\t- minecraft 1.8.9
[12:00:02] [Client thread/INFO]: Setting user: MARKER
[12:00:02] [Client thread/INFO]: (Session ID is token:MARKER:MARKER)
[12:00:03] [Client thread/INFO]: Authorization: Bearer MARKER
\t- late-MARKER 1.0
[12:00:04] [Client thread/INFO]: Connecting to MARKER.example.net, 25565
[12:00:05] [Client thread/INFO]: [CHAT] MARKER: come to https://marker.example/x MARKER@example.com 10.1.2.3
[12:00:06] [Client thread/ERROR]: MARKER java.lang.OutOfMemoryError: MARKER
java.lang.IllegalStateException: MARKER at /Users/MARKER/secret
MARKER second line of the message
\tat knot//net.minecraft.client.Minecraft.run(Minecraft.java:380) ~[MARKER.jar:?]
\tat java.base/java.lang.Thread.run(Thread.java:1583) [?:?]
\tat MARKER
\tat com.bedwarsqol.Thing.<init>(MARKER)
\tat com.bedwarsqol.Thing.lambda$go$0(Thing.java:12)
\t... 12 more
Caused by: java.net.UnknownHostException: MARKER.example.net
\tat java.base/java.net.InetAddress.lookup(Unknown Source)
[12:00:07] [Client thread/INFO]: java.lang.MARKERException: not at the line's start
\tat stray.After.log(After.java:1)
MARKERException: no package
https://marker.example/x.Error: MARKER
";
    const CRASH: &str = "\
---- Minecraft Crash Report ----
// MARKER

Time: 12/26/26 9:59 PM
Description: MARKER

java.lang.NullPointerException: Cannot invoke \"MARKER\"
\tat net.minecraft.client.gui.GuiScreen.draw(GuiScreen.java:77)

A detailed walkthrough of the error, its code path and all known details is as follows:
Stacktrace:
\tat net.minecraft.client.gui.GuiScreen.draw(GuiScreen.java:77)
-- System Details --
\tOperating System: MARKER
\tJVM Flags: -Dmarker=MARKER --accessToken MARKER
\tUser: MARKER
";
    const JAVA: &str = "\
#
# A fatal error has been detected by the Java Runtime Environment:
#
#  EXCEPTION_ACCESS_VIOLATION (0xc0000005) at pc=0x00007ffMARKER, pid=1, tid=2
#
# Problematic frame:
# C  [nvoglv64.dll+0x9f1a20]  MARKER+0x12
#
# Core dump will be written. Default location: C:\\Users\\MARKER\\core
#

---------------  S U M M A R Y ------------

Command Line: --username MARKER --accessToken MARKER
# C  [MARKER.dll+0x1]
USERNAME=MARKER
";

    #[test]
    fn the_form_has_its_fields_and_nothing_else() {
        assert_eq!(
            form(&head(), LOG, CRASH, JAVA, &[]),
            "Cobblify report\nMinecraft crashed\n\nCobblify 0.21.0\nmacOS 27.0\nJava 25, 4 GB\n2026-12-27 03:03 UTC\n\
             \nKnown problems\nMinecraft ran out of memory.\n\
             \nJava crash\nEXCEPTION_ACCESS_VIOLATION\nnvoglv64.dll+0x9f1a20\n\
             \nMods\nargentum 1.0.3-beta.8\nbedwarsqol 0.21.0\ninner_mod 2.0+build.4\nother-inner 1.0\nminecraft 1.8.9\n\
             \nErrors\njava.lang.NullPointerException\n  at net.minecraft.client.gui.GuiScreen.draw(GuiScreen.java:77)\n\
             java.lang.IllegalStateException\n  at net.minecraft.client.Minecraft.run(Minecraft.java:380)\n  at java.lang.Thread.run(Thread.java:1583)\n  at com.bedwarsqol.Thing.lambda$go$0(Thing.java:12)\n\
             java.net.UnknownHostException\n  at java.net.InetAddress.lookup(Unknown Source)\n"
        );
    }

    /// The same texts moved around: whichever file they stand in, no marker comes out.
    #[test]
    fn no_free_text_comes_out_of_any_file() {
        let all = [LOG, CRASH, JAVA, &format!("{JAVA}{CRASH}{LOG}")[..], &format!("{LOG}{CRASH}{JAVA}")[..]].map(str::to_string);
        for a in &all {
            for b in &all {
                for c in &all {
                    let out = form(&head(), a, b, c, &[]);
                    assert!(!out.to_ascii_lowercase().contains("marker"), "{out}");
                    assert!(out.is_ascii() && !out.contains("://") && !out.contains('@'));
                }
            }
        }
    }

    #[test]
    fn each_grammar_takes_its_own_and_drops_the_rest() {
        for bad in [
            "java.lang.Exception MARKER", "Exception", "a..bException", "java.lang.Exceptional: x", " java.lang.Exception: x",
            "[main]: java.lang.Exception", "Bearer.x-y.Error", "1a.Error: x", "über.Error: x",
        ] {
            assert_eq!(error_class(bad), None, "{bad}");
        }
        assert_eq!(error_class("Caused by: a.b.C$DError").as_deref(), Some("a.b.C$DError"));
        assert_eq!(error_class(&format!("a.{}Error", "x".repeat(200))), None);
        for bad in [
            "at a.b.C(C.java:1)", "\tat a.b.C", "\tat C(C.java:1)", "\tat a.b.c d(C.java:1)", "\tat a.b.C(/Users/x/C.java:1)",
            "\tat a.b.C(C.java:x)", "\tat a.b.C(C.java:1234567)", "\tat a.b.C(secret.txt:1)", "\tat a.b.C(C.java)", "\tat a.<init>.b(C.java:1)",
        ] {
            assert_eq!(frame(bad), None, "{bad}");
        }
        assert_eq!(frame("    at app//a.B.<clinit>(SourceFile:9)").as_deref(), Some("a.B.<clinit>(SourceFile:9)"));
        for bad in ["A", "Abc", "a b", "a.b", "1ab", "ab/c", ""] {
            assert!(!is_mod_id(bad), "{bad}");
        }
        for bad in ["", "1 0", "1/0", "a@b", &"1".repeat(41)] {
            assert!(!is_version(bad), "{bad}");
        }
        let hit = |line: &str| native(&format!("# SIGSEGV (0xb) at pc=1\n# Problematic frame:\n{line}\n"));
        assert_eq!(hit("# C  [libGLcore.dylib+0x1f]"), ["SIGSEGV", "libGLcore.dylib+0x1f"]);
        assert_eq!(hit("# j  net.minecraft.Foo.bar(I)V+12"), ["SIGSEGV", "net.minecraft.Foo.bar"]);
        assert_eq!(hit("# J 12 c2 net.minecraft.Foo.bar(I)V (9 bytes) @ 0x1"), ["SIGSEGV", "net.minecraft.Foo.bar"]);
        for bad in ["# C  [/Users/x/lib.dylib+0x1]", "# C  [a b.dll+0x1]", "# C  [secret+0x1]", "# C  [x.dll+0xzz]", "# V  nothing", ""] {
            assert_eq!(hit(bad), ["SIGSEGV"], "{bad}");
        }
        assert!(native("# SIGWHAT (0xb)\n").is_empty());
    }

    #[test]
    fn the_players_own_names_are_taken_out_of_code_names_too() {
        let log = "Loading 1 mods:\n\t- steve_mod 1.0\n\njava.lang.Error\n\tat net.STEVE_1.Main.run(Main.java:1)\n";
        let out = form(&head(), log, "", "", &["Steve".into(), "0123456789abcdef0123456789abcdef".into(), "ab".into()]);
        assert!(!out.to_ascii_lowercase().contains("steve"), "{out}");
        assert!(out.contains("[player]_mod 1.0") && out.contains("net.[player]_1.Main.run"));
    }

    /// Reviews code-1 B1 and code-2 B1: whatever became of the accounts, no report holds a name.
    #[test]
    fn a_report_names_nobody_even_when_the_accounts_are_gone() {
        let dir = tempfile::tempdir().unwrap();
        let since = SystemTime::now() - Duration::from_secs(60);
        fs::create_dir_all(dir.path().join("crash-reports")).unwrap();
        fs::write(dir.path().join("crash-reports/crash-1-client.txt"), "java.lang.RuntimeException\n\tat net.WoolBridger.Main.run(Main.java:1)\n").unwrap();
        let report = |at_launch: Option<&str>, now: &[&str]| {
            build(&head(), dir.path(), since, at_launch.map(|n| vec![n.into()]), now.iter().map(|n| n.to_string()).collect())
        };
        let clean = |out: Option<String>| {
            let out = out.expect("a report");
            assert!(out.contains("net.[player].Main.run") && !out.contains("WoolBridger"), "{out}");
        };
        clean(report(Some("WoolBridger"), &[]));
        assert_eq!(report(None, &[]), None, "nobody knows who played");
        assert_eq!(report(None, &["SomebodyElse"]), None, "and today's accounts do not prove it");
        fs::create_dir_all(dir.path().join("logs")).unwrap();
        fs::write(dir.path().join("logs/latest.log"), "[12:00:01] [Render thread/INFO]: Setting user: WoolBridger\n").unwrap();
        clean(report(None, &[]));
        clean(report(Some("SomebodyElse"), &[]));
    }

    #[test]
    fn long_files_give_a_short_report() {
        let log = |name: &str| {
            let mut log = String::from("Loading 900 mods:\n");
            (0..900).for_each(|i| log += &format!("\t- mod-{i} 1.0\n"));
            (0..500).for_each(|i| {
                log += &format!("a.b.E{i}Error\n");
                (0..300).for_each(|f| log += &format!("\tat a.b.{name}.m{f}(C.java:{f})\n"));
            });
            log
        };
        let out = form(&head(), &log("C"), "", "", &[]);
        assert!(out.contains("mod-59 1.0\n") && !out.contains("mod-60 "));
        assert!(out.contains("a.b.E499Error") && out.contains("a.b.E494Error") && !out.contains("a.b.E493Error"), "the last six");
        assert!(out.contains(".m59(") && !out.contains(".m60("));
        let long = form(&head(), &log(&"x".repeat(150)), "", "", &[]);
        assert!(long.len() <= MAX_REPORT && long.ends_with(")\n") && long.contains("mod-59 1.0\n"), "cut between two lines, the mods whole");
    }

    #[test]
    fn only_a_file_from_this_launch_is_a_crash() {
        let dir = tempfile::tempdir().unwrap();
        let reports = dir.path().join("crash-reports");
        fs::create_dir_all(&reports).unwrap();
        let launch = SystemTime::now();
        let put = |path: PathBuf, at: SystemTime| {
            fs::write(&path, "x").unwrap();
            File::options().write(true).open(&path).unwrap().set_modified(at).unwrap();
        };
        assert!(!crashed(dir.path(), launch));
        put(reports.join("crash-old.txt"), launch - Duration::from_secs(5));
        put(dir.path().join("hs_err_pid1.log"), launch - Duration::from_secs(5));
        put(reports.join("notes.txt"), launch + Duration::from_secs(5));
        fs::create_dir(reports.join("crash-folder.txt")).unwrap();
        assert!(!crashed(dir.path(), launch), "an old crash, another file and a folder never count");
        put(reports.join("crash-a.txt"), launch + Duration::from_secs(1));
        put(reports.join("crash-b.txt"), launch + Duration::from_secs(2));
        put(reports.join("crash-c.txt"), launch + Duration::from_secs(1));
        assert_eq!(crash_files(dir.path(), launch).game, Some(reports.join("crash-b.txt")));
        put(dir.path().join("hs_err_pid2.log"), launch);
        assert_eq!(crash_files(dir.path(), launch).java, Some(dir.path().join("hs_err_pid2.log")));
    }

    #[test]
    fn a_log_from_before_the_launch_is_not_read() {
        let dir = tempfile::tempdir().unwrap();
        fs::create_dir_all(dir.path().join("logs")).unwrap();
        fs::write(dir.path().join("logs/latest.log"), LOG).unwrap();
        let now = SystemTime::now();
        assert!(build(&head(), dir.path(), now - Duration::from_secs(60), Some(vec![]), vec![]).unwrap().contains("argentum"));
        assert!(!build(&head(), dir.path(), now + Duration::from_secs(60), Some(vec![]), vec![]).unwrap().contains("argentum"));
    }

    #[test]
    fn a_huge_log_is_read_at_both_ends() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("x.log");
        let mut all = b"START\n".to_vec();
        all.resize(5 * 1024 * 1024, b'.');
        all.extend_from_slice(b"\nEND\n");
        fs::write(&path, &all).unwrap();
        let read = read_ends(&path);
        assert!(read.starts_with("START") && read.ends_with("END\n") && read.len() as u64 <= 2 * MAX_READ + 1);
        fs::write(&path, vec![b'x'; MAX_READ as usize + 10]).unwrap();
        assert_eq!(read_ends(&path).len() as u64, MAX_READ + 11, "nothing twice");
    }

    #[test]
    fn dates_are_dates() {
        let at = |s| utc(UNIX_EPOCH + Duration::from_secs(s));
        assert_eq!(at(0), "1970-01-01 00:00 UTC");
        assert_eq!(at(951_782_400), "2000-02-29 00:00 UTC");
        assert_eq!(at(1_798_761_599), "2026-12-31 23:59 UTC");
    }

    /// Changes the real clipboard, so it only runs when asked: `cargo test clipboard -- --ignored`.
    #[test]
    #[ignore = "replaces what is on the clipboard"]
    fn the_clipboard_holds_the_report() {
        use std::process::Command;
        let text = form(&head(), LOG, CRASH, JAVA, &[]);
        copy(&text).unwrap();
        let mut paste = if cfg!(windows) {
            let mut c = Command::new("powershell");
            c.args(["-NoProfile", "-Command", "Get-Clipboard -Raw"]);
            c
        } else {
            Command::new("/usr/bin/pbpaste")
        };
        let back = String::from_utf8_lossy(&paste.output().unwrap().stdout).replace("\r\n", "\n");
        assert_eq!(back.trim_end(), text.trim_end());
    }
}

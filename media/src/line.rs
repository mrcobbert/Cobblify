//! What the mod may say: seven short lines, nothing else. Anything longer or different is dropped whole.

/// The longest line that is looked at.
const MAX: usize = 16;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Button {
    Previous,
    Toggle,
    Next,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Command {
    Press(Button),
    /// Percent.
    Volume(u8),
    Quiet(bool),
    /// Put the system's permission question, if it is still open (macOS).
    Ask,
}

fn parse(line: &[u8]) -> Option<Command> {
    Some(match line {
        b"previous" => Command::Press(Button::Previous),
        b"toggle" => Command::Press(Button::Toggle),
        b"next" => Command::Press(Button::Next),
        b"quiet on" => Command::Quiet(true),
        b"quiet off" => Command::Quiet(false),
        b"ask" => Command::Ask,
        _ => {
            let digits = line.strip_prefix(b"volume ")?;
            if digits.is_empty() || digits.len() > 3 || !digits.iter().all(u8::is_ascii_digit) {
                return None;
            }
            if digits.len() > 1 && digits[0] == b'0' {
                return None;
            }
            let n = digits.iter().fold(0u16, |n, d| n * 10 + u16::from(d - b'0'));
            Command::Volume(u8::try_from(n).ok().filter(|n| *n <= 100)?)
        }
    })
}

/// Cuts a stream of bytes into commands, in constant memory.
#[derive(Default)]
pub struct Lines {
    line: Vec<u8>,
    too_long: bool,
}

impl Lines {
    pub fn feed(&mut self, bytes: &[u8], mut found: impl FnMut(Command)) {
        for b in bytes {
            if *b != b'\n' {
                if self.line.len() < MAX {
                    self.line.push(*b);
                } else {
                    self.too_long = true;
                }
                continue;
            }
            if !self.too_long {
                if let Some(c) = parse(&self.line) {
                    found(c);
                }
            }
            self.line.clear();
            self.too_long = false;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn all(text: &[u8], piece: usize) -> Vec<Command> {
        let (mut l, mut out) = (Lines::default(), Vec::new());
        for p in text.chunks(piece) {
            l.feed(p, |c| out.push(c));
        }
        assert!(l.line.capacity() <= 64);
        out
    }

    #[test]
    fn the_seven_commands() {
        let text = b"previous\ntoggle\nnext\nvolume 0\nvolume 7\nvolume 100\nquiet on\nquiet off\nask\n";
        let want = [
            Command::Press(Button::Previous),
            Command::Press(Button::Toggle),
            Command::Press(Button::Next),
            Command::Volume(0),
            Command::Volume(7),
            Command::Volume(100),
            Command::Quiet(true),
            Command::Quiet(false),
            Command::Ask,
        ];
        for piece in [1, 3, 1000] {
            assert_eq!(all(text, piece), want);
        }
    }

    #[test]
    fn nothing_else() {
        for line in [
            "", " ", "Next", "next ", " next", "next\r", "next next", "volume", "volume ", "volume 101", "volume 999", "volume 1000", "volume -1",
            "volume +1", "volume 01", "volume 00", "volume 1.5", "volume  5", "volume 5 ", "volume \u{661}", "quiet", "quiet On", "quiet on ", "ask ", "Ask", "open spotify",
            "nextnextnextnextnext", "next\0", "volume 5\0",
        ] {
            assert_eq!(all(format!("{line}\n").as_bytes(), 1000), [], "{line:?}");
        }
        assert_eq!(all(b"next", 1000), [], "without its end");
    }

    #[test]
    fn a_long_line_is_dropped_whole_and_the_next_one_counts() {
        let mut text = b"next".repeat(100_000);
        text.extend(b"\nnext\n");
        assert_eq!(all(&text, 4096), [Command::Press(Button::Next)]);
        assert_eq!(all(b"xxxxxxxxxxxxxxxxnext\ntoggle\n", 1000), [Command::Press(Button::Toggle)]);
    }

    #[test]
    fn random_bytes_only_ever_give_the_six() {
        let mut x = 0x9E37_79B9_7F4A_7C15u64;
        let words: [&[u8]; 8] = [b"next", b"volume ", b"quiet on", b"\n", b"100", b"\r", b" ", b"9"];
        for _ in 0..2_000 {
            let mut text = Vec::new();
            for _ in 0..40 {
                x ^= x << 13;
                x ^= x >> 7;
                x ^= x << 17;
                if x & 1 == 0 {
                    text.extend(words[(x >> 8) as usize % words.len()]);
                } else {
                    text.push((x >> 16) as u8);
                }
            }
            for c in all(&text, 7) {
                assert!(!matches!(c, Command::Volume(101..)));
            }
        }
    }
}

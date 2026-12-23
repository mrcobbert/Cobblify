//! The cover on Windows. Spotify hands Windows a 300 x 300 card: the cover at 234 x 234 with a strip under it. The mod gets
//! one 128 x 128 picture, cut to the cover itself. Any picture that is not laid out exactly like that stays whole.

use crate::out::Out;
use std::io::Write;

pub const SIDE: usize = 128;
/// Rows in one line, so that no line is over 4 KB.
const ROWS: usize = 4;
const CARD: usize = 300;
const INNER: usize = 234;
const LEFT: usize = 33;

/// Four bytes a pixel: red, green, blue, alpha (not multiplied in).
pub struct Picture {
    pub width: usize,
    pub height: usize,
    pub rgba: Vec<u8>,
}

impl Picture {
    fn over_black(&self, x: usize, y: usize) -> [u32; 3] {
        let p = &self.rgba[(y * self.width + x) * 4..][..4];
        [0, 1, 2].map(|i| u32::from(p[i]) * u32::from(p[3]) / 255)
    }

    /// The card's margins on both sides of the cover hold one flat colour.
    pub fn is_card(&self) -> bool {
        if self.width != CARD || self.height != CARD {
            return false;
        }
        let first = self.over_black(0, 0);
        let flat = |x, y| self.over_black(x, y).iter().zip(first).all(|(a, b)| a.abs_diff(b) <= 6);
        (0..INNER).all(|y| (0..LEFT).chain(LEFT + INNER..CARD).all(|x| flat(x, y)))
    }

    /// For the owner's test: where the picture stops being its corner's colour, on row 100 from the left and right and in
    /// column 40 from below, and the largest difference inside the margins. Numbers only.
    #[cfg(windows)]
    pub fn layout(&self) -> String {
        if self.width != CARD || self.height != CARD {
            return "not 300 x 300".into();
        }
        let first = self.over_black(0, 0);
        let off = |x, y| self.over_black(x, y).iter().zip(first).map(|(a, b)| a.abs_diff(b)).max().unwrap_or(0);
        let row: Vec<usize> = (0..CARD).filter(|&x| off(x, 100) > 6).collect();
        let low = (0..CARD).rev().find(|&y| off(40, y) > 6);
        let worst = (0..INNER).flat_map(|y| (0..LEFT).chain(LEFT + INNER..CARD).map(move |x| (x, y))).map(|(x, y)| off(x, y)).max();
        format!("left {:?}, right {:?}, bottom {low:?}, margin differs by {}", row.first(), row.last(), worst.unwrap_or(0))
    }

    /// The square to show: x, y and side.
    fn window(&self) -> (usize, usize, usize) {
        if self.is_card() {
            return (LEFT, 0, INNER);
        }
        let side = self.width.min(self.height);
        ((self.width - side) / 2, (self.height - side) / 2, side)
    }

    /// 128 x 128, three bytes a pixel, each the mean of what it covers.
    pub fn small(&self) -> Option<Vec<u8>> {
        if self.width == 0 || self.height == 0 || self.rgba.len() != self.width * self.height * 4 {
            return None;
        }
        let (left, top, side) = self.window();
        let span = |i: usize| {
            let from = i * side / SIDE;
            from..((i + 1) * side).div_ceil(SIDE).max(from + 1)
        };
        let mut out = Vec::with_capacity(SIDE * SIDE * 3);
        for y in 0..SIDE {
            for x in 0..SIDE {
                let (mut sum, mut n) = ([0u32; 3], 0);
                for v in span(y) {
                    for u in span(x) {
                        let p = self.over_black(left + u, top + v);
                        sum = [sum[0] + p[0], sum[1] + p[1], sum[2] + p[2]];
                        n += 1;
                    }
                }
                out.extend(sum.map(|s| ((s + n / 2) / n) as u8));
            }
        }
        Some(out)
    }
}

fn base64(bytes: &[u8]) -> String {
    const ABC: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(bytes.len().div_ceil(3) * 4);
    for c in bytes.chunks(3) {
        let n = u32::from(c[0]) << 16 | u32::from(*c.get(1).unwrap_or(&0)) << 8 | u32::from(*c.get(2).unwrap_or(&0));
        for i in 0..4 {
            out.push(if i <= c.len() { ABC[(n >> (18 - 6 * i) & 63) as usize] as char } else { '=' });
        }
    }
    out
}

/// Says one cover, `number` telling its lines from another's.
pub fn say<W: Write>(out: &Out<W>, number: u32, rgb: &[u8]) {
    for (part, rows) in rgb.chunks(SIDE * 3 * ROWS).enumerate() {
        out.say(&format!("{{\"cover\":{number},\"part\":{part},\"rgb\":\"{}\"}}", base64(rows)));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn picture(width: usize, height: usize, at: impl Fn(usize, usize) -> [u8; 4]) -> Picture {
        let rgba = (0..height).flat_map(|y| (0..width).map(move |x| (x, y))).flat_map(|(x, y)| at(x, y)).collect();
        Picture { width, height, rgba }
    }

    fn card(margin: [u8; 4]) -> Picture {
        picture(300, 300, move |x, y| match (x, y) {
            (33..=266, 0..=233) => [200, 100, 50, 255],
            (100..=200, 250..=280) => [255, 255, 255, 255],
            _ => margin,
        })
    }

    #[test]
    fn spotifys_card_is_cut_to_the_cover() {
        for margin in [[0, 0, 0, 0], [255, 255, 255, 0], [18, 18, 18, 255], [90, 20, 20, 255]] {
            let small = card(margin).small().unwrap();
            assert_eq!(small.len(), 128 * 128 * 3);
            assert!(small.chunks(3).all(|p| p == [200, 100, 50]), "{margin:?}");
        }
    }

    #[test]
    fn any_other_picture_stays_whole() {
        let plain = picture(300, 300, |x, _| [(x * 255 / 299) as u8, 0, 0, 255]);
        assert!(!plain.is_card());
        let small = plain.small().unwrap();
        assert!(small[0] < 4 && small[127 * 3] > 250);
        let mut almost = card([18, 18, 18, 255]);
        almost.rgba[(100 * 300 + 10) * 4] = 80;
        assert!(!almost.is_card(), "one mark in the margin");
        assert!(!picture(640, 640, |_, _| [9, 9, 9, 255]).is_card());
    }

    #[test]
    fn sizes() {
        for (w, h) in [(1, 1), (64, 64), (127, 127), (128, 128), (640, 640), (1024, 1024), (300, 200), (200, 300)] {
            let small = picture(w, h, |_, _| [10, 20, 30, 255]).small().unwrap();
            assert!(small.chunks(3).all(|p| p == [10, 20, 30]), "{w} x {h}");
        }
        assert!(Picture { width: 5, height: 5, rgba: vec![0; 7] }.small().is_none());
        assert!(Picture { width: 0, height: 0, rgba: vec![] }.small().is_none());
    }

    #[test]
    fn letters() {
        for (text, want) in [("", ""), ("f", "Zg=="), ("fo", "Zm8="), ("foo", "Zm9v"), ("foob", "Zm9vYg=="), ("\u{0}\u{7f}~", "AH9+")] {
            assert_eq!(base64(text.as_bytes()), want);
        }
    }

    #[test]
    fn a_cover_is_thirty_two_short_lines() {
        #[derive(Clone, Default)]
        struct Shared(std::sync::Arc<std::sync::Mutex<Vec<u8>>>);
        impl Write for Shared {
            fn write(&mut self, b: &[u8]) -> std::io::Result<usize> {
                self.0.lock().unwrap().extend(b);
                Ok(b.len())
            }
            fn flush(&mut self) -> std::io::Result<()> {
                Ok(())
            }
        }
        let to = Shared::default();
        say(&Out::new(to.clone()), 7, &vec![255; 128 * 128 * 3]);
        let text = String::from_utf8(to.0.lock().unwrap().clone()).unwrap();
        let lines: Vec<&str> = text.lines().collect();
        assert_eq!(lines.len(), 32);
        assert!(lines.iter().all(|l| l.len() < 4096));
        assert!(lines[31].starts_with("{\"cover\":7,\"part\":31,\"rgb\":\"////"));
    }
}

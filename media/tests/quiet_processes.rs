//! Two games at once, commands in any order, and helpers killed at any moment: in the end every level is one the player chose.
#![cfg(feature = "stand-in")]

mod common;

use common::{until, World};
use std::time::Duration;

struct Dice(u64);

impl Dice {
    fn roll(&mut self, sides: u64) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        (self.0 >> 20) % sides
    }
}

fn round(seed: u64) {
    let mut dice = Dice(seed.wrapping_mul(0x9E37_79B9_7F4A_7C15) | 1);
    let w = World::new(&[10_000, 5_000]);
    let mut helpers = [w.helper(&[]), w.helper(&[])];
    let mut chosen = vec![10_000, 5_000];
    let mut story = Vec::new();
    for _ in 0..25 {
        let i = dice.roll(2) as usize;
        match dice.roll(10) {
            0..=3 => {
                helpers[i].say("quiet on");
                story.push(format!("{i} on"));
            }
            4..=5 => {
                helpers[i].say("quiet off");
                story.push(format!("{i} off"));
            }
            6 => {
                // Far from every quiet level, so that a level left low is seen.
                let n = 60 + dice.roll(20) as u32;
                helpers[i].say(&format!("volume {n}"));
                chosen.push(n * 100);
                story.push(format!("{i} volume {n}"));
            }
            7 => {
                helpers[i].input = None;
                helpers[i].gone();
                helpers[i] = w.helper(&[]);
                story.push(format!("{i} closed"));
            }
            _ => {
                helpers[i].kill();
                helpers[i] = w.helper(&[]);
                story.push(format!("{i} killed"));
            }
        }
        std::thread::sleep(Duration::from_millis(dice.roll(25)));
    }
    if dice.roll(2) == 0 {
        helpers.iter_mut().for_each(common::Helper::kill);
    } else {
        for h in &mut helpers {
            h.input = None;
            h.gone();
        }
    }
    let mut last = w.helper(&["--restore"]);
    last.gone();
    until("the record goes", Duration::from_secs(5), || !w.record());
    let levels = w.levels();
    assert!(levels.len() == 2 && levels.iter().all(|l| chosen.contains(l)), "seed {seed}: {levels:?} after {story:?}");
}

#[test]
fn every_level_is_one_the_player_chose() {
    // More rounds by hand: COBBLIFY_ROUNDS=2000.
    let rounds: u64 = std::env::var("COBBLIFY_ROUNDS").ok().and_then(|n| n.parse().ok()).unwrap_or(48);
    std::thread::scope(|s| {
        for t in 0..8 {
            s.spawn(move || (t..rounds).step_by(8).for_each(round));
        }
    });
}

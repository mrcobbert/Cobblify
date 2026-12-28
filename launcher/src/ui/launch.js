/**
 * The five steps of a launch, played one after the other, never ahead of the log.
 *
 *   reach(n)   the log says step n is reached: every step not played yet is played, in order
 *   fail(kind) after the steps already reached have been played
 *   reset()    back to home; anything still playing is dropped
 *
 * onStep(n) does the work and answers a promise or nothing; the next step waits for it, and for GAP at least.
 */
export const STEPS = [null, { pct: 10, label: "Opening Prism" }, { pct: 35, label: "Starting Minecraft" }, { pct: 60, label: "Loading mods" }, { pct: 85, label: "Adding Cobblify" }, { pct: 100, label: "Join Hypixel" }];
export const FAILS = { not_started: { text: "Minecraft didn't start" }, not_loaded: { text: "Cobblify didn't load", report: true }, crashed: { text: "Minecraft crashed", report: true } };
export const GAP = 240;

export function createSequence({ onStep, onFail, onReset }) {
  let run = 0, at = 0, goal = 0, failed = null, busy = false;
  const wait = (ms) => new Promise((r) => setTimeout(r, ms));
  async function play() {
    if (busy) return;
    busy = true;
    const id = run;
    while (id === run && at < goal) { at++; await Promise.all([onStep(at), wait(GAP)]); }
    if (id !== run) return;
    busy = false;
    if (failed) onFail(failed, at);
  }
  return {
    get step() { return at; },
    reach(n) { if (failed) return; if (n > goal) { goal = n; play(); } },
    fail(kind) { if (failed || !goal) return; failed = kind; if (!busy) onFail(kind, at); },
    reset() { if (!goal && !failed) return; run++; at = goal = 0; failed = null; busy = false; onReset(); },
  };
}

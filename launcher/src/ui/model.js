/**
 * What the home and the settings sheet show, as a pure function of the backend's replies and the few things the
 * window remembers (spec-flows.md §1: first run, setup, launch). Cobblify runs in Prism, in its own instance, as the
 * account picked here.
 *
 * - Prism not set up: Set up Prism, alone in the middle (no island). It sets Prism up, or opens Prism's download page
 *   and waits for the install ("Install Prism" + Download).
 * - A setup run (`setup://progress` snapshots): the key as a bar, the stops, Try again; the island is
 *   built one part per check.
 * - Home: Launch, the launch phases and outcomes.
 */
import { targetOf } from "../setup-view.js";
import { CL } from "./art.js";

/** Backend progress stages (progress.rs) -> the prototype's launch phases, in order. */
const STAGE_INDEX = { prism_fired: 0, prism_attached: 1, prism_discovered: 2, prism_mixing: 3, prism_settled: 4 };
const PHASE_PCT = [10, 35, 60, 85];

/** The six setup checks, read out to screen readers. */
export const CHECKS = ["Checking Cobblify's own files", "Looking for Prism", "Checking Prism has been signed in", "Checking the instance is closed", "Looking for old Cobblify files", "Adding Cobblify to the instance"];
const N = CHECKS.length;

/** The setup labels a long check shows instead of "Setting up …" (snapshot `label`). */
const LONG = { making_instance: "Making a 1.8.9 instance", java: "Downloading Java 25", mods: "Downloading mods" };

/**
 * The launch key while launching. Home holds it until Cobblify reports in (`loaded`), then the window is the
 * dashboard, whose Join Hypixel message waits for the player (TEST-NOTES 2): a quiet log (`settled`) is no proof the
 * game is up, so it keeps "Adding Cobblify". A Cobblify-made Prism instance's first launch shows
 * "Downloading Minecraft" (22%) between "Opening Prism" and "Starting Minecraft". With no game ~15 s after the click
 * and Prism still up (`waiting`: an update or a sign-in in its own window), "Opening" reads "Waiting for Prism": not an
 * error, and Cobblify waits as long as Prism runs.
 */
export function launchHero(stage, waiting = false, inGame = false) {
  if (inGame) return { kind: "prog", step: 5, label: "Join Hypixel", pct: 100 };
  if (stage === "prism_downloading") return { kind: "prog", step: 1, label: "Downloading Minecraft", pct: 22, hold: true };
  const i = Math.min(3, STAGE_INDEX[stage] ?? 0);
  if (waiting && i === 0) return { kind: "prog", step: 1, label: `Waiting for ${CL.prism.short}`, pct: PHASE_PCT[0], hold: true };
  const labels = ["Opening Prism", "Starting Minecraft", "Loading mods", "Adding Cobblify"];
  return { kind: "prog", step: i + 1, label: labels[i], pct: PHASE_PCT[i] };
}

/** What a refused launch says over "Try again" (launch.rs Refusal codes). Any other refusal is only read out. */
const REFUSED = { accounts_unreadable: "Accounts can't be read", account_changed: "Account changed in Prism", settings_not_written: "Memory couldn't be set" };

/** How the last launch ended (`launch.outcome`): the key says "Try again", the words are launch.js FAILS'. */
function outcomeView(outcome) {
  const said = { not_started: "Minecraft didn't start. Nothing is running.", not_loaded: "Cobblify didn't load. Minecraft started without it.", crashed: "Minecraft crashed." }[outcome];
  return said ? { hero: { kind: "act", label: "Try again", act: "play" }, failed: outcome, said } : null;
}

/** A critical update blocks Launch until it is installing (updater.rs blocks_launch). */
export const blocksLaunch = (u) => u?.critical === true && u?.state !== "installing";

const pct = (u) => (u?.sizeBytes > 0 ? Math.min(100, Math.round((u.downloadedBytes / u.sizeBytes) * 100)) : 0);

function updateHero(u) {
  const v = u.availableVersion || "";
  if (u.state === "downloading" || u.state === "installing") {
    return { kind: "prog", label: `Updating to ${v}`.trim(), pct: u.state === "installing" ? 100 : pct(u) };
  }
  if (u.state === "paused") return { kind: "act", label: "Resume update", act: "update", action: "resume" };
  if (u.state === "ready") return { kind: "act", label: "Update to play", act: "update", action: "install" };
  if (u.state === "checking") return { kind: "wait", label: "Checking" };
  return { kind: "act", label: "Update to play", act: "update", action: "download" };
}

/* ---------- what the status says about Prism ---------- */

/** Prism's target. A target of any other kind is not Cobblify's to show. */
const prismTarget = (status) => targetOf(status, CL.prism.kind);
/** Cobblify is set up in Prism. A ready target always is (older replies carry no `set_up`). */
export const isSetUp = (status) => {
  const t = prismTarget(status);
  return !!t && (t.set_up === true || t.state === "ready");
};
/** Prism is on this computer. */
export const isInstalled = (status) => {
  const t = prismTarget(status);
  if (!t) return false;
  return typeof t.installed === "boolean" ? t.installed : t.issue !== "missing_launcher";
};

/* ---------- setup ---------- */

/** The setup check name the screen reader hears. */
export const checkName = (i) => CHECKS[Math.max(0, Math.min(N - 1, i))];

/** Setup's fill: 4, 17, 33, 50, 67, 83, then 100 once done. */
export const setupPct = (check) => Math.max(4, Math.round((check / N) * 100));

/* The island while Prism is being set up: nothing before it starts, then one part per check, and a part it has to wait for
 * hangs grey. The bed comes last, when it is done. */
const island = (check, { stuck = false, done = false } = {}) => ({ built: check, ghost: stuck && check < N, bed: done });

function setupView(snap) {
  const name = CL.prism.short;
  const check = Math.max(0, Math.min(N, snap.check | 0));
  if (snap.phase === "done") return { hero: { kind: "prog", label: `Setting up ${name}`, pct: 100 }, island: island(N, { done: true }), said: checkName(N - 1) + "." };
  if (snap.phase === "failed") return { hero: { kind: "act", label: "Try again", act: "retry-setup" }, reason: { text: "Setup didn't finish" }, island: island(check, { stuck: true }), said: "Setup didn't finish. Launch waits until setup finishes." };
  if (snap.stop === "signin") return { hero: { kind: "act", label: `Open ${name}`, act: "open-prism" }, reason: { text: `Sign in to ${name}` }, island: island(check, { stuck: true }), said: "Sign in to Prism. Prism has no Microsoft account on this computer yet." };
  if (snap.stop === "game_open") return { hero: { kind: "wait", label: "Close Minecraft" }, island: island(check, { stuck: true }), said: "Game open. Minecraft is running. Setup finishes once it closes." };
  const long = LONG[snap.label] ?? null;
  return { hero: { kind: "prog", label: long ?? `Setting up ${name}`, pct: setupPct(check) }, island: island(check), said: (long ?? checkName(check)) + "." };
}

/* ---------- the model ---------- */

/**
 * hero: { kind: "play" | "prog" | "wait" | "act", label, act }. reason: { text } for the white words over the key.
 * island: null for the whole island with its bed, else { built, ghost, bed, solo }.
 * failed: how the last launch ended. blocked: Launch cannot run at all (the bed is not there).
 * `people`: who could play (accounts.rs AccountsView `state`); null counts as nobody to name, so Prism decides.
 */
export function homeModel({ status, launch = {}, update = {}, setup = null, wait = false, freshSetup = false, people = null }) {
  const launching = !!launch.kind && (launch.busy || launch.phase === "loading" || launch.phase === "done");
  const blank = { reason: null, failed: null, blocked: false, launching: false, island: null, setup: false, loading: false };
  const BARE = { built: 6, ghost: false, bed: false };

  if (status.state === "loading") {
    return { ...blank, loading: true, hero: { kind: "wait", label: "Checking" }, said: "Checking setup" };
  }
  if (status.state === "error" && !(status.targets ?? []).length) {
    return { ...blank, blocked: true, island: BARE, reason: { text: "Setup files are missing" }, hero: { kind: "act", label: "Try again", act: "refresh" }, said: `Setup didn't finish. ${status.message ?? ""}`.trim() };
  }

  if (setup?.snap) {
    return { ...blank, setup: true, ...setupView(setup.snap) };
  }

  if (!isSetUp(status)) {
    const said = wait
      ? `Waiting for ${CL.prism.name} to be installed. Setup starts by itself once it is.`
      : isInstalled(status)
        ? `Set up Cobblify in ${CL.prism.name}.`
        : `Cobblify runs in ${CL.prism.name}, which downloads first.`;
    return {
      ...blank,
      setup: true,
      island: { ...island(0), solo: true },
      hero: { kind: "act", label: isInstalled(status) ? `Set up ${CL.prism.short}` : `Get ${CL.prism.short}`, act: "setup-prism" },
      reason: wait ? { text: `Install ${CL.prism.short}` } : null,
      said,
    };
  }

  const base = { ...blank, launching }, shut = { ...base, blocked: true, island: BARE };

  if (launching) {
    // No Cancel (TEST-NOTES 2): once Prism has the launch, Cobblify can't stop it.
    const hero = launchHero(launch.stage, launch.waiting, launch.inGame);
    return { ...base, hero, said: hero.label };
  }
  if (blocksLaunch(update)) {
    const hero = updateHero(update);
    return { ...shut, hero, said: `${update.availableVersion ?? "An update"} is required to play` };
  }
  if (launch.prefHealth === "invalid" || launch.prefUncertain) {
    return { ...shut, reason: { text: "Settings need repair" }, hero: { kind: "act", label: "Repair", act: "repair-pref" }, said: launch.prefError || "Cobblify's settings file needs repair" };
  }
  // Prism was set up with other pinned mods: Cobblify's own instance needs its setup, never a silent download. The
  // player starts it.
  const target = prismTarget(status);
  if (target?.issue === "prism_new_setup") {
    return { ...shut, hero: { kind: "act", label: "Set up Prism", act: "repair-setup" }, said: "Prism needs a new setup." };
  }
  // Set up, but its files could not be brought up to date (a game was open, a jar it may not touch, a write that
  // failed): its setup runs again, through the flow and its stops.
  if (target?.state !== "ready") {
    return { ...shut, reason: { text: "Setup didn't finish" }, hero: { kind: "act", label: "Try again", act: "repair-setup" }, said: "Setup didn't finish. Launch waits until setup finishes." };
  }
  // The picked account left Prism: somebody has to be picked before anything starts.
  if (people?.state === "gone") {
    return { ...base, hero: { kind: "act", label: "Pick account", act: "choose" }, said: "The account you picked is not in Prism any more. Pick an account." };
  }
  if (launch.prefError || people?.state === "unreadable") {
    const text = REFUSED[launch.refusal] ?? (people?.state === "unreadable" ? REFUSED.accounts_unreadable : null);
    return { ...base, reason: text ? { text } : null, hero: { kind: "act", label: "Try again", act: "play" }, said: text ? `${text}.` : launch.prefError };
  }
  const ended = outcomeView(launch.outcome);
  if (ended) return { ...base, ...ended };
  const hero = { kind: "play" };
  const said = freshSetup ? "In game, Right Shift opens Cobblify's settings." : `Launch Cobblify in ${CL.prism.name}`;
  return { ...base, hero, said };
}

/**
 * The settings sheet's rows. Prism's row (Set up / Repair) is disabled while launching, in game, and while a setup
 * is up (defaults 15: no interleaving).
 */
export function sheetModel({ status, launch = {}, update = {}, overlayOn = true, overlaySaving = false, version = "", devPending = null, setupActive = false }) {
  const locked = !!launch.active || !!launch.busy;
  const rowsOff = locked || !!setupActive;
  const u = update;
  let word = "Up to date", key = { label: "Check", act: "update", action: "check" }, label = `Cobblify ${version || u.currentVersion || ""}`.trim();
  switch (u.state) {
    case "checking": word = "Checking"; key = { ...key, disabled: true }; break;
    case "error": word = "Check failed"; break;
    case "available": word = u.availableVersion ?? "Available"; key = { label: "Update", act: "update", action: "download" }; break;
    case "critical_required": word = `${u.availableVersion ?? ""} required`.trim(); key = { label: "Update", act: "update", action: "download" }; break;
    case "downloading": word = `${pct(u)}%`; key = null; break;
    case "paused": word = "Paused"; key = { label: "Resume", act: "update", action: "resume" }; break;
    case "ready": label = `Cobblify ${u.availableVersion ?? ""}`.trim(); word = "ready"; key = { label: "Restart", act: "update", action: "install" }; break;
    case "installing": word = "Installing"; key = null; break;
    default: break;
  }
  const loaded = status.state !== "loading" && !(status.state === "error" && !(status.targets ?? []).length);
  return {
    locked,
    overlay: { on: !!overlayOn, disabled: locked || overlaySaving || !!launch.prefUncertain },
    autoUpdate: { on: !!u.autoUpdateEnabled, disabled: false },
    // While the channel save is in flight the snapshot still carries the OLD channel: the switch keeps the
    // player's click (devPending) instead of visibly undoing it.
    dev: { on: u.channelSaving && devPending != null ? devPending : u.updateChannel === "dev", disabled: locked || !!u.channelSaving || u.state === "checking" },
    version: { label, word, key },
    prism: !loaded ? null
      : isSetUp(status) ? { label: "Repair", act: "sheet-change", disabled: rowsOff }
      : { label: "Set up", act: "sheet-setup", disabled: rowsOff },
  };
}

/**
 * What the home and the settings sheet show, as a pure function of the backend's replies and the few things the
 * window remembers (spec-flows.md §1: first run, setup, launch). Cobblify runs in Prism, in its own instance.
 *
 * - Prism not set up: Set up Prism, alone in the middle (no island). It sets Prism up, or opens Prism's download page
 *   and waits for the install ("Install Prism" + Download).
 * - A setup run (`setup://progress` snapshots): the slim bar with its under-row, the stops, Try again; the island is
 *   built one part per check.
 * - Home: Launch, the launch phases and outcomes.
 */
import { targetOf } from "../setup-view.js";
import { CL, uiId } from "./art.js";

/** Backend progress stages (progress.rs) -> the prototype's launch phases, in order. */
const STAGE_INDEX = { forge_fired: 0, forge_attached: 1, forge_discovered: 2, forge_mixing: 3, forge_settled: 4 };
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
export function launchHero(stage, waiting = false) {
  if (stage === "forge_downloading") return { kind: "prog", label: "Downloading Minecraft", pct: 22 };
  const i = Math.min(3, STAGE_INDEX[stage] ?? 0);
  if (waiting && i === 0) return { kind: "prog", label: `Waiting for ${CL.prism.short}`, pct: PHASE_PCT[0] };
  const labels = ["Opening Prism", "Starting Minecraft", "Loading mods", "Adding Cobblify"];
  return { kind: "prog", label: labels[i], pct: PHASE_PCT[i] };
}

/**
 * How the last launch ended, for the home it returned to (`launch.outcome` from the progress
 * poll). `under` is the under-row's data; the view draws it.
 * - not_loaded: Minecraft started without Cobblify. "Try again"; under: "Cobblify didn't load".
 * - not_started: Prism closed before any game appeared. "Try again", nothing under it.
 */
function outcomeView(outcome) {
  if (outcome === "not_started") {
    return { hero: { kind: "act", label: "Try again", act: "play" }, under: null, said: `${CL.prism.short} didn't start. Nothing is running. Try again when you're ready.` };
  }
  if (outcome === "not_loaded") {
    return {
      hero: { kind: "act", label: "Try again", act: "play" },
      under: { kind: "notLoaded" },
      said: "Cobblify didn't load. Minecraft started without Cobblify.",
    };
  }
  return null;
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
  if (u.state === "ready") return { kind: "act", label: "Restart to update", act: "update", action: "install" };
  if (u.state === "checking") return { kind: "wait", label: "Checking" };
  return { kind: "act", label: `Update to ${v}`.trim(), act: "update", action: "download" };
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

/**
 * Where the grey ghost part hangs (the check whose part waits), carried across snapshots: a failure and the game-open
 * stop hang the part of the check they stopped at; it keeps hanging through that check's re-run (Try again, or the
 * game closing) and drops once the check passes.
 */
export function stuckAfter(prev, snap) {
  if (!snap) return null;
  if (snap.phase === "failed" || snap.stop === "game_open") return snap.check;
  if (prev != null && (snap.check > prev || snap.phase === "done")) return null;
  return prev;
}

/** The slim bar's fill: 4, 17, 33, 50, 67, 83, then 100 once done. */
export const setupPct = (check) => Math.max(4, Math.round((check / N) * 100));

function setupView(snap, stuckAt) {
  const name = CL.prism.short;
  const check = Math.max(0, Math.min(N, snap.check | 0));
  const built = check / N;
  if (snap.phase === "done") {
    return { hero: { kind: "slim", label: `Setting up ${name}`, pct: 100 }, island: { built: 1 }, said: checkName(N - 1) + "." };
  }
  if (snap.phase === "failed") {
    return {
      hero: { kind: "act", label: "Try again", act: "retry-setup" },
      island: { built, stuck: true },
      said: "Setup didn't finish. Play waits until setup finishes.",
    };
  }
  const stuck = stuckAt != null && stuckAt === check;
  if (snap.stop === "signin") {
    return {
      hero: { kind: "slim", label: `Sign in to ${name}`, pct: setupPct(check), open: { label: "Open", id: uiId(snap.kind) } },
      island: { built },
      said: "Sign in to Prism. Prism has no Microsoft account on this computer yet.",
    };
  }
  if (snap.stop === "game_open") {
    return {
      hero: { kind: "wait", label: "Close Minecraft" },
      island: { built, stuck: true },
      said: "Game open. Minecraft is running. Setup finishes once it closes.",
    };
  }
  const long = LONG[snap.label] ?? null;
  return {
    hero: { kind: "slim", label: long ?? `Setting up ${name}`, pct: setupPct(check) },
    island: { built, stuck },
    said: (long ?? checkName(check)) + ".",
  };
}

/* ---------- the model ---------- */

/**
 * @param {{
 *   status: object,
 *   launch?: { kind?: string|null, phase?: string, busy?: boolean, stage?: string|null,
 *              outcome?: "not_loaded"|"not_started"|null,
 *              prefError?: string|null, prefHealth?: string, prefUncertain?: boolean,
 *              waiting?: boolean, inGame?: boolean },
 *   update?: object,
 *   setup?: { snap: object, stuckAt?: number|null } | null,   the setup run the window shows
 *   wait?: boolean,          first run: Prism's download page is open and its install is awaited
 *   freshSetup?: boolean,    setup has just finished (the ready line)
 * }} input
 *
 * hero kinds: play | slim (setup's bar) | prog | wait | act.
 * island: null = the whole island; else { built, stuck }. solo = no island, the column centred.
 */
export function homeModel({ status, launch = {}, update = {}, setup = null, wait = false, freshSetup = false }) {
  const launching = !!launch.kind && (launch.busy || launch.phase === "loading" || launch.phase === "done");
  const updReady = update.state === "ready";
  const blank = { under: null, keys: [], launching: false, updReady, island: null, setup: false };

  if (status.state === "loading") {
    return { ...blank, solo: true, sel: null, hero: { kind: "wait", label: "Checking" }, said: "Checking setup" };
  }
  if (status.state === "error" && !(status.targets ?? []).length) {
    return { ...blank, solo: true, sel: null, hero: { kind: "act", label: "Try again", act: "refresh" }, said: `Setup didn't finish. ${status.message ?? ""}`.trim() };
  }

  if (setup?.snap) {
    const v = setupView(setup.snap, setup.stuckAt ?? null);
    return { ...blank, solo: false, sel: "prism", setup: true, ...v };
  }

  if (!isSetUp(status)) {
    const said = wait
      ? `Waiting for ${CL.prism.name} to be installed. Setup starts by itself once it is.`
      : isInstalled(status)
        ? `Set up Cobblify in ${CL.prism.name}.`
        : `Cobblify runs in ${CL.prism.name}, which downloads first.`;
    return {
      ...blank,
      solo: true,
      sel: null,
      hero: { kind: "act", label: `Set up ${CL.prism.short}`, act: "setup-prism" },
      under: wait ? { kind: "install", id: "prism" } : null,
      said,
    };
  }

  const base = { ...blank, solo: false, sel: "prism", launching };

  if (launching) {
    // No Cancel (TEST-NOTES 2): once Prism has the launch, Cobblify can't stop it.
    const hero = launchHero(launch.stage, launch.waiting);
    return { ...base, hero, said: hero.label };
  }
  if (blocksLaunch(update)) {
    const hero = updateHero(update);
    return { ...base, hero, said: `${update.availableVersion ?? "An update"} is required to play` };
  }
  if (launch.prefHealth === "invalid" || launch.prefUncertain) {
    return { ...base, hero: { kind: "act", label: "Repair", act: "repair-pref" }, said: launch.prefError || "Cobblify's settings file needs repair" };
  }
  if (launch.prefError) {
    return { ...base, hero: { kind: "act", label: "Try again", act: "play" }, said: launch.prefError };
  }
  // Prism was set up with other pinned mods: Cobblify's own instance needs its setup, never a silent download. The
  // player starts it.
  const target = prismTarget(status);
  if (target?.issue === "prism_new_setup") {
    return { ...base, hero: { kind: "act", label: "Set up", act: "repair-setup" }, said: "Prism needs a new setup." };
  }
  // Set up, but its files could not be brought up to date (a game was open, a jar it may not touch, a write that
  // failed): its setup runs again, through the flow and its stops.
  if (target?.state !== "ready") {
    return { ...base, hero: { kind: "act", label: "Try again", act: "repair-setup" }, said: "Setup didn't finish. Play waits until setup finishes." };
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
    reason: locked ? (launch.inGame ? "Locked during the game" : "Locked while launching") : null,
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

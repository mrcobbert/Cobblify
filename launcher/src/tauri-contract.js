/**
 * Sole adapter for Tauri invoke command names, argument keys, and reply tags.
 */

export const CMD = {
  launchPreferences: "launch_preferences",
  setUseExternalOverlay: "set_use_external_overlay",
  accounts: "accounts",
  pickAccount: "pick_account",
  gameSettings: "game_settings",
  setMemory: "set_memory",
  setFullScreen: "set_full_screen",
  launchPrism: "launch_prism",
  lobbyState: "lobby_state",
  acknowledgeLobbySnapshot: "acknowledge_lobby_snapshot",
  launchProgress: "launch_progress",
  resetSessionEnd: "reset_session_end",
  abortLaunchSession: "abort_launch_session",
  quitApp: "quit_app",
  refreshSetup: "refresh_setup",
  status: "status",
  getLauncher: "get_launcher",
  openLauncher: "open_launcher",
  updatePreferences: "update_preferences",
  setAutoUpdate: "set_auto_update",
  setUpdateChannel: "set_update_channel",
  updateStatus: "update_status",
  checkForUpdate: "check_for_update",
  startUpdate: "start_update",
  pauseUpdate: "pause_update",
  resumeUpdate: "resume_update",
  installUpdate: "install_update",
  deferUpdate: "defer_update",
  copyReport: "copy_report",
  openInfo: "open_info",
  gameTheme: "game_theme",
  beginSetup: "begin_setup",
  resumeSetup: "resume_setup",
  setupState: "setup_state",
};

/** Tauri event carrying every setup `SetupSnapshot` change (the whole snapshot). */
export const SETUP_EVENT = "setup://progress";

/**
 * Starts setting Prism up from check 1. Prism always gets Cobblify's own Ornithe instance (the
 * saved one, else the one Cobblify made, else a new "Cobblify 1.8.9 Ornithe"). Replies with the
 * first snapshot; progress follows on `SETUP_EVENT`. Rejects with "busy" while anything else
 * (another setup included) runs.
 * @param {"prism"} kind
 */
export function beginSetup(invoke, kind) {
  return invoke(CMD.beginSetup, { kind });
}

/**
 * Try again: resumes a failed setup of `kind` at the check it failed at. Rejects with
 * "nothing_to_resume" when the last run of that kind did not fail.
 * @param {"prism"} kind
 */
export function resumeSetup(invoke, kind) {
  return invoke(CMD.resumeSetup, { kind });
}

/** The current `SetupSnapshot`, or null before any setup ran. */
export function setupState(invoke) {
  return invoke(CMD.setupState);
}

/** Fresh install, first open after an update, or neither (captured at startup). */
export function openInfo(invoke) {
  return invoke(CMD.openInfo);
}

/** The accent/font tokens of the game Prism runs (`kind` "prism"). */
export function gameTheme(invoke, kind) {
  return invoke(CMD.gameTheme, { kind });
}

export function launchPreferences(invoke) {
  return invoke(CMD.launchPreferences);
}

export function setUseExternalOverlay(invoke, enabled) {
  return invoke(CMD.setUseExternalOverlay, { enabled });
}

/**
 * The accounts Prism knows: `{ state, accounts: [{ id, name, skin? }], me }`. `state`: "ready"
 * (`me` is who a launch plays as), "none" (nobody to name: Prism decides), "gone" (the picked
 * account left Prism) or "unreadable". `skin` is a base64 PNG.
 */
export function accounts(invoke) {
  return invoke(CMD.accounts);
}

/** Picks who Cobblify launches as; replies like `accounts`. Rejects with "account_gone". */
export function pickAccount(invoke, id) {
  return invoke(CMD.pickAccount, { id });
}

/**
 * What the next launch gets: `{ memory: { gb, min, max, mark, total }, fullScreen }`, all in
 * whole GB; `fullScreen` is null while Cobblify has no instance. The setters reply the same.
 */
export function gameSettings(invoke) {
  return invoke(CMD.gameSettings);
}

export function setMemory(invoke, gb) {
  return invoke(CMD.setMemory, { gb });
}

/** Rejects with "game_running" while the game runs: it writes that file itself. */
export function setFullScreen(invoke, on) {
  return invoke(CMD.setFullScreen, { on });
}

export function updatePreferences(invoke) {
  return invoke(CMD.updatePreferences);
}

export function setAutoUpdate(invoke, enabled) {
  return invoke(CMD.setAutoUpdate, { enabled });
}

/** @param {"stable"|"dev"} channel */
export function setUpdateChannel(invoke, channel) {
  return invoke(CMD.setUpdateChannel, { channel });
}

export function updateStatus(invoke) {
  return invoke(CMD.updateStatus);
}

export function checkForUpdate(invoke, manual) {
  return invoke(CMD.checkForUpdate, { manual });
}

export function startUpdate(invoke) { return invoke(CMD.startUpdate); }
export function pauseUpdate(invoke) { return invoke(CMD.pauseUpdate); }
export function resumeUpdate(invoke) { return invoke(CMD.resumeUpdate); }
export function installUpdate(invoke) { return invoke(CMD.installUpdate); }
export function deferUpdate(invoke) { return invoke(CMD.deferUpdate); }

/** Puts the last launch's report on the clipboard: versions, mods, error names; never a line of a log. */
export function copyReport(invoke) {
  return invoke(CMD.copyReport);
}

/**
 * Launches never join a server: Prism starts with `--launch <id>`, and `--profile <name>` for
 * the account. The player joins Hypixel themselves. `expectedAccount` is the id the window
 * shows, or null; when it is not who would play, the launch is refused ("account_changed").
 */
export function launchPrism(invoke, expectedUseExternalOverlay, expectedAccount = null) {
  return invoke(CMD.launchPrism, { expectedUseExternalOverlay, expectedAccount });
}

export function resetSessionEnd(invoke) {
  return invoke(CMD.resetSessionEnd);
}

/**
 * Forcing variant of the reset for a user-cancelled launch: argument-free,
 * and answered with the SAME `ResetReply` shape as `reset_session_end`.
 * `not_terminal` cannot occur on this path (the whole point of the abort is
 * that no terminal exists yet) but stays a retryable reply defensively.
 */
export function abortLaunchSession(invoke) {
  return invoke(CMD.abortLaunchSession);
}

export function quitApp(invoke) {
  return invoke(CMD.quitApp);
}

export function lobbyState(invoke) {
  return invoke(CMD.lobbyState);
}

export function acknowledgeLobbySnapshot(invoke, token, generation, snapshot) {
  return invoke(CMD.acknowledgeLobbySnapshot, { token, generation, snapshot });
}

/** @returns {Promise<LaunchProgress>} */
export function launchProgress(invoke) {
  return invoke(CMD.launchProgress);
}

/** @typedef {{ useExternalOverlay: boolean, health: string, diagnostic?: string }} LaunchPreferencesView */
/** @typedef {{ autoUpdateEnabled: boolean, autoUpdatePrompted: boolean, health: string, diagnostic?: string }} UpdatePreferencesView */
/** @typedef {'idle'|'checking'|'current'|'available'|'downloading'|'paused'|'ready'|'installing'|'error'|'critical_required'} UpdateState */
/** @typedef {{ status: 'saved', useExternalOverlay: boolean } | { status: 'reconciled', useExternalOverlay: boolean } | { status: 'not_saved', diagnostic: string } | { status: 'indeterminate' }} PreferenceSaveReply */
/** @typedef {'stale_preference' | 'launch_cooldown' | string} LaunchRejectionCode */
/** @typedef {{ status: 'launched', outcome: { useExternalOverlay: boolean, action: 'game_launch_requested' }, generation: number } | { status: 'preexisting_game', preferences: LaunchPreferencesView } | { status: 'rejected', code: LaunchRejectionCode, preferences?: LaunchPreferencesView, message?: string }} LaunchReply */
/**
 * `launch_progress`. Stages: prism_fired / prism_downloading (a new instance's first launch) /
 * prism_attached / prism_discovered / prism_mixing / prism_settled. `outcome`, once present, ends
 * the launch: `not_loaded` (Minecraft started, or died, without Cobblify), `crashed` (it died and left a crash
 * file) or `not_started` (Prism
 * closed before any game appeared). `waiting`: no game ~15 s after the click and Prism still up.
 * @typedef {{ stage: string, percent: number, loaded?: boolean, waiting?: boolean, outcome?: 'not_loaded' | 'not_started' | 'crashed' }} LaunchProgress
 */
/** @typedef {{ kind: 'snapshot', snapshot: object, token: number } | { kind: 'unavailable', reason?: string } | { kind: 'session_ended', reason: string }} LobbyPoll */
/** Reply of BOTH `reset_session_end` and `abort_launch_session`. */
/** @typedef {{ status: 'ok', preferences: LaunchPreferencesView } | { status: 'already_reset', preferences: LaunchPreferencesView } | { status: 'not_terminal' } | { status: 'busy' }} ResetReply */
/** @typedef {{ version: string, updated: boolean, fresh: boolean }} OpenInfo */
/** @typedef {{ accent?: string, font?: 'minecraft'|'modern' }} GameTheme */
/** @typedef {{ gen: number, kind: 'prism', check: number, phase: 'running'|'stop'|'failed'|'done', stop?: 'signin'|'game_open', label?: 'making_instance'|'java'|'mods', failedAt?: number, message?: string }} SetupSnapshot */

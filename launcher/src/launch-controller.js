import {
  launchPrism,
  launchPreferences,
  lobbyState,
  acknowledgeLobbySnapshot,
  launchProgress,
  setUseExternalOverlay,
} from "./tauri-contract.js";
import { classifyLive } from "./lobby-validator.js";

/**
 * Launches never join a server (0.18): Prism starts with `--launch <id>` and the account's
 * `--profile`, and the player joins Hypixel themselves. The launch key's copy lives in ui/model.js (`launchHero`).
 */

/**
 * @param {Function} invoke
 * @param {{ onChange?: () => void, account?: () => string | null | Promise<string | null> }} [opts] `account`:
 *   the id of the account the window shows (launch-choices.js)
 */
export function createLaunchController(invoke, { onChange, account = () => null } = {}) {
  let operationGen = 0;
  let refreshGen = 0;
  let prefOpGen = 0;
  let pollGen = 0;
  let launchGen = 0;
  let optimisticOverlay = true;
  let confirmedOverlay = true;
  let prefHealth = "missing";
  let prefDiagnostic = null;
  let prefUncertain = false;
  /** @type {'overlay' | null} Which key the uncertainty belongs to (the only one 0.18 saves). */
  let prefUncertainKey = null;
  let prefError = null;
  /** @type {string | null} The code of the last refused launch, until the next try or reset. */
  let refusal = null;
  let prefSaving = false;
  let launchBusy = false;
  let activeOutcome = null;
  /** @type {'idle' | 'loading' | 'done'} */
  let launchPhase = "idle";
  /**
   * @type {'prism' | null} The target that owns the current launch session,
   * from the click until the session resets to idle.
   */
  let launchKind = null;

  function notify() {
    onChange?.();
  }

  function syncFromView(view) {
    optimisticOverlay = view.useExternalOverlay;
    confirmedOverlay = view.useExternalOverlay;
    prefHealth = view.health;
    prefDiagnostic = view.diagnostic ?? null;
    prefUncertain = false;
    prefUncertainKey = null;
    prefError = null;
  }

  async function refreshPreferences() {
    const gen = ++refreshGen;
    try {
      const view = await launchPreferences(invoke);
      if (gen !== refreshGen) return;
      syncFromView(view);
      notify();
    } catch (e) {
      if (gen !== refreshGen) return;
      prefError = String(e);
      notify();
    }
  }

  /**
   * The External Overlay save path (0.18's only launch preference). An
   * uncertain save can only be repaired with the same value. Saves are
   * rejected outright during a launch or an active session, matching the DOM
   * disable so a programmatic or stale change event cannot mutate a
   * preference mid-launch.
   *
   * @param {'overlay'} key
   * @param {boolean} enabled
   * @param {{ repair?: boolean }} [opts]
   */
  async function setPreference(key, enabled, { repair = false } = {}) {
    if (prefSaving || launchBusy || activeOutcome != null) return;
    if (prefUncertain && !repair && (key !== prefUncertainKey || enabled !== optimisticOverlay)) {
      prefError = "Repair the settings before changing them.";
      notify();
      return;
    }
    if (prefUncertain && repair && key !== prefUncertainKey) {
      prefError = "Repair the settings before changing them.";
      notify();
      return;
    }
    const gen = ++prefOpGen;
    refreshGen += 1;
    const prevOverlay = optimisticOverlay;
    prefSaving = true;
    optimisticOverlay = enabled;
    prefError = null;
    notify();
    try {
      const reply = await setUseExternalOverlay(invoke, enabled);
      if (gen !== prefOpGen) return;
      if (reply.status === "saved" || reply.status === "reconciled") {
        confirmedOverlay = reply.useExternalOverlay;
        optimisticOverlay = reply.useExternalOverlay;
        prefUncertain = false;
        prefUncertainKey = null;
        prefHealth = "valid";
        prefDiagnostic = null;
      } else if (reply.status === "not_saved") {
        optimisticOverlay = prevOverlay;
        prefError = reply.diagnostic;
      } else if (reply.status === "indeterminate") {
        prefUncertain = true;
        prefUncertainKey = key;
        prefError = "Could not confirm the save. Try again.";
      }
      notify();
    } catch (e) {
      if (gen !== prefOpGen) return;
      optimisticOverlay = prevOverlay;
      prefError = String(e);
      notify();
    } finally {
      if (gen === prefOpGen) {
        prefSaving = false;
        notify();
      }
    }
  }

  async function setOverlay(enabled, opts) {
    return setPreference("overlay", enabled, opts);
  }

  /**
   * @param {'prism'} kind
   * @param {{ onLaunchReply: (reply: any) => void, onProgressStart: () => void }} hooks
   */
  async function launch(kind, hooks) {
    if (launchBusy || prefSaving || prefUncertain || activeOutcome != null) return;
    if (prefHealth === "invalid") {
      prefError = "Repair Cobblify's settings before launching.";
      notify();
      return;
    }
    launchBusy = true;
    launchPhase = "loading";
    launchKind = kind;
    refusal = null;
    refreshGen += 1;
    const gen = ++operationGen;
    notify();
    try {
      const reply = await launchPrism(invoke, confirmedOverlay, await account());
      if (gen !== operationGen) return;
      launchBusy = false;
      if (reply.status === "launched") {
        activeOutcome = reply.outcome;
        launchGen = reply.generation;
        pollGen = reply.generation;
        launchPhase = "loading";
        hooks.onLaunchReply(reply);
        if (reply.outcome.action === "game_launch_requested") hooks.onProgressStart();
      } else if (reply.status === "preexisting_game") {
        launchPhase = "idle";
        launchKind = null;
        hooks.onLaunchReply(reply);
      } else if (reply.status === "rejected") {
        launchPhase = "idle";
        launchKind = null;
        refusal = reply.code;
        if (reply.code === "stale_preference" && reply.preferences) {
          optimisticOverlay = reply.preferences.useExternalOverlay;
          confirmedOverlay = reply.preferences.useExternalOverlay;
        }
        // The backend's cooldown message carries the remaining seconds; the
        // fallback stays truthful without inventing a number.
        prefError =
          reply.message ??
          (reply.code === "launch_cooldown"
            ? "The previous launch may still be starting - try again in a moment."
            : reply.code);
        notify();
      }
      notify();
    } catch (e) {
      if (gen !== operationGen) return;
      launchBusy = false;
      launchPhase = "idle";
      launchKind = null;
      prefError = String(e);
      notify();
    }
  }

  async function tryAgainLaunch(kind, hooks) {
    return launch(kind, hooks);
  }

  /**
   * @param {{ onPoll: (poll: any) => void }} hooks
   */
  async function pollLobbyOnce(hooks) {
    const gen = pollGen;
    try {
      const poll = await lobbyState(invoke);
      if (gen !== pollGen) return;
      await hooks.onPoll(poll);
    } catch {
      // fail-soft
    }
  }

  async function acknowledgeSnapshot(token, generation, snapshot) {
    return acknowledgeLobbySnapshot(invoke, token, generation, snapshot);
  }

  return {
    refreshPreferences,
    setOverlay,
    launch,
    tryAgainLaunch,
    pollLobbyOnce,
    acknowledgeSnapshot,
    pollProgress: () => launchProgress(invoke),
    getState() {
      return {
        optimisticOverlay,
        confirmedOverlay,
        prefHealth,
        prefDiagnostic,
        prefUncertain,
        prefUncertainKey,
        prefError,
        refusal,
        prefSaving,
        launchBusy,
        activeOutcome,
        launchGen,
        pollGen,
        launchPhase,
        launchKind,
        classifyLive,
      };
    },
    /** Another account was picked: what the last launch was refused for is over. */
    clearRefusal() {
      if (refusal == null) return;
      refusal = null;
      prefError = null;
      notify();
    },
    settleLaunchPhase() {
      launchPhase = "done";
      notify();
    },
    bumpPollGen() {
      pollGen = launchGen;
    },
    /**
     * Session reset step 1: discard every in-flight async result before any
     * UI changes. Generations 0 can never match a backend generation, and
     * bumping the op counters orphans pending launch/save/refresh replies.
     */
    invalidateSession() {
      operationGen += 1;
      prefOpGen += 1;
      refreshGen += 1;
      pollGen = 0;
      launchGen = 0;
      launchBusy = false;
      prefSaving = false;
    },
    /**
     * Session reset commit: back to a launchable idle home. `view`, when
     * present (carried by both reset success variants), resyncs the
     * External Overlay checkbox.
     */
    resetLaunchSession(view) {
      activeOutcome = null;
      launchPhase = "idle";
      launchKind = null;
      prefError = null;
      refusal = null;
      if (view) syncFromView(view);
      notify();
    },
  };
}

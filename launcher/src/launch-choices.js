import { accounts, gameSettings, pickAccount, setFullScreen, setMemory } from "./tauri-contract.js";

/** After "Add account" the list is read this often, for this long: signing in happens in Prism. */
const ADD_EVERY_MS = 2000;
const ADD_FOR_MS = 5 * 60 * 1000;

/**
 * What the player chose for launches, as the backend last said it: the accounts, and memory and
 * full screen. A choice shows at once and goes back if it was not stored.
 *
 * @param {Function} invoke
 * @param {{ onChange?: () => void, setTimer?: typeof setTimeout, clearTimer?: typeof clearTimeout, now?: () => number }} [opts]
 */
export function createLaunchChoices(invoke, { onChange, setTimer = setTimeout, clearTimer = clearTimeout, now = Date.now } = {}) {
  /** @type {{ state: string, accounts: { id: string, name: string, skin?: string }[], me: string | null } | null} */
  let people = null;
  /** @type {{ memory: { gb: number, min: number, max: number, mark: number, total: number }, fullScreen: boolean | null } | null} */
  let game = null;
  let error = null;
  // Every read and save takes a number; an answer only counts if nothing newer started.
  let peopleOp = 0;
  let gameOp = 0;
  let addTimer = null;
  let addUntil = 0;
  /** The first read of the accounts, once it is under way. */
  let firstRead = null;
  // The backend stores one thing at a time, so saves wait for each other.
  let saves = Promise.resolve();
  const inTurn = (save) => {
    const run = saves.then(save);
    saves = run.catch(() => {});
    return run;
  };

  const notify = () => onChange?.();

  function refreshAccounts() {
    const read = readAccounts();
    firstRead ??= read;
    return read;
  }

  async function readAccounts() {
    const op = ++peopleOp;
    try {
      const reply = await accounts(invoke);
      if (op !== peopleOp) return;
      const same = JSON.stringify(reply) === JSON.stringify(people);
      people = reply;
      if (!same) notify();
    } catch {
      // The last answer stays; the launch itself checks again.
    }
  }

  async function refreshGame() {
    const op = ++gameOp;
    try {
      const reply = await gameSettings(invoke);
      if (op !== gameOp) return;
      game = reply;
      notify();
    } catch {
      // The last answer stays.
    }
  }

  /** @returns {Promise<boolean>} whether the pick is stored */
  async function pick(id) {
    if (!people?.accounts.some((a) => a.id === id)) return false;
    if (people.me === id) return true;
    const op = ++peopleOp;
    const before = people;
    people = { ...people, state: "ready", me: id };
    error = null;
    notify();
    try {
      const reply = await inTurn(() => pickAccount(invoke, id));
      if (op === peopleOp) people = reply;
      return true;
    } catch (e) {
      error = String(e);
      if (op === peopleOp) {
        people = before;
        // What is really stored, and who is still there.
        refreshAccounts();
      }
      return false;
    } finally {
      notify();
    }
  }

  async function change(shown, save) {
    if (!game) return false;
    const op = ++gameOp;
    const before = game;
    game = shown(game);
    error = null;
    notify();
    try {
      const reply = await inTurn(save);
      if (op === gameOp) game = reply;
      return true;
    } catch (e) {
      error = String(e);
      if (op === gameOp) {
        game = before;
        refreshGame();
      }
      return false;
    } finally {
      notify();
    }
  }

  function stopWatching() {
    if (addTimer != null) clearTimer(addTimer);
    addTimer = null;
  }

  function watchTick() {
    addTimer = null;
    if (now() >= addUntil) return;
    refreshAccounts();
    addTimer = setTimer(watchTick, ADD_EVERY_MS);
  }

  return {
    refreshAccounts,
    refreshGame,
    pick,
    setMemory: (gb) => change((g) => ({ ...g, memory: { ...g.memory, gb } }), () => setMemory(invoke, gb)),
    setFullScreen: (on) => change((g) => ({ ...g, fullScreen: on }), () => setFullScreen(invoke, on)),
    /** "Add account" opened Prism: look for the new one for a while. */
    watchForNew() {
      stopWatching();
      addUntil = now() + ADD_FOR_MS;
      addTimer = setTimer(watchTick, ADD_EVERY_MS);
    },
    stopWatching,
    /** The id a launch must play as, for `expectedAccount`. */
    me: () => people?.me ?? null,
    /** When the accounts were read and every choice made so far is stored: a launch waits for it. */
    settled: async () => {
      await (firstRead ?? refreshAccounts());
      await saves;
    },
    getState: () => ({ people, game, error }),
  };
}

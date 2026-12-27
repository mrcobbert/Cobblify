import { accounts, gameSettings, pickAccount, setFullScreen, setMemory } from "./tauri-contract.js";

/** After "Add account" the list is read this often, for this long: signing in happens in Prism. */
const ADD_EVERY_MS = 2000;
const ADD_FOR_MS = 5 * 60 * 1000;

/**
 * Something the backend stores, and what shows of it. A choice shows at once; once no choice is
 * on its way any more, what shows is again what the backend last said it stored.
 *
 * @template T
 * @param {{ read: () => Promise<T>, inTurn: Function, notify: () => void, failed: (e: unknown) => void }} parts
 */
function createStored({ read, inTurn, notify, failed }) {
  /** @type {T | null} */
  let stored = null;
  /** @type {T | null} */
  let shown = null;
  let choosing = 0;
  // An answer to a read only counts if no other read and no choice began after it.
  let latest = 0;

  async function refresh() {
    // The choice's own answer is newer than anything read now.
    if (choosing) return;
    const mine = ++latest;
    let reply;
    try {
      reply = await read();
    } catch {
      return; // The last answer stays; a launch checks again.
    }
    if (mine !== latest) return;
    const same = JSON.stringify(reply) === JSON.stringify(shown);
    stored = shown = reply;
    if (!same) notify();
  }

  /** @returns {Promise<boolean>} whether the choice is stored */
  async function choose(next, save) {
    latest += 1;
    choosing += 1;
    shown = next;
    failed(null);
    notify();
    let ok = true;
    try {
      stored = await inTurn(save);
    } catch (e) {
      failed(e);
      ok = false;
    }
    choosing -= 1;
    if (!choosing) {
      shown = stored;
      if (!ok) refresh();
    }
    notify();
    return ok;
  }

  return { refresh, choose, now: () => shown };
}

/**
 * What the player chose for launches, as the backend last said it: the accounts, and memory and
 * full screen. A choice shows at once and goes back if it was not stored.
 *
 * @param {Function} invoke
 * @param {{ onChange?: () => void, setTimer?: typeof setTimeout, clearTimer?: typeof clearTimeout, now?: () => number }} [opts]
 */
export function createLaunchChoices(invoke, { onChange, setTimer = setTimeout, clearTimer = clearTimeout, now = Date.now } = {}) {
  let error = null;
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
  const parts = {
    inTurn,
    notify: () => onChange?.(),
    failed: (e) => (error = e == null ? null : String(e)),
  };
  /** @type {{ refresh: Function, choose: Function, now: () => { state: string, accounts: { id: string, name: string, skin?: string }[], me: string | null } | null }} */
  const people = createStored({ ...parts, read: () => accounts(invoke) });
  /** @type {{ refresh: Function, choose: Function, now: () => { memory: { gb: number, min: number, max: number, mark: number, total: number }, fullScreen: boolean | null } | null }} */
  const game = createStored({ ...parts, read: () => gameSettings(invoke) });

  function refreshAccounts() {
    const read = people.refresh();
    firstRead ??= read;
    return read;
  }

  /** @returns {Promise<boolean>} whether the pick is stored */
  async function pick(id) {
    const list = people.now();
    if (!list?.accounts.some((a) => a.id === id)) return false;
    if (list.me === id) return true;
    return people.choose({ ...list, state: "ready", me: id }, () => pickAccount(invoke, id));
  }

  async function change(chosen, save) {
    const settings = game.now();
    return settings ? game.choose(chosen(settings), save) : false;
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
    refreshGame: game.refresh,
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
    me: () => people.now()?.me ?? null,
    /** When the accounts were read and every choice made so far is stored: a launch waits for it. */
    settled: async () => {
      await (firstRead ?? refreshAccounts());
      await saves;
    },
    getState: () => ({ people: people.now(), game: game.now(), error }),
  };
}

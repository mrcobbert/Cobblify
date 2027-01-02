/**
 * Home: the island, all of it in view, with nobody on it. A launch is told by the bar on the Launch key alone.
 * Launch, your face and the gear stand in the left half; the island is in the middle of the space to the right of them.
 * While settings is open, and always in a tall window, the island stands above them, and Launch is in the middle under it.
 * The face key is there for one account too: its list holds "Add account".
 */
import { T, esc, pix } from "./art.js";
import { glyph } from "./parts.js";
import { KEY, homeScale } from "./kit.js";

/* the keys in su: Launch with the face key, the face key alone (it shares a border with Launch), the gap and the gear, how high */
const LAUNCH = 157 * KEY, FACE = 31 * KEY, GAP = 6 * KEY, HIGH = 24 * KEY, GEAR = GAP + HIGH;

export default function createHome(k) {
  const home = k.scene.canvas.closest("#home");
  let open = false, wasSheet = false;

  const listEl = () => home.querySelector(".alist"), inList = () => !!listEl()?.contains(document.activeElement);
  const toCell = () => home.querySelector(".who")?.focus({ preventScroll: true });
  const shut = () => { const was = open; if (open) { const back = inList(); open = false; k.paint(); if (back) toCell(); } return was; }; // true: there was a list to close
  const go = (el) => { el?.focus({ preventScroll: true }); el?.scrollIntoView?.({ block: "nearest" }); };
  const walkList = (d) => { const all = [...(listEl()?.querySelectorAll("button") ?? [])], i = all.indexOf(document.activeElement); go(all[i < 0 ? 0 : (i + d + all.length) % all.length]); };
  home.addEventListener("keydown", (e) => { if (open && (e.key === "ArrowDown" || e.key === "ArrowUp")) { e.preventDefault(); walkList(e.key === "ArrowDown" ? 1 : -1); } });

  /** The face key stands at the end of Launch, except during a launch and where there is nobody to pick. */
  const withFace = (v) => v.faces && !v.setup && !v.blocked && !v.loading && !(v.step && !v.failed);

  /* settings is open, or the window is tall: the island, and Launch with your face in the middle under it, always; the gear hangs beside them (the user, 2026-12-29).
     Settings takes its width off the right, and the island keeps its size where it fits. The free height is three equal parts: over the island, under it and under the
     keys; 18 su between island and keys where there is that much, for the words over Launch */
  function stacked(v, wide, high) {
    const d = window.devicePixelRatio || 1, px = (n) => Math.round(n * v.su * d) / d / v.su, W = wide / v.su, H = high / v.su, strip = v.bar ? v.bar / 2 + 2 : 20, room = v.sheet ? W - v.sheetW : W, side = v.sheet ? 8 : 0;
    const whole = v.tall ? Math.min(0.615 * H, 1.027 * W, H - strip - 66) : (1.5 * 231 * homeScale(wide, high)) / v.su; // the size it has with settings closed. 1.027: four fifths of the width, for the island is 231 high to 180 wide
    const isle = v.sheet ? Math.min(whole, ((room - 2 * side) * 231) / 180) : whole, free = H - strip - isle - HIGH, gap = Math.max(Math.min(18, free / 2), free / 3), top = strip + (free - gap) / 2;
    const cell = withFace(v) ? FACE : 0, lone = v.solo && !v.sheet;
    const x = px(Math.max(4, Math.min((room - LAUNCH) / 2, room - LAUNCH - GEAR - 3))), y = px(lone ? H / 2 : top + isle + gap); // in the narrowest windows the gear comes first: it never goes under settings
    return { launch: { x, y, w: LAUNCH - cell }, gear: { x: x + LAUNCH + GAP, y }, why: { x, y: y - 20 * KEY }, cam: [side * v.su, (room - side) * v.su, top * v.su, (top + isle) * v.su], top: strip + 4 };
  }

  return {
    layout(v) {
      const W = home.clientWidth || v.W * v.su, H = home.clientHeight || v.H * v.su;
      if (v.tall || v.sheet) return stacked(v, W, H);
      /* Launch and the gear in the middle of the left half. The island keeps the place it has beside full-size keys, whose top edge is on the middle line */
      const d = window.devicePixelRatio || 1, px = (n) => Math.round(n * v.su * d) / d / v.su, half = v.W / 2 - 12, full = Math.min(157, half - 30), y = px(v.H / 2 + (24 - HIGH) / 2);
      const middle = (w, gear) => (v.solo ? px((v.W - w) / 2) : px(12 + (half - w - gear) / 2)), x = middle(LAUNCH, GEAR), end = middle(full, 30) + full + 30;
      /* the island: in the middle between that edge and the window's, and in the middle of the window's height */
      const left = end * v.su, m = 8 * v.su, tall = Math.max(H * 0.075, 14);
      return { launch: { x, y, w: LAUNCH - (withFace(v) ? FACE : 0) }, gear: { x: x + LAUNCH + GAP, y }, why: { x, y: y - 20 * KEY }, cam: [left + m, W - m, tall, H - tall] };
    },

    paint(v) {
      if (v.sheet !== wasSheet) { wasSheet = v.sheet; open = false; }
      if (v.locked || !withFace(v)) open = false;
      const L = this.layout(v), ui = [], up = v.tall || v.sheet; // under the island Launch stands low, so the accounts open upwards
      if (withFace(v)) ui.push({ id: "cell", x: L.launch.x + L.launch.w - KEY, y: L.launch.y, html: cellKey(v.me, open, up, v.locked) });
      if (open) {
        const under = L.launch.y + HIGH + 2 * KEY, room = (up ? L.launch.y - L.top : v.H - under - 8) / KEY - (up ? 20 : 18), most = Math.min(v.accounts.length, 8), rh = Math.max(14, Math.min(16, Math.floor(room / most))), n = Math.min(most, Math.floor(room / rh)), y = up ? L.launch.y - (2 + n * rh + 18) * KEY : under;
        ui.push({ id: "row", x: L.launch.x, y, html: accountList(v, n, rh) });
      }
      return { world: { grey: v.failed === "not_loaded" }, ui };
    },

    choose() { k.settle(); open = !open; k.paint(); if (open) go(listEl()?.querySelector("[aria-current]") ?? listEl()?.querySelector("button")); },
    chosen() { const keys = inList() && document.activeElement.matches(":focus-visible"), was = inList(); if (was && !keys) document.activeElement.blur(); open = false; k.paint(); if (keys) toCell(); },
    arrow(d) { if (!open) return false; walkList(d); return true; },
    outside: shut,
  };
}

/* no skin, or nobody: a grey tile */
const faceImg = (a) => (a?.face ? `<img alt="" draggable="false" src="${a.face}">` : `<i class="noface"></i>`);
/* the accounts, in Prism's order: a face and a name each, so none has to be pointed at to be read */
const accountList = (v, n, rh) => `<div class="alist" role="group" aria-label="Accounts"><div class="ascroll" style="--n:${n};--rh:${rh}">${v.accounts.map((a) => `<button class="arow${a === v.me ? " on" : ""}" data-act="pick" data-id="${esc(a.id)}"${a === v.me ? ' aria-current="true"' : ""}>${faceImg(a)}${T(a.name, "sh nm")}</button>`).join("")}</div><button class="arow add" data-act="add">${glyph("arrow", "currentColor")}${T("Add account", "nm")}</button></div>`;
const CARET = ["#######", ".#####.", "..###..", "...#..."];
const cellKey = (a, open, up, off) => `<button class="key acc who${open ? " dn" : ""}${up ? " up" : ""}" data-act="choose" aria-haspopup="true" aria-expanded="${open}"${off ? " disabled" : ""} aria-label="${a ? "Playing as " + esc(a.name) + ", change" : "Choose account"}">${faceImg(a)}<span class="car" aria-hidden="true">${pix(up ? CARET.slice().reverse() : CARET, "#121212")}</span></button>`; // in a tall window the list opens upwards

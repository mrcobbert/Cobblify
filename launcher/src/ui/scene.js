/**
 * The picture: today's island (island3d.js, the launcher's own code), on today's plain ground.
 * cam is [left, right, top, bottom]: the box in CSS px the island stands in the middle of. Its size follows the window without steps: 1.5 CSS px per art px at 846 x 491 (kit.js BEST), which is 70% of the height.
 */
import * as I3 from "./island3d.js";
import { homeScale, isTall } from "./kit.js";
import { PICTURE, STILL } from "../game/still.js";

const FRONT = 270, OPENING = { pace: 0.7, first: 120, each: 100 }, HURRY = 0.3;
const clamp = (v, a = 0, b = 1) => Math.max(a, Math.min(b, v)), ease = (t) => t * t * (3 - 2 * t);

export function createScene(host) {
  const canvas = document.createElement("div"); canvas.className = "isl3d"; canvas.setAttribute("aria-hidden", "true"); host.appendChild(canvas);
  const S = { cam: [440, 884, 39, 481], world: null };
  let W = 900, H = 520, queued = false, turn = 0, build = null, raf = 0, spot = null, sent = "", fitted = "", fresh = false, isl = null, dead = false;
  try { isl = I3.mount(canvas, { edges: "art", rest: "letgo", motion: "still", light: "smooth", artAA: false, yaw0: FRONT }); } catch { isl = null; }
  if (!isl) { dead = true; host.classList.add("flat"); const i = document.createElement("i"); i.style.backgroundImage = `url(${PICTURE})`; host.append(i); }
  isl?.set({ built: 0, buildStyle: "partdrop", stuck: false, bed: false, gen: false, grey: false });

  /* ---- where it stands: what you see of it is in the middle of the box, at each of its four sides */
  const swept = I3.sweptBox(6), sides = [0, 1, 2, 3].map((i) => { const b = I3.restBox(6, ((FRONT + i * 90) * Math.PI) / 180); return { x: (b.minX + b.maxX) / 2 - swept.minX, y: (b.minY + b.maxY) / 2 - swept.minY, w: b.maxX - b.minX, h: b.maxY - b.minY }; });
  function stand() {
    const d = window.devicePixelRatio || 1, [l, r, t, b] = S.cam;
    const wide = ((r - l) * d) / Math.max(...sides.map((q) => q.w)), high = isTall(W, H) ? ((b - t) * d) / Math.max(...sides.map((q) => q.h)) : 1.5 * d * homeScale(W, H); // above the keys it fills its box (home.js stacked)
    const k = Math.max(1, Math.min(high, wide));
    const q = ((((turn / (Math.PI / 2)) % 4) + 4) % 4), i = Math.floor(q), f = ease(q - i), m = (a) => sides[i][a] + (sides[(i + 1) % 4][a] - sides[i][a]) * f, u = k / d, snap = (v) => Math.round(v * d) / d;
    spot = { u, k, d, x: snap((l + r) / 2 - m("x") * u), y: snap((t + b) / 2 - m("y") * u) };
    if (isl) { const key = [k, d].join(); if (key !== fitted) { fitted = key; isl.size(k); fresh = true; } canvas.style.left = spot.x + "px"; canvas.style.top = spot.y + "px"; }
  }

  /* what the island is told: only when it changed, for a change of parts is what makes them fall */
  function tell() {
    const w = S.world, o = build?.k, t = !w ? { built: 0, bed: false } : { built: (o ?? w.built ?? 6) / 6, bed: o == null ? !!w.bed : o === 6 && build.bed, stuck: !!w.stuck, wool: w.grey ? "#8e8e8e" : w.wool || "#c0dcff" }, sig = JSON.stringify(t);
    if (sig !== sent) { sent = sig; isl?.set(t); }
  }
  function draw() {
    queued = false; stand(); tell();
    if (build?.end != null && performance.now() >= build.end) { const b = build; build = null; b.resolve(); }
    const w = S.world;
    if (isl && w) isl.turn((FRONT * Math.PI) / 180 + turn);
    if (isl && fresh) { fresh = false; isl.now(); } // a new size empties the canvas: fill it before anyone sees that
    if (dead && w) flat(w);
    if (build && !raf) raf = window.requestAnimationFrame(() => { raf = 0; draw(); });
  }
  /* no 3D: the still picture stands where the island would */
  function flat(w) {
    const u = spot.k / STILL.k / spot.d, [l, r, t, b] = S.cam;
    host.style.filter = w.grey ? "saturate(.6)" : ""; host.classList.toggle("none", (w.built ?? 6) < 6);
    host.style.setProperty("--still-at", `${(l + r - STILL.w * u) / 2}px ${(t + b - STILL.h * u) / 2}px`); host.style.setProperty("--still-size", `${STILL.w * u}px ${STILL.h * u}px`);
  }
  const dirty = () => { if (!queued) { queued = true; queueMicrotask(draw); } };

  /* ---- turning it by hand; let go and it turns back to the nearest side, as today */
  const home = host.closest("#home"); let grab = null, spin = 0;
  const QUARTER = Math.PI / 2, still = () => !!window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
  const settle = (to, ms = 260) => { window.cancelAnimationFrame(spin); const from = turn, t0 = performance.now(); if (still() || from === to) { turn = to; dirty(); return; } const go = () => { const u = clamp((performance.now() - t0) / ms); turn = from + (to - from) * ease(u); dirty(); if (u < 1) spin = window.requestAnimationFrame(go); }; go(); };
  home.addEventListener("pointerdown", (e) => { if (e.button || dead || e.target.closest("button,.piece,[data-act]")) return; grab = { x: e.clientX, turn, far: false, id: e.pointerId }; window.cancelAnimationFrame(spin); });
  window.addEventListener("pointermove", (e) => { if (!grab) return; const d = e.clientX - grab.x; if (!grab.far && Math.abs(d) < 5) return; if (!grab.far) { grab.far = true; home.classList.add("turning"); } turn = grab.turn + (d / 160) * QUARTER; dirty(); });
  const letGo = () => { if (!grab) return; const g = grab; grab = null; if (!g.far) { if (turn % QUARTER) settle(Math.round(turn / QUARTER) * QUARTER); return; } home.classList.remove("turning"); turned = performance.now(); settle(Math.round(turn / QUARTER) * QUARTER); };
  let turned = -1e9; window.addEventListener("pointerup", letGo); window.addEventListener("pointercancel", letGo);
  home.addEventListener("click", (e) => { if (performance.now() - turned < 60) { e.stopPropagation(); e.preventDefault(); } }, true);

  const api = {
    canvas,
    firstFrame: () => isl?.firstFrame() ?? Promise.resolve(),
    size(w, h) { if (W === w && H === h && spot && spot.d === (window.devicePixelRatio || 1)) return; W = w; H = h; dirty(); },
    set(patch) { Object.assign(S, patch); dirty(); },
    get cam() { return S.cam; },
    /** The parts come down by today's own code. opening: all six in 1.4 s, as on every start. The bed comes last. Answers when all of it is there. */
    build(from, to, { opening = false, bed = false } = {}) {
      api.finish(true);
      return new Promise((resolve) => {
        const b = (build = { k: opening ? 0 : null, bed, end: null, resolve });
        isl?.pace(opening ? OPENING.pace : 1);
        const last = () => { if (build !== b) return; tell(); land(b); dirty(); };
        if (!opening) { last(); return; }
        const next = () => { if (build !== b || b.k == null) return; b.k++; tell(); if (b.k < 6) setTimeout(next, OPENING.each); else last(); };
        draw(); window.requestAnimationFrame(() => setTimeout(next, OPENING.first));
      });
    },
    /** A click or a key: what is left comes down at once, quickly, and nobody waits for it. now: it is simply there. */
    finish(now = false) {
      if (!build) return; const b = build;
      if (now) { build = null; tell(); isl?.skip(); isl?.pace(1); b.resolve(); dirty(); return; }
      if (b.hurried) return; b.hurried = true; b.k = null; isl?.pace(HURRY); tell(); land(b); setTimeout(() => isl?.pace(1), 900); b.resolve(); dirty();
    },
    /** ms until the build under way has landed. */
    left: () => (!build ? 0 : build.end == null ? 2000 : Math.max(0, build.end - performance.now())),
  };
  const land = (b) => { b.end = performance.now() + (isl?.buildEnd() ?? 0); };
  return api;
}

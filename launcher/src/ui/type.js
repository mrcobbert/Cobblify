/**
 * Pixel lettering at any size. A browser scales a pixel font as it scales any other: at 2.36 px to the font's pixel some strokes land
 * on the screen's pixels and some between two of them, so they come out sharp here and grey there. Here every letter is drawn on the
 * screen's own pixels instead, the way hinted type is:
 *   - a stroke is always n screen pixels thick, in every letter and in both directions, and the white between two strokes is n or n + 1:
 *     never less, or an a and an e close up (at 2.5 px they had strokes of 3 and gaps of 2)
 *   - what is left over goes into the white inside a letter, evenly on both sides, and into the gaps between letters
 *   - capitals, small letters and the line they stand on keep one height through the whole text
 * So a text is as sharp as at a whole size, grows with the window, and is never more than one screen pixel from its true width.
 * At a whole size this is the font itself, pixel for pixel.
 *
 * The text stays in the page, unseen, and goes on giving the layout its size and the screen reader its words. Icons (art.js) and the
 * wordmark (kit.js) go through the same grid. Colours come from CSS: currentColor, and --ts for the shadow.
 */
import { LETTERS } from "../game/letters.js";

/** How thick a stroke is at s screen pixels to the font's pixel: the nearest whole number, but the lower one up to .7, for the white has to be as wide at least. */
export const thick = (s) => Math.max(1, Math.floor(s + 0.3));
const round = Math.round, sum = (a) => a.reduce((p, q) => p + q, 0);

/** r screen pixels over m places, the same on both sides of the middle. whole: every one of them has to go somewhere, the odd one low. */
function spread(r, m, whole) {
  const out = Array(m).fill(Math.trunc(r / m)); let q = Math.abs(r - out[0] * m); const one = Math.sign(r), mid = (m - 1) / 2;
  let odd = 0; if (q % 2) { q--; if (m % 2) out[mid] += one; else odd = whole ? one : 0; }
  let d = m % 2 ? 1 : 0.5; for (; q > 0; d++, q -= 2) { out[mid - d] += one; out[mid + d] += one; }
  if (odd) out[mid + d] += odd; // beside the pairs, never on a line that has given already
  return out;
}
/** How thick each line of a grid is. kind: 2 a stroke, 1 a lone pixel, 0 white, or only the length of strokes that run the other way. */
function fit(kind, total, n, whole) {
  const w = kind.map(() => n), least = Math.min(...kind); if (least && kind.length < 3 && !whole && (least > 1 || total > n * kind.length)) return w; // an i has no white to give: the gap beside it does
  const most = Math.max(least, 1), at = kind.map((k, i) => (k <= most ? i : -1)) // lone pixels give as well: white alone would close a c.filter((i) => i >= 0);
  spread(total - n * kind.length, at.length, whole).forEach((v, i) => { w[at[i]] = Math.max(1, n + v); });
  return w;
}
/** For the columns of a grid (across) or its rows: which of them hold a stroke. ink(line, place) */
function kinds(lines, places, ink) {
  return Array.from({ length: lines }, (_, i) => {
    let k = 0; for (let p = 0; p < places; p++) if (ink(i, p) && !ink(i - 1, p) && !ink(i + 1, p)) k = Math.max(k, (ink(i, p - 1) && !ink(i - 1, p - 1) && !ink(i + 1, p - 1)) || (ink(i, p + 1) && !ink(i - 1, p + 1) && !ink(i + 1, p + 1)) ? 2 : 1);
    return k;
  });
}
const edges = (w, from = 0) => w.reduce((e, v) => (e.push(e[e.length - 1] + v), e), [from]);
/** One path out of a grid whose lines have these edges, moved by x and y: whole strokes, not pixels, so there is little to draw. bold: every stroke that much wider. */
function trace(cols, rows, ink, x = 0, y = 0, bold = 0) {
  const W = cols.length - 1, H = rows.length - 1, done = new Set(); let d = "";
  for (let r = 0; r < H; r++) for (let c = 0; c < W; c++) {
    if (!ink(c, r) || done.has(r * 99 + c)) continue;
    let a = c, b = c, t = r, u = r; while (b + 1 < W && ink(b + 1, r)) b++; while (u + 1 < H && ink(c, u + 1)) u++;
    if (b - c >= u - r) { while (a && ink(a - 1, r)) a--; u = r; } else { while (t && ink(c, t - 1)) t--; b = c; }
    const all = (r0, r1, c0, c1) => { for (let q = r0; q <= r1; q++) for (let k = c0; k <= c1; k++) if (!ink(k, q)) return false; return true; };
    if (b > c) while (u + 1 < H && all(u + 1, u + 1, a, b)) u++; else while (b + 1 < W && all(t, u, b + 1, b + 1)) b++;
    for (let q = t; q <= u; q++) for (let k = a; k <= b; k++) done.add(q * 99 + k);
    const w = cols[b + 1] - cols[a] + bold; d += `M${x + cols[a]} ${y + rows[t]}h${w}v${rows[u + 1] - rows[t]}h${-w}z`;
  }
  return d;
}

/* ---- letters ---- */
const shapes = new Map(), texts = new Map();
/** A letter at s screen pixels to the font's pixel: its columns' and rows' edges, y 0 = the line it stands on. */
function shape(ch, s) {
  const key = ch + "|" + s, had = shapes.get(key); if (had) return had;
  const [adv, x, bits, lo = 0] = LETTERS[ch], n = thick(s), cols = bits.length ? 32 - Math.clz32(bits.reduce((p, q) => p | q, 0)) : 0;
  const ink = (c, r) => c >= 0 && r >= 0 && r < bits.length && !!((bits[r] >> c) & 1), low = /\p{Ll}/u.test(ch), kc = kinds(cols, bits.length, ink), kr = kinds(bits.length, cols, (r, c) => ink(c, r));
  const w = cols ? fit(kc, round(cols * s - (cols > 2 ? 0.15 : 0)), n) : []; // a hair under: two wide letters must not meet
  /* rows: capitals and figures are 7 high (rows 1 to 7). Small letters have 5 of them in common, what stands higher has the other 2 */
  const h = bits.map(() => n), part = (a, b, total) => { const k = []; for (let r = a; r <= b; r++) k.push(kr[r - lo] ?? 0); fit(k, total, n, true).forEach((v, i) => { if (a + i - lo < h.length) h[a + i - lo] = v; }); };
  /* three strokes and two gaps, as in a, e and s: the gaps alike */
  const five = 3 * n + 2 * Math.max(n, round((5 * s - 3 * n) / 2)), all = Math.max(round(7 * s), five + 2 * n); if (low) { part(1, 2, all - five); part(3, 7, five); } else part(1, 7, all);
  const base = 8 - lo, up = sum(h.slice(0, base)) + n * Math.max(0, base - h.length), out = { adv, x, wide: cols, ink, cols: edges(w), rows: edges(h, -up) };
  if (shapes.size > 4000) shapes.clear(); shapes.set(key, out); return out;
}
/** How wide a text is in the font's own pixels. */
export const wide = (text) => sum([...text].map((ch) => LETTERS[ch]?.[0] ?? 6));
/** A whole text: one path, y 0 = the line. null when the font lacks a letter. */
export function line(text, s, bold = 0) {
  const key = s + "|" + bold + "|" + text, had = texts.get(key); if (had !== undefined) return had;
  let at = 0, d = "", end = -99, n = 0; const least = Math.max(2, thick(s) - 1);
  for (const ch of text) {
    if (!LETTERS[ch]) { d = null; break; }
    const g = shape(ch, s), w = g.cols[g.cols.length - 1]; let x = at ? round((at + g.x) * s + (g.wide * s - w) / 2) : round(g.x * s); // in the middle of its true place; the first one flush, for a column of names
    if (w && s >= 2) x = Math.max(x, end + least); if (w) end = x + w; // and never against the letter before it
    d += trace(g.cols, g.rows, g.ink, x + (bold ? round((n++ * s) / 3) : 0), 0, bold); at += g.adv; // bolder letters stand a third of a font pixel further apart, whatever their strokes were rounded to: so the word grows without a jump
  }
  if (texts.size > 2000) texts.clear(); texts.set(key, d); return d;
}

/* ---- icons: '#' and '+' are two inks on one grid ---- */
const icons = new Map();
export function icon(rows, s) {
  const key = s + "|" + rows, had = icons.get(key); if (had) return had;
  const g = rows.split("/"), W = g[0].length, H = g.length, any = (c, r) => (g[r]?.[c] ?? ".") !== "." && c >= 0, n = Math.max(1, round(s));
  /* a line drawing keeps its strokes, as a letter does. A shape (gear, prism, X) keeps its proportions, and its two halves alike */
  const side = (k, ink, across) => {
    const kind = kinds(k, across, ink); if (kind.includes(2)) return edges(fit(kind, round(k * s), n));
    let same = true; for (let i = 0; i < k; i++) for (let p = 0; p < across; p++) if (ink(i, p) !== ink(k - 1 - i, p)) same = false;
    const all = same && k % 2 === 0 ? 2 * round((k * s) / 2) : round(k * s); return Array.from({ length: k + 1 }, (_, i) => (same && i > k / 2 ? all - round(((k - i) * all) / k) : round((i * all) / k)));
  };
  const w = side(W, any, H), h = side(H, (r, c) => any(c, r), W);
  const out = { w: w[W], h: h[H], n, d: { "#": trace(w, h, (c, r) => g[r]?.[c] === "#"), "+": trace(w, h, (c, r) => g[r]?.[c] === "+") } };
  if (icons.size > 400) icons.clear(); icons.set(key, out); return out;
}
/* ---- the wordmark: strokes of 3 across and 2 down */
function mark(path, s) {
  const key = "wm" + s, had = icons.get(key); if (had) return had;
  const on = Array.from({ length: 10 }, () => Array(64).fill(false)); for (const [, x, y, w, h] of path.matchAll(/M(\d+) (\d+)h(\d+)v(\d+)/g)) for (let r = 0; r < +h; r++) for (let c = 0; c < +w; c++) on[+y + r][+x + c] = true;
  const S = Math.max(3, round(3 * s)), T = Math.max(2, round(2 * s)), cut = (v, k) => edges(Array(k).fill(0)).map((_, i) => round((v * i) / k)), one = (v, k) => cut(v, k).slice(1).map((q, i) => q - cut(v, k)[i]);
  const free = round(10 * s) - 3 * T, a = Math.ceil(free / 2), rows = edges([...one(T, 2), ...one(a, 2), ...one(T, 2), ...one(free - a, 2), ...one(T, 2)]);
  let d = ""; for (let c = 0; c < 64; c++) {
    if (!on.some((r) => r[c])) continue; const c0 = c; while (on.some((r) => r[c + 1])) c++; const k = c - c0 + 1, W = Math.max(S, round(k * s)), wide = k === 3 ? one(S, 3) : k === 7 ? [...one(S, 3), Math.max(1, W - 2 * S), ...one(S, 3).reverse()] : [...one(S, 3), ...one(Math.max(1, W - S), k - 3)];
    d += trace(edges(wide), rows, (q, r) => on[r][c0 + q], round(c0 * s));
  }
  const out = { d, n: Math.max(1, round(s)) }; icons.set(key, out); return out;
}

/* ---- putting it on the page ---- */
const NS = "http://www.w3.org/2000/svg", MOVING = "#sheet";
const attr = (e, k, v) => { if (e.getAttribute(k) !== v) e.setAttribute(k, v); };
/** Everything in `scope`: su and fpx are the same unit here, in CSS px. Reads first, writes after. */
export function typeset(scope, su) {
  const doc = scope.ownerDocument, win = doc.defaultView, d = win.devicePixelRatio || 1, mc = doc.documentElement.dataset.font === "minecraft", put = [];
  const own = scope.closest?.(MOVING), slides = new Set([...(own ? [own] : []), ...scope.querySelectorAll(MOVING)].filter((c) => c.getAnimations?.().length)), rides = (e) => { if (!slides.size) return false; const c = e.closest(MOVING); return !!c && slides.has(c); };
  const range = doc.createRange?.(), of = (q) => (scope.matches?.(q) ? [scope, ...scope.querySelectorAll(q)] : scope.querySelectorAll(q));
  if (!range?.getClientRects) return;
  for (const e of of(".alist")) { // a list that scrolls starts on a whole pixel too. Written only when it changes: a write wakes the watcher below
    const q = e.getBoundingClientRect(), [mx, my] = (e.dataset.set || "0 0").split(" ").map(Number), L = (q.left - mx) * d, U = (q.top - my) * d, x = (round(L) - L) / d, y = (round(U) - U) / d;
    if (q.width && (!e.dataset.set || Math.abs(x - mx) > 0.02 || Math.abs(y - my) > 0.02)) { e.dataset.set = x + " " + y; e.style.position = "relative"; e.style.left = x + "px"; e.style.top = y + "px"; }
  }
  for (const e of of(".t")) {
    const t = e.firstChild, svg = e.querySelector(":scope>svg"), plain = () => { if (svg || e.classList.contains("px")) put.push(() => { svg?.remove(); e.classList.remove("px"); }); }; // back to the browser's own letters
    if (!mc || !t || t.nodeType !== 3 || [...e.childNodes].some((n) => n !== t && n !== svg)) { plain(); continue; }
    if (svg && rides(e)) continue; // it is only passing here: its place is right for where it is going
    range.selectNodeContents(t); const q = [...range.getClientRects()].filter((c) => c.width); // WebKit gives one for every word
    if (!q.length) { if (!svg) plain(); continue; }
    const s = round((+e.closest("[data-su]")?.dataset.su || su) * d * (e.classList.contains("x2") ? 2 : 1) * 1000) / 1000, path = q.some((c) => Math.abs(c.top - q[0].top) > 1) ? null : line(t.data, s, +e.closest("[data-bold]")?.dataset.bold || 0); if (path === null) { plain(); continue; } // more than one line, or a letter we do not have
    const b = e.getBoundingClientRect(), cs = b.height ? b : q[0], x = round(q[0].left * d + s / 2) / d - cs.left, bl = e.clientLeft || 0;
    /* the middle of the line: of the box when the box is the line, else of its first line (a box may be stretched) */
    let mid = b.top + b.height / 2; if (Math.abs(b.height - (9 * s) / d) > 1.01 / d) { const c = win.getComputedStyle(e), lh = c.display === "inline" ? NaN : parseFloat(c.lineHeight); mid = lh ? b.top + lh / 2 : q[0].top + q[0].height / 2; }
    const y = round(mid * d + 3.5 * s) / d - cs.top;
    put.push(() => {
      let v = svg; if (!v) { v = doc.createElementNS(NS, "svg"); v.setAttribute("aria-hidden", "true"); v.innerHTML = '<path class="s"/><path/>'; e.append(v); e.classList.add("px"); }
      const H = round(16 * d), side = H / d + "px"; attr(v, "viewBox", `0 ${-H} ${H} ${H}`); if (v.style.height !== side) for (const k of ["width", "height"]) v.style.setProperty(k, side, "important"); const left = x - bl + "px", top = y - H / d + "px"; /* the box stands on the line: under it, it would give a list something to scroll to */ if (v.style.left !== left) v.style.left = left; if (v.style.top !== top) v.style.top = top;
      const n = thick(s); attr(v.firstChild, "d", path); attr(v.lastChild, "d", path); attr(v.firstChild, "transform", `translate(${n} ${n})`);
    });
  }
  for (const e of of("svg[data-g],svg[data-wm]")) {
    const q = e.getBoundingClientRect(); if (!q.width || (rides(e) && e.dataset.set)) continue;
    const [mx, my] = (e.dataset.set || "0 0").split(" ").map(Number), wm = e.dataset.wm != null, W = +e.dataset.w, s = round(((q.width * d) / W) * 1000) / 1000, g = wm ? mark(e.dataset.wm, s) : icon(e.dataset.g, s);
    /* the box itself is moved onto a whole pixel: inside a box that stands between two, a browser softens every edge */
    const L = (q.left - mx) * d, U = (q.top - my) * d, x = (round(wm ? L : L + (q.width * d - g.w) / 2) - L) / d, y = (round(wm ? U : U + (q.height * d - g.h) / 2) - U) / d;
    put.push(() => {
      attr(e, "data-set", x + " " + y); attr(e, "viewBox", `0 0 ${q.width * d} ${q.height * d}`); attr(e, "preserveAspectRatio", "none");
      if (e.style.position !== "relative") e.style.position = "relative"; const left = x + "px", top = y + "px"; if (e.style.left !== left) e.style.left = left; if (e.style.top !== top) e.style.top = top;
      for (const p of e.children) { attr(p, "d", wm ? g.d : g.d[p.dataset.c || "#"]); attr(p, "transform", p.dataset.s ? `translate(${g.n} ${g.n})` : "translate(0 0)"); }
    });
  }
  for (const f of put) f();
}

/** Letters new texts as they come, before they are seen, and again whatever moves by a press. */
export function watchType(app, su) {
  const win = app.ownerDocument.defaultView, ours = (n) => n.nodeType === 1 && !!n.closest(".t>svg,svg[data-g],svg[data-wm]");
  let ask = 0; const again = () => { if (!ask) ask = win.requestAnimationFrame(() => { ask = 0; typeset(app, su()); }); };
  if (typeof win.MutationObserver === "function") new win.MutationObserver((list) => {
    const at = new Set(); for (const m of list) { const t = m.target.nodeType === 1 ? m.target : m.target.parentElement; if (!t || ours(t) || !t.isConnected) continue; if (m.type === "childList" && t.classList.contains("t") && [...m.addedNodes].every((n) => n.nodeName === "svg") && !m.removedNodes.length) continue; if (m.type === "attributes" && (t.classList.contains("t") || (m.attributeName === "style" && t.classList.contains("alist")))) continue; at.add(t); }
    if (at.size > 6) typeset(app, su()); else for (const t of at) typeset(t, su());
  }).observe(app, { subtree: true, childList: true, characterData: true, attributes: true, attributeFilter: ["class", "hidden", "aria-expanded", "aria-checked", "style"] });
  for (const type of ["pointerdown", "pointerup", "pointercancel", "keydown", "keyup", "blur"]) win.addEventListener(type, again, true); // on the window: a key may be let go anywhere
  app.addEventListener("transitionend", (e) => { if (e.target.matches?.(MOVING)) typeset(e.target, su()); });
}

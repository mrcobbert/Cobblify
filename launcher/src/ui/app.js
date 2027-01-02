/**
 * The home window's shell: the header, the Launch key, the gear with its update dot, the words over Launch, the settings
 * sheet, What's New, the release notes, keyboard and mouse. home.js says where home's pieces stand and draws the face
 * key and the accounts; scene.js is the picture.
 *
 * main.js owns the backend and hands it a model (ui/model.js) and the actions: play(), openPrism(), retrySetup(),
 * repairSetup(), setupPrism(), change(), refresh(), repairPref(), update(action), setOverlay(on), setAutoUpdate(on),
 * setDev(on), pickAccount(id), addAccount(), setMemory(gb), setFullScreen(on), copyReport().
 */
import { typeset, watchType, wide } from "./type.js";
import { BUTTONS, KEY, KEY_WHITE, TEXT, homeUnits, isTall, keyVars, medium, shade, wordmark } from "./kit.js";
import { ART, CL, T, esc, pix, pixSh, trimArt } from "./art.js";
import { channelOf, fmtDate, whatsNewItems, whatsNewNotes } from "./notes.js";
import NOTES from "../release-notes.json";
import { createScene } from "./scene.js";
import { createAccounts } from "./accounts.js";
import { createSequence, FAILS, STEPS } from "./launch.js";
import { memoryRow, memoryWords } from "./parts.js";
import createHome from "./home.js";
import "./parts.css";
import "./home.css";

export function createApp(app, actions) {
  const $ = (s, r = app) => r.querySelector(s);
  const doc = app.ownerDocument, win = doc.defaultView, root = doc.documentElement;
  const dpr = () => win.devicePixelRatio || 1;
  const suPx = () => parseFloat(win.getComputedStyle(app).getPropertyValue("--su")) || 2;
  const insetPx = () => parseFloat(win.getComputedStyle(root).getPropertyValue("--window-top-inset")) || 0;
  const isMC = () => root.dataset.font !== "modern";
  const reduced = () => !!win.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
  const accentHex = () => win.getComputedStyle(root).getPropertyValue("--acc").trim() || "#C0DCFF";

  let H = null, S = null, U = {}, G = null; // home, sheet and update models, and the game settings (null: no instance yet)
  let version = "", previous = null, devTag = false;
  let view = "home", active = true, sheetOpen = false, historyFromSheet = false, modal = null, histSel = NOTES[0]?.version ?? null;
  let sheetFocus = null, sheetFocusTimer = null;

  app.innerHTML = `<div id="home">
      <div class="hbar" data-tauri-drag-region="deep"><span class="wm"></span><span class="tag dev" id="pv" hidden>${T("Preview", "sh")}</span></div>
      <div class="pic"></div>
      <div class="why" id="why" role="status" aria-live="polite"></div>
      <div class="go" id="go"></div>
      <div class="ui" id="ui"></div>
      <button class="key gear" id="gear" data-act="settings" aria-haspopup="dialog" aria-controls="sheet" aria-expanded="false" aria-label="Settings" title="Settings">${pix(ART.gear, "var(--hi)")}<span class="gdot" aria-hidden="true" hidden></span></button>
      <p class="sr" id="said" role="status" aria-live="polite"></p></div>
    <div id="main" hidden></div><aside class="sheet" id="sheet" role="dialog" aria-label="Settings"></aside><div id="layer"></div><div class="tbar" data-tauri-drag-region aria-hidden="true"></div>`;
  const homeEl = $("#home"), uiEl = $("#ui"), goEl = $("#go"), gear = $("#gear"), whyEl = $("#why"), dotEl = $(".gdot"), wmEl = $(".hbar .wm"), pvEl = $("#pv");
  const scene = createScene($(".pic"));

  /* ================= home: what it reads (v) and may ask for (k) ================= */
  /* motion: one run at a time. A stopped tween never goes on, so half finished code after an await does nothing. */
  let runId = 0, stopRun = () => {};
  const tween = (ms, fn, ease = (t) => t) => new Promise((done) => {
    const id = runId;
    if (reduced() || doc.hidden || ms <= 0) { fn(1); done(); return; }
    let t0 = null;
    const tick = (now) => { if (id !== runId) return; t0 ??= now; const t = Math.min(1, (now - t0) / ms); fn(ease(t)); if (t < 1) win.requestAnimationFrame(tick); else done(); };
    fn(ease(0)); win.requestAnimationFrame(tick);
  });
  const people = createAccounts(doc, { pick: actions.pickAccount, onChange: () => refresh() });
  const v = { step: 0, failed: null };
  const k = {
    scene,
    /** Settings is still coming or going: be there now. */
    settle: () => { if (homeEl.dataset.go) { stop(); arrive(); } },
    /** Draw again, after its own state changed (a list opened). */
    paint: () => refresh(),
  };
  const home = createHome(k);

  /** Everything home reads. Lengths in su. */
  function look() {
    const su = suPx(), W = app.clientWidth / su, Ht = app.clientHeight / su, I = H?.island;
    Object.assign(v, {
      su, W, H: Ht, tall: isTall(app.clientWidth, app.clientHeight), bar: insetPx(), sheet: sheetOpen, wool: accentHex(),
      accounts: people.accounts, me: people.me, locked: people.locked, faces: people.accounts.length > 0 || H?.hero.act === "choose",
      loading: !H || H.loading, built: I ? I.built : 6, ghost: !!I?.ghost, bed: I ? I.bed : true,
      setup: !!H?.setup, blocked: !!H?.blocked, solo: !!I?.solo,
    });
    v.sheetW = Math.round(SHEET * sheetSu() * dpr()) / dpr() / su; // whole device px, so its words land where they were set while it slides
    return v;
  }

  /* ---------- drawing home ---------- */
  let moving = false, shown = { built: null, bed: null }, intro = false;
  const put = (el, x, y) => { el.style.left = `round(calc(${x}*var(--su)),var(--px))`; el.style.top = `round(calc(${y}*var(--su)),var(--px))`; }; // whole device px, where a browser draws a box anyway
  /** Gives a piece its own unit, u su: everything in it is measured in that, and lettered (type.js) in words su. put() then takes its place in that unit too. */
  const unit = (el, u, words = u) => { el.style.setProperty("--su", v.su * u + "px"); el.style.setProperty("--fpx", v.su * words + "px"); el.dataset.su = v.su * words; };
  const putKey = (el, x, y) => { unit(el, KEY, TEXT); put(el, x / KEY, y / KEY); };
  let L = null;
  function refresh({ slide = 0 } = {}) {
    if (!H || view !== "home" || !active) return;
    look(); L = home.layout(v);
    putKey(goEl, L.launch.x, L.launch.y); goEl.style.width = `calc(${L.launch.w / KEY}*var(--su))`;
    putKey(gear, L.gear.x, L.gear.y);
    putKey(whyEl, L.why.x, L.why.y);
    /* the top line: beside the Mac window's buttons, in the usual window in the middle of their bar; else in the corner */
    const x = v.bar ? BUTTONS / v.su / TEXT + 20 / 3 : 11 / TEXT, y = (v.bar ? v.bar / 4 : 11) / TEXT - 5;
    for (const el of [wmEl, pvEl]) unit(el, TEXT);
    put(wmEl, x, y); put(pvEl, x + 67, y - 1);
    placeSheet();
    drawKeys();
    pvEl.hidden = !devTag;
    scene.size(app.clientWidth, app.clientHeight);
    if (moving) return; // a step is being played: its own end draws
    if (v.loading) { scene.set({ world: null }); return; }
    paintPicture(L, slide);
  }
  /* settings: the right edge of any window, from top to bottom, no wider than its longest row (the user, 2026-12-29). What is in it has a unit of its own */
  const SHEET = 152, sheetSu = () => suPx() * TEXT;
  function placeSheet() { const el = $("#sheet"); unit(el, TEXT); el.style.width = v.sheetW * v.su + "px"; }
  function paintPicture(L, slide) {
    const pic = home.paint(v), was = scene.cam;
    const world = { built: v.built, stuck: v.ghost, wool: v.wool, bed: v.bed, ...pic.world };
    scene.set({ world, ...(slide && !reduced() && String(scene.cam) !== String(L.cam) ? {} : { cam: L.cam }) });
    drawUi(pic.ui);
    if (slide && !reduced() && String(was) !== String(L.cam)) slideCam(was, L.cam, slide);
    landed();
  }
  /* parts that land because setup got on, and the bed that ends it */
  function landed() {
    const s = shown; shown = { built: v.built, bed: v.bed, stuck: v.ghost };
    if (reduced() || s.built == null || intro) return;
    const bed = v.bed && !s.bed;
    if (v.built > s.built || bed || (v.ghost && !s.stuck)) scene.build(Math.min(s.built, v.built), v.built, { bed });
  }
  /* Settings comes and goes in one move with home (parts.css has the times of the keys, app.css the sheet's). Opening: the keys drop first and the island glides in over them. Closing:
     the island leaves first and the keys rise after it. So they never cross. glide(a) is the style sheet's cubic-bezier(a,0,0,1) */
  const glide = (a) => (x) => { let lo = 0, hi = 1; for (let i = 0; i < 20; i++) { const s = (lo + hi) / 2; if (3 * a * s * (1 - s) ** 2 + s ** 3 < x) lo = s; else hi = s; } return x >= 1 ? 1 : lo * lo * (3 - 2 * lo); };
  const SOFT = glide(0.2), LATE = glide(0.4);
  function slideCam(from, to, dir) { play(() => tween(dir > 0 ? 360 : 280, (t) => scene.set({ cam: to.map((v, i) => from[i] + (v - from[i]) * t) }), dir > 0 ? LATE : SOFT)); }
  let goTimer = 0;
  function travel(way) { if (reduced()) return; homeEl.dataset.go = way; win.clearTimeout(goTimer); goTimer = win.setTimeout(arrive, 400); }
  /** The keys are where they belong: at the end of the move, or at once when the window or home changes on the way. Letters set on the way get their pixels again. */
  function arrive() { if (!homeEl.dataset.go) return; win.clearTimeout(goTimer); homeEl.dataset.go = "there"; void homeEl.offsetWidth; delete homeEl.dataset.go; nudge(homeEl); } // "there" stops what still runs: a move under way outlives the rule that began it

  /** Plays one piece of motion: whatever ran before stops, and the still picture is drawn again after it. */
  function play(fn) {
    stop(); const id = runId; moving = true;
    const ended = new Promise((r) => { stopRun = r; });
    let p; try { p = fn(); } catch (e) { moving = false; throw e; }
    return Promise.race([Promise.resolve(p), ended]).then(() => { if (id === runId) { moving = false; refresh(); } });
  }
  function stop() { runId++; moving = false; stopRun(); stopRun = () => {}; }

  /* home's own pieces: the face key and the list. Same id, same element, so focus and clicks survive */
  const uis = new Map();
  function drawUi(list) {
    const keep = new Set();
    for (const u of list) {
      keep.add(u.id);
      let e = uis.get(u.id);
      if (!e) { const el = doc.createElement("div"); el.className = "piece"; uiEl.appendChild(el); uis.set(u.id, (e = { el, html: null })); }
      if (e.html !== u.html) {
        const f = e.el.contains(doc.activeElement) ? doc.activeElement.dataset : null;
        e.el.innerHTML = u.html; e.html = u.html;
        if (f?.act) [...e.el.querySelectorAll("[data-act]")].find((b) => b.dataset.act === f.act && b.dataset.id === f.id)?.focus({ preventScroll: true });
        nudge(e.el);
      }
      putKey(e.el, u.x, u.y);
    }
    for (const [id, e] of uis) if (!keep.has(id)) { e.el.remove(); uis.delete(id); }
  }

  /* ---------- launching ---------- */
  /* home again: everything is in its place at once, face key and all */
  const goBack = () => { people.lock(false); stop(); refresh(); };
  let fill = 0, fillRun = 0, keySig = "", copied = "", copiedTimer = 0;
  const seq = createSequence({
    onStep(n) {
      const was = v.step; v.step = n; v.failed = null; people.lock(true);
      const to = STEPS[n].pct, from = was ? STEPS[was].pct : 0, id = ++fillRun, ms = reduced() ? 0 : 240;
      drawKeys();
      const fillTo = new Promise((r) => {
        const t0 = performance.now();
        const tick = () => { if (id !== fillRun) return r(); const t = ms ? Math.min(1, (performance.now() - t0) / ms) : 1; setFill(from + (to - from) * t); if (t < 1) win.requestAnimationFrame(tick); else r(); };
        tick();
      });
      return Promise.all([fillTo, refresh()]);
    },
    onFail(kind) { v.failed = kind; goBack(); },
    onReset() { fillRun++; v.step = 0; v.failed = null; fill = 0; goBack(); },
  });
  function setFill(p) {
    fill = p;
    const el = goEl.querySelector(".prog"); if (!el) return;
    const su = suPx() * KEY, w = el.clientWidth, px = Math.min(w, Math.round((p / 100) * w / su) * su);
    el.style.setProperty("--pw", px + "px");
  }

  /* The ink on the white key: dark, and a second one for the prism's lit side. */
  const okL = (hex) => { const n = parseInt(hex.slice(1), 16), f = (c) => { c /= 255; return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4; }; return Math.cbrt(0.2126 * f((n >> 16) & 255) + 0.7152 * f((n >> 8) & 255) + 0.0722 * f(n & 255)); };
  function heroInk() {
    const on = keyVars()["--key-on"].toUpperCase(), light = on !== "#121212";
    const ink2 = shade(KEY_WHITE, (okL(on) - okL(KEY_WHITE)) / 2, light ? 0.9 : 0.8).toUpperCase();
    return `--ink:${on};--ink2:${ink2};--ink-sh:transparent;--ink2-sh:transparent`;
  }
  function keyHTML() {
    const h = H.hero, ink = heroInk(), prog = (label, pct) => `<button class="key acc hero prog static" style="${ink}" aria-disabled="true" aria-label="${esc(label)}, ${pct} percent">
      <span class="fill"></span><span class="lab">${T(label)}</span><span class="lab on" aria-hidden="true">${T(label)}</span></button>`;
    if (v.step && !v.failed) {
      return prog(h.hold && v.step === 1 ? h.label : STEPS[v.step].label, STEPS[v.step].pct);
    }
    if (h.kind === "prog") return prog(h.label, h.pct);
    if (h.kind === "wait") return `<div class="hero plate" role="status">${T(h.label, "sh")}</div>`;
    if (h.kind === "play") return `<button class="key acc hero play" style="${ink}" data-act="play" aria-label="Launch Cobblify in ${esc(CL.prism.name)}"><span class="pi">${pixSh(trimArt(CL.prism.art), "var(--ink)", "var(--ink2)", "var(--ink-sh)", "var(--ink2-sh)", 1.2)}</span><span class="pls">${T("Launch")}</span></button>`;
    return `<button class="key acc hero" style="${ink}" data-act="${h.act}"${h.action ? ` data-action="${h.action}"` : ""}>${T(h.label)}</button>`;
  }
  /* Launch's words are Medium. The longest (an update's number) are smaller, so that they stay on the key */
  function sizeWords() {
    const text = goEl.querySelector(".t")?.firstChild?.data ?? "", size = Math.min(TEXT, (L.launch.w - 4) / (wide(text) + text.length / 3)), s = size * v.su * dpr();
    unit(goEl, KEY, size); goEl.dataset.bold = medium(s); goEl.style.setProperty("--bold", s / 3); // --bold: how much further apart the letters stand, in screen pixels
  }
  function drawKeys() {
    if (!H || !L) return;
    const html = keyHTML(), focus = goEl.contains(doc.activeElement);
    if (html !== keySig) { goEl.innerHTML = keySig = html; sizeWords(); nudge(goEl); if (focus) $("button", goEl)?.focus({ preventScroll: true }); }
    sizeWords();
    const running = v.step && !v.failed;
    if (!running && H.hero.kind === "prog") setFill(H.hero.pct); else if (running) setFill(H.hero.hold && v.step === 1 && H.hero.pct > fill ? H.hero.pct : fill);
    const f = v.failed ? FAILS[v.failed] : null, r = f || (running ? null : H.reason);
    const why = r ? `<span class="ntag flat">${T(r.text, "sh")}</span>${f?.report ? `<button class="key" data-act="copy">${T(copied || "Copy report", "sh")}</button>` : ""}` : "";
    if (whyEl.dataset.h !== why) { whyEl.innerHTML = why; whyEl.dataset.h = why; nudge(whyEl); }
    /* an update waiting for a restart is a dot on the gear and Restart in Settings, nowhere else (0.20.0; the user, 2026-12-29) */
    const ready = U.state === "ready"; dotEl.hidden = !ready; gear.setAttribute("aria-label", ready ? "Settings, an update is ready" : "Settings");
    $("#said").textContent = running ? STEPS[v.step].label : H.said || "";
  }
  function drawHeader() {
    wmEl.innerHTML = wordmark(2, { font: isMC() ? "minecraft" : "modern", any: true }, 1).replace(/width="[^"]*" height="[^"]*"/, 'style="width:calc(64*var(--su));height:calc(11*var(--su))"');
    pvEl.hidden = !devTag; if (devTag) nudge(pvEl);
  }

  /* ---------- release history: a version list beside one reading column ---------- */
  const historyHead = () => `<header class="hdr" data-tauri-drag-region="deep"><button class="key back" data-act="back" aria-label="Back">${pix(ART.back, "var(--hi)")}</button>${T("Release notes", "sh")}<span class="grow"></span></header>`;
  function historyHTML() {
    const rows = NOTES.map((n) => `<button class="row${n.version === histSel ? " sel" : ""}" data-act="jump" data-v="${esc(n.version)}"><span class="txt">${T(n.version, "sh")}${T(fmtDate(n.date, true), "mid")}</span></button>`).join("");
    const rels = NOTES.map((n) => `<article class="rel" id="rel-${n.version.replace(/\./g, "_")}">
      <div class="rel-h">${T(n.version, "sh nm")}<span class="tag${n.channel === "dev" ? " dev" : ""}">${T(n.channel === "dev" ? "Preview" : "Stable")}</span>${T(fmtDate(n.date), "mid")}</div>
      ${n.sections.map(([h, items]) => `<h4>${T(h)}</h4><ul>${items.map((i) => `<li>${esc(i)}</li>`).join("")}</ul>`).join("")}</article>`).join("");
    return `<div class="body"><aside class="master hist-list" aria-label="Releases"><div class="mh">${T(`Releases (${NOTES.length})`, "sh")}</div><div class="div"></div>${rows}</aside>
      <div class="reading" id="reading"><div class="rcol">${rels}</div></div></div>`;
  }

  /* ---------- settings sheet (the in-game RShift sheet) ---------- */
  const row = (id, label, ctl) => `<div class="srow" data-row="${id}"><div class="lbl">${T(label, "sh")}</div><div class="ctl">${ctl}</div></div>`;
  const tog = (key, label, st) => `<button class="tog" role="switch" aria-checked="${!!st.on}" aria-label="${esc(label)}" data-act="tog" data-key="${key}"${st.disabled ? " disabled" : ""}><span class="tf"></span><span class="ti">${pix(["#", "#", "#", "#", "#", "#"], "var(--acc-on)")}</span><span class="to">${pix(["#####", "#...#", "#...#", "#...#", "#...#", "#####"], "var(--lo)")}</span><span class="tk"></span></button>`;
  const keyBtn = (b) => `<button class="key" data-act="${b.act}"${b.action ? ` data-action="${esc(b.action)}"` : ""}${b.disabled ? " disabled" : ""}>${T(b.label, "sh")}</button>`;
  /* every setting is one line (the user, 2026-12-29). In su: what a row holds, and what its keys take of it with the gap before each */
  const ROOM = SHEET - 22, keysWide = (keys) => keys.reduce((n, k) => n + wide(k.label) + 13 + 4, 2);
  /** The version row's words: all of them where they fit; else without what its key says already; else without the name; else the news alone. */
  function versionWords({ label, word, key }) {
    const number = label.replace(/^Cobblify /, ""), room = ROOM - (key ? keysWide([key]) : 0), said = word === "ready" || word === "Up to date";
    return [[label, word], ...(said ? [[label, ""]] : []), [number, word], [said ? number : word, ""]].find(([a, b]) => wide(a) + (b ? 5 + wide(b) : 0) <= room) ?? [number, ""];
  }
  function sheetRows() {
    const s = S, [name, word] = versionWords(s.version), sec = (...rows) => `<section class="sec">${rows.join("")}</section>`;
    const verRow = `<div class="srow" data-row="version"><div class="lbl"><button class="t sh version-link" data-act="history" title="Release notes" aria-label="${esc(s.version.label)}, release notes">${esc(name)}</button>${word ? `<span class="t mid st">${esc(word)}</span>` : ""}</div><div class="ctl">${s.version.key ? keyBtn(s.version.key) : ""}</div></div>`;
    const prism = s.prism ? (s.prism.act === "sheet-setup" ? [s.prism] : [{ label: "Open", act: "open-prism" }, s.prism]) : [];
    return `${sec(G ? row("full", "Full screen", tog("full", "Full screen", { on: G.fullScreen, disabled: s.locked })) : "", row("overlay", "External Overlay", tog("overlay", "External Overlay", s.overlay)))}
      ${sec(row("auto", "Auto-update", tog("auto", "Auto-update", s.autoUpdate)), row("dev", "Preview updates", tog("dev", "Preview updates", s.dev)), verRow)}
      ${sec(row("prism", wide(CL.prism.name) + keysWide(prism) <= ROOM ? CL.prism.name : CL.prism.short, prism.map(keyBtn).join("")))}
      ${G ? sec(memoryRow(G.memory, s.locked)) : ""}
      <p class="read disclaim">Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.</p>`;
  }
  function sheetHTML() {
    return `<div class="sh-hdr" data-tauri-drag-region="deep">${T("Settings", "sh nm")}<span class="grow"></span><button class="key xkey" data-act="close" aria-label="Close settings">${pix(ART.x, "var(--hi)")}</button></div><div class="sh-body">${sheetRows()}</div>`;
  }
  /* the rows share the height over the legal line: first they grow themselves, from 20 to 34 su, then the room between their groups does */
  function fitSheet() {
    const body = $("#sheet .sh-body"); if (!body) return;
    look(); placeSheet();
    const su = sheetSu();
    /* in the other font a row can still be too long: then it takes a second line */
    for (const r of body.querySelectorAll('[data-row=version],[data-row=prism]')) {
      r.classList.remove("stack"); const long = (s, gap) => [...r.querySelector(s).children].reduce((n, e) => n + e.offsetWidth + gap * su, -gap * su);
      r.classList.toggle("stack", long(".lbl", 5) + 4 * su + long(".ctl", 4) > r.clientWidth); // the 6 su between them may be 4
    }
    const rows = body.querySelectorAll(".srow").length, gaps = 2 * body.querySelectorAll(".sec").length, more = (G ? 12 : 0) + 14 * body.querySelectorAll(".stack").length; // the slider's own line, and a second line
    const free = Math.floor((body.clientHeight - body.querySelector(".disclaim").offsetHeight) / su) - more - 4, high = Math.max(20, Math.min(34, Math.floor((free - 4 * gaps) / rows)));
    for (const [k, n] of [["--row", high], ["--gap", Math.max(1, Math.floor((2 * (free - high * rows)) / gaps) / 2)], ["--under", high > 25 ? 4 : 1]]) body.style.setProperty(k, n);
  }
  /* memory: whole GB, by dragging, by the arrow keys and by pressing the mark. It is stored when the hand lets go */
  let held = false;
  function showMemory(gb, m = G.memory) {
    const sl = $("#sheet .slider"); if (!sl) return;
    const at = Math.max(m.min, Math.min(m.max, gb)); sl.style.setProperty("--i", at - m.min);
    const kn = sl.querySelector(".sknob"); kn.setAttribute("aria-valuenow", at); kn.setAttribute("aria-valuetext", gb + " GB");
    const words = $("#sheet [data-gb].t"), said = memoryWords(gb, m.total); if (words.firstChild.data !== said) words.textContent = said;
  }
  const inRange = (gb) => Math.max(G.memory.min, Math.min(G.memory.max, Math.round(gb)));
  const chooseMemory = (gb) => { gb = inRange(gb); showMemory(gb); if (gb !== G.memory.gb) actions.setMemory(gb); };
  $("#sheet").addEventListener("pointerdown", (e) => {
    const sl = e.target.closest(".slider"); if (!sl || !G || S?.locked || e.button || e.target.closest(".smark")) return;
    const { min, max } = G.memory, tr = sl.querySelector(".strack").getBoundingClientRect(), half = 7 * sheetSu();
    const at = (x) => inRange(min + ((x - tr.left - half) / (tr.width - 2 * half)) * (max - min));
    let gb = at(e.clientX); const kn = sl.querySelector(".sknob"); e.preventDefault(); kn.focus({ preventScroll: true }); showMemory(gb); held = true; sl.classList.add("held");
    const move = (ev) => showMemory((gb = at(ev.clientX))), up = (ev) => {
      for (const [type, fn] of [["pointermove", move], ["pointerup", up], ["pointercancel", up]]) win.removeEventListener(type, fn);
      held = false; sl.classList.remove("held");
      if (ev.type === "pointerup" && !S?.locked) chooseMemory(gb); else showMemory(G.memory.gb);
    };
    for (const [type, fn] of [["pointermove", move], ["pointerup", up], ["pointercancel", up]]) win.addEventListener(type, fn);
  });
  $("#sheet").addEventListener("keydown", (e) => {
    if (!e.target.classList?.contains("sknob") || !G || S?.locked) return;
    const d = { ArrowRight: 1, ArrowUp: 1, ArrowLeft: -1, ArrowDown: -1, PageUp: 2, PageDown: -2, Home: -99, End: 99 }[e.key];
    if (d) { e.preventDefault(); e.stopPropagation(); chooseMemory(inRange(G.memory.gb) + d); }
  });
  /* settings change in place: a switch keeps its element (and its 90 ms motion) when only its state changed */
  function patchSheet() {
    const sh = $("#sheet"), body = sh.querySelector(".sh-body");
    if (!body) { sh.innerHTML = sheetHTML(); nudge(sh); return; }
    const tmp = doc.createElement("div");
    tmp.innerHTML = sheetRows();
    if (sheetFocus && doc.activeElement !== doc.body) sheetFocus = null;
    const same = tmp.querySelectorAll("[data-row]").length === body.querySelectorAll("[data-row]").length
      && [...tmp.querySelectorAll("[data-row]")].every((r, i) => r.dataset.row === body.querySelectorAll("[data-row]")[i].dataset.row);
    if (!same) {
      const f = doc.activeElement && body.contains(doc.activeElement) ? doc.activeElement.dataset.key || doc.activeElement.dataset.act : null;
      body.innerHTML = tmp.innerHTML;
      if (f) body.querySelector(`[data-key="${f}"],[data-act="${f}"]`)?.focus({ preventScroll: true });
    } else {
      tmp.querySelectorAll("[data-row]").forEach((r) => {
        const old = body.querySelector(`[data-row="${r.dataset.row}"]`);
        if (r.dataset.row === "memory") { // the slider keeps its element, and a hand on it
          const now = old.querySelector(".slider"), next = r.querySelector(".slider");
          now.classList.toggle("off", !!S.locked); now.toggleAttribute("inert", !!S.locked);
          if (now.dataset.max !== next.dataset.max || now.dataset.total !== next.dataset.total) old.innerHTML = r.innerHTML; else if (!held) showMemory(G.memory.gb);
          return;
        }
        const nt = r.querySelector(".tog"), ot = old.querySelector(".tog");
        if (nt && ot) {
          ot.setAttribute("aria-checked", nt.getAttribute("aria-checked"));
          ot.disabled = nt.disabled;
        } else if (old.innerHTML !== r.innerHTML) {
          const focusedAction = old.contains(doc.activeElement) ? doc.activeElement.dataset.act
            : sheetFocus?.row === r.dataset.row ? sheetFocus.act : null;
          old.innerHTML = r.innerHTML;
          if (focusedAction) {
            const key = old.querySelector(`[data-act="${focusedAction}"]`) || old.querySelector("button");
            sheetFocus = key?.disabled ? { row: r.dataset.row, act: focusedAction } : null;
            key?.focus({ preventScroll: true });
          }
        }
      });
    }
    fitSheet(); nudge(sh);
  }
  function cancelSheetFocus() {
    win.clearTimeout(sheetFocusTimer);
    sheetFocusTimer = null;
  }
  // Record interaction when it happens. A setting can disable its focused
  // switch while saving, leaving body focused before the opening timer runs.
  for (const event of ["focusin", "pointerdown", "click"]) {
    $("#sheet").addEventListener(event, cancelSheetFocus);
  }
  function openSheet() {
    cancelSheetFocus();
    const opener = doc.activeElement;
    sheetFocus = null; sheetOpen = true;
    gear.setAttribute("aria-expanded", "true");
    const sh = $("#sheet");
    sh.innerHTML = sheetHTML();
    fitSheet(); void sh.offsetWidth;
    travel("in"); sh.classList.add("open");
    nudge(sh);
    refresh({ slide: 1 });
    sheetFocusTimer = win.setTimeout(() => {
      sheetFocusTimer = null;
      if (active && sheetOpen && !modal && view === "home" && (doc.activeElement === opener || doc.activeElement === doc.body)) $("#sheet .xkey")?.focus({ preventScroll: true });
    }, 150);
  }
  /* quiet: the sheet closes for one of its own actions (Set up, Repair), which then runs */
  function closeSheet({ quiet = false } = {}) {
    cancelSheetFocus();
    if (!sheetOpen) return;
    sheetOpen = false; sheetFocus = null;
    gear.setAttribute("aria-expanded", "false");
    travel("out"); $("#sheet").classList.remove("open");
    refresh({ slide: -1 });
    if (!quiet) gear.focus({ preventScroll: true });
  }
  function backFromHistory() {
    view = "home"; render();
    if (historyFromSheet) { historyFromSheet = false; openSheet(); } else gear.focus({ preventScroll: true });
  }

  /* ---------- What's New: Ore's update pop-up ---------- */
  function modalHTML() {
    if (modal !== "whatsnew") return "";
    const list = whatsNewNotes(NOTES, version, previous);
    if (!list.length) return "";
    const n = list[0];
    const title = `What's new in ${n.version}`;
    return `<div class="scrim" data-act="close-modal"></div>
      <div class="modal" role="dialog" aria-modal="true" aria-label="${esc(title)}" data-center>
        <div class="sh-hdr">${T(title, "sh nm")}<span class="grow"></span><button class="key xkey" data-act="close-modal" aria-label="Close">${pix(ART.x, "var(--hi)")}</button></div>
        <div class="wn">${T(`${fmtDate(n.date)} · ${channelOf(version)}`, "mid")}<ul>${list.flatMap(whatsNewItems).map((i) => `<li>${esc(i)}</li>`).join("")}</ul>
          <button class="lnk" data-act="history">${T("All release notes")}</button></div>
        <div class="mfoot-band"><button class="key acc" data-act="close-modal">${T("Continue")}</button></div>
      </div>`;
  }
  function openWhatsNew() {
    if (!whatsNewNotes(NOTES, version, previous).length) return;
    closeSheet({ quiet: true });
    modal = "whatsnew";
    render();
  }
  function closeModal() {
    modal = null;
    $("#layer").innerHTML = ""; $("#layer").dataset.h = "";
    syncModalBackground();
    ($("button.hero:not([aria-disabled])") || gear)?.focus({ preventScroll: true });
  }

  /* ---------- render ---------- */
  const modalButtons = () => [...app.querySelectorAll(".modal button:not(:disabled)")];
  function syncModalBackground() {
    for (const el of app.querySelectorAll("#home,#main,#sheet")) {
      el.toggleAttribute("inert", !!modal);
    }
  }
  function ensureModalFocus() {
    if (active && modal && !$(".modal")?.contains(doc.activeElement)) {
      $(".modal .mfoot-band .key")?.focus({ preventScroll: true });
    }
  }
  doc.addEventListener("focusin", ensureModalFocus);
  let histUp = false;
  function render() {
    if (!H) return;
    look(); app.classList.toggle("tall", v.tall); app.classList.toggle("thin", v.tall && v.W < 320); // thin: narrower than any window was before there was a tall layout
    const hist = view === "history", m = $("#main");
    homeEl.hidden = hist; m.hidden = !hist;
    if (hist && !histUp) m.innerHTML = historyHead() + historyHTML();
    if (!hist) m.innerHTML = "";
    histUp = hist;
    const mh = modalHTML(), layer = $("#layer");
    if (layer.dataset.h !== mh) { layer.innerHTML = mh; layer.dataset.h = mh; }
    syncModalBackground();
    for (const el of [m, layer]) unit(el, TEXT); // the release notes and What's New are read as settings are, so they have its unit
    if (sheetOpen && S) patchSheet();
    drawHeader();
    after();
    ensureModalFocus();
  }
  function after() {
    app.style.setProperty("--acc-tsh", win.getComputedStyle(root).getPropertyValue("--acc-on").trim().toUpperCase() === "#EDEDED" ? "#3B3B3B" : "transparent");
    refresh(); centerAll(); if (sheetOpen) fitSheet(); nudge();
  }
  function centerAll() {
    /* under the line with the name: the title bar on the Mac, and in a tall window, where a pop-up is nearly as wide, the corner as well */
    const d = dpr(), top = (insetPx() * suPx()) / 2 || (isTall(app.clientWidth, app.clientHeight) ? 16 * suPx() : 0); app.style.setProperty("--pop-top", top + "px");
    app.querySelectorAll("[data-center]").forEach((el) => {
      const p = el.offsetParent || app;
      el.style.left = Math.round(((p.clientWidth - el.offsetWidth) / 2) * d) / d + "px";
      el.style.top = Math.max(0, Math.round((top + (p.clientHeight - top - el.offsetHeight) / 2) * d) / d) + "px";
    });
  }
  /** Every text and icon in it on the screen's own pixels (type.js). */
  const nudge = (scope = app) => typeset(scope, suPx());
  watchType(app, suPx);

  /* ---------- opening: the parts land, then the bed; any click or key ends it and still counts ---------- */
  async function playIntro() {
    if (!H || H.loading || H.setup || !active || view !== "home" || doc.hidden || reduced()) return;
    intro = true; homeEl.classList.add("intro");
    await scene.build(0, 6, { opening: true, bed: v.bed });
    intro = false; homeEl.classList.remove("intro"); refresh();
  }
  for (const ev of ["pointerdown", "wheel"]) app.addEventListener(ev, () => scene.finish(), { capture: true, passive: true });
  doc.addEventListener("keydown", (e) => { if (e.key === "Tab" && !e.metaKey && !e.altKey && !e.ctrlKey) root.dataset.tab = ""; scene.finish(); }, true); // app.css; the mouse ends it
  doc.addEventListener("pointerdown", () => { delete root.dataset.tab; }, true);
  win.addEventListener("blur", () => scene.finish());

  /* ---------- mouse on the picture ---------- */
  const onPicture = (t) => scene.canvas.contains(t) || t === homeEl || t === uiEl || t.classList?.contains("hbar") || t.classList?.contains("pic");
  homeEl.addEventListener("click", (e) => { if (onPicture(e.target)) home.outside(); });

  async function copyReport() {
    const say = (word) => { copied = word; win.clearTimeout(copiedTimer); copiedTimer = win.setTimeout(() => { copied = ""; drawKeys(); }, 2200); drawKeys(); };
    try { await actions.copyReport(); say("Copied"); } catch { say("Not copied"); }
  }

  /* ---------- interactions ---------- */
  app.addEventListener("click", (e) => {
    if (!active) return;
    const b = e.target.closest("[data-act]");
    if (!b || !app.contains(b) || b.disabled || b.getAttribute("aria-disabled") === "true") return;
    if (modal && !b.closest(".modal,.scrim")) return;
    const a = b.dataset.act;
    if (a === "play") actions.play();
    else if (a === "choose") home.choose();
    else if (a === "pick") { home.chosen(); people.pick(b.dataset.id); }
    else if (a === "add") actions.addAccount();
    else if (a === "copy") copyReport();
    else if (a === "mem-mark") chooseMemory(+b.dataset.gb);
    else if (a === "open-prism") actions.openPrism();
    else if (a === "retry-setup") actions.retrySetup();
    else if (a === "repair-setup") actions.repairSetup();
    else if (a === "setup-prism") actions.setupPrism();
    else if (a === "refresh") actions.refresh();
    else if (a === "repair-pref") actions.repairPref();
    else if (a === "update") actions.update(b.dataset.action || H.hero.action);
    else if (a === "settings") (sheetOpen ? closeSheet : openSheet)();
    else if (a === "close") closeSheet();
    else if (a === "history") { historyFromSheet = sheetOpen; modal = null; closeSheet({ quiet: true }); view = "history"; render(); $('.hdr [data-act="back"]')?.focus({ preventScroll: true }); }
    else if (a === "back") backFromHistory();
    else if (a === "jump") {
      histSel = b.dataset.v;
      app.querySelectorAll(".hist-list .row").forEach((r) => r.classList.toggle("sel", r.dataset.v === histSel));
      const el = $("#rel-" + histSel.replace(/\./g, "_"));
      if (el) $("#reading").scrollTo?.({ top: el.offsetTop - 12 * sheetSu() });
      nudge();
    }
    else if (a === "close-modal") closeModal();
    else if (a === "tog") {
      const on = b.getAttribute("aria-checked") !== "true";
      b.setAttribute("aria-checked", String(on));
      ({ full: actions.setFullScreen, overlay: actions.setOverlay, auto: actions.setAutoUpdate, dev: actions.setDev })[b.dataset.key]?.(on);
    }
    else if (a === "sheet-setup") { closeSheet({ quiet: true }); actions.setupPrism(); }
    else if (a === "sheet-change") { closeSheet({ quiet: true }); actions.change(); }
  });
  doc.addEventListener("keydown", (e) => {
    if (!active) return;
    if (modal && e.key === "Tab") {
      const buttons = modalButtons(), index = buttons.indexOf(doc.activeElement);
      e.preventDefault();
      buttons[index < 0 ? (e.shiftKey ? buttons.length - 1 : 0) : (index + (e.shiftKey ? -1 : 1) + buttons.length) % buttons.length]?.focus({ preventScroll: true });
      return;
    }
    const free = !sheetOpen && !modal && view === "home" && !H?.setup;
    if (e.key === "Escape") {
      if (modal) closeModal();
      else if (sheetOpen) { if (!home.outside()) closeSheet(); } // the accounts first, where they are open beside it
      else if (view === "history") backFromHistory();
      else home.outside();
    } else if (e.key === "Enter" && free && !e.repeat && !e.target.closest?.("button")) {
      goEl.querySelector("button.hero:not([aria-disabled])")?.click();
    } else if ((e.key === "ArrowLeft" || e.key === "ArrowRight") && free && !e.metaKey && !e.ctrlKey && !e.altKey) {
      const d = e.key === "ArrowRight" ? 1 : -1;
      if (!home.arrow(d) && v.faces && !H?.blocked) people.step(d);
    }
  });
  let lastSize = "";
  const relayout = () => { homeUnits(win); if (!active || !H) return; const s = app.clientWidth + "x" + app.clientHeight + "x" + insetPx(); if (s === lastSize) return; lastSize = s; if (moving) stop(); arrive(); render(); };
  win.addEventListener("resize", relayout); // before the frame is drawn; the observer below is for a change of the box alone
  doc.addEventListener("cobblify:window-chrome", relayout);
  if (typeof win.ResizeObserver === "function") new win.ResizeObserver(() => { relayout(); }).observe(app);
  if (doc.fonts?.load) {
    Promise.all(["9px Minecraft", "18px Minecraft", "400 16px Inter", "500 16px Inter", "600 16px Inter"].map((f) => doc.fonts.load(f).catch(() => null))).then(() => { if (active && H) render(); });
    doc.fonts.addEventListener?.("loadingdone", () => { if (active && H) after(); });
  }
  doc.addEventListener("cobblify:units", () => { if (H) { keySig = ""; render(); } });
  doc.addEventListener("cobblify:theme", () => { if (H) render(); });

  const api = {
    /** Re-render from a new model. */
    update({ home: h, sheet, version: ver, dev, update: u, people: p, game: g }) {
      H = h; S = sheet; U = u || U; G = g ?? null; version = ver ?? version; devTag = !!dev;
      people.set(p ?? null);
      render();
      if (H.launching) { if (v.failed) seq.reset(); seq.reach(H.hero.step || 1); }
      else if (H.failed) { if (seq.step) seq.fail(H.failed); }
      else if (seq.step) seq.reset();
    },
    closeOverlays() { closeSheet({ quiet: true }); },
    buildEnd: () => (reduced() ? 0 : scene.left()),
    /** Answers once the picture is there, so the window never flashes in half-drawn. */
    firstFrame: () => scene.firstFrame(),
    setActive(on) {
      active = !!on;
      if (!active) cancelSheetFocus();
      app.hidden = !active;
      if (active && H) render();
    },
    /** The opening. Answers whether it played: only a ready home plays it. */
    open(info) {
      if (H?.hero?.kind !== "play" || !active || view !== "home" || doc.hidden) return false;
      previous = info?.previous ?? null;
      const next = info?.updated ? openWhatsNew : () => {};
      playIntro().then(next, next);
      return true;
    },
  };
  return api;
}

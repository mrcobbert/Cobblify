import test from "node:test";
import assert from "node:assert/strict";
import { JSDOM } from "jsdom";
import { readFileSync } from "node:fs";

import { TEXT, accentVars, contrast, homeSu, medium, shade, snap, units, wordmark } from "./ui/kit.js";
import { line, thick } from "./ui/type.js";

test("snap lands on whole device pixels and never below one", () => {
  assert.equal(snap(2, 1), 2);
  assert.equal(snap(2, 2), 2);
  assert.equal(snap(2, 1.25), 2.4); // round(2.5) = 3 device px
  assert.equal(snap(2, 1.5), 2);
  assert.equal(snap(0.1, 1), 1);
});

test("units sets --su and --fpx for the window's scale", () => {
  const dom = new JSDOM("<!doctype html><html></html>");
  Object.defineProperty(dom.window, "devicePixelRatio", { value: 1.25 });
  units(dom.window);
  const s = dom.window.document.documentElement.style;
  assert.equal(s.getPropertyValue("--su"), "2.4px");
  assert.equal(s.getPropertyValue("--fpx"), "2.4px");
});

test("tokens.css's default accent block is exactly what setAccent writes for Pale Blue", () => {
  // The prototype boots with setAccent("Pale Blue"), so these are the values it renders; the stylesheet only
  // covers the moment before JS runs and must not differ from them.
  const css = readFileSync(new URL("./ui/tokens.css", import.meta.url), "utf8");
  const v = accentVars("#C0DCFF");
  for (const [k, want] of Object.entries(v)) {
    const m = css.match(new RegExp(k + ":\\s*(#[0-9A-Fa-f]{6})"));
    assert.ok(m, k);
    assert.equal(m[1].toLowerCase(), want.toLowerCase(), k);
  }
  assert.equal(v["--acc-rim"], "#e4fdff");
  assert.equal(shade("#808080", 0), "#808080");
});

test("dark accents get light ink", () => {
  assert.equal(accentVars("#017922")["--acc-on"], "#EDEDED");
  assert.ok(contrast("#000000", "#FFFFFF") > 20);
});

test("the wordmark is crisp SVG at whole device pixels", () => {
  const svg = wordmark(2, { font: "minecraft" }, 2);
  assert.match(svg, /width="64" height="11"/);
  assert.match(svg, /fill="#FFFFFF"/);
  assert.match(svg, /translate\(1 1\)/);
  assert.doesNotMatch(wordmark(3, { shadow: false }, 1), /translate/);
});

test("a letter's strokes are never thicker than the white between them, at any size, and the gaps of an a, e and s are alike", () => {
  const run = (text, s) => { // down the middle of the letter: strokes and gaps, in screen pixels
    const boxes = [...line(text, s).matchAll(/M(-?\d+) (-?\d+)h(\d+)v(\d+)/g)].map((m) => m.slice(1).map(Number)), mid = Math.max(...boxes.map(([x, , w]) => x + w)) / 2;
    const bars = boxes.filter(([x, , w]) => x <= mid && x + w > mid).sort((a, b) => a[1] - b[1]);
    return { bars: bars.map((b) => b[3]), gaps: bars.slice(1).map((b, i) => b[1] - bars[i][1] - bars[i][3]) };
  };
  for (let i = 100; i <= 1600; i++) {
    const s = i / 100;
    for (const ch of "aes") {
      const { bars, gaps } = run(ch, s), told = `${ch} at ${s}: strokes ${bars}, gaps ${gaps}`;
      assert.equal(bars.length, 3, told); assert.equal(new Set(bars).size, 1, told);
      assert.equal(gaps[0], gaps[1], told); assert.ok(gaps[0] >= bars[0] && gaps[0] <= bars[0] + 1, told);
    }
  }
});

test("every window is the usual one made larger: the letters have one share of it, whatever its size (the user, 2027-01-02)", () => {
  const at = (w, h) => homeSu({ innerWidth: w, innerHeight: h });
  const share = (w, h) => (at(w, h) * TEXT) / h, best = share(846, 491);
  for (let f = 1; f < 4.5; f += 0.01) assert.ok(Math.abs(share(846 * f, 491 * f) / best - 1) < 1e-9, `letters at ${f}`);
  assert.equal(at(846, 491) * TEXT * 9, 13.5, "and at that size they are 13.5 px, the smallest there are");
});

test("the word Launch grows with the window without a jump, though its strokes are whole screen pixels", () => {
  const width = (s) => Math.max(...[...line("Launch", s, medium(s)).matchAll(/M(-?[\d.]+) -?[\d.]+h([\d.]+)/g)].map((m) => +m[1] + +m[2]));
  const best = width(3) / 3;
  for (let s = 3; s < 12; s += 0.01) assert.ok(Math.abs(width(s) - best * s) <= 2.5, `at ${s.toFixed(2)}: ${width(s)} for ${(best * s).toFixed(1)} screen pixels`);
});

test("Medium: every stroke four thirds of a font pixel wide, at least one screen pixel, and the letters as much further apart", () => {
  assert.deepEqual([1.25, 2.5, 3, 4, 7].map(medium), [1, 1, 1, 1, 2]);
  for (let s = 2.5; s < 16; s += 0.01) assert.ok(Math.abs(thick(s) + medium(s) - (4 * s) / 3) <= 0.5 + 1e-9 || medium(s) === 1, `the strokes of Launch grow with it, at ${s}`);
  const strokes = (d) => [...d.matchAll(/M(-?[\d.]+) (-?[\d.]+)h([\d.]+)v([\d.]+)/g)].map((m) => m.slice(1).map(Number));
  const plain = strokes(line("ll", 3)), bold = strokes(line("ll", 3, 1)), letter = plain.length / 2;
  assert.deepEqual(bold, plain.map(([x, y, w, h], i) => [x + (i < letter ? 0 : 1), y, w + 1, h]));
});

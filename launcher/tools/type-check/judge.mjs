/** The lettering, judged from pictures; both functions run in a page. Used by ../home-regression.mjs and webkit.mjs. */
/** In the page: every text in view, and where it is drawn, in device px. */
export function textsInView() {
  const d = devicePixelRatio, su = parseFloat(getComputedStyle(document.querySelector("#app")).getPropertyValue("--su")) * d;
  return [...document.querySelectorAll(".t")].flatMap((e) => {
    const q = e.getBoundingClientRect(), x = q.left + q.width / 2, y = q.top + q.height / 2, svg = e.querySelector("svg");
    if (!q.width || x <= 0 || y <= 0 || x >= innerWidth || y >= innerHeight || getComputedStyle(e).visibility !== "visible") return [];
    if (!document.elementsFromPoint(x, y).some((o) => o === e || o === e.parentElement)) return []; // under something
    const v = svg?.getBoundingClientRect();
    // a piece may have its own unit, and be bolder
    return [{ text: e.firstChild.data, drawn: v ? { x: v.left * d, line: v.bottom * d } : null, s: +e.closest("[data-su]")?.dataset.su * d || su, bold: +e.closest("[data-bold]")?.dataset.bold || 0, width: q.width * d }];
  });
}
/** In the page: the picture itself, text by text. Answers what is wrong with it. */
export async function judge([png, texts]) {
  const img = new Image();
  img.src = "data:image/png;base64," + png;
  await img.decode();
  const c = Object.assign(document.createElement("canvas"), { width: img.width, height: img.height }), g = c.getContext("2d", { willReadFrequently: true });
  g.drawImage(img, 0, 0);
  const bad = [];
  for (const { text, drawn, s, bold, width } of texts) {
    if (!drawn) { bad.push(`${text}: not lettered`); continue; }
    const n = Math.max(1, Math.floor(s + 0.3)) + bold, x0 = Math.round(drawn.x), y1 = Math.round(drawn.line), y0 = y1 - Math.round(7 * s), w = Math.round(width - s / 2) + 2, h = y1 - y0;
    if (x0 < 0 || y0 < 0 || x0 + w > c.width || y1 > c.height) continue;
    const { data } = g.getImageData(x0, y0, w, h), at = (x, y) => (data[(y * w + x) * 4] << 16) | (data[(y * w + x) * 4 + 1] << 8) | data[(y * w + x) * 4 + 2], count = new Map();
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) count.set(at(x, y), (count.get(at(x, y)) ?? 0) + 1);
    const sum = (k) => (k >> 16) + ((k >> 8) & 255) + (k & 255), order = [...count].sort((a, b) => b[1] - a[1]).map(([k]) => k);
    const ink = order.reduce((a, b) => (Math.abs(sum(b) - sum(order[0])) > Math.abs(sum(a) - sum(order[0])) ? b : a));
    // ink, ground, shadow; and a key's lit edge or the bar's fill where the text runs over it
    if (order.length > 4) bad.push(`${text}: ${order.length} colours`);
    const is = (x, y) => x >= 0 && x < w && y >= 0 && y < h && at(x, y) === ink;
    let thin = 0;
    for (let y = 0; y < h; y++) for (let x = 0, run = 0; x <= w; x++) {
      if (is(x, y)) { run++; continue; }
      if (run && run < n) {
        // a lone pixel of a slanted stroke may be 1 narrower; an upright stroke may not
        const alone = (r) => is(x - 1, r) && !is(x, r) && !is(x - run - 1, r);
        let a = y, b = y;
        while (alone(a - 1)) a--;
        while (alone(b + 1)) b++;
        if (b - a + 1 >= 1.6 * n) thin++;
      }
      run = 0;
    }
    if (thin) bad.push(`${text}: ${thin} thin strokes`);
  }
  return bad;
}

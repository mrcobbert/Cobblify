/** The lettering of home in the Mac's own web engine, which the launcher runs in there. From `dist`; no window is shown.
 *   node tools/type-check/webkit.mjs
 * Builds wk.swift with swiftc, takes the pictures at 1x and 2x (a Mac screen has no other), and judges them in Chrome
 * (Playwright, as ../home-regression.mjs). OUT=<folder> keeps the pictures.
 */
import { execFileSync, spawn } from "node:child_process";
import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { judge, textsInView } from "./judge.mjs";

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE ? pathToFileURL(process.env.PLAYWRIGHT_MODULE).href : "playwright");
const HERE = path.dirname(fileURLToPath(import.meta.url)), DIST = path.join(HERE, "../../dist"), OUT = process.env.OUT ?? fs.mkdtempSync(path.join(os.tmpdir(), "wk-"));
fs.mkdirSync(OUT, { recursive: true });
const wk = path.join(OUT, "wk");
execFileSync("swiftc", ["-O", path.join(HERE, "wk.swift"), "-o", wk], { stdio: ["ignore", "ignore", "inherit"] });

const KINDS = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css", ".woff2": "font/woff2", ".otf": "font/otf", ".png": "image/png" };
const server = http.createServer((q, r) => {
  const file = path.join(DIST, path.normalize(new URL(q.url, "http://x").pathname).replace(/^\/$/, "/index.html"));
  if (!fs.existsSync(file)) return r.writeHead(404).end();
  r.writeHead(200, { "content-type": KINDS[path.extname(file)] ?? "application/octet-stream" });
  r.end(fs.readFileSync(file));
});
await new Promise((r) => server.listen(0, "127.0.0.1", r));

// an engine without a window does not run motion
const CALM = "const st=document.createElement('style');st.textContent='*,*::before,*::after{transition:none!important;animation:none!important}';document.head.append(st);const mm=matchMedia.bind(window);window.matchMedia=(q)=>/reduced-motion/.test(q)?{matches:true,addEventListener(){},removeEventListener(){}}:mm(q);";
const pause = (ms) => `await new Promise(r=>setTimeout(r,${ms}));`;
const SCREENS = [["home", CALM], ["settings", "document.querySelector('#gear').click();"], ["accounts", `document.querySelector('#gear').click();${pause(300)}document.querySelector('.who').click();`]];
let failures = 0, count = 0;
const fail = (what) => { failures++; if (failures < 40) console.log("FAIL", what); };

function run(scale, w, h) {
  const prefix = path.join(OUT, `wk-${scale}x-${w}x${h}-`), js = prefix + "steps.js";
  fs.writeFileSync(js, SCREENS.map(([, act]) => `${act}${pause(700)}return JSON.stringify({d:devicePixelRatio,list:(${textsInView})()});\n`).join("//----\n"));
  return new Promise((resolve) => {
    const child = spawn(wk, [`http://127.0.0.1:${server.address().port}/`, "state=prismReady&accounts=3", String(w), String(h), prefix, js], { env: { ...process.env, WK_SCALE: String(scale) } });
    let out = "";
    child.stdout.on("data", (d) => (out += d));
    child.on("close", () => {
      const got = new Map([...out.matchAll(/^R(\d) (\{.*\})$/gm)].map((m) => [Number(m[1]), JSON.parse(m[2])]));
      if (got.size < SCREENS.length) fail(`${scale}x ${w}x${h}: incomplete: ${out.slice(-300)}`);
      resolve([...got].map(([i, r]) => ({ where: `${scale}x ${w}x${h} ${SCREENS[i][0]}`, scale, ...r, file: `${prefix}${i}.png` })));
    });
  });
}
const jobs = [1, 2].flatMap((scale) => [[640, 480], [846, 491], [962, 559], [738, 922]].map(([w, h]) => [scale, w, h])), shots = [];
await Promise.all(Array.from({ length: 4 }, async () => { for (let j; (j = jobs.shift());) shots.push(...(await run(...j))); }));
server.close();

const browser = await chromium.launch({ headless: true, ...(process.env.PLAYWRIGHT_CHROMIUM ? { executablePath: process.env.PLAYWRIGHT_CHROMIUM } : { channel: "chrome" }) });
const page = await browser.newPage();
for (const s of shots) {
  if (s.d !== s.scale) fail(`${s.where}: the scale is ${s.d}`);
  if (!s.list.length) fail(`${s.where}: no texts`);
  count += s.list.length;
  for (const b of await page.evaluate(judge, [fs.readFileSync(s.file).toString("base64"), s.list])) fail(`${s.where}: ${b}`);
}
await browser.close();
console.log(count, "texts in", shots.length, "pictures", failures ? `, ${failures} FAILED` : ": all good");
process.exitCode = failures ? 1 : 0;

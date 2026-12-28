/** Small ready parts, as HTML strings. Their look is in parts.css and home.css. */
import { T, pixSh } from "./art.js";

/* 1 art px = 1 su. arrow: a box with an arrow leaving it (another program opens). */
const GLYPH = { arrow: ["...####", ".....##", "##..#.#", "#..#..#", "#.....#", "#.....#", "#######"] };
export const glyph = (name, colour = "var(--hi)") => pixSh(GLYPH[name], colour, null, "var(--hi-sh)");

/** The memory slider. `m`: { gb, min, max, mark, total }, where gb is above max when Prism's own settings say so. */
export function memoryRow({ gb, min, max, mark, total }, off) {
  const at = Math.max(min, Math.min(max, gb));
  return `<div class="srow memory" data-row="memory"><div class="mem-h">${T("Memory", "sh")}<span class="t mid" data-gb>${memoryWords(gb, total)}</span></div>
    <div class="slider${off ? " off" : ""}" data-min="${min}" data-max="${max}" data-total="${total}" style="--n:${Math.max(1, max - min)};--i:${at - min}"${off ? " inert" : ""}>
      <button class="smark" data-act="mem-mark" data-gb="${mark}" style="--m:${mark - min}" aria-label="Recommended, ${mark} GB" title="${mark} GB"></button>
      <div class="strack"><span class="sfill"></span></div>
      <div class="sknob" role="slider" tabindex="0" aria-label="Memory" aria-valuemin="${min}" aria-valuemax="${max}" aria-valuenow="${at}" aria-valuetext="${gb} GB"></div>
    </div></div>`;
}
export const memoryWords = (gb, total) => `${gb} GB of ${total} GB`;

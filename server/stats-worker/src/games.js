/**
 * The games the Worker reads off a hypixel.net player page. One descriptor per game carries
 * everything that differs between them; the fetch, origin gate, 429 handling, breaker, caches and
 * Urchin enrichment are shared and take the descriptor.
 *
 *   needle          the game's `stats-content-<game>` block marker
 *   cushion         bytes kept reading past the needle so the whole block is captured
 *   maxPrefixBytes  hard stop on the page read (also fully contains any <50 KB challenge page)
 *   parse           (html, player) -> body
 *   l1Prefix        caches.default path under https://bedwarsqol.internal/
 *   l2Prefix        Workers KV key prefix
 *   fallback        "shmeado" = second source while the origin breaker is set; null = none
 *   modesWarn       log code when the page's per-mode rows did not resolve
 */

import { parseBedwarsFromHtml } from "./bedwars-parse.js";
import { parseDuelsFromHtml } from "./duels-parse.js";

// Header + full Bed Wars block live in the first ~21% (~55 KB decompressed) of the ~258 KB page.
// These are the values the Worker has always used; /bedwars reads no more of a page than before.
export const BEDWARS = Object.freeze({
  id: "bedwars",
  needle: "stats-content-bedwars",
  cushion: 22_000,
  maxPrefixBytes: 90_000,
  parse: parseBedwarsFromHtml,
  l1Prefix: "cache/bedwars/v2/",
  l2Prefix: "bw:v2:",
  fallback: "shmeado",
  modesWarn: "BEDWARS_MODES_UNPARSED",
});

// The Duels block opens at ~121 KB of the live page (measured 2026-12-07 on three accounts) and its
// summary card's closing marker sits ~23,600 bytes later, so the cushion covers it with margin.
// shmeado only carries Bed Wars, so Duels has no second source.
export const DUELS = Object.freeze({
  id: "duels",
  needle: "stats-content-duels",
  cushion: 26_000,
  maxPrefixBytes: 200_000,
  parse: parseDuelsFromHtml,
  l1Prefix: "cache/duels/v1/",
  l2Prefix: "du:v1:",
  fallback: null,
  modesWarn: "DUELS_MODES_UNPARSED",
});

/** Route segment -> game. */
export const GAMES = Object.freeze({ bedwars: BEDWARS, duels: DUELS });

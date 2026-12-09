/**
 * Unit tests for duels-parse.js against trimmed copies of real hypixel.net player pages (fetched
 * 2026-12-07): `gamerboy80` has played Duels, `Notch` never has (every row printed at 0). The
 * fixtures keep the account header, the Bed Wars block and the Duels block as served.
 *
 * The Duels block runs from its `stats-content-duels` marker to the next `stats-content-` marker,
 * which is the Duels summary card's own "View All Stats" link. The card repeats `Wins`, `Losses`
 * and `Deaths` after the full table, so reads are first-match on exact labels, as in Bed Wars.
 */
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { parseDuelsFromHtml, DUELS_MODES } from "../src/duels-parse.js";

const fixture = (name) =>
  readFileSync(fileURLToPath(new URL(`./fixtures/${name}`, import.meta.url)), "utf8");

const OK = fixture("duels-ok-gamerboy80.html");
const NEVER = fixture("duels-never-notch.html");
const DRIFT = fixture("duels-drift-gamerboy80.html");

const MODE_KEYS = [
  "uhc", "skywars", "sumo", "megaWalls", "blitz", "bow", "bridge", "op", "classic",
  "noDebuff", "combo", "tntGames", "parkour", "arena", "boxing", "bedwars", "spleef", "quakecraft",
];

/** The fixture with its Duels block cut out (the Bed Wars block stays). */
function withoutDuelsBlock(html) {
  const start = html.indexOf('<div id="stats-content-duels"');
  const end = html.lastIndexOf("</div>\n</body>");
  assert.ok(start > 0 && end > start);
  return html.slice(0, start) + html.slice(end);
}

test("a played account reads its overall numbers and every mode from the page", () => {
  const b = parseDuelsFromHtml(OK, "gamerboy80");
  assert.equal(b.success, true);
  assert.equal(b.state, "OK");
  assert.equal(b.displayName, "gamerboy80");
  assert.equal(b.wins, 1397);
  assert.equal(b.losses, 509);
  assert.equal(b.kills, 1147);
  assert.equal(b.deaths, 925);
  assert.deepEqual(b.overall, { wins: 1397, losses: 509, kills: 1147, deaths: 925 });
  assert.equal(b.modesError, undefined);
  assert.deepEqual(Object.keys(b.modes), MODE_KEYS, "all 18 modes, in page order, under stable keys");
  assert.deepEqual(b.modes.uhc, { wins: 518, bestWinstreak: 26 });
  assert.deepEqual(b.modes.sumo, { wins: 298, bestWinstreak: 17 });
  assert.deepEqual(b.modes.bridge, { wins: 85, bestWinstreak: 47 });
  assert.deepEqual(b.modes.classic, { wins: 113, bestWinstreak: 9 });
  assert.deepEqual(b.modes.op, { wins: 33, bestWinstreak: 24 });
  assert.deepEqual(b.modes.noDebuff, { wins: 9, bestWinstreak: 7 });
  assert.deepEqual(b.modes.tntGames, { wins: 0, bestWinstreak: 0 });
  assert.deepEqual(b.modes.quakecraft, { wins: 0, bestWinstreak: 0 });
});

test("the mode table lists the 18 page labels once each", () => {
  assert.deepEqual(DUELS_MODES.map((m) => m.key), MODE_KEYS);
  assert.deepEqual(DUELS_MODES.map((m) => m.label), [
    "UHC", "SkyWars", "Sumo", "Mega Walls", "Blitz", "Bow", "Bridge", "OP", "Classic",
    "No Debuff", "Combo", "TNT Games", "Parkour", "Arena", "Boxing", "Bed Wars", "Spleef", "Quakecraft",
  ]);
});

test("a never-played account is NEVER_PLAYED with every row read as 0, never an error", () => {
  const b = parseDuelsFromHtml(NEVER, "Notch");
  assert.equal(b.success, true);
  assert.equal(b.state, "NEVER_PLAYED");
  assert.deepEqual(b.overall, { wins: 0, losses: 0, kills: 0, deaths: 0 });
  assert.deepEqual(Object.keys(b.modes), MODE_KEYS);
  for (const k of MODE_KEYS) assert.deepEqual(b.modes[k], { wins: 0, bestWinstreak: 0 }, k);
});

test("a page with neither the Duels nor the Bed Wars block is NICKED", () => {
  const b = parseDuelsFromHtml("<html><body><h1>Some profile without stats</h1></body></html>", "NickGuy");
  assert.equal(b.success, false);
  assert.equal(b.state, "NICKED");
  assert.equal(b.displayName, "NickGuy");
});

test("a page with the Bed Wars block but no Duels block is parse_failed, never NICKED", () => {
  const b = parseDuelsFromHtml(withoutDuelsBlock(OK), "gamerboy80");
  assert.equal(b.success, false);
  assert.equal(b.state, "ERROR");
  assert.equal(b.error, "parse_failed");
});

test("a read cut short before the Duels block (Bed Wars-sized prefix) is parse_failed", () => {
  const b = parseDuelsFromHtml(OK.slice(0, OK.indexOf("stats-content-duels") - 10), "gamerboy80");
  assert.equal(b.state, "ERROR");
  assert.equal(b.error, "parse_failed");
});

test("a drifted page whose overall label no longer resolves is parse_failed, not zeros", () => {
  const b = parseDuelsFromHtml(DRIFT, "gamerboy80");
  assert.equal(b.success, false);
  assert.equal(b.state, "ERROR");
  assert.equal(b.error, "parse_failed");
  assert.equal(b.wins, undefined);
});

test("a drifted mode table keeps the overall numbers and flags modesError", () => {
  // Every "<Mode> Wins" / "Best <Mode> Winstreak" label renamed: overall still resolves.
  // (`>Wins<` itself has no space before "Wins", so the overall row is untouched.)
  const drifted = OK.replace(/>([A-Za-z ]+) Wins</g, ">$1 Victories<")
    .replace(/>Best ([A-Za-z ]+) Winstreak</g, ">Top $1 Streak<");
  const b = parseDuelsFromHtml(drifted, "gamerboy80");
  assert.equal(b.success, true);
  assert.equal(b.state, "OK");
  assert.equal(b.wins, 1397);
  assert.equal(b.modes, undefined);
  assert.equal(b.modesError, "parse_failed");
});

test("a label missing from the Duels block is not answered by the next game's block", () => {
  const start = OK.indexOf('<div id="stats-content-duels"');
  const kills = OK.indexOf('<td class="statName">Kills</td>', start);
  const html = OK.slice(0, kills) + '<td class="statName">Total Kills</td>' +
    OK.slice(kills + '<td class="statName">Kills</td>'.length).replace(
      "</div>\n</body>",
      '<div id="stats-content-megawalls"><table><tr><td>Kills</td><td>999</td></tr></table></div></div>\n</body>');
  const b = parseDuelsFromHtml(html, "gamerboy80");
  assert.equal(b.state, "ERROR");
  assert.equal(b.error, "parse_failed");
});

test("an empty value cell is missing, not zero", () => {
  const html = '<div id="stats-content-duels"><table>' +
    "<tr><td>Wins</td><td></td></tr><tr><td>Losses</td><td>3</td></tr>" +
    "<tr><td>Kills</td><td>4</td></tr><tr><td>Deaths</td><td>5</td></tr></table></div>";
  const b = parseDuelsFromHtml(html, "SomeGuy");
  assert.equal(b.state, "ERROR");
  assert.equal(b.error, "parse_failed");
});

test("a challenge page is a cloudflare_block error, not NICKED", () => {
  const b = parseDuelsFromHtml("<html><head><title>Just a moment...</title></head><body></body></html>", "SomeGuy");
  assert.equal(b.state, "ERROR");
  assert.equal(b.error, "cloudflare_block");
});

// Code review I2: one unreadable row of a mode must not turn into a measured 0.
test("a mode with only one of its two rows readable is left out, never served with a 0", () => {
  const noWins = parseDuelsFromHtml(OK.replace(">UHC Wins<", ">UHC Victories<"), "Fixture");
  assert.equal(noWins.state, "OK");
  assert.equal(noWins.overall.wins, 1397);
  assert.equal(noWins.modes.uhc, undefined);
  assert.deepEqual(noWins.modes.sumo, { wins: 298, bestWinstreak: 17 });
  assert.equal(Object.keys(noWins.modes).length, 17);

  const noStreak = parseDuelsFromHtml(OK.replace(">Best UHC Winstreak<", ">UHC Best Streak<"), "Fixture");
  assert.equal(noStreak.modes.uhc, undefined);
  assert.equal(Object.keys(noStreak.modes).length, 17);
});

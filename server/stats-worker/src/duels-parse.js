/** Parse overall + per-mode Duels stats from hypixel.net/player HTML. */

const SECTION_MARKER_PREFIX = "stats-content-";
const DUELS_MARKER = SECTION_MARKER_PREFIX + "duels";
const BEDWARS_MARKER = SECTION_MARKER_PREFIX + "bedwars";

/**
 * The page's 18 Duels modes in print order: stable JSON key and the page label. Each mode prints
 * `<label> Wins` and `Best <label> Winstreak`. These rows most likely count the 1v1 queue only
 * (mode wins sum to less than overall wins on every page checked), so they are a lower bound.
 */
export const DUELS_MODES = Object.freeze([
  { key: "uhc", label: "UHC" },
  { key: "skywars", label: "SkyWars" },
  { key: "sumo", label: "Sumo" },
  { key: "megaWalls", label: "Mega Walls" },
  { key: "blitz", label: "Blitz" },
  { key: "bow", label: "Bow" },
  { key: "bridge", label: "Bridge" },
  { key: "op", label: "OP" },
  { key: "classic", label: "Classic" },
  { key: "noDebuff", label: "No Debuff" },
  { key: "combo", label: "Combo" },
  { key: "tntGames", label: "TNT Games" },
  { key: "parkour", label: "Parkour" },
  { key: "arena", label: "Arena" },
  { key: "boxing", label: "Boxing" },
  { key: "bedwars", label: "Bed Wars" },
  { key: "spleef", label: "Spleef" },
  { key: "quakecraft", label: "Quakecraft" },
]);

export function parseDuelsFromHtml(html, player) {
  const lower = html.toLowerCase();
  const idx = lower.indexOf(DUELS_MARKER);
  if (idx < 0) {
    if (html.length < 50_000 && CHALLENGE_RE.test(html)) {
      return { success: false, state: "ERROR", error: "cloudflare_block", displayName: player };
    }
    // A member page carries every game's block, so a page with the Bed Wars block and no Duels
    // block is drift or a short read - never evidence of a nick. Only a page with neither is one.
    if (lower.includes(BEDWARS_MARKER)) {
      return { success: false, state: "ERROR", error: "parse_failed", displayName: player };
    }
    return { success: false, state: "NICKED", displayName: player };
  }

  // The block ends at the next `stats-content-` marker: the Duels summary card's own "View All
  // Stats" link. The card repeats Wins/Losses/Deaths after the full table, which is why reads take
  // the FIRST exact label match. Without that marker the read's cushion bounds the block.
  const next = lower.indexOf(SECTION_MARKER_PREFIX, idx + DUELS_MARKER.length);
  const section = html.slice(idx, next < 0 ? html.length : next);
  const tokens = section.replace(/<[^>]+>/g, "\n").split(/\n/).map((s) => s.trim()).filter(Boolean);

  const wins = readExact(tokens, "Wins");
  const losses = readExact(tokens, "Losses");
  const kills = readExact(tokens, "Kills");
  const deaths = readExact(tokens, "Deaths");
  // The page prints all four rows even for a never-played account (every row at 0), so a missing
  // one is markup drift: fail as a transient error instead of serving zeros.
  if (wins === null || losses === null || kills === null || deaths === null) {
    return { success: false, state: "ERROR", error: "parse_failed", displayName: player };
  }

  const modes = {};
  let modesFound = 0;
  for (const { key, label } of DUELS_MODES) {
    const modeWins = readExact(tokens, label + " Wins");
    const best = readExact(tokens, "Best " + label + " Winstreak");
    // Both rows or nothing: a mode with one unreadable row is left out (the client then shows
    // overall numbers for it) rather than served with an invented 0.
    if (modeWins === null || best === null) continue;
    modesFound++;
    modes[key] = { wins: modeWins, bestWinstreak: best };
  }

  const overall = { wins, losses, kills, deaths };
  const body = { success: true, displayName: player, ...overall, overall };
  // Every mode row is printed even for a never-played account, so none resolving is drift: omit
  // the modes (the client falls back to overall) and flag it.
  if (modesFound === 0) body.modesError = "parse_failed";
  else body.modes = modes;

  const neverPlayed = wins === 0 && losses === 0 && kills === 0 && deaths === 0;
  return { ...body, state: neverPlayed ? "NEVER_PLAYED" : "OK" };
}

function readExact(tokens, label) {
  for (let i = 0; i < tokens.length - 1; i++) {
    if (tokens[i] === label) {
      const raw = tokens[i + 1].replace(/,/g, "");
      // An empty cell contributes no token, so the next token is the next label: missing, not 0.
      if (!/^\d+$/.test(raw)) return null;
      return parseInt(raw, 10);
    }
  }
  return null;
}

// Actual interstitial markers only (see bedwars-parse.js).
const CHALLENGE_RE =
  /just a moment|cf-challenge|turnstile|attention required/i;

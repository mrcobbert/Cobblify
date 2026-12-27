/**
 * Made-up accounts for the browser preview (?accounts=0..40|gone|unreadable|odd). Their skins are drawn here.
 */
const LOOKS = [["#4a3222", "#d3a27e", "#3f6fae"], ["#d9b45a", "#ecc2a0", "#3b7a4c"], ["#1c1a1c", "#8a5a3c", "#1a1a1a"], ["#a34a24", "#f3cdae", "#4a7a9a"], ["#3f8f3a", "#7fc46a", "#1d2a16"]];
const NAMES = ["WoolBridger", "bed_defender", "Pickaxe", "TheLongestNameYet", "leafy", "ironforge_7", "Endstone", "gapple"];

/** Names the launcher's font lacks, too long ones, and one that must stay text. */
const ODD = ["\u5e8a\u306e\u5b88\u308a\u624b", "\u{1F6CF} bedtime", "ThisNameIsMuchTooLongForOneRow_1234567890", "<b>bold</b>"];

/** A 64 x 64 skin with only a head, as base64 PNG. */
function skin([hair, face, eye]) {
  const c = document.createElement("canvas");
  c.width = c.height = 64;
  const g = c.getContext("2d");
  if (!g) return undefined;
  for (const [colour, x, y, w, h] of [[face, 8, 8, 8, 8], [hair, 8, 8, 8, 2], ["#ffffff", 9, 12, 2, 1], ["#ffffff", 13, 12, 2, 1], [eye, 10, 12, 1, 1], [eye, 13, 12, 1, 1], [hair, 40, 8, 1, 4], [hair, 47, 8, 1, 4]]) {
    g.fillStyle = colour;
    g.fillRect(x, y, w, h);
  }
  return c.toDataURL().split(",")[1];
}

export function previewAccounts(which, me) {
  if (which === "unreadable") return { state: "unreadable", accounts: [], me: null };
  const names = which === "odd" ? ODD : NAMES;
  const n = which === "odd" ? ODD.length : which === "gone" ? 2 : Math.max(0, Math.min(40, Number(which ?? 3) || 0));
  const accounts = Array.from({ length: n }, (_, i) => ({ id: `p${i}`, name: names[i] ?? `Player_${i + 1}`, ...(i % 6 === 5 ? {} : { skin: skin(LOOKS[i % LOOKS.length]) }) }));
  const picked = accounts.find((a) => a.id === me)?.id ?? (which === "gone" ? null : accounts[0]?.id ?? null);
  return { state: picked ? "ready" : which === "gone" ? "gone" : "none", accounts, me: picked };
}

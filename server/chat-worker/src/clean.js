// Server-side message safety. clean() runs on every message; checkGlobal() only on Global.

import { RegExpMatcher, englishDataset, englishRecommendedTransformers } from "obscenity";
import { MAX_TEXT_CHARS } from "./protocol.js";

const MAX_MARKS_PER_BASE = 2;

// Whitespace control characters (tab, LF, VT, FF, CR, NEL) become spaces so words stay apart.
const CONTROL_WHITESPACE = /[\t\n\v\f\r\u0085]/g;
// Removed on both channels: the section sign (formatting codes), C0 and C1 controls, DEL, zero-width
// and bidi controls (U+061C, U+200B-U+200F, U+202A-U+202E, U+2060-U+2069, U+FEFF), every
// Default_Ignorable_Code_Point (tag characters, variation selectors, fillers), every code point above
// U+FFFF and every lone surrogate. Minecraft 1.8.9 draws a surrogate at width 0, so an emoji or a tag
// character inside a word would vanish on the recipient's screen. The shared fixture
// (test/fixtures/frames.json, "cleaning") lists the BMP set; the Java client removes the same.
const STRIP =
  /[§\u0000-\u001f\u007f-\u009f؜​-‏‪-‮⁠-⁩﻿\p{Default_Ignorable_Code_Point}\u{10000}-\u{10ffff}\ud800-\udfff]/gu;
// Global keeps only what a 1.8.9 player can see and the English filter can judge: printable ASCII,
// Latin-1 Supplement and Latin Extended-A, without the section sign and U+00AD. Every code point in
// U+0020-U+017F has a nonzero width in the 1.8.9 font: assets/minecraft/font/glyph_sizes.bin from the
// 1.8.9 client jar (sha1 3870888a6c3d349d3771a3e9d16c9bf5e076b908; the file's sha1 is
// 822f8be3025a81fb5be51472dfc07ca829aead4d), and ASCII is drawn from the default ascii font. Anything
// else (Cyrillic, CJK, ~10k BMP code points 1.8.9 draws at width 0) is removed before the link and
// word checks and is not delivered. Same ranges as the fixture's "globalAllow".
const NOT_GLOBAL = /[^ -~¡-¦¨-¬®-ſ]/gu;
const MARK = /\p{M}/u;

/** Both channels' removal step: whitespace controls become spaces, invisible characters go. */
export function strip(s) {
  return s.replace(CONTROL_WHITESPACE, " ").replace(STRIP, "");
}

/** Global's allow-list step: every character outside it goes. */
export function keepGlobal(s) {
  return s.replace(NOT_GLOBAL, "");
}

/**
 * Returns the cleaned message, or null when it is empty or longer than 100 characters (code
 * points) after cleaning. Order: NFKC; strip; cap combining marks; on Global (channel
 * "g") the allow-list; collapse whitespace and trim. The result is both what the Global checks
 * see and what is delivered.
 */
export function clean(text, channel = "p") {
  if (typeof text !== "string") return null;
  let s = strip(text.normalize("NFKC"));
  s = capMarks(s);
  if (channel === "g") s = keepGlobal(s);
  s = s.replace(/\s+/gu, " ").trim();
  if (s.length === 0) return null;
  if ([...s].length > MAX_TEXT_CHARS) return null;
  return s;
}

function capMarks(s) {
  let out = "";
  let run = 0;
  for (const ch of s) {
    if (MARK.test(ch)) {
      if (++run > MAX_MARKS_PER_BASE) continue;
    } else {
      run = 0;
    }
    out += ch;
  }
  return out;
}

const TLDS = [
  "com", "net", "org", "io", "gg", "me", "co", "xyz", "tv", "ly", "be", "uk", "de", "ru", "info", "biz", "club",
  "app", "dev", "link", "live", "site", "online", "store", "shop", "top", "fun", "pro", "tk", "ml", "ga", "cf", "gq",
  "us", "ca", "fr", "nl", "pl", "eu", "cc", "to", "sh", "ai", "gl", "im", "it", "es", "br", "au", "in", "jp", "cn",
  "kr", "se", "no", "fi", "dk", "ch", "at", "cz", "ws", "su", "vip", "win", "bot", "lol", "wtf", "rip", "zip",
];
const LINK_PATTERNS = [
  /\b[a-z][a-z0-9+.-]*:\/\//i, // any scheme
  /\bwww\./i,
  new RegExp(`\\b[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.(?:${TLDS.join("|")})\\b`, "i"), // name.tld
  /\b\d{1,3}(?:\.\d{1,3}){3}\b/, // dotted-quad IP
  /\bdiscord(?:app)?\.(?:gg|com\/invite|io)\b/i,
];

/** True when the text holds a URL, a domain with a common TLD, an IP or a Discord invite. */
export function hasLink(text) {
  return LINK_PATTERNS.some((re) => re.test(text));
}

const matcher = new RegExpMatcher({ ...englishDataset.build(), ...englishRecommendedTransformers });

/** True when the obscenity English dataset (recommended transformers) matches. */
export function hasProfanity(text) {
  return matcher.hasMatch(text);
}

/** Global-only checks on cleaned text: "link", "filter", or null when allowed. */
export function checkGlobal(text) {
  if (hasLink(text)) return "link";
  if (hasProfanity(text)) return "filter";
  return null;
}

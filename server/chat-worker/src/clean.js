// Server-side message safety. clean() runs on every message; checkGlobal() only on Global.

import { RegExpMatcher, englishDataset, englishRecommendedTransformers } from "obscenity";
import { MAX_TEXT_CHARS } from "./protocol.js";

const MAX_MARKS_PER_BASE = 2;

// Whitespace control characters (tab, LF, VT, FF, CR, NEL) become spaces so words stay apart.
const CONTROL_WHITESPACE = /[\t\n\v\f\r\u0085]/g;
// Section sign (formatting codes), C0 and C1 controls, DEL, zero-width and bidi controls
// (U+200B-U+200F, U+202A-U+202E, U+2060-U+2069, U+FEFF, and the Arabic letter mark U+061C).
const STRIP = /[§\u0000-\u001f\u007f-\u009f؜​-‏‪-‮⁠-⁩﻿]/g;
const MARK = /\p{M}/u;

/**
 * Returns the cleaned message, or null when it is empty or longer than 100 characters (code
 * points) after cleaning. Order: NFKC; strip; cap combining marks; collapse whitespace and trim.
 */
export function clean(text) {
  if (typeof text !== "string") return null;
  let s = text.normalize("NFKC");
  s = s.replace(CONTROL_WHITESPACE, " ").replace(STRIP, "");
  s = capMarks(s);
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

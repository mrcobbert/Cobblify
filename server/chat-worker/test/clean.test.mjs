/**
 * Server-side message safety (C3): clean() strips formatting codes, control, bidi and zero-width
 * characters, caps combining marks, applies NFKC, collapses whitespace and enforces the 100-character
 * cap; checkGlobal() rejects links, IPs and invites and runs the word filter.
 */
import test from "node:test";
import assert from "node:assert/strict";
import { clean, hasLink, hasProfanity, checkGlobal } from "../src/clean.js";

test("plain text passes unchanged", () => {
  assert.equal(clean("hi team, rush mid"), "hi team, rush mid");
});

test("strips the section sign so no formatting code survives", () => {
  assert.equal(clean("§chello §lworld"), "chello lworld");
  assert.equal(clean("§§§"), null);
});

test("strips C0 and C1 control characters and DEL; whitespace controls become spaces", () => {
  assert.equal(clean("a\u0000b\u0007c\u007fd\u0085e\u009bf"), "abcd ef");
  assert.equal(clean("line1\nline2\r\nline3\tend"), "line1 line2 line3 end");
});

test("strips bidi controls and zero-width characters", () => {
  const sneaky = "a​b‌c‍d‎e‏f‪g‫h‬i‭j‮k⁠l⁦m⁩n﻿o؜p";
  assert.equal(clean(sneaky), "abcdefghijklmnop");
});

test("caps combining marks at two per base character", () => {
  const zalgo = "e" + "́̂̃̄̅" + "x";
  const out = clean(zalgo);
  // NFKC composes e + U+0301 into U+00E9, leaving one base with at most two further marks.
  assert.ok([...out].length <= 4, out);
  assert.equal(clean("à́̂̃b̀́̂"), "à́̂b̀́".normalize("NFKC"));
  const bare = "̀́̂̃";
  assert.equal(clean("x" + bare), "x" + bare.slice(0, 2));
});

test("applies NFKC (fullwidth and ligatures fold to plain letters)", () => {
  assert.equal(clean("ｈｅｌｌｏ"), "hello");
  assert.equal(clean("ﬁne"), "fine");
});

test("collapses whitespace and trims", () => {
  assert.equal(clean("   lots    of  space　here  "), "lots of space here");
});

test("rejects empty, whitespace-only and over-100-character text", () => {
  assert.equal(clean(""), null);
  assert.equal(clean("   \t\n "), null);
  assert.equal(clean("​​"), null);
  assert.equal(clean("x".repeat(100)), "x".repeat(100));
  assert.equal(clean("x".repeat(101)), null);
  // The cap counts code points, not UTF-16 units.
  assert.equal([...clean("\u{1F600}".repeat(100))].length, 100);
  assert.equal(clean("\u{1F600}".repeat(101)), null);
  assert.equal(clean(null), null);
  assert.equal(clean(42), null);
});

test("links: schemes, www, domains with common TLDs, IPs and Discord invites", () => {
  for (const s of [
    "go to https://evil.example", "http://x", "ftp://files", "www.something",
    "join mc.hypixel.net now", "free stuff at scam.gg", "bit.ly/abc", "visit EVIL.COM",
    "server 192.168.1.1", "ip 10.0.0.255:25565", "discord.gg/abcd", "discord.com/invite/abcd",
    "discordapp.com/invite/xyz",
  ]) assert.equal(hasLink(s), true, s);
  for (const s of ["hello there", "gg ez", "3.5 stars", "version 1.8.9", "rush mid.", "ok. me too", "e.g. this"]) {
    assert.equal(hasLink(s), false, s);
  }
});

test("word filter blocks profanity including leetspeak and passes clean words", () => {
  for (const s of ["fuck you", "FUCK", "fuuuck", "sh1t", "you are a b1tch"]) assert.equal(hasProfanity(s), true, s);
  for (const s of ["hello", "class assignment", "bass", "grass", "nice clutch"]) assert.equal(hasProfanity(s), false, s);
});

test("checkGlobal: link before filter, null when allowed", () => {
  assert.equal(checkGlobal("visit evil.com"), "link");
  assert.equal(checkGlobal("fuck"), "filter");
  assert.equal(checkGlobal("good game everyone"), null);
});

#!/usr/bin/env node
// Stages the bundled resources for a launcher release build: the Ornithe jar and the
// manifest.json that launcher/src-tauri/src/resources.rs reads. The manifest's keys are
// exactly ornithe_jar, ornithe_sha256 and mod_version (deny_unknown_fields on the Rust side).
import { createHash } from "node:crypto";
import { copyFile, mkdir, readFile, readdir, writeFile } from "node:fs/promises";
import path from "node:path";

const args = process.argv.slice(2);
const [resourcesDir, ornitheJar, version] = args;
if (args.length !== 3 || ![resourcesDir, ornitheJar, version].every(Boolean)) {
  throw new Error("usage: stage-update-resources.mjs <resources-dir> <ornithe-jar> <version>");
}
if (!/^[0-9A-Za-z._+-]+$/.test(version)) throw new Error("unsafe version");

await mkdir(resourcesDir, { recursive: true });
const existing = (await readdir(resourcesDir)).filter((name) => name.endsWith(".jar") || name === "manifest.json");
if (existing.length) throw new Error(`refusing to overwrite staged resources: ${existing.join(", ")}`);

const name = path.basename(ornitheJar);
if (!/^[0-9A-Za-z._+-]+\.jar$/.test(name)) throw new Error(`unsafe jar name: ${name}`);
const target = path.join(resourcesDir, name);
await copyFile(ornitheJar, target);
// Hash the staged copy: the manifest describes the bytes that ship.
const sha256 = createHash("sha256").update(await readFile(target)).digest("hex");

const manifest = { ornithe_jar: name, ornithe_sha256: sha256, mod_version: version };
await writeFile(path.join(resourcesDir, "manifest.json"), `${JSON.stringify(manifest)}\n`, { flag: "wx" });
console.log(`staged the verified Ornithe jar for ${version}`);

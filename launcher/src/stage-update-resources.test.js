import test from "node:test";
import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { createHash } from "node:crypto";
import { mkdir, mkdtemp, readFile, readdir, rm, writeFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

const run = promisify(execFile);
const here = path.dirname(fileURLToPath(import.meta.url));
const TOOL = path.resolve(here, "../tools/stage-update-resources.mjs");

/** The fields `resources.rs` `RawManifest` deserializes (deny_unknown_fields: exactly these). */
async function manifestFields() {
  const src = await readFile(path.resolve(here, "../src-tauri/src/resources.rs"), "utf8");
  const body = src.match(/struct RawManifest \{([\s\S]*?)\n\}/);
  assert.ok(body, "resources.rs declares RawManifest");
  return [...body[1].matchAll(/^\s*(\w+): String,/gm)].map((m) => m[1]).sort();
}

const tmpRoot = await mkdtemp(path.join(os.tmpdir(), "cobblify-stage-resources-"));
test.after(() => rm(tmpRoot, { recursive: true, force: true }));

// The release step, end to end: a fake Ornithe jar in, the bundled resources out.
test("stages the Ornithe jar alone, with exactly the manifest the launcher reads", async () => {
  const jar = path.join(tmpRoot, "Cobblify-1.8.9-ornithe-0.19.0.jar");
  await writeFile(jar, "fake ornithe jar");
  const out = path.join(tmpRoot, "resources");
  await mkdir(out);
  await writeFile(path.join(out, ".gitkeep"), "");
  await run(process.execPath, [TOOL, out, jar, "0.19.0"]);

  assert.deepEqual((await readdir(out)).sort(), [".gitkeep", "Cobblify-1.8.9-ornithe-0.19.0.jar", "manifest.json"]);
  const manifest = JSON.parse(await readFile(path.join(out, "manifest.json"), "utf8"));
  assert.deepEqual(Object.keys(manifest).sort(), await manifestFields());
  assert.equal(manifest.ornithe_jar, "Cobblify-1.8.9-ornithe-0.19.0.jar");
  assert.equal(manifest.ornithe_sha256, createHash("sha256").update("fake ornithe jar").digest("hex"));
  assert.equal(manifest.mod_version, "0.19.0");
});

test("refuses extra jars, a missing argument, an unsafe version and staged leftovers", async () => {
  const jar = path.join(tmpRoot, "Cobblify-1.8.9-ornithe-0.19.1.jar");
  await writeFile(jar, "fake");
  const fresh = async (name) => {
    const dir = path.join(tmpRoot, name);
    await mkdir(dir);
    return dir;
  };
  await assert.rejects(run(process.execPath, [TOOL, await fresh("a"), jar, jar, "0.19.1"]), /usage/);
  await assert.rejects(run(process.execPath, [TOOL, await fresh("b"), jar]), /usage/);
  await assert.rejects(run(process.execPath, [TOOL, await fresh("c"), jar, "0.19.1;rm"]), /unsafe version/);
  const used = await fresh("d");
  await writeFile(path.join(used, "manifest.json"), "{}");
  await assert.rejects(run(process.execPath, [TOOL, used, jar, "0.19.1"]), /refusing to overwrite/);
});

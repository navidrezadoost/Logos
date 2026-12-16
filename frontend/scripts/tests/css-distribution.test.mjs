// Regression guard for the native frontend CSS distribution contract.
//
// `resources/templates/index.mustache` links `css/main.css`, `css/ui.css` and,
// in debug builds, `css/debug.css`. The asset build wrote `main.css` and
// `debug.css`, but `ui.css` is copied from the shared UI package build. On a
// fresh checkout that copy ran before `resources/public/css/` existed and
// failed silently, so `index.html` linked a stylesheet that 404ed.
//
// Run: node --test scripts/tests/css-distribution.test.mjs
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

import { linkedStylesheets, verifyDistributionCss } from "../_helpers.js";

const here = path.dirname(fileURLToPath(import.meta.url));
const frontend = path.resolve(here, "../..");

const read = (rel) => readFileSync(path.join(frontend, rel), "utf8");

test("index.html links main.css, ui.css and debug.css", () => {
  const links = linkedStylesheets(read("resources/templates/index.mustache"));
  assert.deepEqual(links.map((link) => link.file).sort(), [
    "debug.css",
    "main.css",
    "ui.css",
  ]);
  assert.equal(links.find((l) => l.file === "debug.css").debugOnly, true);
  assert.equal(links.find((l) => l.file === "main.css").debugOnly, false);
  assert.equal(links.find((l) => l.file === "ui.css").debugOnly, false);
});

test("the ui.css copy creates its target directory and fails loudly", () => {
  const viteConfig = read("packages/ui/vite.config.mts");
  // The directory must exist before the copy: on a fresh checkout the
  // postinstall build of @penpot/ui runs before build:app:assets creates it.
  const mkdir = viteConfig.indexOf("mkdirSync(");
  const copy = viteConfig.indexOf("copyFileSync(");
  assert.ok(mkdir !== -1 && copy !== -1 && mkdir < copy);
  // A failed copy has to break the build instead of leaving index.html
  // linking a stylesheet that is not there.
  const closeBundle = viteConfig.slice(
    viteConfig.indexOf("closeBundle:"),
    viteConfig.indexOf("export default"),
  );
  assert.doesNotMatch(closeBundle, /try\s*\{/);
  assert.doesNotMatch(closeBundle, /Error copying css file/);
});

test("the asset build verifies the linked stylesheets exist", () => {
  assert.match(
    read("scripts/build-app-assets.js"),
    /ensureDistributionCss\(\)/,
  );
  assert.match(
    read("scripts/_helpers.js"),
    /export async function ensureDistributionCss/,
  );
  assert.match(
    read("scripts/_helpers.js"),
    /export function verifyDistributionCss/,
  );
});

test("verifyDistributionCss accepts the real template", () => {
  const missing = verifyDistributionCss(
    read("resources/templates/index.mustache"),
    { isDebug: true, exists: () => true },
  );
  assert.deepEqual(missing, []);
});

test("verifyDistributionCss reports a missing ui.css", () => {
  const missing = verifyDistributionCss(
    read("resources/templates/index.mustache"),
    { isDebug: true, exists: (file) => file !== "ui.css" },
  );
  assert.deepEqual(missing, ["ui.css"]);
});

test("verifyDistributionCss does not require debug.css in production", () => {
  const missing = verifyDistributionCss(
    read("resources/templates/index.mustache"),
    { isDebug: false, exists: () => true },
  );
  assert.deepEqual(missing, []);
  const prodMissing = verifyDistributionCss(
    read("resources/templates/index.mustache"),
    { isDebug: false, exists: (file) => file !== "debug.css" },
  );
  assert.deepEqual(prodMissing, []);
});

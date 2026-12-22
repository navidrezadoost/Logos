// Regression test for the SCSS spacing scale.
//
// Keep the merge dialog tied to the shared $s-600 spacing token while retaining
// its responsive viewport limit. The compiled value must remain 37.5rem.
//
// Run: node --test scripts/tests/scss-tokens.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import path from "node:path";
import { fileURLToPath } from "node:url";

import * as sass from "sass-embedded";
import { readFile } from "node:fs/promises";

const here = path.dirname(fileURLToPath(import.meta.url));
const frontend = path.resolve(here, "../..");

const loadPaths = [
  path.join(frontend, "node_modules/animate.css"),
  path.join(frontend, "resources/styles/common/"),
  path.join(frontend, "resources/styles"),
  path.join(frontend, "src/app/main/ui/"),
];

test("spacing scale defines the $s-600 token referenced by branches.scss", async () => {
  // Compile the affected stylesheet directly and verify the source token use.
  const entry = path.join(frontend, "src/app/main/ui/workspace/branches.scss");
  const source = await readFile(entry, "utf8");
  assert.match(
    source,
    /inline-size:\s*min\(deprecated\.\$s-600,\s*90vw\)/,
    "merge dialog should use the $s-600 token",
  );
  const result = sass.compile(entry, { loadPaths });

  // The merge dialog overrides the base dialog width (25rem) with
  // $s-600 = 0.25rem * 150 = 37.5rem.
  assert.match(
    result.css,
    /merge-dialog\s*\{[^}]*inline-size:\s*min\(37\.5rem, 90vw\)/,
    "merge dialog should be 37.5rem wide ($s-600)",
  );
});

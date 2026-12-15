// Regression test for the SCSS spacing scale.
//
// `workspace/branches.scss` referenced `deprecated.$s-600`, but
// `resources/styles/common/refactor/spacing.scss` never defined it, so the
// whole CSS asset build failed with "Undefined variable". This test compiles
// the affected stylesheet and asserts the merge dialog resolves to the
// intended 600-unit width (37.5rem = 0.25rem * 150). It fails on the source
// before the token is defined and passes once it is.
//
// Run: node --test scripts/tests/scss-tokens.test.mjs

import test from "node:test";
import assert from "node:assert/strict";
import path from "node:path";
import { fileURLToPath } from "node:url";

import * as sass from "sass-embedded";

const here = path.dirname(fileURLToPath(import.meta.url));
const frontend = path.resolve(here, "../..");

const loadPaths = [
  path.join(frontend, "node_modules/animate.css"),
  path.join(frontend, "resources/styles/common/"),
  path.join(frontend, "resources/styles"),
  path.join(frontend, "src/app/main/ui/"),
];

test("spacing scale defines the $s-600 token referenced by branches.scss", () => {
  // Compile the affected stylesheet directly. Before the token exists this
  // throws "Undefined variable"; after the fix it resolves to 37.5rem.
  const entry = path.join(frontend, "src/app/main/ui/workspace/branches.scss");
  const result = sass.compile(entry, { loadPaths });

  // The merge dialog overrides the base dialog width (25rem) with
  // $s-600 = 0.25rem * 150 = 37.5rem.
  assert.match(
    result.css,
    /merge-dialog\s*\{[^}]*inline-size:\s*37\.5rem/,
    "merge dialog should be 37.5rem wide ($s-600)",
  );
});

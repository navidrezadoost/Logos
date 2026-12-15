// Focused guard for the Slate-Blue inspector skin.
//
// Compiles the real `sidebar.scss` entry with the same load paths the app
// build uses, then checks that the skin is opt-in: every custom property it
// defines must sit inside a `[data-logos-skin=slate-blue]` selector, the dark
// and light roots must both exist, and the accent must not leak globally.
import { test } from "node:test";
import assert from "node:assert/strict";
import * as sass from "sass-embedded";
import { readFileSync } from "node:fs";

const ENTRY = "src/app/main/ui/workspace/sidebar.scss";
const PARTIAL = "resources/styles/workspace/sidebar/_slate_blue.scss";

const css = sass.compile(ENTRY, {
  loadPaths: [
    "node_modules/animate.css",
    "resources/styles/common/",
    "resources/styles",
    "src/app/main/ui/",
  ],
  sourceMap: false,
}).css;

const count = (re) => (css.match(re) ?? []).length;

test("sidebar.scss imports the Slate-Blue skin", () => {
  const source = readFileSync(ENTRY, "utf8");
  assert.match(source, /@use "workspace\/sidebar\/slate_blue";/);
});

test("the skin has a dark and a light root", () => {
  assert.equal(count(/(^|\n)\[data-logos-skin=slate-blue\] \{/g), 1);
  assert.equal(count(/(^|\n):global\(body\.light\) \[data-logos-skin=slate-blue\] \{/g), 1);
});

test("skin custom properties stay inside the opt-in scope", () => {
  const blocks = css.split("}");
  const scoped = blocks.filter((block) =>
    block.includes("[data-logos-skin=slate-blue]"),
  );
  const unscoped = blocks.filter(
    (block) =>
      /--logos-inspector-[a-z-]+:/.test(block) &&
      !block.includes("[data-logos-skin=slate-blue]"),
  );
  assert.ok(scoped.length >= 2, "expected scoped blocks to define the tokens");
  assert.deepEqual(unscoped, [], "no skin token may be defined outside the scope");
});

test("the accent is defined once per theme and never globally", () => {
  assert.equal(count(/--logos-inspector-accent: #0383ff;/g), 2);
  assert.equal(count(/--color-accent-primary: var\(--logos-inspector-accent\);/g), 2);
});

test("the partial lives outside src/ so the build compiles it once", () => {
  // `scripts/_helpers.js` compiles every .scss under src/; keeping the skin in
  // resources/styles means it is only emitted through the sidebar import.
  const source = readFileSync(PARTIAL, "utf8");
  assert.match(source, /\[data-logos-skin="slate-blue"\]/);
});

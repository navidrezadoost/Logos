// Regression guard for the native frontend CSS distribution contract.
//
// `resources/public/index.html` links `css/main.css`, `css/ui.css` and, in
// debug builds, `css/debug.css`. The asset build wrote `main.css` and
// `debug.css`, but `ui.css` is copied from the shared UI package build. On a
// fresh checkout that copy ran before `resources/public/css/` existed and
// failed silently, so `index.html` linked a stylesheet that 404ed.
//
// The check runs on the generated HTML rather than on the template, and it
// requires each linked stylesheet to be a readable, non-empty regular file.
//
// Run: node --test scripts/tests/css-distribution.test.mjs
import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, mkdirSync, writeFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

import {
  checkStylesheetFile,
  excludedStylesheetReason,
  linkedStylesheets,
  verifyDistributionCss,
} from "../_helpers.js";

const here = path.dirname(fileURLToPath(import.meta.url));
const frontend = path.resolve(here, "../..");

// A minimal generated page: the stylesheet links are the ones a browser would
// load, with the version query string the templates add.
function page(hrefs) {
  const links = hrefs
    .map((href) => `<link href="${href}" rel="stylesheet" type="text/css" />`)
    .join("\n");
  return `<!doctype html><html><head>\n${links}\n</head><body></body></html>`;
}

// `files` maps a path under `resources/public/` to its content; `null` makes
// a directory, and every missing parent directory is created first.
function withCssDir(files) {
  const dir = mkdtempSync(path.join(tmpdir(), "logos-css-"));
  mkdirSync(path.join(dir, "css"), { recursive: true });
  for (const [name, content] of Object.entries(files)) {
    if (name === "css") continue;
    const target = path.join(dir, name);
    if (content === null) {
      mkdirSync(target, { recursive: true });
    } else {
      mkdirSync(path.dirname(target), { recursive: true });
      writeFileSync(target, content);
    }
  }
  return dir;
}

function cleanup(dir) {
  rmSync(dir, { recursive: true, force: true });
}

test("linkedStylesheets reads the rendered page links", () => {
  const links = linkedStylesheets(
    page([
      "css/main.css?version=develop",
      "css/ui.css?version=develop",
      "./css/debug.css?version=develop",
    ]),
  );
  assert.deepEqual(
    links.map((link) => link.file),
    ["css/main.css", "css/ui.css", "css/debug.css"],
  );
  // The raw href keeps the query string the template added.
  assert.equal(links[0].href, "css/main.css?version=develop");
});

test("linkedStylesheets ignores non-stylesheet links", () => {
  const html = `<!doctype html><html><head>
    <link rel="icon" href="images/favicon.svg" />
    <link rel="preload" as="style" href="css/preload.css" />
    <link rel="" href="css/rel-empty.css" />
    <link rel="stylesheet" />
    <link rel="stylesheet" href="css/only.css" />
  </head></html>`;
  assert.deepEqual(
    linkedStylesheets(html).map((link) => link.file),
    ["css/only.css"],
  );
});

test("verifyDistributionCss accepts the real generated page", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
    "css/ui.css": "body {}",
    "css/debug.css": "body {}",
  });
  try {
    const html = page([
      "css/main.css?version=develop",
      "css/ui.css?version=develop",
      "css/debug.css?version=develop",
    ]);
    assert.deepEqual(verifyDistributionCss(html, { baseDir: dir }), []);
  } finally {
    cleanup(dir);
  }
});

test("verifyDistributionCss reports a missing stylesheet", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
  });
  try {
    const html = page(["css/main.css", "css/ui.css"]);
    assert.deepEqual(verifyDistributionCss(html, { baseDir: dir }), [
      { file: "ui.css", reason: "missing" },
    ]);
  } finally {
    cleanup(dir);
  }
});

test("verifyDistributionCss rejects a directory named like a stylesheet", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
    "css/ui.css": null,
  });
  try {
    const html = page(["css/main.css", "css/ui.css"]);
    assert.deepEqual(verifyDistributionCss(html, { baseDir: dir }), [
      { file: "ui.css", reason: "directory" },
    ]);
  } finally {
    cleanup(dir);
  }
});

test("verifyDistributionCss rejects an empty placeholder stylesheet", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
    "css/ui.css": "",
  });
  try {
    const html = page(["css/main.css", "css/ui.css"]);
    assert.deepEqual(verifyDistributionCss(html, { baseDir: dir }), [
      { file: "ui.css", reason: "empty" },
    ]);
  } finally {
    cleanup(dir);
  }
});

test("verifyDistributionCss checks a debug stylesheet only when linked", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
    "css/ui.css": "body {}",
    // No debug.css: a production page does not link it.
  });
  try {
    const production = page(["css/main.css", "css/ui.css"]);
    assert.deepEqual(verifyDistributionCss(production, { baseDir: dir }), []);

    const development = page(["css/main.css", "css/ui.css", "css/debug.css"]);
    assert.deepEqual(verifyDistributionCss(development, { baseDir: dir }), [
      { file: "debug.css", reason: "missing" },
    ]);
  } finally {
    cleanup(dir);
  }
});

test("verifyDistributionCss skips stylesheets hosted outside css/", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
  });
  try {
    const html = page([
      "css/main.css",
      "https://example.invalid/extra.css",
      "vendor/vendor.css",
    ]);
    assert.deepEqual(verifyDistributionCss(html, { baseDir: dir }), []);
  } finally {
    cleanup(dir);
  }
});

test("verifyDistributionCss ignores paths that climb out of css/", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
    // A file at the root that a `css/../` href would reach.
    "secret.css": "body {}",
  });
  try {
    const html = page([
      "css/main.css",
      "css/../secret.css",
      "css/nested/../../secret.css",
    ]);
    // The href resolves outside css/, so it is not a generated stylesheet and
    // the check neither fails on it nor reads the file it points to.
    assert.deepEqual(verifyDistributionCss(html, { baseDir: dir }), []);
  } finally {
    cleanup(dir);
  }
});

test("verifyDistributionCss rejects a missing ./css/ui.css", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
  });
  try {
    const html = page(["css/main.css", "./css/ui.css"]);
    assert.deepEqual(verifyDistributionCss(html, { baseDir: dir }), [
      { file: "ui.css", reason: "missing" },
    ]);
  } finally {
    cleanup(dir);
  }
});

test("verifyDistributionCss rejects a missing /css/ui.css", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
  });
  try {
    const html = page(["css/main.css", "/css/ui.css"]);
    assert.deepEqual(verifyDistributionCss(html, { baseDir: dir }), [
      { file: "ui.css", reason: "missing" },
    ]);
  } finally {
    cleanup(dir);
  }
});

test("verifyDistributionCss accepts valid relative CSS references", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
    "css/ui.css": "body {}",
  });
  try {
    // The three ways a page can name the same local stylesheet all pass the
    // outcome check, with the query string and fragment ignored.
    const html = page([
      "css/main.css?version=develop",
      "./css/ui.css?version=develop#frag",
      "/css/ui.css?version=develop",
    ]);
    assert.deepEqual(verifyDistributionCss(html, { baseDir: dir }), []);
  } finally {
    cleanup(dir);
  }
});

test("verifyDistributionCss does not treat protocol-relative URLs as local", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
  });
  try {
    // No local css/vendor.css exists. A protocol-relative URL resolves to
    // another origin, so it must not be demanded from the css directory.
    const html = page(["css/main.css", "//cdn.example/css/vendor.css"]);
    assert.deepEqual(verifyDistributionCss(html, { baseDir: dir }), []);
    assert.equal(
      excludedStylesheetReason(linkedStylesheets(html)[1]),
      "external",
    );
  } finally {
    cleanup(dir);
  }
});

test("verifyDistributionCss does not inspect files outside the distribution", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
    // Real files outside css/ that an escaping href could reach on disk.
    "secret.css": "body {}",
    "outside/passwd.css": "body {}",
  });
  try {
    const inspected = [];
    const html = page([
      "css/main.css",
      "css/../secret.css",
      "css/../../outside/passwd.css",
      "..",
    ]);
    const problems = verifyDistributionCss(html, {
      baseDir: dir,
      check: (file, baseDir) => {
        inspected.push(file);
        return checkStylesheetFile(file, baseDir);
      },
    });
    // Only the css/ stylesheet reached the file check; the escaping hrefs
    // were skipped before any filesystem access.
    assert.deepEqual(inspected, ["css/main.css"]);
    assert.deepEqual(problems, []);
    assert.deepEqual(
      linkedStylesheets(html)
        .slice(1)
        .map((link) => excludedStylesheetReason(link)),
      ["outsideCss", "outsideCss", "outsideCss"],
    );
  } finally {
    cleanup(dir);
  }
});

test("checkStylesheetFile rejects unreadable files", () => {
  const dir = withCssDir({
    css: null,
    "css/locked.css": "body {}",
  });
  try {
    // Root ignores the mode bits, so only assert the outcome when the
    // unreadable mode actually takes effect.
    const locked = path.join(dir, "css/locked.css");
    const fs = process.getBuiltinModule("node:fs");
    fs.chmodSync(locked, 0);
    const reason = checkStylesheetFile("css/locked.css", dir);
    if (process.getuid?.() === 0) {
      assert.equal(reason, null);
    } else {
      assert.equal(reason, "unreadable");
    }
    fs.chmodSync(locked, 0o644);
  } finally {
    cleanup(dir);
  }
});

test("checkStylesheetFile accepts a non-empty regular file", () => {
  const dir = withCssDir({
    css: null,
    "css/main.css": "body {}",
  });
  try {
    assert.equal(checkStylesheetFile("css/main.css", dir), null);
  } finally {
    cleanup(dir);
  }
});

test("the ui.css copy creates its target directory and fails loudly", () => {
  const fs = process.getBuiltinModule("node:fs");
  const viteConfig = fs.readFileSync(
    path.join(frontend, "packages/ui/vite.config.mts"),
    "utf8",
  );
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

test("the asset build validates the generated index.html", () => {
  const fs = process.getBuiltinModule("node:fs");
  const helpers = fs.readFileSync(
    path.join(frontend, "scripts/_helpers.js"),
    "utf8",
  );
  const builder = fs.readFileSync(
    path.join(frontend, "scripts/build-app-assets.js"),
    "utf8",
  );
  assert.match(builder, /ensureDistributionCss\(\)/);
  assert.match(
    helpers,
    /resources\/public\/index\.html/,
    "validation must read the generated index.html",
  );
  assert.match(helpers, /export async function ensureDistributionCss/);
  assert.match(helpers, /export function verifyDistributionCss/);
  assert.match(helpers, /export function checkStylesheetFile/);
  assert.doesNotMatch(
    helpers,
    /export function linkedStylesheets\(template\)/,
    "the template line parser is gone",
  );
});

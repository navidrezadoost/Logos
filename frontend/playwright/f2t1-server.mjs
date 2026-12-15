// Static file server for the V1-F2-T1 file-card keyboard qualification.
//
// It serves a built `resources/public` tree unchanged, and synthesizes the
// generated `js/config.js` that `scripts/build-app-assets.js` normally writes.
// That keeps the browser qualification independent of the asset build step
// (which needs a working `rsync` and is unrelated to the keyboard contract).
//
// Usage:
//   node playwright/f2t1-server.mjs <public-dir> [port]
//
// The served `config.js` never turns on feature flags; the Playwright spec
// rewrites `penpotFlags` per test via `page.route`, exactly like the existing
// Aurora dashboard acceptance spec.

import express from "express";
import compression from "compression";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const publicDir = path.resolve(process.argv[2] ?? path.join(here, "..", "resources", "public"));
const port = Number(process.argv[3] ?? process.env.F2T1_PORT ?? 3000);

const CONFIG_JS = [
  'var penpotFlags = "";',
  'var penpotThemes = "";',
  'var penpotVersion = "0.0.0";',
  'var penpotBuildDate = "unknown";',
  'var penpotVersionTag = "develop";',
  "",
].join("\n");

const app = express();
app.use(compression());

app.get("/js/config.js", (_req, res) => {
  res.type("application/javascript").send(CONFIG_JS);
});

app.use(express.static(publicDir));

app.listen(port, "127.0.0.1", () => {
  console.log(`f2t1-server serving ${publicDir} at http://127.0.0.1:${port}`);
});

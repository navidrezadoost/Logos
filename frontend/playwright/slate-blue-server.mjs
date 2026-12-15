// Static file server for the V1-F4-C3 Slate-Blue inspector qualification.
//
// Serves a built `resources/public` tree unchanged and synthesizes the
// generated `js/config.js`. The spec rewrites `penpotFlags` per test through
// `page.route`, so this file only has to exist and parse.
//
// Usage: node playwright/slate-blue-server.mjs <public-dir> [port]

import express from "express";
import compression from "compression";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const publicDir = path.resolve(
  process.argv[2] ?? path.join(here, "..", "resources", "public"),
);
const port = Number(process.argv[3] ?? process.env.SLATE_BLUE_PORT ?? 3020);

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
  console.log(`slate-blue-server serving ${publicDir} at http://127.0.0.1:${port}`);
});

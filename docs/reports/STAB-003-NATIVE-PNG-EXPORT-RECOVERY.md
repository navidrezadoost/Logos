# STAB-003 Native PNG Export Recovery — investigation record

Status: investigation complete, no product source change made.
Base: `7bc873b9330e82ee9386018261b415b4726925ea` (Merge origin/development into
`deepseek_develop`, tree `7f5be6c0…`), branch `deepseek_develop`.

## Scope

Reproduce the historical QA failure "ordinary saved design failed to produce
PNG download within observation period" (P0-044 R2, 2026-12-15) on the current
baseline, find its origin, and change product code only if the defect still
reproduces. The native exporter was not replaced, authorization was not
weakened, and no timeout was raised.

## Method

Isolated runtime, separate from the historical QA runtime and from the other
agent's services:

- PostgreSQL 18.7 on port 5563 (own data directory), Valkey 9.1.2 on port 6403.
- Backend from this tree on 127.0.0.1:3473 (fs object storage, own directory).
- Exporter built from this tree (`exporter/target/app.js`) on 127.0.0.1:6073.
- A local proxy on 127.0.0.1:3474 that mirrors the devenv nginx topology:
  `/api/export*` to the exporter, `/api|/assets|/internal|/ws` to the backend,
  static files from the built frontend, `X-Accel-Redirect` asset handling, and
  generated `js/config.js` / `js/config-render.js`.
- Two synthetic users. Playwright (Chromium) drives the real workspace UI to
  draw a Board, a Rectangle, and a Text layer inside the board, saves, reloads,
  clicks "Add export" and "Export 1 element", and records the download.

## What the historical failure was

The P0-044 evidence log shows the download wait timing out after 30000 ms. In
that runtime the proxy forwarded `/api` to the backend only. Nothing on that
origin served `/api/export` (the exporter) and the proxy did not serve the
asset `X-Accel-Redirect` that the backend returns for the exported file. That
proxy limitation is the likely origin; the historical setup was not the
devenv nginx topology from `docker/devenv/files/nginx.conf`.

## Reproduction on the isolated runtime

The failure reproduced once, and the cause was runtime configuration:

1. First attempt with `PENPOT_INTERNAL_URI` pointing at the **backend**:
   `POST /api/export` returned 500. The exporter log showed it opened
   `http://127.0.0.1:3473/render.html` (the backend has no such page, 404), so
   the exporter waited for `#screenshot-<id>` for 10 s and failed. The
   frontend showed the job error and no download arrived.
2. The proxy returned the backend's 204 + `X-Accel-Redirect` untouched, so the
   browser download of the file was cancelled (empty file).

Both are wiring facts of the runtime, not product defects. The docker set-up
points the exporter's internal URI at the **frontend** container
(`PENPOT_INTERNAL_URI: http://penpot-frontend:8080`, which serves `render.html`)
and nginx handles `X-Accel-Redirect` through `@handle_redirect`.

## Result after the runtime was wired as designed

Run: `export-smoke` on the fixture after exporter `PENPOT_INTERNAL_URI` was set
to the frontend origin (127.0.0.1:3474) and the proxy handled accel redirects.

- `add-export` `update-file` response: 200.
- Network: one `POST /api/export` → 200 (no other API calls).
- Websocket: `export-update` progress done 0 → done 1, `mtype image/png`.
- Download: `Board.png`, 4491 bytes, signature `89504e470d0a1a0a`.
- PNG decoded: 347×350, RGB (color type 2), 257 distinct colors.
- Pixel check: white board 347×350; rectangle `#B1B2B5` at x 77–230,
  y 70–229; dark text pixels at x 116–316, y 123–133 (the typed token).
  Content outside the board was correctly not exported.
- Browser console errors: 0; page errors: 0. Elapsed: ~2.6 s.

## Repeat run and selection-dependent path

A repeat run on the same fixture returned `Board.zip` (10896 bytes, PK zip
signature) instead of a single PNG. The frontend sent `:force-multiple true`
with three identical entries for the selected Board. The zip holds
`Board.png`, `Board-2.png`, `Board-3.png`, each 4491 bytes and byte-identical
to the single PNG from the first run (same SHA-256 prefix `252105d6`). The
download arrived in 2259 ms and no export failure appeared. The first run
selected only the Board and got one PNG. The zip path is the normal
multi-export behaviour, not a failure.

## Negative authorization checks

With a second authenticated user:

- `get-file` and `get-page` on the owner's file → 404.
- Render page as the other user → `get-page` 404, no `#screenshot-*` element.
- Exporter request carrying the other user's session cookie and the owner's
  `:profile-id` in the body: job handle accepted, job ends in `error`
  (`#screenshot…` timeout); with `:wait true` → HTTP 500 with the locator
  timeout. The session profile wins over the body profile.
- Fetching the owner's exported tempfile asset as the other user → 404;
  without authentication → 401.

Authorization is enforced along the export path and was not touched.

Additional checks for anonymous callers on the legacy `POST /api/export`:

- No session, body `:profile-id` set to the owner, `:wait true` → 400
  (`render-params`: `:token nil`).
- No session, body `:profile-id` set to the owner, `:wait false` → HTTP 200
  with a resource handle, then the job ends in `state="error"` with the same
  `render-params` spec assertion. No PNG is uploaded or delivered.
- `POST /api/export/jobs` without a session → 401 `authentication-required`.

The 200 handle for the anonymous async call is the legacy contract: it
never results in a rendered artifact. Recorded here, not changed.

## Exporter test suite

`exporter/test/exporter_tests` (22 tests, 68 assertions) passes on this
baseline (`exit 0`, log `/tmp/stab003/logs/exporter-tests.log`). These tests
cover job state, scheduler, renderer, shell, wasm pool and HTTP listen; none
cover `resolve-profile-id` or the legacy body-profile fallback.

## Observations, not fixed

- `js/config-render.js` is referenced by the render page but is not generated
  by any build script in this tree nor referenced in `docker/`. Serving the
  render page therefore logs a console `SyntaxError` inside the export
  browser. It does not affect the export result (run above passes), and the gap
  predates this task. Recorded for the owners; no change was made here.
- The frontend sent `:is-wasm false` because the wasm frontend renderer was not
  initialized in this runtime. The exporter then used its browser bitmap
  renderer successfully. Not a defect for this task.

## Disposition

The historical failure does not reproduce on the current baseline when the
exporter service is wired as the product expects (exporter reachable at
`/api/export`, exporter internal URI at the frontend origin serving
`render.html`, accel-redirect asset delivery). No product source change is
proposed; the evidence above is the deliverable. If a runtime lacks a separate
exporter or accel-redirect handling, export will fail as the historical log
shows, so QA environments must run the nginx/exporter topology.

# STAB-003 Native PNG Export Recovery — investigation record

Status: investigation complete for the historical renderer failure. The
authentication observations below were made before PR #122 and are superseded
by the current legacy-handler authentication boundary.
Base: `7bc873b9330e82ee9386018261b415b4726925ea` (Merge origin/development into
`deepseek_develop`, tree `7f5be6c0…`), branch `deepseek_develop`.
Corrected by STAB-003-R2: the authorization statement, accel-redirect security
guidance and the reviewer's reproduction note were revised after EXPORT-AUTH-001
(PR #122). The historical observations are kept, but they do not describe the
corrected implementation.

## Scope

Reproduce the historical QA failure "ordinary saved design failed to produce
PNG download within observation period" (P0-044 R2, 2026-12-15) on the current
baseline, find its origin, and change product code only if the defect still
reproduces. The native exporter was not replaced, authorization was not
weakened, and no timeout was raised.

## Result summary

- The historical failure reproduced on an isolated native runtime only while
  the runtime wiring was incomplete (exporter internal origin, accel-redirect
  delivery). Both causes are runtime configuration, not product defects.
- With the wiring the product expects, a native PNG export succeeds from the
  real workspace UI: valid 347×350 RGB PNG with the drawn shapes. This was
  observed in the author's isolated runtime; an independent reviewer has not
  yet reproduced it.
- The successful path used the exporter's **browser bitmap renderer**
  (`render.html` in headless Chromium). It is **not** WASM export acceptance:
  the frontend render-wasm module was not initialized in this runtime, so the
  request carried `:is-wasm false` and the exporter did not use its
  headless WASM workers. WASM raster export was not exercised here.
- No product source change is proposed.

## Required toolchain and service versions

| Component | Version |
| --- | --- |
| JDK | OpenJDK 27 (system default Java 21 fails to start this tree) |
| Node.js | 24.13.1 |
| pnpm | 12.16.1 |
| Clojure CLI | 1.12.6.1673 |
| PostgreSQL | 18.7 |
| Valkey | 9.1.2 |
| Rust (render-wasm) | 1.91.0, target `wasm32-unknown-emscripten` |
| Emscripten SDK | required by `render-wasm/build` (`EMSDK_ROOT`) |
| Playwright (frontend and exporter) | declared `1.63.0` in both `package.json` files; the workspace modules used by the scripts resolved to `1.62.1` |
| Chromium (Playwright browser) | installed under `PLAYWRIGHT_BROWSERS_PATH` |

The reverse proxy used for the smoke run was a small local Node proxy that
mirrors the devenv nginx topology (`docker/devenv/files/nginx.conf`). A real
nginx 1.30.5 is equivalent if configured as in that file.

## Build entry points

All commands run from the repository root with `JAVA_HOME` pointing at the
JDK 27 install.

1. render-wasm artifacts (needed by exporter and frontend):
   - `render-wasm/build export` → `exporter/resources/wasm/render-wasm.js`,
     `render-wasm.wasm`, and `exporter/src/app/wasm/shared.js`.
   - `render-wasm/build frontend` → `frontend/resources/public/js/render-wasm.js`,
     `render-wasm.wasm`, `js/worker/render.js`, and
     `frontend/src/app/render_wasm/api/shared.js`.
   - The run used the default debug mode (`NODE_ENV` unset). These artifacts
     are fine for functional checks and are not release hashes.
   - `frontend/src/app/render_wasm/api/shared.js` must exist before the
     frontend shadow-cljs build; run the frontend render-wasm build first.
2. Frontend (`frontend/`):
   - `clojure -M:dev:shadow-cljs release main worker` (`build:app:main`).
   - `node ./scripts/build-libs.js` (`build:app:libs`).
   - `node ./scripts/build-app-assets.js` (`build:app:assets`).
   - `js/config.js` is not produced by these scripts; the proxy generated it
     (see reverse proxy).
3. Exporter (`exporter/`):
   - `pnpm install --frozen-lockfile`.
   - `clojure -M:dev:shadow-cljs release main` (`build:app`) → `target/app.js`.

## Service environment variables

Names only; values are example placeholders.

Backend (`clojure -A:dev -M -m app.main` in `backend/`):

- `PENPOT_HTTP_SERVER_PORT`, `PENPOT_HTTP_SERVER_HOST`, `PENPOT_HOST`
- `PENPOT_TENANT` (default tenant)
- `PENPOT_PUBLIC_URI` (frontend origin)
- `PENPOT_DATABASE_URI`, `PENPOT_DATABASE_USERNAME`,
  `PENPOT_DATABASE_PASSWORD`
- `PENPOT_REDIS_URI`
- `PENPOT_OBJECTS_STORAGE_BACKEND=fs`,
  `PENPOT_OBJECTS_STORAGE_FS_DIRECTORY`
- `PENPOT_FLAGS`: the run disabled integrations it did not run (smtp, ldap,
  oidc, repls, webhooks, quotes, admin-console, telemetry, rpc limits, account
  lockout, user feedback) and enabled `login-with-password`,
  `backend-worker`, `backend-asserts`, file data maps, file schema validation,
  redis cache, snapshots, access tokens. `disable-admin-console` is required
  for local registration: with the default admin console on, profile
  registration fails when the console service is unreachable.

Exporter (`node target/app.js` in `exporter/`):

- `PENPOT_PUBLIC_URI` (frontend origin)
- `PENPOT_INTERNAL_URI` (see next section)
- `PENPOT_REDIS_URI`
- `PENPOT_HTTP_SERVER_PORT`, `PENPOT_HTTP_SERVER_HOST`
- `PENPOT_TENANT`
- `PENPOT_SECRET_KEY`
- `PENPOT_EXPORTER_SHARED_KEY` (the exporter's management key; backend must
  accept the same value)
- `PENPOT_TEMPDIR` (job temporary files)
- `PENPOT_FLAGS`: `disable-secure-session-cookies`, `enable-feature-render-wasm`
  were set; the run did not depend on the WASM renderer because the frontend
  sent `:is-wasm false`.

## Exporter internal-origin configuration

`PENPOT_INTERNAL_URI` must be the **frontend origin** (the reverse proxy),
not the backend. The exporter opens `render.html` and fetches assets from this
origin, and calls the backend `get-profile` RPC through it as well.

- Wrong value (backend origin): the backend has no `render.html` and returns
  404; the exporter waits for `#screenshot-<id>` for 10 s and the job fails
  with `locator.waitFor: Timeout 10000ms exceeded`. This was the first
  reproduction of the failure on the isolated runtime.
- Correct value (frontend origin): the render page loads and the job ends
  `state="ended"`.

The docker compose sets `PENPOT_INTERNAL_URI` to the frontend container
(`http://penpot-frontend:8080`). The devenv runs all processes behind one
nginx origin, where the internal URI falls back to `PENPOT_PUBLIC_URI`.

## Reverse-proxy routing and accel-redirect behavior

The proxy mirrors `docker/devenv/files/nginx.conf`:

- `/api/export` and `/api/export/*` → exporter.
- `/api`, `/assets`, `/internal`, `/webhooks`, `/management`, `/dbg`,
  `/link-preview`, `/ws` → backend.
- `/ws/notifications` → backend with WebSocket upgrade headers forwarded
  (the frontend receives export progress on this socket).
- Everything else → static files from the built `frontend/resources/public`,
  with SPA fallback to `index.html`.

Accel redirect:

- The backend answers a tempfile asset request with `204` and an
  `X-Accel-Redirect: /internal/assets/<sharded path>` header. nginx maps that
  internal location to the backend assets directory.
- A proxy that forwards the 204 and the header untouched makes the browser
  download fail (zero-byte / cancelled file). The proxy must resolve the header
  to the stored file under `PENPOT_OBJECTS_STORAGE_FS_DIRECTORY` and return
  the file bytes with status 200.

Security requirements for any proxy or reproduction harness that resolves
accel redirects (these are constraints on the local test setup, not product
changes):

- Internal asset locations must not be directly reachable by external
  clients. `/internal/assets/...` is an `internal` nginx location or the
  equivalent: an external request to that path must not serve a stored file.
- Backend authorization must run before an internal redirect is resolved. The
  proxy resolves `X-Accel-Redirect` only for a response the backend produced
  for the authenticated request; never resolve a client-supplied header or a
  path without the backend check.
- Resolve the header only inside the configured storage root. Reject any
  path that escapes `PENPOT_OBJECTS_STORAGE_FS_DIRECTORY` (for example `..`
  segments, absolute paths, or symlink targets outside the root) rather than
  reading an arbitrary file.
- Do not add a bypass route, do not relax backend checks, and do not expose
  the storage directory over HTTP to make the smoke run pass. A harness that
  cannot satisfy these rules cannot be used as export evidence.

The `PENPOT_FLAGS` listed above (`disable-secure-session-cookies`,
`enable-feature-render-wasm`, the disabled integrations) are isolated local
testing configuration only. Never use this flag set in a production or
shared deployment.

## `config-render.js` during the successful run

`render.html` (generated by `frontend/scripts/_helpers.js`) includes
`./js/config-render.js`. No build script or docker file in this tree produces
that file, so the successful run served it from the reverse proxy: the proxy
returned a small script with `penpotFlags`, `penpotVersion`,
`penpotVersionTag`, `penpotPublicURI` and the other config globals for both
`/js/config.js` and `/js/config-render.js`.

Without it, the fallback `index.html` is returned for the script path and the
exporter's Chromium logs a `SyntaxError`. It did not prevent the export in this
run but should be considered a pre-existing gap in the tree.

## Synthetic fixture and smoke procedure

Sanitized procedure (fixture data is disposable; no real accounts or files):

1. Start PostgreSQL, Valkey, backend, exporter and the proxy with the
   environment above. Keep all ports and storage directories separate from
   other runtimes.
2. Create two synthetic users through `POST /api/rpc/command/register-profile`
   (password flow). The `email-verification` flag is on by default in this
   tree, so a fresh profile stays inactive until it is activated (the run
   marked the synthetic profiles active in its own database) or email
   verification is completed. Log in with
   `POST /api/rpc/command/login-with-password` and keep the `auth-token`
   cookie.
3. Owner calls `get-all-projects` and `create-file` to get a disposable file;
   record `file-id`, `page-id`, `team-id`, `project-id`.
4. Playwright (Chromium headless) opens the workspace URL with the owner's
   session:
   - wait for "Saved";
   - draw a Board (`frame` tool, drag), a Rectangle (`rect` tool), and Text
     (`text` tool) inside the board, typing a marker token into the active
     editor (`.public-DraftEditor-content`);
   - wait for the `update-file` response 200 and "Saved";
   - reload, expand the Board row in the layer tree (it starts collapsed),
     wait for the marker and "Rectangle";
   - select the Board, click "Add export" and wait for the resulting
     `update-file` 200;
   - click "Export 1 element" and wait for `page.waitForEvent("download")`.
5. Validate the downloaded file with `docs/reports/p0-007/png-content.mjs`
   (`inspectPng`) and check pixel bounds for the rectangle and marker.
6. Negative checks with the second user's session and with anonymous requests
   (see below).

Harness assertions versus application behavior:

- The single-selection run (`export-smoke`) downloaded `Board.png`, 4491 bytes,
  PNG signature `89504e470d0a1a0a`, 347×350 RGB, 257 distinct colors. Pixel
  bounds: rectangle `#B1B2B5` at x 77–230, y 70–229; dark text at x 116–316,
  y 123–133. Content outside the Board was not exported. One
  `POST /api/export` → 200, websocket progress done 0 → done 1,
  `mtype image/png`. 0 console errors, 0 page errors, ~2.6 s.
- The repeat run on the same fixture downloaded `Board.zip` (10896 bytes, PK
  signature) in 2259 ms with no export failure. The harness then exited 1
  because `inspectPng` asserted "The export is not a PNG file". That exit code
  is a **harness assertion** (it expected the single-PNG case), not an
  application error. The zip contains `Board.png`, `Board-2.png`,
  `Board-3.png`, each 4491 bytes and byte-identical to the single PNG.
- Why the repeat run produced three entries: the frontend sent
  `:force-multiple true` with three identical export entries for the selected
  Board. This is recorded as observed behavior; it is **not** shown to be the
  correct multi-selection result, and this task did not verify multi-selection
  behavior.

Historical pre-PR-#122 authorization observations (candidate before
EXPORT-AUTH-001):

- Another authenticated user: `get-file` and `get-page` on the owner's file →
  404; render page as that user → `get-page` 404, no `#screenshot-*` element;
  export request with that user's session cookie and the owner's
  `:profile-id` in the body → the session id replaces the body id, then the job
  ends in `error` after `get-page` rejects the file (with `:wait true`, HTTP
  500 locator timeout); fetching the owner's exported tempfile asset as that
  user → 404.
- Anonymous legacy `POST /api/export` with the owner's `:profile-id` in the
  body: `:wait true` → 400 (`render-params`: `:token nil`); `:wait false` →
  200 with a resource handle, then the job ends `state="error"` with the same
  spec assertion; no PNG uploaded or delivered. `POST /api/export/jobs` without
  a session → 401 `authentication-required`.

These observations are not evidence of correct request-boundary authorization.
On the tested pre-PR-#122 source, the authenticated cross-profile request
created a job under the session profile before backend resource authorization
failed. The anonymous legacy request used the caller-supplied profile id;
`:wait false` returned a resource handle after job creation. The later render
failures prevented export results, but happened after job creation. The run
did not capture notification routing or verify worker acquisition. A failed
render must not be treated as an authorization denial.

PR #122 (`62f8a72ff3a8afa7573b4a0a769ef831f60ad7c3`) changes the current
legacy handler to require a resolved session profile before calling
`export/export!`, then replaces the body profile id with that session id. At
source level, missing, invalid, expired, or unresolved sessions therefore
cannot enter the export preparation/job path. The current handler behavior has
not yet received the runtime security acceptance described in
EXPORT-AUTH-001-R2; source inspection alone is not that acceptance.

The pre-fix authenticated cross-profile request was denied later by resource
authorization, but that result does not replace the request-identity binding
check. The current identity binding and downstream resource checks are
separate controls and require separate regression evidence.

## Share-link export compatibility

The frontend viewer export path carries `share-id` into the export request
(`frontend/src/app/main/ui/inspect/exports.cljs` and
`frontend/src/app/main/data/exports/assets.cljs`). The exporter shape schema
accepts that id, and backend `get-page` passes it to file-read authorization.
The current legacy handler also preserves it for authenticated sessions.

The current handler requires a non-anonymous session profile before starting
any legacy export. Therefore an anonymous share-link request is rejected at
the exporter boundary even when its request includes `share-id`. Source review
cannot establish whether anonymous export is an intended product capability
or whether the viewer should require login for export. No guest exception or
new guest capability was added. The Product Owner must decide whether
anonymous share-link export is supported before that compatibility question
can be closed. Runtime behavior for this path remains unverified.

The historical browser run also produced a valid 347×350 PNG for the owner's
own session. That result was observed once and was not independently repeated.
The second user and anonymous requests were denied artifact retrieval (404/401)
for file, page, render and tempfile access. Those later denials do not change
the legacy handler's earlier body-profile attribution defect described above.

## Exporter test suite

`exporter/test/exporter_tests` (22 tests, 68 assertions) passes on this
baseline at `f41bd5a4` (the pre-EXPORT-AUTH-001 tree). These tests cover job
state, scheduler, renderer, shell, wasm pool and HTTP listen; none cover
`resolve-profile-id` or the legacy body-profile fallback.

After EXPORT-AUTH-001 (PR #122, candidate `5712e1a6`, identical exporter tree
in `62f8a72f`/`1f100479`) the bundle has 24 tests and 70 assertions, including
the two new `exporter-tests.auth-test` cases. Every namespace passes on its
own (`--focus exporter-tests.<ns>`: auth 2/2, export-artifact 5/27,
export-shapes 1/2, http 1/1, jobs 6/17, renderer-svg 2/4, scheduler 2/5,
shell 3/5, wasm-pool 2/7 — 24 tests / 70 assertions, all exit 0). The
unfocused `node target/tests/test.js` run aborts with
`UnhandledPromiseRejection` (`#<Promise>`) before printing the
summary, on every attempt (three times at the candidate, once in a fresh
worktree at `1f100479`). The same full run passes at `f41bd5a4` (22/68, exit
0). A diagnostic build that removed `exporter-tests.auth-test` from the
runner's list returned to the passing 22/68 full run; the abort reproduces
with only the auth test in the list, and with a synchronous variant that calls
`require-profile-id nil` and swallows the rejection. This is an exporter test
harness issue with the new auth test in the combined (unfocused) run, not a
failure of any assertion. Reported to the owners; not changed here (this PR is
documentation only).

## Independent review note (STAB-003-R2)

The reviewer has not yet reproduced the native PNG export in an independent
runtime. The 347×350 PNG result above comes from the author's isolated runtime
and remains to be independently confirmed. The EXPORT-AUTH-001 source review
candidate is `5712e1a6d5504aba711694dea24b6892bf186d2f`; its source findings
are recorded separately in this PR's review report.

## What the historical failure was

The P0-044 evidence log shows the download wait timing out after 30000 ms. In
that runtime the proxy forwarded `/api` to the backend only. Nothing on that
origin served `/api/export` (the exporter) and the proxy did not serve the
asset `X-Accel-Redirect` that the backend returns for the exported file. That
proxy limitation is the likely origin; the historical setup was not the
devenv nginx topology from `docker/devenv/files/nginx.conf`.

## Observations, not fixed

- `js/config-render.js` is referenced by the render page but is not generated
  by any build script in this tree nor referenced in `docker/`. Recorded for
  the owners; no change was made here.
- The frontend sent `:is-wasm false` because the wasm frontend renderer was
  not initialized in this runtime. The exporter then used its browser bitmap
  renderer successfully. This run does not accept or reject WASM export.
- The repeat-run zip contains three identical PNGs because the frontend sent
  three export entries with `:force-multiple true`. Not proven correct
  multi-selection behavior; not changed here.

## Disposition

The historical failure does not reproduce on the current baseline when the
exporter service is wired as the product expects (exporter reachable at
`/api/export`, exporter internal URI at the frontend origin serving
`render.html`, accel-redirect asset delivery, `config-render.js` served). No
product source change is proposed; the evidence above is the deliverable. If a
runtime lacks a separate exporter or accel-redirect handling, export will fail
as the historical log shows, so QA environments must run the nginx/exporter
topology.

Open items after STAB-003-R2:

- Independent reproduction of the native PNG export by the reviewer in its own
  runtime is still outstanding.
- Post-fix runtime acceptance of EXPORT-AUTH-001 (corrected legacy and job
  endpoints, and anonymous share-link behavior) is still outstanding. The
  authorization correction is source-reviewed only; no runtime result exists
  for it yet.

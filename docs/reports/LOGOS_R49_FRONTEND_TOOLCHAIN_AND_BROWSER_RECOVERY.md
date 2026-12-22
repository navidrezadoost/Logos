# LOGOS R49 — Frontend Toolchain and Browser Recovery

**Date:** 2026-12-22
**Branch:** `development`
**Starting HEAD:** `a545502734bfd10c0fff964029f49039d8f5fe3f`
**Fresh remote SHA:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Push/deployment:** not performed

## Preflight and isolation

The checkout was on `development` at the expected R48 commit. The remote SHA
was fetched through the approved local proxy and is an ancestor of the local
HEAD. The only pre-existing working-tree item is the untracked R33 report:

`docs/reports/LOGOS_R33_HOSTED_BACKEND_CI_VERIFICATION.md`

The R47 temporary stack remained isolated:

- Backend: `r47-backend`, host `127.0.0.1:16060`.
- PostgreSQL: `r47-postgres`, PostgreSQL 18, database `logos_r47`.
- Valkey: `r47-valkey`, logical database 2.
- Docker network: `r47-net`.
- Frontend proxy: temporary Nginx on `127.0.0.1:3449`.

No persistent developer database, production secret, migration, workflow or
authorization policy was changed.

## Pinned toolchain

The authoritative pin is in `docker/devenv/Dockerfile`:

- Emscripten: `4.0.6`.
- Rust: `1.99.0` for the full devenv image.
- The local render image used for this run contains Emscripten `4.0.6` and
  Rust `1.91.0`, matching the existing `logos-render-wasm-build:4.0.6` image.
- Node: `.nvmrc` requires `24.22.3`.
- pnpm: `12.16.1`.
- Java: the host has Java 21; the repository JVM flags require a newer runtime.
  The run used the installed Java 27 with a process-local wrapper that removed
  the unsupported `--sun-misc-unsafe-memory-access=allow` flag. No source file
  or global Java setting was changed.

The existing local image was verified with `emcc --version` and reported
Emscripten `4.0.6 (1ddaae4d2d6dfbb678ecc193bc988820d1fc4633)`. No arbitrary SDK
was installed and `/opt/emsdk` on the host was not modified.

## Build and asset evidence

The WASM build ran in the pinned local image with host networking for the
approved proxy:

```text
docker run --rm --network host \
  -v <checkout>:/workspace \
  -w /workspace/render-wasm logos-render-wasm-build:4.0.6 \
  bash -lc 'rustup default 1.91.0; rustup target add wasm32-unknown-emscripten;
  . ./_build_env frontend; . ./_build_lock; acquire_build_lock;
  cargo build; copy_target_artifacts'
```

Result: exit 0. The generated artifacts include:

- `frontend/resources/public/js/render-wasm.js`.
- `frontend/resources/public/js/render-wasm.wasm` (about 44 MiB).
- `frontend/resources/public/js/worker/render.js`.
- `frontend/src/app/render_wasm/api/shared.js`.

The official frontend commands then completed:

- `pnpm install --frozen-lockfile`: exit 0.
- `pnpm run build:app`: exit 0.
- `pnpm run build:app:assets`: exit 0.
- Generated `frontend/resources/public/index.html`: present, about 294 KiB.
- `main.js`, `libs.js`, `shared.js`, workers and translations: present.

Generated dependencies and public assets are ignored by Git and were not
staged.

## Static and unit checks

- `pnpm run check-fmt:js`: exit 0.
- `pnpm run check-fmt:scss`: exit 0.
- `pnpm run lint:js`: exit 0.
- `pnpm run test:css-distribution`: 18 passed, 0 failed.
- `pnpm run test:scss-tokens`: failed one existing assertion. The failure says
  the generated `branches.scss` content does not match the test's expected
  `$s-600` merge-dialog contract. No source change was authorized or made.
- `pnpm test`: blocked by its own `pnpm run build:wasm` step because the host
  still lacks `/opt/emsdk`; the separately executed pinned-image WASM build
  passed. The frontend unit test binary was therefore not executed by the
  standard wrapper.
- `git diff --check`: passed.

## Browser setup and execution

The repository's seven native Playwright acceptance tests were discovered.
The previous browser symlink was broken, and Playwright's CDN download for its
new Chromium build returned HTTP 403 in this environment. A locally installed
`/usr/bin/google-chrome-stable` was therefore used through a temporary
Playwright configuration with headless execution. The application was served
by a temporary Nginx configuration that served the generated assets and
proxied `/api`, `/assets` and `/ws/notifications` to `127.0.0.1:16060`.

Browser smoke evidence:

- `GET http://127.0.0.1:3449/`: HTTP 200.
- Page title: `Penpot | Full-stack design`.
- JavaScript bundles, CSS, worker and WASM resources loaded.
- The application logged `{:type :nitrate-unavailable}` from the real
  `get-profile` request and rendered “Penpot is temporarily unavailable due to
  a system issue.”
- A seeded isolated account login RPC itself returned HTTP 200 and an
  `auth-token`, but the subsequent Frontend `get-profile` request returned
  HTTP 503 because the approved Nitrate dependency is unavailable.

The native acceptance test
`authenticated native Logos Dashboard and Workspace acceptance` ran one test
and failed when `dashboard-header` did not appear after the Nitrate 503. The
failure is an integration dependency failure, not evidence for changing
permissions or bypassing Nitrate.

## Journey classification

| Journey | Result | Evidence |
|---|---|---|
| Official Frontend build | PASS | Pinned WASM, ClojureScript and asset builds completed. |
| Frontend shell load | PASS | HTTP 200 and all main resources loaded in Chrome. |
| Login RPC | PASS | Seeded account login returned HTTP 200 and cookie. |
| Session restoration in UI | BLOCKED | `get-profile` returned `nitrate-unavailable`. |
| Dashboard | BLOCKED | `dashboard-header` never appeared after the 503. |
| Organization dashboard | NOT TESTED | Session could not reach the authenticated dashboard. |
| Project discovery | NOT TESTED | Session could not reach the authenticated dashboard. |
| Branch and Review UI | NOT TESTED | Session could not reach an authenticated Project. |
| Main Merge UI | NOT TESTED | Session could not reach an authenticated Project. |
| Unauthorized navigation | NOT TESTED | No authenticated UI route was available. |

## Defects and fixes

No production correction was made. The R48 toolchain blocker was recovered by
using the repository-pinned Emscripten image and a temporary browser proxy.
The remaining application blocker is the approved Nitrate outage surfaced by
the real Frontend request. Team-derived runtime remains disabled. No licensing
or authorization boundary was bypassed.

The SCSS token test failure is retained as an open Frontend quality issue. It
was not changed because this directive does not authorize speculative styling
or assertion edits.

## Final classification

**R46 Backend Local Qualification:** PASS

**R47 Product Integration:** PARTIAL

**R48 Frontend Integration:** BLOCKED

**R49 Toolchain and Browser Recovery:** PARTIAL — the official build and real
browser execution now work, but authenticated product journeys remain blocked
by `nitrate-unavailable`, and one SCSS regression remains.

**Unpublished Hosted CI:** PENDING

**Issue #150:** PARTIAL / NO-GO

**Team-derived Runtime:** DISABLED

**Nitrate Licensing:** UNRESOLVED

**Issue #151:** NOT STARTED

## Required next steps

Provide the approved Nitrate service and licensing configuration in the
isolated environment, then rerun the same browser suite. Resolve or formally
accept the SCSS token test failure before claiming a clean Frontend quality
gate. Keep the temporary proxy, generated assets and dependency directories
outside Git; no push or deployment is authorized by R49.

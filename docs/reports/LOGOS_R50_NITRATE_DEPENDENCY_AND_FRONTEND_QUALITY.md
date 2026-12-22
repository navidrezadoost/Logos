# LOGOS R50 — Nitrate Dependency and Frontend Quality

**Date:** 2026-12-22
**Branch:** `development`
**Starting HEAD:** `3db4f0796bbe873b503ad4af3377edd6bcca3c0a`
**Remote evidence:** fresh `ls-remote` attempted at 2026-12-22T13:26:55+03:30;
GitHub returned HTTP 503 through `http://127.0.0.1:8080`. The last confirmed
published SHA remains `01509b333175b00b941a61abe7e55ea21baf1f72`.

## Nitrate call graph

The authenticated RPC is defined in
`backend/src/app/rpc/commands/profile.clj:126-144`. It loads the profile,
then calls `with-nitrate-licence` at lines 116-120 when the `:admin-console`
flag is enabled. That helper calls
`app.nitrate/add-nitrate-licence-to-profile`.

`backend/src/app/nitrate.clj:598-615` requests
`:get-subscription` through `app.nitrate/call`. The client requires
`:admin-console-uri` and the admin-console shared key
(`backend/src/app/nitrate.clj:156-165`). `with-validate` maps a missing response
or any HTTP 5xx to `:nitrate-unavailable` at lines 92-115. The exception is
re-thrown for this failure class at lines 608-610.

`backend/src/app/http/errors.clj:171-178` intentionally maps that internal
error to HTTP 503 with the sanitized body `{:type :nitrate-unavailable}`. This
keeps the dependency fail-closed and does not expose the service URL or status.

## Root cause and contract decision

The isolated R47 backend has the `admin-console` flag enabled but no reachable,
licensed Nitrate/Admin Console service. The browser reproduced the exact
failure: the shell returned HTTP 200, then authenticated `get-profile` returned
HTTP 503 and the UI rendered the static temporary-unavailable page.

This is an unavailable external dependency, not evidence that the profile RPC
or permission contract should bypass Nitrate. The accepted behavior is
**BLOCKED/PENDING** until an approved Nitrate service, shared key and license
are supplied. A local mock or permissive fallback would change the production
contract and was not introduced.

Repository configuration documents the approved deployment shape in
`docker/images/docker-compose.yaml:122-151`: Backend talks to the
`penpot-admin-console` service through `PENPOT_ADMIN_CONSOLE_URI`. No approved
Nitrate service image, credentials or license is present in this checkout.

## SCSS correction

`frontend/resources/styles/common/refactor/spacing.scss:148` defines
`$s-600` as `37.5rem`. The Branch dialog had a literal `37.5rem` at
`frontend/src/app/main/ui/workspace/branches.scss:132-134`, while the regression
test described a shared token. The smallest correction now uses
`min(deprecated.$s-600, 90vw)`, preserving the responsive viewport cap.
The test also checks the source token reference and the compiled CSS value.

## Validation evidence

- `node --test scripts/tests/scss-tokens.test.mjs`: 1 test, 1 pass, 0 fail.
- `pnpm run check-fmt:scss`: pass.
- `pnpm run check-fmt:js`: pass.
- `pnpm run lint:js`: pass (script exits successfully).
- `pnpm run test:css-distribution`: 18 tests, 18 pass.
- `pnpm run build:app:assets`: pass.
- `PATH=/tmp/r49-java-bin:$PATH pnpm run build:app`: main and worker builds
  completed (1169/913 and 924/750 files respectively); library build completed
  with 0 warnings and 0 errors. The wrapper removes an unsupported Java 27
  compatibility flag; no repository file was changed for this workaround.
- `git diff --check`: pass.

The standard host `pnpm test` wrapper still cannot run its WASM step because
host `/opt/emsdk` is absent. The pinned Emscripten 4.0.6 build image used in
R49 remains the reproducible supported path.

## Browser evidence

A real local Chrome executable loaded the generated bundle from a temporary
static/proxy server at `127.0.0.1:3449` and reached the isolated backend at
`127.0.0.1:16060`. The unauthenticated and authenticated shell loads returned
HTTP 200. The authenticated session then received HTTP 503
`nitrate-unavailable` from `get-profile`; the dashboard acceptance flow could
not reach `dashboard-header`. No browser authorization PASS is claimed.

## Required next phase

1. Provide an approved, licensed Nitrate/Admin Console endpoint and shared key.
2. Repeat authenticated dashboard, Organization, Project and Branch browser
   journeys against the same isolated backend.
3. Keep the Nitrate failure mapping and Team-derived runtime disabled.
4. Re-run hosted Backend CI after the dependency is available.

R46 remains PASS. R49 remains PARTIAL. R50 is PARTIAL: the frontend toolchain
and SCSS regression are repaired locally, but authenticated acceptance is
blocked by Nitrate. Hosted qualification is pending. Issue #150 remains
PARTIAL / NO-GO; Issue #151 has not started.

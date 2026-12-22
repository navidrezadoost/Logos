# LOGOS R48 — Frontend Runtime and Browser Integration

**Date:** 2026-12-22
**Branch:** `development`
**Starting HEAD:** `32a07805356889ade30a8ecffe8eb60202a183cf`
**Fresh remote SHA:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Push/deployment:** not performed

## Scope and isolation

Validation used the temporary R47 stack only:

- Backend: `127.0.0.1:16060`, container `r47-backend`.
- PostgreSQL: `r47-postgres`, PostgreSQL 18, database `logos_r47`.
- Valkey: `r47-valkey`, logical database 2.
- Network: Docker network `r47-net`.

The shared developer database and persistent development services were not used.
No source, migration, permission policy or workflow file was changed.

## Frontend preparation

The committed frontend lockfile was honored with:

```text
cd frontend
pnpm install --frozen-lockfile
```

The install completed successfully through the approved local HTTP proxy. It
created local dependencies only; generated dependencies are not part of the
outgoing Git diff.

The official application build was then attempted with `pnpm run build:app`.
The build reached the ClojureScript phase and stopped because the checkout does
not have the required Emscripten SDK:

```text
ERROR: EMSDK_ROOT must contain emsdk_env.sh: /opt/emsdk
```

A local Java compatibility wrapper was used only to remove an unsupported JVM
flag on the installed JDK. It did not alter repository files or bypass the
Emscripten requirement. The resulting application bundle was not produced;
`frontend/resources/public/index.html` remains absent.

Frontend formatting checks passed:

- `pnpm run check-fmt:js`: exit 0.
- `pnpm run check-fmt:scss`: exit 0.

Playwright discovery succeeded and found seven native acceptance tests, but no
browser test was executed because there was no generated application to serve.

## Browser surface

The required Chrome Control skill was initialized. The in-app browser rejected
the local backend URL with `net::ERR_BLOCKED_BY_CLIENT`. The connected Chrome
extension was unavailable, so no alternate browser surface could be used. This
is recorded as an environment limitation; it is not evidence that the UI works.

## Journey results

| Journey | Result | Evidence |
|---|---|---|
| Backend readiness | PASS | `GET /readyz` returned HTTP 200 `OK`. |
| Frontend application bundle | BLOCKED | Build requires `/opt/emsdk`; `index.html` is absent. |
| Sign-in through browser UI | NOT TESTED | No serveable bundle or browser surface. |
| Dashboard route | NOT TESTED | No serveable bundle or browser surface. |
| Organization dashboard | NOT TESTED | No serveable bundle or browser surface. |
| Project listing and navigation | NOT TESTED | No serveable bundle or browser surface. |
| Branch creation and Review UI | NOT TESTED | No serveable bundle or browser surface. |
| Main Merge UI state | NOT TESTED | No serveable bundle or browser surface. |
| UI/server authorization parity | NOT TESTED | Backend evidence exists, browser evidence does not. |

The previously recorded R47 HTTP evidence remains valid for the isolated
Backend: seeded sign-in, Organization creation/listing and Organization Project
listing passed; registration completion and Team creation remained blocked by
`nitrate-unavailable`.

## Security and product boundaries

The temporary stack preserved the approved security contract:

- Direct Project grants precede Organization governance and gated Team fallback.
- Governance visibility does not grant Project administration.
- Main Merge still requires direct Project edit authority.
- Team-derived runtime remains disabled.
- Nitrate licensing and service availability remain unresolved.

No permissions were widened and no test guard was weakened to obtain a frontend
result.

## R48 classification

**R46 Backend Local Qualification:** PASS

**R47 Product Integration:** PARTIAL

**R48 Frontend Integration:** BLOCKED — the official bundle cannot be built
without the required Emscripten SDK, and the available browser surfaces could
not open the local runtime.

**Unpublished HEAD Hosted CI:** PENDING

**Issue #150:** PARTIAL / NO-GO

**Team-derived Runtime:** DISABLED

**Nitrate:** UNRESOLVED

**Issue #151:** NOT STARTED

## Required next steps

Provide the pinned Emscripten SDK at `/opt/emsdk` or an approved equivalent,
build the official bundle, serve it through the documented local frontend
proxy, and rerun the native Playwright journeys against the isolated Backend.
Capture browser evidence for sign-in, Dashboard, Organization, Project, Branch,
Review and Main Merge states before changing the R48 classification.

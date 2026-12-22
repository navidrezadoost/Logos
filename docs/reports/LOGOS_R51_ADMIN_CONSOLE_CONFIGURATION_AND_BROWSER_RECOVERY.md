# LOGOS R51 — Admin Console Configuration and Browser Recovery

**Date:** 2026-12-22
**Branch:** `development`
**Starting HEAD:** `110c85b17aed0dcb77bf710c0708e09dec01e2e2`
**Final HEAD:** `4b93bef9b2cebe0bd3163c20e087d55361adfe67`
**Remote:** Fresh verification was attempted at 2026-12-22T13:42:25+03:30;
GitHub again returned HTTP 503 through the configured proxy. The last confirmed
published SHA remains `01509b333175b00b941a61abe7e55ea21baf1f72`.

## Configuration parity

The common flag parser in `common/src/app/common/flags.cljc:260-285` starts from
the default flag list and applies flags in order. `enable-admin-console` adds
`:admin-console`; `disable-admin-console` removes it. The Backend checks that
flag in `backend/src/app/rpc/commands/profile.clj:116-120` before calling the
Nitrate licence enrichment.

| Runtime | Effective Admin Console | Nitrate consequence |
|---|---|---|
| R47 isolated HTTP | Disabled explicitly by `disable-admin-console` in the test flags | `get-profile` does not call Nitrate; independent authorization routes can run. |
| R49/R50 browser Backend | Enabled by default; `disable-nitrate` was present but is not a registered default feature gate for profile enrichment | `get-profile` called Nitrate and returned 503. |
| Documented local development | Disabled by `PENPOT_FLAGS=... disable-admin-console` in `docs/development/LOCAL_STARTUP_AND_SHUTDOWN.md:54` | Supported local independent-product mode. |
| Docker deployment | Admin Console enabled by default in the current product contract; `PENPOT_ADMIN_CONSOLE_URI` points to `penpot-admin-console` in `docker/images/docker-compose.yaml:122-151` | Nitrate/Admin Console is required and must fail closed when unavailable. |

The `PENPOT_DEVENV` comment in `docker/devenv/docker-compose.main.yml:105-108`
also documents the development switch. The actual backend source uses the
parsed `:admin-console` flag; no production resolver was changed.

## Controlled runtime experiment

A disposable `r51-backend` was started on the existing `r47-net`, using the
run-owned PostgreSQL 18 database `logos_r47`, Valkey logical DB 2 and the same
filesystem object directory. Its only relevant flag change was
`disable-admin-console`. The effective startup log listed the Logos and audit
flags but no `admin-console` flag. `/readyz` returned HTTP 200.

The prior Admin Console-enabled backend logged a Nitrate request to
`http://localhost:3000/admin-console/api/subscriptions/...` and returned
`nitrate-unavailable`. The disabled runtime did not make that call.

No license data was fabricated, no Nitrate mock was inserted, and no
production configuration was changed.

## Browser evidence

The existing pinned Frontend bundle was served through the temporary loopback
proxy and tested with local Chrome/Playwright against the disabled disposable
Backend. A real login used `r47-owner@example.test` in the run-owned test
fixture.

| Journey | Result | Evidence |
|---|---|---|
| Sign-in | PASS | `login-with-password` returned HTTP 200 and a signed cookie. |
| `get-profile` | PASS | HTTP 200; profile returned without Nitrate enrichment. |
| Session restore and refresh | PASS | Reload issued `get-profile` HTTP 200 with the stored cookie. |
| Dashboard initialization | PASS | Team-scoped dashboard rendered with R47 Team and R47 Project. |
| Organization/team listing | PASS | `get-teams` and team member calls returned HTTP 200. |
| Organization Project listing | PASS | Team dashboard called `get-projects` and rendered the project. |
| Project opening | PASS | Project route rendered R47 Project and called `get-project-files` HTTP 200. |
| File discovery | PASS | File discovery request returned HTTP 200; fixture contains zero files. |
| Branch navigation/review/merge | NOT TESTED | No branch action was executed in this run. |
| Registration and Nitrate-backed Team management | BLOCKED | These remain licensed Nitrate journeys. |

The initial dashboard URL without a team identifier rendered a 404 page. The
supported route includes the team identifier; with it, dashboard initialization
succeeded. This is route parameter behavior, not a Nitrate failure.

## Authorization parity

The browser run covered the seeded Organization owner only. It did not claim a
complete browser authorization matrix. Existing R47/R46 HTTP suites remain the
source for negative authorization evidence. The following browser cases remain
to be executed with separate identities: Organization Admin, ordinary Member,
direct Project Editor, direct Viewer, Owner/Admin with Direct Viewer,
revoked member, and cross-Organization caller.

The security contract remains **Direct Project > Organization Governance >
gated Team fallback**. Main Merge still requires direct Project edit authority.
Team-derived runtime remains disabled.

## Frontend regression checks

- `pnpm run test:scss-tokens`: 1 test, 1 pass.
- `pnpm run test:css-distribution`: 18 tests, 18 pass.
- `pnpm run check-fmt:js`: pass.
- `pnpm run check-fmt:scss`: pass.
- `pnpm run lint:js`: pass.
- `git diff --check`: pass.

R50's pinned Emscripten 4.0.6 and Frontend build evidence remains valid. The
host `pnpm test` wrapper still needs `/opt/emsdk`; the pinned build container is
the validated equivalent.

## Decision and next step

The Admin Console-disabled configuration is **SUPPORTED AND APPROVED for local
development and independent Organization/Project authorization journeys**.
It does not change the production default and does not create a Nitrate-free
commercial mode. Admin Console-enabled deployments must keep the Nitrate call
and fail closed on outage.

R51 is **PARTIAL**: core owner browser integration now runs, while the full
authorization browser matrix, Branch UI flow and licensed Nitrate journeys
remain outstanding. Recommend R52 to execute the browser authorization matrix
in the disabled local mode and separately qualify the licensed Admin Console
mode when a valid service is available.

R46 Backend Qualification: PASS. R49 Frontend Build Recovery: PARTIAL.
R50 Frontend Quality Recovery: PARTIAL. Hosted CI for this unpublished HEAD:
PENDING. Issue #150: PARTIAL / NO-GO. Issue #151: NOT STARTED.

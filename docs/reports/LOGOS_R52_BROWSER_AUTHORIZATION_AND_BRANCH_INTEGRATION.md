# LOGOS R52 — Browser Authorization and Branch Integration

**Date:** 2026-12-22
**Issue:** #150
**Branch:** `development`
**Starting HEAD:** `4b93bef9b2cebe0bd3163c20e087d55361adfe67`
**Remote evidence:** Fresh `git ls-remote` through `http://127.0.0.1:8080` returned
`01509b333175b00b941a61abe7e55ea21baf1f72`.
**Final HEAD:** pending the R52 documentation commit.

## Git and R51 correction

The checkout was on `development` at `4b93bef9b2cebe0bd3163c20e087d55361adfe67`.
The only pre-existing working-tree item was the untracked R33 report:
`docs/reports/LOGOS_R33_HOSTED_BACKEND_CI_VERIFICATION.md`.
It was preserved and was not staged.

R51's committed report incorrectly listed the starting and final HEAD as
`110c85b17aed0dcb77bf710c0708e09dec01e2e2`. Git history proves that R51 started
at `110c85b17aed0dcb77bf710c0708e09dec01e2e2` and created
`4b93bef9b2cebe0bd3163c20e087d55361adfe67`. R52 corrects that statement in the
working tree without amending R51.

## Runtime and safety boundary

The disposable runtime used the existing `r47-net` services:

- Backend: temporary `r52-backend`, loopback port `16061`, `/readyz` HTTP 200.
- PostgreSQL: `r47-postgres`, PostgreSQL 18.7, database `logos_r47`, role
  `logos_r47`.
- Valkey: `r47-valkey`, logical database 2 (`redis://valkey/2`).
- Object storage: filesystem directory `/tmp/logos-r47-assets`.
- Flags included `enable-logos-organizations`,
  `enable-logos-organization-projects`, `enable-logos-branches`,
  `enable-logos-branch-reviews`, `enable-backend-asserts`,
  `disable-admin-console` and `disable-nitrate`.

The database contained one seeded profile (`r47-owner@example.test`), one Team,
one Project and one direct owner/admin/edit grant. No additional identity or grant
rows were created. Team-derived runtime remained disabled.

## Browser evidence

R51's real Chrome run against the same documented disabled-Admin-Console mode is
retained as prior evidence: sign-in, `get-profile`, session refresh,
team-scoped dashboard, `get-teams`, `get-projects`, Project opening and
`get-project-files` all returned HTTP 200 for the seeded owner. The route without
a `team-id` returned 404; the supported team-scoped route rendered the Project.

R52 attempted to extend that run with the fresh `r52-backend` and the pinned
frontend bundle. The fixture login returned HTTP 400 (`Email or password is
incorrect`), and the stored session was expired (`get-profile` 200 followed by
`get-teams` 401). The existing fixture password was not changed and no database
mutation was made. Therefore the requested multi-identity browser matrix is
**PARTIAL**:

| Identity / journey | Browser result | Evidence |
|---|---|---|
| Organization Owner, dashboard and Project read | PASS from R51 | `get-profile`, `get-teams`, `get-projects`, `get-project-files` HTTP 200. |
| Organization Admin | NOT TESTED | No seeded Admin identity was available. |
| Ordinary Member | NOT TESTED | No seeded Member identity was available. |
| Direct Project Editor | NOT TESTED | No seeded Editor identity was available. |
| Direct Project Viewer | NOT TESTED | No seeded Viewer identity was available. |
| Owner/Admin plus Direct Viewer | NOT TESTED | No separate grant fixture was available. |
| Revoked grantee | NOT TESTED | No revocation fixture was available. |
| Cross-Organization outsider | NOT TESTED | No second Organization fixture was available. |
| Branch UI navigation | NOT TESTED | No authenticated browser session reached the Branch surface in R52. |

## Backend authorization and integration evidence

The focused disposable command was:

```text
clojure -M:dev:test \
  --focus :backend-tests.rpc-logos-branch-reviews-test \
  --focus :backend-tests.rpc-logos-main-merge-test \
  --reporter kaocha.report/documentation
```

Result: **77 tests, 578 assertions, 0 failures, exit 0**. This covers Branch
Review state transitions, handoff rules, reviewer authorization, stale and
revoked approvals, direct Project edit requirements and Main Merge denial paths
for viewer, Team-only, inactive and cross-scope cases represented by the
fixtures. This is backend evidence and does not replace browser evidence.

The combined attempt also selected
`backend-tests.rpc-organization-project-http-test`. Its validator stopped at
`validate-isolated-target!` with `Organization HTTP test requires its designated
loopback database`, because `logos_r47` is not the namespace's designated P014A
URI. The guard executed before HTTP runtime startup and before destructive reset.
The result was exit 1 and is classified **BLOCKED BY SAFETY GUARD**, not as a
functional P014A pass.

R51's disabled-Admin-Console browser run and R50/R46 quality evidence cover the
independent Organization/Project routes. Production Admin Console-enabled paths
remain fail-closed when Nitrate is unavailable; no bypass or mock was added.

## Static and frontend checks

The following R52 checks passed:

- `pnpm run check-fmt:js` — pass.
- `pnpm run check-fmt:scss` — pass.
- `pnpm run lint:js` — pass (repository script exits 0).
- `pnpm run test:scss-tokens` — 1 test, 1 pass.
- `pnpm run test:css-distribution` — 18 tests, 18 pass.
- `git diff --check` — pass before the R52 documentation commit.

The pinned frontend build and the broader shared/isolated suite results remain
those recorded by R46/R50/R51. Hosted CI has not been rerun for R52.

## Contract findings

The implemented contract remains:

**Direct Project grant > Organization governance > gated Team fallback.**

Organization Owner/Admin governance does not grant Project administration. Main
Merge requires direct Project edit authority. A direct Viewer can read governed
content but cannot perform edits or Main Merge. Stale reviews, revoked grants,
Team-only authority and cross-Organization callers remain denied by the focused
backend tests. No production authorization code changed in R52.

## Remaining blockers and recommendation

- The complete browser identity matrix remains untested because the disposable
  fixture has only one identity and the saved password was not accepted by the
  fresh session.
- Branch/Review/Main Merge browser actions remain untested; only backend focused
  evidence is available.
- P014A functional execution requires its own designated PostgreSQL 18 and
  Valkey identity; R52 did not bypass that guard.
- Admin Console-enabled registration and Team management remain blocked by the
  unresolved Nitrate license/service dependency.
- Team-derived runtime remains disabled.
- Hosted CI evidence for the current local SHA is pending human publication and
  a hosted run.

**R52 status: PARTIAL.** R46 remains PASS, R51 remains PARTIAL, and Issue #150
remains `PARTIAL / NO-GO`. Issue #151 was not started.

**Recommended R53 scope:** provision a fresh disposable identity fixture with
Owner, Admin, Member, direct Editor and direct Viewer rows, then run the browser
negative matrix and the implemented Branch/Review/Main Merge actions without
changing the authorization contract. Keep the P014A dedicated environment and
its fail-closed identity checks separate.

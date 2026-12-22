# LOGOS R53 — Browser Authorization and P014A Recovery

**Date:** 2026-12-22
**Issue:** #150
**Branch:** `development`
**Starting HEAD:** `13df8c4ea33afd5f31b81c9fffc70d86cb0fef39`
**Fresh remote SHA:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Remote status:** remote is an ancestor of the local HEAD.
**Final HEAD:** `08bc5e3547521ee492215db6b6d2df363496576f`

## Preflight

The canonical checkout was on `development` at the expected R52 commit. The
working tree contained only the pre-existing untracked R33 report before R53
work. It remained untracked and was not changed. No reset, rebase, amend, push,
deployment or workflow change was performed.

## R52 blocker and P014A recovery

R52 used the R47 interactive database for the P014A namespace. The committed
guard correctly rejected it because it was not the designated P014A target. The
current source uses the `PENPOT_P013BE_HTTP_*` values first and accepts the
parallel `PENPOT_P014A_HTTP_*` values; the committed workflow supplies both sets.
The workflow's authoritative disposable target is:

- PostgreSQL 18, database `penpot_p014a_ci`, role `penpot_p014a`, password
  supplied only to the disposable container.
- Valkey 9, logical database 15, URI `redis://redis/15`.
- HTTP port `34530`.
- Explicit `PENPOT_P013BE_HTTP_ENABLE=1` and
  `PENPOT_P014A_HTTP_ENABLE=1`.

A new Docker network with only PostgreSQL 18 and Valkey 9 was created for this
run. The test container independently used the expected database name, role,
PostgreSQL version, Valkey URI and port. The destructive fixture was therefore
allowed by the existing guard.

Command:

```text
clojure -M:dev:test \
  --focus :backend-tests.rpc-organization-project-http-test \
  --reporter kaocha.report/documentation
```

Result: **48 tests, 658 assertions, 0 failures, 0 errors, exit 0**. The result
matches the R46 baseline. No guard was changed.

## Browser runtime and fixture evidence

The browser run reused the documented development mode with
`disable-admin-console`. A temporary backend used PostgreSQL `logos_r47`,
Valkey DB 2 and `/tmp/logos-r47-assets`; `/readyz` returned HTTP 200. The
frontend bundle was served through the temporary loopback proxy on
`127.0.0.1:3449`. The effective backend flags did not contain `admin-console`.

The disposable R47 database had accumulated test fixtures. The relevant rows
were inspected before browser execution. `profile1.test@nodomain.com` owned a
Project and could authenticate after a test-only password hash was installed.
A new `r53-outsider@example.test` profile was inserted with no Team membership
and no Project grant. No production or persistent developer database was used.

| Identity / operation | Result | Evidence |
|---|---|---|
| Direct Project owner sign-in | PASS | `login-with-password` HTTP 200; `get-profile`, `get-teams` and Project listing HTTP 200. |
| Direct Project owner Project open | PASS | Supported `dashboard-files` route rendered the Project; `get-project-files` HTTP 200. |
| Direct Project owner branch creation | PASS | Browser session POST to `create-logos-branch` returned HTTP 200 and a branch id. |
| Cross-Organization outsider Project listing | PASS (denied) | `r53-outsider` had no membership/grant; direct `get-project-files` returned HTTP 404 `object-not-found`. |
| Cross-Organization outsider branch creation | PASS (denied) | Browser session POST to `create-logos-branch` returned HTTP 404 `object-not-found`. |
| Negative side effects | PASS | No branch row was created for the outsider; only the owner branch row appeared. |
| Organization Admin | NOT TESTED | No independent Admin fixture was available. |
| Ordinary Organization Member | NOT TESTED | No independent Member fixture was available. |
| Direct Project Editor | NOT TESTED | No same-Project Editor fixture was available. |
| Direct Project Viewer | NOT TESTED | No same-Project Viewer fixture was available. |
| Owner/Admin with Direct Viewer | NOT TESTED | No precedence fixture was available for browser execution. |
| Revoked grantee | NOT TESTED | No browser revocation fixture was available. |

The previously recorded R51 owner browser evidence remains valid for dashboard,
Project listing, Project opening and file discovery. The browser matrix is still
partial because the available database did not contain the full role fixture.

## Branch and Review browser coverage

The owner browser session successfully created a Branch through the authenticated
RPC call. The Branch UI surface could not be clicked in the same session because
the onboarding modal overlay intercepted the Project card. The exact Playwright
failure was a pointer-event timeout on the onboarding form. This is classified
**ENVIRONMENT/fixture blocked**, not as a product success or failure.

No browser Review request, stale Review, handoff or Main Merge action is claimed
in R53. The backend Branch Review and Main Merge suites remain the authoritative
regression evidence for those contracts. A real browser run must first use a
fixture with onboarding completed and a nonempty Project/File path.

## Regression checks

- P014A isolated HTTP: **48 tests, 658 assertions, 0 failures, exit 0**.
- Frontend JS formatting: pass.
- Frontend SCSS formatting: pass.
- Frontend lint: pass.
- SCSS token tests: **1 test, 1 pass**.
- CSS distribution tests: **18 tests, 18 pass**.
- `git diff --check`: pass before the R53 commit.

No production source or authorization policy changed. Direct Project grant
precedence, Organization governance limits, Main Merge direct-edit protection,
R16 destructive guards and the R24/R30 three-job topology remain unchanged.
Team-derived runtime remains disabled.

## Remaining blockers

- Admin, Member, Editor, Viewer, revoked and Owner/Admin-plus-Viewer browser
  identities still need a dedicated same-Organization fixture.
- Branch Review and Main Merge need a browser fixture with onboarding completed,
  a nonempty File and reviewable Branch state.
- Admin Console-enabled registration and Team management remain blocked by
  unresolved Nitrate licensing. The disabled-Admin-Console development mode was
  used only for independent product routes.
- Hosted CI for unpublished HEAD remains pending.

**R53 status: PARTIAL.** R46 Backend Qualification remains PASS. R51 Browser
Integration remains PARTIAL. R52 Browser Authorization remains PARTIAL. Issue
#150 remains `PARTIAL / NO-GO`; Team-derived Runtime is DISABLED; Nitrate
Licensing is UNRESOLVED; Issue #151 was not started.

**Recommended R54:** create a clean disposable browser database with all nine
required identities, mark onboarding complete, seed one nonempty Project/File,
and run the remaining browser authorization, Review and Main Merge journeys.

# LOGOS R54 — Browser Fixtures and Authorization Acceptance

**Date:** 2026-12-22
**Issue:** #150
**Branch:** `development`
**Starting HEAD:** `08bc5e3547521ee492215db6b6d2df363496576f`
**Fresh remote SHA:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Final HEAD:** `48377ed6a9031c1d9101ca0b010b7e0a34a50eb7`.

## Preflight and isolation

The canonical checkout was on `development` at the expected R53 commit. The
remote was refreshed through the configured proxy and remained at
`01509b333175b00b941a61abe7e55ea21baf1f72`; it is an ancestor of the local
history. The pre-existing untracked R33 report remained untouched.

R54 used a new disposable environment, separate from R47, P0011B and P014A:

- Docker network: `r54-net`.
- PostgreSQL: container `r54-postgres`, PostgreSQL 18, database
  `r54_browser`, role `r54_user`.
- Valkey: container `r54-valkey`, logical database 4.
- Backend: container `r54-backend`, loopback port `16062`.
- Frontend proxy: loopback `127.0.0.1:3450`.
- Object storage: `/tmp/r54-assets`.
- Effective flags included `disable-admin-console`, Logos Organization,
  Organization Project, Branch and Branch Review flags. The startup flag list
  did not contain `admin-console`.

No R47, P014A, P0011B or persistent developer data was used.

## Deterministic fixture construction

Nine test-only profiles were created through the supported
`prepare-register-profile` and `register-profile` RPCs. Because email delivery
is not configured in this local environment, the profiles were activated in
the disposable database and marked onboarding-complete for this fixture only.
The owner then created the Organization, Organization Project and nonempty File
through normal RPCs. Project grants and Organization memberships were assigned
through the normal owner RPCs.

The resulting fixture included:

- Organization owner: `r54-owner@example.test`.
- Organization admin: `r54-admin@example.test`.
- Organization member: `r54-member@example.test`.
- Direct Project owner/editor: `r54-editor@example.test`.
- Direct Project viewer: `r54-viewer@example.test`.
- Owner with Direct Viewer: `r54-owner@example.test` after the owner grant was
  downgraded to `project-viewer` while another direct owner remained.
- Admin with Direct Viewer: `r54-admin-viewer@example.test`.
- Revoked grantee: `r54-revoked@example.test`, whose direct grant was removed.
- Cross-Organization outsider: `r54-outsider@example.test`, with no membership
  or Project grant.

The fixture was independently inspected before browser actions. Team-derived
Project runtime was not enabled and no Team Project grant was created.

## Browser authorization matrix

Each identity used an independent Chrome context and the real password login
flow. The supported Project route and direct RPC calls were used to record both
visible behavior and server responses.

| Scenario | Discovery / read | Edit attempt | Project administration | Classification |
|---|---|---|---|---|
| Direct Project Editor | `get-project-files` 200 | `create-file` 200; file created | Grant list 200 | PASS |
| Direct Project Viewer | `get-project-files` 200 | `create-file` 404 | Grant list 404 | PASS |
| Governance-only Organization Owner | Project discovery was not independently isolated after the owner was converted to Direct Viewer | See Owner+Viewer row | Not separately tested | NOT TESTED |
| Governance-only Organization Admin | Project listing 404; direct governed file read 200 | `create-file` 404 | Grant list 404 | PASS for read-only governance evidence |
| Owner with Direct Viewer | Project listing 200; file read 200 | `create-file` 404 | Grant list 404 | PASS |
| Admin with Direct Viewer | Project listing 404; file read 200 | `create-file` 404 | Grant list 404 | PASS |
| Ordinary Organization Member | Project listing 404; file read 404 | `create-file` 404 | Grant list 404 | PASS |
| Revoked grantee | Project listing 404; file read 404 | `create-file` 404 | Grant list 404 | PASS |
| Cross-Organization outsider | Project listing 404; file read 404 | `create-file` 404 | Grant list 404 | PASS |

The UI owner session logged in successfully, loaded the supported team-scoped
Dashboard route and rendered the Project. The editor and owner contexts also
loaded the Project/File route. The denied responses were server responses, not
button visibility assumptions. A read-only response of HTTP 200 for governed
content is consistent with the approved contract; administration and edit calls
remained denied.

No denied mutation created a file or Project grant. The database was checked
before and after the negative matrix. Only the editor's approved file creation
appeared.

## Onboarding overlay

The onboarding props were initialized in the disposable profile rows, and the
Backend returned `~:onboarding-viewed=true` and
`~:onboarding-questions-answered=true`. The pinned frontend still showed the
onboarding overlay in the Branch UI attempt. Playwright reported that the
onboarding form intercepted pointer events on the Project card. The overlay was
not bypassed with a forced click. This is classified **ENVIRONMENT BLOCKED** for
browser Branch UI interaction and needs a focused frontend fixture or state
repair in R55.

## Branch, Review and Main Merge

The owner browser session reached the Project/File surface and the following
real RPC returned HTTP 200:

```text
create-logos-branch
```

The outsider's same browser RPC returned HTTP 404 and created no Branch. The
Branch UI click, Review request, reviewer action, stale Review and Main Merge
button could not be exercised because the onboarding overlay blocked the
Project card. No UI success is claimed for these paths.

The existing backend Branch Review and Main Merge suites remain the regression
source for stale approvals, reviewer revocation, direct edit requirements,
concurrency and no-side-effect denial. R54 made no production authorization
change and did not weaken those tests.

| Journey | Result | Reason |
|---|---|---|
| Project/File open | PASS | Real Chrome route and RPC responses succeeded. |
| Branch creation through browser RPC | PASS | Owner 200; outsider 404. |
| Branch UI selection | BLOCKED | Onboarding overlay intercepted pointer events. |
| Review request through UI | NOT TESTED | UI was blocked before the control. |
| Stale Review UI | NOT TESTED | Requires a working Review UI fixture. |
| Main Merge positive UI | NOT TESTED | Requires completed Review UI flow. |
| Main Merge negative UI | NOT TESTED | Backend coverage exists; browser control was blocked. |

## Regression and quality checks

- P014A isolated HTTP remains green from R53: **48 tests, 658 assertions, zero
  failures, exit 0**.
- Frontend JS format: pass.
- Frontend SCSS format: pass.
- Frontend lint: pass.
- SCSS token tests: **1 test, 1 pass**.
- CSS distribution tests: **18 tests, 18 pass**.
- `git diff --check`: pass before the R54 commit.

No workflow, migration, production source, licensing code or permission policy
changed. Native standalone behavior was not changed. Team-derived runtime is
disabled.

## Remaining gaps and R55 priorities

- Build a supported browser acceptance fixture that completes onboarding through
the application's own state update or UI flow before Project navigation.
- Re-run all nine scenarios with separate Organization fixtures for
  governance-only Owner and Owner+Direct Viewer, since one Organization cannot
  hold two active owner memberships.
- Exercise Branch selection, Review, stale Review and Main Merge through actual
  UI controls after the overlay is resolved.
- Keep P014A isolated from browser data and retain its identity guard.
- Resolve Nitrate licensing before Admin Console-enabled registration and Team
  management are claimed.

**R54 status: PARTIAL.** R46 Backend Qualification remains PASS. R53 Browser and
P014A Recovery remains PARTIAL. Unpublished Hosted CI is PENDING. Issue #150
remains `PARTIAL / NO-GO`; Team-derived Runtime is DISABLED; Nitrate Licensing
is UNRESOLVED; Issue #151 was not started.

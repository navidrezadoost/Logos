# LOGOS R55 — Onboarding, Governance and Branch UI Closure

**Date:** 2026-12-22
**Issue:** #150
**Branch:** `development`
**Starting HEAD:** `48377ed6a9031c1d9101ca0b010b7e0a34a50eb7`
**Fresh remote attempt:** blocked by GitHub connection reset; cached
`origin/development` remained `01509b333175b00b941a61abe7e55ea21baf1f72`.

## Result

R55 is **PARTIAL**. The local Browser Branch, Review and Main Merge flow now
runs end to end in a new disposable environment. The onboarding blocker was
reproduced and closed through the supported UI. A governance-versus-Project
administration contract mismatch remains open, and hosted CI has not run for
this unpublished HEAD.

## Onboarding root cause and closure

The R54 fixture marked profiles active and wrote partial onboarding properties
with direct SQL. That did not exercise the supported onboarding state machine.
The real frontend has two sequential gates in `frontend/src/app/main/ui.cljs`:

- the questions modal is shown while `:onboarding-viewed` is false;
- the team-choice modal is shown until `:onboarding-team-id` or
  `:onboarding-viewed` is written.

`frontend/src/app/main/data/profile.cljs` writes these values only through the
normal question and team-choice events. In R55, a real Chrome session completed
all four question steps and selected **Continue without team**. The backend then
returned `:onboarding-viewed true` and the overlay disappeared. No DOM removal,
forced click or source bypass was used.

The R54 Browser fixture also served an empty `frontend/resources/public/js/config.js`.
That left the frontend Logos feature flags absent even though the Backend had
those flags. R55 injected the flags only in the disposable test proxy. No
repository frontend file was changed. With the normal flag contract present,
`branch-bar*` rendered its `data-testid` controls.

## Disposable environment

R55 used only a new environment:

- PostgreSQL 18, database `r55_browser`, role `r55_user`, container
  `r55-postgres`.
- Valkey 9, logical database 4, container `r55-valkey`.
- Backend container `r55-backend`, loopback port 16065.
- Frontend proxy loopback port 3455.
- Object storage `/tmp/r55-assets`.
- `disable-admin-console` and `disable-nitrate` remained enabled. No R47,
  P0011B, P014A or persistent database was used.

## Browser Branch, Review and Main Merge evidence

The owner logged in through the real password UI and opened the Project File in
Chrome. After the onboarding flow, the following UI actions completed:

1. `branch-create-button` opened the create dialog; `r55-ui-branch` was created
   and appeared in the Branch selector.
2. `branch-review-button` opened the Review dialog; a review request was
   created for the Main target.
3. The owner assigned `r55-admin@example.test` after that profile received a
   direct Project admin grant.
4. The admin logged in separately and clicked **Approve**. The UI showed
   `Status: Approved`.
5. The owner logged in again and clicked **Merge to Main**. The UI showed
   `Status: Merged to Main` and the explicit result
   `No content change. The integration was acknowledged without a new Main
   revision.`

This is end-to-end browser evidence for Branch creation, Review creation and
approval, and Main Merge execution. It uses a no-content-change branch, so it
proves authorization and state transitions rather than data-diff application.

## Governance and Project operation matrix

The implementation resolves effective content permissions in
`backend/src/app/rpc/permissions.clj` and uses direct Project grants before the
Team test-only path. Organization governance currently returns
`can-read=true`, `can-edit=true`, but `is-owner=false` and `is-admin=false`.
Grant-list and grant-mutation RPCs require a direct Project owner/admin grant in
`backend/src/app/rpc/commands/projects.clj`.

| Operation | Direct Project owner/admin | Direct editor | Direct viewer | Organization owner/admin only | Team fallback |
|---|---:|---:|---:|---:|---:|
| Read Project content | allow | allow | allow | allow by resolver | disabled at runtime |
| Edit Project content | allow | allow | deny | source says allow; browser recheck required | test-only |
| List/update Project grants | allow | deny | deny | deny | deny |
| Create Branch | allow with edit authority | allow with edit authority | deny | depends on content-edit resolver; needs recheck | disabled |
| Approve Review | direct Project reviewer authority | direct Project reviewer authority | deny | requires direct Project grant | disabled |
| Merge to Main | direct Project edit grant required | direct Project edit grant required | deny | deny without direct grant | disabled |

The approved product discussion requested unrestricted Owner/Admin access. The
current code gives governance Owner/Admin content access but intentionally does
not give them Project administration or Main Merge authority. That is a
contract mismatch requiring CTO decision. R55 does not change it.

The earlier R54 observation that a governance Admin received 404 for
`create-file` conflicts with the current resolver's `can-edit=true` result. It
was not rerun in R55 with a separately isolated governance-only profile, so the
observation remains **UNRESOLVED**, not a basis for changing permissions.

## Regression evidence

- R46 shared Backend qualification: **1,972 tests, 10,528 assertions, 0
  failures, exit 0**.
- R46 P014A isolated HTTP: **48 tests, 658 assertions, 0 failures, exit 0**.
- R46 P0011B disposable authorization: **4 tests, 81 assertions, 0 failures,
  exit 0**.
- R46 Branch Review HTTP: **5 tests, 80 assertions, 0 failures, exit 0**.
- R53 P014A recovery: **48 tests, 658 assertions, 0 failures, exit 0**.
- R54 browser authorization matrix: direct Editor/Viewer, governance read,
  revoked and cross-Organization denial evidence; Branch UI was partial.
- R55 browser flow: Branch create, Review request, separate reviewer approval,
  and owner Main Merge all completed in disposable Chrome sessions.

No R55 source, test, workflow or migration file was changed. `git diff --check`
passed for the documentation patch, and `scripts/check-commit` passed for the
local R55 commit.

## Open blockers

- Fresh remote verification failed with a connection reset; the cached remote
  ref is not fresh evidence.
- Hosted CI is pending for the unpublished R55 commit.
- CTO must decide whether governance Owner/Admin content access must also grant
  Project administration and whether Main Merge may be delegated.
- Team-derived runtime remains disabled.
- Nitrate licensing remains unresolved for Admin Console-enabled production
  paths.
- Issue #150 remains **PARTIAL / NO-GO**. Issue #151 was not started.

**Recommendation:** NO-GO for publication until fresh remote evidence and the
Owner/Admin contract decision are complete.

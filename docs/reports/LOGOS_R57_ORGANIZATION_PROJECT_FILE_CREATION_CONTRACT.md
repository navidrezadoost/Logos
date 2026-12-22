# LOGOS R57 — Organization Project File Creation Contract

**Date:** 2026-12-22
**Issue:** #150
**Branch:** `development`
**Starting HEAD:** `ceefc6271ddae6d330b2be9b7db44730246f699a`
**Final HEAD:** `e2136a08d86a1d4da45137c7f483058a65be0eeb`
**Last cached remote:** `01509b333175b00b941a61abe7e55ea21baf1f72`

## Classification

R57 is **PARTIAL**. The root cause was proven and a narrow correction was
implemented: `create-file` now uses the Project's existing native backing Team
for feature and quota persistence after Project edit authorization succeeds.
It does not add Team membership, grant Team authority or change Main Merge
rules. The focused Organization HTTP, permission, Branch Review HTTP and
standalone compatibility suites pass locally. A fresh browser run against the
new source and a fresh remote fetch remain unavailable, so R57 is not complete.

## Git preflight

- Local branch: `development`.
- Starting local HEAD: `ceefc6271ddae6d330b2be9b7db44730246f699a`.
- `git fetch origin development`: failed with `Recv failure: Connection reset by
  peer`.
- Cached `origin/development`: `01509b333175b00b941a61abe7e55ea21baf1f72`;
  not fresh evidence.
- Cached remote is an ancestor of the local starting HEAD.
- The historical untracked R33 report remains untouched and unstaged.
- R56's final-head field was corrected from its pre-documentation HEAD to
  `ceefc6271ddae6d330b2be9b7db44730246f699a`.

## Create-file call graph and invariants

The RPC is registered as `create-file` in
`backend/src/app/rpc/commands/files_create.clj`. Its path is:

1. `projects/check-edition-permissions!` resolves the caller's Project content
   authority. Direct Project grants take precedence over governance access;
   Direct Viewer remains read-only.
2. The corrected path calls `teams/get-project-backing-team`.
3. The lookup joins `project.team_id` to `team.id` and rejects deleted Project
   or Team rows. It does not inspect caller Team membership.
4. Team feature flags and quota identity are read from that native Team.
5. The existing Team row lock and second Project edit check remain in place.
6. `create-file` creates the native File, owner role, Project timestamp update,
   storage payload and audit event through the unchanged native persistence
   path.

The required invariants are therefore preserved: every Project has one native
backing Team; every File keeps its Project foreign key; Team feature state is
updated on the backing Team; File owner role and storage records are created by
native helpers; no parallel document store is introduced.

## Proven root cause

R56's Governance-only Admin had valid Project content edit permission but was
not a member of the backing Team. `teams/get-team` intentionally requires a
caller-visible Team relationship and returned `team-does-not-exist` before the
native File creation path. The Project fixture had a valid `project.team_id`
and a live Team, so the failure was caller membership lookup, not an invalid
Project relationship.

The correction separates authorization from persistence identity. The caller
must still pass the Project edit check. The backing Team is then selected from
the Project relation solely for native feature, quota and persistence work.
No Team membership row is manufactured.

## Source changes

- `backend/src/app/rpc/commands/teams.clj`: added
  `get-project-backing-team`, a deleted-row-safe persistence lookup.
- `backend/src/app/rpc/commands/files_create.clj`: replaced the
  membership-aware Team lookup with the backing-Team lookup after the existing
  Project authorization check.
- `backend/test/backend_tests/rpc_organization_project_http_test.clj`: added a
  governance-only Organization Admin create-file regression.
- `docs/reports/LOGOS_R56_GOVERNANCE_AND_CONTENT_MERGE_VERIFICATION.md`:
  corrected the final HEAD field.
- `docs/reports/LOGOS_R47_PRODUCT_GAP_BACKLOG.md`: updated with R57 evidence.

No migration, workflow, authorization predicate, grant administration or Main
Merge code changed.

## Authorization and regression evidence

| Path | Result | Evidence |
|---|---|---|
| Governance-only Admin create-file | PASS | New HTTP regression; file creation returns 200. |
| Governance-only Owner create-file | PASS | Existing HTTP scenario remains green. |
| Direct Viewer create-file | PASS | Existing denial assertions remain green. |
| Organization HTTP suite | PASS | 48 tests, 659 assertions, 0 failures, exit 0. |
| Permission precedence suite | PASS | 10 tests, 51 assertions, 0 failures, exit 0. |
| Branch Review HTTP suite | PASS | 5 tests, 80 assertions, 0 failures, exit 0. |
| Native standalone compatibility | PASS | 17 tests, 120 assertions, 0 failures, exit 0. |
| P014A/R16 target guards | PASS | Organization HTTP run used explicit disposable DB and Valkey identity. |
| Direct Main Merge requirement | NOT REGRESSED | Branch Review suite passed; no Main Merge authorization code changed. |
| Real browser file creation on R57 source | NOT TESTED | A fresh source-backed browser runtime was not available. |
| Fresh remote verification | BLOCKED | GitHub connection reset by peer. |

The local disposable PostgreSQL server was PostgreSQL 18, role `r57_user`,
with explicit database identity. Valkey used logical DB 4. Destructive
standalone tests used a separately named `penpot_r57qa1` database with
`PENPOT_QA_ALLOW_DESTRUCTIVE_RESET=true`; no persistent or developer database
was used.

## Security boundary review

- Direct Project Grant remains above Organization Governance.
- Governance-only Owner/Admin content access does not expose Project grant
  administration.
- Direct Viewer remains read-only, including when governance membership exists.
- Main Merge still requires direct Project edit authority.
- Team-derived runtime remains disabled.
- No Nitrate bypass, production Admin Console change or Team role grant was
  introduced.

## Browser and remaining risks

The source correction is covered by the real HTTP stack and native standalone
suite. R57 did not claim browser success because the disposable R56 proxy and
backend were stopped and rebuilding a source-backed browser runtime was outside
this validated run. A fresh browser run must create a File through the visible
UI, reload it, edit it, and repeat Direct Viewer and unauthorized denial cases.

## Recommendation for R58

Run a fresh source-backed browser environment and repeat the full R56 content
Merge workflow after the R57 commit. Then run hosted Shared Backend, P0011B and
P014A jobs on the published SHA. Do not broaden governance into Project
administration or Main Merge while validating the browser path.

R46 Backend Qualification remains a historical PASS. R56 real-content Main
Merge remains a local PASS. Hosted CI for the unpublished R57 HEAD is pending.
Issue #150 remains `PARTIAL / NO-GO`; Team-derived runtime is disabled; Nitrate
licensing is unresolved; Issue #151 was not started.

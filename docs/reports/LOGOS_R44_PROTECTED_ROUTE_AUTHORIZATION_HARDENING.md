# LOGOS R44 — Protected Route Authorization Hardening

**Branch:** `development`
**Starting HEAD:** `5b75a9897fb5c4b11ab42ce5b85f9739423e721c`
**Audit HEAD before documentation commit:** `5b75a9897fb5c4b11ab42ce5b85f9739423e721c`
**Final local HEAD:** recorded in the delivery output after this documentation commit
**Published baseline:** `01509b333175b00b941a61abe7e55ea21f72`

## Outcome

R44 completed a source and test audit without changing production code. The
review found no confirmed authorization defect that can be safely corrected
under the approved contract. Existing focused tests already cover most Priority
B and Priority C paths. The remaining gaps are documented instead of being
filled with speculative privilege or lifecycle behavior.

**Protected-route audit:** COMPLETE for the covered routes.

**Issue #150 Product Release:** PARTIAL / NO-GO.

## Initial audit

- Branch is `development`.
- HEAD matches the R43 starting SHA.
- R43 commit `5b75a9897fb5c4b11ab42ce5b85f9739423e721c` contains exactly the
  three R42/R43 documentation files.
- The untracked R33 report remains untouched:
  `docs/reports/LOGOS_R33_HOSTED_BACKEND_CI_VERIFICATION.md`.
- No reset, rebase, amend, push, remote change, migration or workflow change
  occurred.

## Evidence reviewed

Source reviewed included:

- `backend/src/app/rpc/permissions.clj`
- `backend/src/app/rpc/commands/projects.clj`
- `backend/src/app/rpc/commands/files.clj`
- `backend/src/app/rpc/commands/search.clj`
- `backend/src/app/rpc/commands/logos_branches.clj`
- `backend/src/app/rpc/commands/logos_branch_reviews.clj`
- `backend/src/app/http/assets.clj`
- `backend/src/app/http/websocket.clj`

Tests reviewed included:

- `rpc_organization_project_http_test.clj`
- `rpc_binfile_library_export_authorization_test.clj`
- `rpc_comment_test.clj`
- `http_websocket_test.clj`
- `rpc_logos_branch_reviews_http_test.clj`
- `rpc_logos_main_merge_test.clj`

The Organization Project HTTP namespace already has focused cases for direct
Viewer discovery and read-only behavior, governance access, grant revocation,
linked-library filtering and export denial, comments-related metadata, assets,
thumbnails, WebSockets, deleted Projects and native standalone compatibility.
The WebSocket unit suite separately checks queued delivery after session,
membership and file-access revocation.

## Confirmed defects and fixes

**Confirmed production defects:** none.

**Production fixes:** none.

**Test-only additions:** none. The requested route behavior already has focused
coverage in the current source, and the missing combined Viewer-plus-governance
scenario needs an isolated HTTP environment before adding and validating a new
case.

The lack of a local PostgreSQL 18 / Valkey 15 isolated environment prevented a
new R44 HTTP test from being run safely. Existing long-lived local containers
use older R29-era targets and were not used for destructive or identity-sensitive
execution.

## Validation

- Hosted baseline remains valid: Backend CI Run `50850170317`, Attempt 2 passed
  all three jobs on published SHA `01509b333175b00b941a61abe7e55ea21f72`.
- Hosted counts were recorded in R42: Shared `1,972 / 10,528`, P0011B `4 / 81`,
  and P014A `46 / 598`, all with zero failures.
- `git diff --check` passed before documentation changes.
- Local `cljfmt` and `clj-kondo` binaries were not available on the host
  (`command not found`); no source files changed, and the hosted baseline had
  already passed both checks.
- No new test command was run against an unverified database or Valkey target.

## Remaining route gaps

1. Add a dedicated P014A HTTP case where one profile is both active
   Organization Owner/Admin and direct Project Viewer. Verify read success,
   every tested mutation denial, Main Merge denial, and immediate recalculation
   after grant removal.
2. Add a complete Organization Project HTTP comment matrix for Viewer,
   ordinary member, revoked member and cross-Organization metadata/mutation
   denial.
3. Keep signed URL expiry classified as `UNVERIFIED`; current object handlers
   check authorization before issuing URLs but do not establish immediate
   revocation of an already issued URL.
4. Keep live Nitrate scope, Team move/detach, multi-Team precedence and
   Team-grant-versus-Merge races `BLOCKED` or `NOT APPROVED`.

## Rollback

No production-code change was made, so no production rollback is required. If a
future focused test exposes a defect, preserve the failing negative case, make a
single narrow correction through the central resolver, run the isolated and
shared suites, and use a corrective commit. Do not enable Team runtime or alter
native standalone permissions.

## Recommended remaining work

- **R44A, small:** add and run the combined Viewer-plus-governance HTTP case in
  the existing P014A job.
- **R44B, small:** add the missing Organization Project comment route cases and
  record exact hosted counts.
- **R44C, decision-blocked:** obtain owner/legal approval and an isolated
  licensed Nitrate service before any Team runtime work.
- **R44D, admin-only:** inspect effective `development` branch protection and
  required status checks.

No push, deployment, migration, workflow modification, Team-derived runtime
activation, Issue #151 work or production activation occurred.

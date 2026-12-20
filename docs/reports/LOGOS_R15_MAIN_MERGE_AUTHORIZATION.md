# LOGOS R15 — Main Merge Authorization Security Correction

**Date:** 2026-12-20
**Issue:** #150
**Branch:** `development`
**Status:** **COMPLETE — bounded local correction**

## Git state

- Starting local SHA: `e43e92ce2c029f00d7d506c31bcc0cb1cd3622c2`
- Remote SHA observed: `0c3ff293cb42dc19d4700cdfc6b379f2767da6db`
- `git fetch origin development` was attempted but GitHub reset the connection.
  The locally cached remote ref still equals the last verified remote SHA.
- Team-derived runtime remains disabled.
- No branch, push, PR, Issue, release, or production configuration change was made.

## Original authorization gap

`merge-approved-review` used `files/has-edit-permissions?` for both its advisory
`can-execute?` result and its server checks before and after the Project lock. On an
Organization Project, that predicate accepts the Team-derived `content-edit`
permission map when the isolated test gate is enabled. A Team UX/UI Designer or
Developer could therefore appear eligible for Main Merge even though no separate
Merge authority exists in the approved contract.

Protected Main direct writes already remain behind
`app.features.logos-main-protection/*capability*`; ordinary file edit authority does
not bypass that guard.

## Correction

`app.rpc.permissions/get-main-merge-permissions` now defines the interim Main Merge
invariant:

- Organization Projects require a current direct `project_profile_rel` grant with
  `can-edit` authority.
- Team-derived Project grants never satisfy Main Merge authority.
- Standalone Projects continue to use native Penpot content permissions.

`files/has-main-merge-permissions?` and
`files/check-main-merge-permissions!` are used by both the advisory
`can-execute?` result and the authoritative Merge checks before and after
`logos/lock-merge-project-row!`. Existing review, handoff, freshness, conflict,
transaction, activity, and capability checks remain in place. Denial uses the
existing non-disclosing `:not-found` behavior and occurs before Merge persistence.

## Security regression evidence

The integration test `team-content-edit-does-not-authorize-main-merge` covers Team
UX/UI Designer, Developer, Head of Design, UX Researcher, and Project Viewer roles.
It proves that the advisory result is false, execution is denied, and Main state,
review state, and the merge ledger remain unchanged.

`inactive-or-out-of-scope-team-grant-does-not-authorize-main-merge` covers suspended,
revoked, missing, and Nitrate out-of-scope grants.

`direct-grant-removal-does-not-fall-back-to-team-merge-authority` proves that removing
a direct Project grant does not make an active Team edit grant an implicit Merge
authority.

## Validation results

All commands wrote complete output to log files before inspection.

| Command | Result |
|---|---|
| Main Merge integration suite | 34 tests, 276 assertions, 0 failures; exit 0 |
| Organization Project permissions suite | 10 tests, 47 assertions, 0 failures; exit 0 |
| Project role resolver suite | 9 tests, 36 assertions, 0 failures; exit 0 |
| Branch Review suite | 43 tests, 303 assertions, 0 failures; exit 0 |
| `cljfmt check` on affected files | PASS; exit 0 |
| `clj-kondo` on affected files | 0 errors, 11 pre-existing unused-binding warnings; exit 0 |
| `git diff --check` | PASS |

The complete hosted CI pipeline was not rerun. The previously observed CI failure in
`validate-isolated-target!` remains a separate infrastructure issue and was not
weakened or bypassed.

## Revocation and concurrency classification

Under the enforced interim policy, no Team-only actor can execute Main Merge. The
explicit `logos_project_team_grant` revoke-versus-Merge race is therefore not an
authorized execution scenario and is not claimed as a passing concurrency test.

Direct Project grant revocation versus Main Merge remains covered by the existing
CF3 and Main Merge tests. Existing Project lock ordering and the post-lock authority
recheck are unchanged.

If Issue #153 later approves Team-derived Merge authority, it must add a distinct
capability, policy, and PostgreSQL concurrency test before activation. This correction
does not choose that policy.

## Remaining Issue #150 blockers

- Team-derived runtime authorization is still disabled.
- The role hierarchy and capability policy need CTO approval.
- Nitrate licensing, Team move/detach, timeout, retry, idempotency, and cross-store
  recovery evidence remain unavailable.
- Full explicit Team-grant route qualification remains incomplete.

## Boundary confirmation

This change is a server-side authorization correction only. It does not enable Team
runtime access, add Team Merge capabilities, alter the role hierarchy, change
standalone document behavior, modify Nitrate, or start Issue #151.

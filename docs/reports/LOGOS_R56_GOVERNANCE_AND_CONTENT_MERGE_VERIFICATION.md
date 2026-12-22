# LOGOS R56 — Governance and Content Merge Verification

**Date:** 2026-12-22
**Issue:** #150
**Branch:** `development`
**Starting HEAD:** `788b08371976822d956225f7a34a46dd979d939c`
**Final HEAD:** `ceefc6271ddae6d330b2be9b7db44730246f699a`
**Last cached remote ref:** `01509b333175b00b941a61abe7e55ea21baf1f72`

## Result

R56 is **PARTIAL**. The disposable Browser workflow now proves that a real
content change can be created on a Branch, reviewed, approved by a separate
reviewer and merged into Main. The independent governance matrix also proves
that direct Project grants take precedence and that unauthorized Main Merge
requests fail closed. A governance-only `create-file` route gap remains, and
fresh remote verification was blocked by a GitHub connection reset.

No repository source, test, workflow or migration file was changed during the
investigation. The only local tracked changes proposed by R56 are this report
and the R47 backlog update. The pre-existing untracked R33 report was preserved
and not staged.

## Git evidence

- Branch: `development`.
- Local HEAD: `788b08371976822d956225f7a34a46dd979d939c`.
- `git fetch origin development`: blocked by `Recv failure: Connection reset by
  peer`.
- Cached `origin/development`: `01509b333175b00b941a61abe7e55ea21baf1f72`;
  this is not fresh remote evidence.
- Cached remote is an ancestor of local HEAD.
- Working tree before the R56 report contained only the preserved untracked
  `docs/reports/LOGOS_R33_HOSTED_BACKEND_CI_VERIFICATION.md`.

## Disposable Browser environment

R56 used only a new disposable environment: PostgreSQL 18 (`r56-postgres`,
`r56_browser`, role `r56_user`), Valkey 9 (`r56-valkey`, logical DB 4), the
`r56-backend` container and a local proxy on port 3456. The proxy supplied the
approved Logos feature flags and `disable-admin-console`/`disable-nitrate`; no
repository frontend asset was changed. All profiles completed the supported
onboarding flow before the Branch UI actions.

## Workstream B — real content-changing Branch flow

The owner created `r56-content-branch` from Main and drew a rectangle through
real Chrome controls. The persisted Branch `get-file` response contained the
shape named `Rectangle`, type `~:rect`, width `168` and height `110`.

The owner then created a review for that direct child Branch. A separate Admin
reviewer with a direct Project admin grant approved it. The owner executed
**Merge to Main**. The UI reported `Merged to Main. Main is now at revision 1`.
A fresh `get-file` request for Main returned the same `Rectangle`, and a new
workspace load displayed it. This proves a durable content delta and Main
revision change, rather than the no-content result recorded in R55.

## Workstream A — independent governance and operation matrix

The fixture retained the direct Project owner and added governance memberships
for Admin and Owner profiles. Direct Viewer grants were added for the
`admin-viewer` and `owner-viewer` profiles to verify precedence. The Admin's
direct Project admin grant was removed for the governance-only probes.

| Operation and identity | Result | Evidence |
|---|---|---|
| `get-project-files`, direct owner | 200 allow | Main file returned at `revn=1`. |
| `get-project-files`, governance-only Admin | 200 allow | Organization Admin had content read/edit flags. |
| `get-project-files`, governance-only Owner | 200 allow | Organization Owner had content read/edit flags. |
| `get-project-files`, direct Viewer with governance Admin | 200 allow | Direct Viewer returned `can-edit=false`, `can-read=true`. |
| `get-project-files`, direct Viewer with governance Owner | 200 allow | Direct Viewer returned `can-edit=false`, `can-read=true`. |
| `get-project-files`, member/revoked/outsider | 404 | Missing or unauthorized objects remained indistinguishable. |
| `get-logos-organization-project-grants`, governance-only Admin/Owner | 404 | Grant administration still requires direct Project owner/admin. |
| `create-file`, governance-only Admin | 404 `team-does-not-exist` | Permission resolution allowed content edit, but the route's Team lookup rejected the profile. |
| `create-file`, direct Viewer or governance Viewer | 404 `object-not-found` | Edit mutation denied. |
| Approved Main Merge, direct Viewer | 404 | No mutation occurred. |
| Approved Main Merge, Admin/Owner with Direct Viewer grant | 404 | Direct Viewer precedence blocked Main Merge. |
| Approved Main Merge, outsider/member/revoked | 404 | No mutation occurred. |

The `team-does-not-exist` result is a reproducible route contract mismatch. It
comes from `files_create.clj` calling the Team lookup after the permission
check. R56 records the mismatch; it does not add Team membership or weaken the
approved authorization contract.

## Workstream C — negative Review and Merge scenarios

A fresh approved review was created against a disposable Branch. Before the
owner executed it, direct Viewer, governance Admin plus Direct Viewer and
governance Owner plus Direct Viewer all received HTTP 404 from
`merge-approved-logos-branch-review`. The source command first checks Main
Merge authority after read access, so the negative result is fail-closed. The
separate Admin reviewer approval and the successful owner merge are covered by
Workstream B.

## Workstream D — frontend flags and onboarding

R55's supported onboarding completion and disposable proxy flag injection were
reused and rechecked in R56. The flow completed through the real question steps
and **Continue without team**. Branch, Review and Merge test IDs rendered only
after the approved flags were present. No committed `config.js` or frontend
source was changed. Production Admin Console and Nitrate behavior remains
fail-closed.

## Source contract evidence

- `backend/src/app/rpc/permissions.clj` resolves direct Project grants before
  Organization governance and keeps Team fallback behind the disabled test gate.
- `backend/src/app/rpc/commands/projects.clj` requires direct Project owner/admin
  authority to list or mutate Project grants.
- `backend/src/app/rpc/commands/files_create.clj` performs the edit permission
  check, then requires a Team row to create the file.
- `backend/src/app/rpc/commands/logos_branch_reviews.clj` requires direct Main
  edit authority for a non-merged approved execution; direct Viewer requests
  fail with not-found.

## Remaining decisions and blockers

1. CTO must decide whether governance-only Owner/Admin should be able to create
   files without Team membership, or whether `create-file` remains limited to
   Team-backed file creation.
2. The approved product request for unrestricted Owner/Admin access still does
   not grant Project administration or Main Merge without a direct Project edit
   grant. This remains an open contract decision.
3. Fresh remote verification is still required before any publication decision.
4. Hosted CI has not been run for this unpublished HEAD.
5. Team-derived runtime remains disabled and Nitrate licensing remains
   unresolved.

**Recommendation:** `PARTIAL — NO-GO FOR PUBLICATION` until the governance-only
`create-file` contract is decided and fresh remote evidence is available.
Issue #150 remains `PARTIAL / NO-GO`; Issue #151 was not started.

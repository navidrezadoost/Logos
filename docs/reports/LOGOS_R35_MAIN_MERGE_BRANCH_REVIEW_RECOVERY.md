# LOGOS R35 — Main Merge and Branch Review Regression Recovery

**Issue:** #150
**Branch:** `development`
**Status:** COMPLETE for the scoped R34 regression; hosted validation remains
required.

## Baseline and environment

- Starting local HEAD: `27615ed47259ebe61d65f033aadf159cc17ff697`.
- Published baseline worktree: `439ee6220953035eefa44cecc4092b668778730f`.
- R34 worktree: `499dc3e4bb9a53ef5082b800b21f4995c9f747e9`.
- Current test worktree: R35 checkout with the correction below.
- PostgreSQL: disposable PostgreSQL 17 service, host `postgres`, port 5432.
- Valkey: disposable Valkey 9 service, logical database 1.
- Runtime: `penpotapp/devenv:latest`.
- Flags: `PENPOT_FLAGS=enable-backend-asserts`,
  `PENPOT_TEST_DATABASE_DISPOSABLE=true`, and
  `PENPOT_QA_ALLOW_DESTRUCTIVE_RESET=true`.
- Every comparison used a fresh database with the same migration and test
  runner sequence. No persistent database was reset.

A fresh fetch was attempted but GitHub reset the connection. The cached
`origin/development` value remains `439ee6220953035eefa44cecc4092b668778730f`;
its freshness is unverified for this run.

## Baseline comparison

| Revision | Main Merge result | Interpretation |
| --- | --- | --- |
| Published baseline `439ee62` | 34 tests, 275 assertions, 0 failures | Pass |
| R34 `499dc3e` | 34 tests, 272 assertions, 175 failures, 1 error | Regression |
| R35 correction | 34 tests, 275 assertions, 0 failures | Restored |

The baseline and R34 runs used separate fresh databases and identical container,
flags, migration, Valkey and test selection settings.

## First causal failure

The first R34 failure was in `approved-review-merges-into-main` while assigning
the reviewer. The RPC returned `:object-not-found` from
`logos_branch_reviews/check-manager!`. The subsequent `approve` and merge calls
then received nil review IDs or generations, creating the large cascade of
validation failures.

R34 introduced Organization governance permissions ahead of the direct Project
permission in both the single-project and bulk resolvers. Governance permissions
intentionally set `:is-owner false` and `:is-admin false` to keep governance
access separate from Project administration. The Main Merge and Review manager
contract uses those fields to require direct Project owner/admin authority.
The R34 resolver therefore masked the fixture owner's direct Project authority
with the governance result.

This is an **R34 authorization regression**, not a test-environment mismatch.
The approved product contract already requires direct Project roles to take
precedence and keeps Organization governance access separate from Main Merge.

## Correction

Changed file:

- `backend/src/app/rpc/permissions.clj`

The resolver now applies this order for Organization Projects:

1. Direct `project_profile_rel` grant.
2. Active Organization Owner/Admin governance access.
3. Explicitly enabled Team grant.

The same order is used by single-resource and bulk resolution. No new role,
capability, feature flag, migration, Main Merge rule or Team hierarchy was
introduced. Governance access still grants content read/edit while leaving
Project owner/admin flags false. Direct grants retain their owner/admin flags,
which allows existing Main Merge manager checks to work.

## Regression evidence

All commands ran against authorized disposable services.

- Main Merge: **34 tests, 275 assertions, 0 failures, 0 errors**.
- Branch Review: **43 tests, 302 assertions, 0 failures, 0 errors**.
- R34 role and Organization permission tests: **20 tests, 91 assertions,
  0 failures, 0 errors**.
- CF6 deadlock probe: **1 test, 9 assertions, 0 failures, 0 errors**.
- Native permission and library export tests: **8 tests, 39 assertions,
  0 failures, 0 errors**.
- Container `cljfmt check --parallel=true src/ test/`: passed.
- Container `clj-kondo --parallel --lint ../common/src src/`: passed with
  0 errors and 0 warnings.
- `git diff --check`: passed.

The Main Merge namespace includes the required negative cases for Organization
Owner/Admin without direct Project edit authority, Team-derived Editor without
a direct grant, branch contributor, reviewer-only access, revoked direct grant,
and authorized direct Project execution. The green result covers both advisory
eligibility and execution paths in that namespace.

## Branch Review correctness

The green Branch Review run covers review creation, reviewer assignment,
approval, stale-generation handling, revocation, handoff state changes,
concurrent transitions and not-found masking. No parallel review model or
assertion weakening was added.

## Remaining validation

- P014A HTTP must still run in the dedicated PostgreSQL 18 / Valkey 15 job.
- P0011B dedicated coverage remains a separate hosted requirement.
- Full Shared Backend hosted CI has not been rerun for R35.
- Nitrate licensed move/detach qualification remains unresolved.
- Team role precedence and any provenance API remain Product Owner decisions.
- Remote freshness could not be re-established after the fetch reset.

## Security boundaries

- R15 direct Project edit authorization for Main Merge remains enforced.
- Organization governance content access is not used as Merge authority.
- R16 database and Valkey isolation guards remain unchanged.
- R24/R30 three-job topology remains unchanged.
- Team-derived runtime remains disabled.
- No production deployment, push, Issue #151 work or Nitrate bypass occurred.
- Issue #150 remains PARTIAL / NO-GO pending its separate product and hosted
  acceptance requirements.

## Final classification

**COMPLETE for R35's scoped regression recovery.** The causal R34 regression
was proven, corrected with the smallest precedence change, and the required
local Main Merge, Branch Review and focused authorization regressions pass.
Hosted CI and the remaining external/product gates are still required before
release qualification.

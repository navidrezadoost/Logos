# LOGOS R36 — Protected Resource Authorization

**Issue:** #150
**Branch:** `development`
**Status:** PARTIAL — R35 authorization is stable; route audit and focused
coverage are recorded, while the search governance gap and hosted suites remain
open.

## Preconditions and history

- Starting HEAD: `21b945a8f462cc9bfb70c89d3feb66710154d326`.
- Published baseline: `439ee6220953035eefa44cecc4092b668778730f6`.
- R34, R34B and R35 history remains intact.
- A fresh remote fetch was attempted and failed with `connection reset`; the
  cached remote value is retained as historical reference only.
- The untracked R33 report remains preserved and unstaged.

## Contract applied

The R35 resolver order is preserved across single and bulk Project checks:

1. Direct `project_profile_rel` grant.
2. Active Organization Owner/Admin governance access.
3. Team-derived grant only when the existing test-only gate is enabled.

Governance content access does not set Project owner/admin flags. Main Merge
continues to require direct Project edit authority. Ordinary Organization
members, Team-only members and revoked grants do not gain Project access.

## Inventory result

The protected-route matrix is maintained at
`docs/security/LOGOS_R36_PROTECTED_ROUTE_MATRIX.md`. It records the source
entry point, enforcement resolver, lifecycle behavior, test references and
whether each area is covered, incomplete or pending hosted validation.

The audit covered Project and File discovery, search, comments, unread counts,
assets, thumbnails, previews, fonts, libraries, exports, duplication, moves,
snapshots, Branch Reviews, Main Merge, WebSocket/editor access and shared-link
handlers.

## Proven finding

`backend/src/app/rpc/commands/search.clj` builds a `projects` CTE before calling
`get-organization-project-permissions-bulk`. The CTE includes Team membership,
direct Project grants and Team grants. It has no branch for an active
Organization Owner/Admin without a direct Project grant. Such a caller may be
missing from search results before the approved governance resolver runs.

This is a source-level candidate discrepancy, not yet a committed correction.
The safe next step is a dedicated PostgreSQL 18 P0011B regression that creates
an Organization Owner/Admin with no direct Project row and proves search
visibility, while proving ordinary members and cross-Organization callers stay
empty. No query change is made in R36 without that regression.

## Local validation

All runs used disposable PostgreSQL 17 and Valkey 9 with explicit R16 reset
authorization:

- Main Merge: 34 tests, 275 assertions, 0 failures, 0 errors.
- Branch Review: 43 tests, 302 assertions, 0 failures, 0 errors.
- R34 role and Organization permissions: 20 tests, 91 assertions, 0 failures,
  0 errors.
- CF6 deadlock probe: 1 test, 9 assertions, 0 failures, 0 errors.
- Native permission and library export: 8 tests, 39 assertions, 0 failures,
  0 errors.
- Existing search focused tests: 3 tests, 6 assertions, 0 failures, 0 errors.
- Container `cljfmt check --parallel=true src/ test/`: passed.
- Container `clj-kondo --parallel --lint ../common/src src/`: passed with
  0 errors and 0 warnings.
- `git diff --check`: passed.

These results validate existing authorization behavior and R35 invariants.
They do not prove the new governance-only search case, WebSocket active-session
revocation, signed URL invalidation, or hosted CI.

## Deferred or incomplete areas

- Search governance-only visibility requires a dedicated P0011B test and a
  reviewed query correction if the test fails.
- Comments need a dedicated Organization Owner/Admin HTTP matrix.
- Asset, font and library coverage needs cross-scope HTTP evidence.
- WebSocket active-session revocation is not immediate under the current
  protocol; a protocol change requires separate approval.
- Signed URLs are not claimed to be revoked after issuance.
- P0011B must run on its PostgreSQL 18 topology; P014A must run on its existing
  dedicated PostgreSQL 18 / Valkey 15 topology.
- Nitrate move/detach qualification remains externally blocked.

## Security boundaries

No Main Merge expansion, Team runtime activation, role hierarchy decision,
Nitrate bypass, CI topology change, deployment or push occurred. R16 guards and
the three Backend jobs remain unchanged. Issue #151 was not started.

## Final classification

**PARTIAL.** R35 authorization is locally green and the protected route matrix
is documented. One governance-only search gap is identified but not changed
without its PostgreSQL 18 regression. Hosted CI and external product gates
remain open. Issue #150 remains PARTIAL / NO-GO.

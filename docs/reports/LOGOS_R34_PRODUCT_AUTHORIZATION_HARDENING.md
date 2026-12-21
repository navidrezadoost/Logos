# LOGOS R34 — Product Authorization and Collaboration Hardening

**Issue:** #150
**Branch:** `development`
**Status:** PARTIAL — local implementation committed; product and external gates remain open

## Baseline

- Starting local SHA: `439ee6220953035eefa44cecc4092b668778730f`
- Fresh remote SHA: `439ee6220953035eefa44cecc4092b668778730f`
- Published R33 baseline is an ancestor of the working tree.
- The pre-existing untracked R33 report was preserved and not staged.

## Implemented in this increment

### Organization governance content access

The approved product contract gives active Organization Owners and Admins full
content access to Projects in their Organization. The permission resolver now
reads the active `logos_organization_member` role for the current profile and
grants content read/edit permission without marking the profile as a Project
Owner or Project Admin. This keeps governance visibility separate from Project
administration and Main Merge authority.

The bulk Organization Project resolver uses the same governance source, so
Project listing and single-resource checks agree. Inactive Organizations still
fail closed. Team-derived access remains behind the existing test-only gate.

### Fixed role input hardening

The shared role resolver now normalizes string role values, ignores malformed
role values, and returns one normalized role with its source. It does not alter
the current fixed Team precedence or union capabilities.

## Tests

- Role resolver: 10 tests, 40 assertions, 0 failures, 0 errors.
- Organization permission resolver: 10 tests, 51 assertions, 0 failures,
  0 errors.
- Combined focused run: 20 tests, 91 assertions, 0 failures, 0 errors.
- Container `cljfmt check --parallel=true src/ test/`: passed.
- Container `clj-kondo --parallel --lint ../common/src src/`: passed with
  0 errors and 0 warnings, using a writable temporary cache copy.
- `git diff --check`: passed.

The focused tests used disposable PostgreSQL 17 and Valkey 9 services with
explicit disposable authorization. The repository cache remained untouched.
The Main Merge namespace was also attempted on a fresh disposable database and
returned 34 tests, 272 assertions, 175 failures and 1 error; this is recorded
as an unverified environmental/fixture failure, not as a regression verdict.

## Security invariants preserved

- Direct Project grants remain distinct from Organization governance access.
- Main Merge still requires the established direct Project edit authority.
- Team membership alone does not grant Project access.
- Team-derived runtime access remains disabled by default.
- Invalid role codes fail closed.
- Soft-deleted Projects remain unavailable through ordinary reads.
- R16 disposable database guards and the R24/R30 three-job topology remain
  unchanged.

## Workstream status

| Workstream | Status | Evidence or blocker |
| --- | --- | --- |
| Fixed roles and effective resolution | Implemented / locally tested | Role normalization and matrix tests pass; precedence still needs Product Owner decision |
| Main, Branch, Review and Merge | Preserved / partially covered | Existing R15/R24 tests remain; no new workflow capability was added |
| Protected route coverage | Partial | Existing route tests cover major paths; full matrix still needs execution on hosted CI |
| Effective-role provenance | Design boundary only | Resolver keeps source internally; an authorized admin API needs a bounded design and approval |
| Nitrate readiness | External blocker | Controlled mocks are available; licensed move/detach qualification is still required |
| CI and release evidence | Preserved | Three jobs remain unchanged; formatter/linter unavailable locally |

## Decisions still required

1. Approve the fixed Team role precedence, replace it with another fixed order,
   or select a primary Team explicitly.
2. Define the authorized administrative interface for effective role and grant
   provenance without exposing cross-Project or cross-Organization data.
3. Confirm whether Organization governance content editing includes every
   protected route and export path, while keeping Main Merge separately gated.
4. Qualify real Nitrate move/detach and uncertain-outcome recovery behavior in
   an isolated licensed environment.

No role hierarchy was silently changed. No Team runtime flag was enabled. No
Nitrate license or entitlement check was bypassed.

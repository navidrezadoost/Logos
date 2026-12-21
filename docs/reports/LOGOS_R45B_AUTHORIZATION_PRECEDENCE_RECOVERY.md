# LOGOS R45B — Authorization Precedence Recovery

**Branch:** `development`
**Starting local HEAD:** `65b50b263b0230e8041b29cdec23187c5e580aaf`
**Published hosted baseline:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Remote SHA observed:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Execution:** local validation only; no push

## Decision and policy

R45 attempted to resolve Organization governance before a direct Project grant.
That inverted the established contract recorded by R35, R43 and the access
control ADR. The approved order remains:

1. Direct Project grant.
2. Active Organization Owner/Admin governance access.
3. Gated Team-derived fallback.

An explicit direct Project Viewer row therefore remains read-only, even for an
Organization Owner or Admin. Governance access does not grant Project admin or
Main Merge authority.

## Correction

`backend/src/app/rpc/permissions.clj` restores direct-grant precedence in both
`get-organization-project-permissions` and
`get-organization-project-permissions-bulk`. The separate R45 Main Merge change
was removed; the existing direct-role check now operates on the restored
resolver result.

`backend/test/backend_tests/rpc_organization_project_http_test.clj` replaces the
R45 governance-first expectation with
`organization-governance-and-direct-viewer-precedence`. It proves that Owner and
Admin direct Viewers can read but cannot create Files, list Project grants or
authorize Main Merge. Removing the direct rows restores governance reads;
removing Organization membership denies access. Cross-Organization access also
fails closed. The existing comment authorization matrix remains in the suite.

## Validation evidence

All database-backed commands used disposable services and the repository's
fail-closed test configuration.

| Check | Result |
| --- | --- |
| Focused precedence test | 1 test, 22 assertions, 0 failures, exit 0 |
| Organization Project HTTP suite | 48 tests, 658 assertions, 0 failures, exit 0 |
| Permission suite | 10 tests, 51 assertions, 0 failures, exit 0 |
| Main Merge suite (PostgreSQL 17, Valkey DB 1) | 34 tests, 276 assertions, 0 failures, exit 0 |
| Branch Review suite (PostgreSQL 17, Valkey DB 1) | 43 tests, 302 assertions, 0 failures, exit 0 |
| HTTP target guard | Passed before HTTP runtime startup |

The earlier R45 Main Merge attempt used the P014A environment with a fixture
probe that created nil review identifiers and produced a cascade of failures.
The supported shared disposable topology reproduced the R35 baseline and passed;
this was a fixture setup issue, not a permission regression.

Formatting, lint and `git diff --check` must pass again after the final document
edits before the local commit is created.

## Documentation updates

- `docs/security/LOGOS_R44_PROTECTED_ROUTE_CLOSURE_MATRIX.md` now records direct
  Viewer precedence and the R45B correction.
- `docs/reports/LOGOS_R45_DIRECT_VIEWER_AND_COMMENT_HTTP_CLOSURE.md` preserves
  the R45 history and marks the governance-first change as superseded.

No workflow, migration, Team runtime flag, Nitrate integration, Main Merge
policy, production deployment or Issue #151 work changed.

## Remaining blockers

- The correction is local and **NOT HOSTED-QUALIFIED** until the three-job
  Backend workflow runs on a published commit.
- Team-derived runtime remains disabled.
- Nitrate licensing and live scope/revocation evidence remain unresolved.
- Issue #150 remains PARTIAL / NO-GO.

**R45B classification:** PENDING VALIDATION until the final quality checks and
local commit are complete.

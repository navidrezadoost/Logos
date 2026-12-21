# LOGOS R45 — Direct Viewer and Comment HTTP Closure

**Branch:** `development`
**R45 starting local HEAD:** `5e2752f3a047dec4729a006f1b302d6112b57b0c`
**R45 attempted commit:** `65b50b263b0230e8041b29cdec23187c5e580aaf`
**Published hosted baseline:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Execution mode:** local isolated validation; no push

## Scope

R44 left two authorization gaps. R45 added real HTTP coverage for direct Viewer
and comment routes. Its first resolver change placed Organization governance
ahead of a direct Project grant. R45B rejected that change because it violated
the established policy: **Direct Project > Organization Governance > gated Team
fallback**.

## R45B correction

`backend/src/app/rpc/permissions.clj` now resolves direct Project rows before
Organization governance in both the single and bulk paths. This keeps an
explicit direct Viewer grant read-only even when the profile is also an
Organization Owner or Admin. Removing the direct row restores governance-only
content access. Main Merge still requires a direct Project grant with edit
authority; governance access is not Merge authority.

`backend/test/backend_tests/rpc_organization_project_http_test.clj` contains:

- `organization-governance-and-direct-viewer-precedence`: Owner and Admin with
  direct Viewer rows can read, cannot create Files or list Project grants, and
  cannot authorize Main Merge. Removing those rows restores governance reads;
  membership removal then denies access and an unrelated Organization remains
  denied.
- `organization-project-comment-http-authorization-matrix`: active Owner,
  Editor and Viewer comment reads and mutations, revoked access, cross-
  Organization denial and soft-deleted Project denial.

## Isolated validation

The HTTP suite used a disposable PostgreSQL 18 database `penpot_p014a_ci`, role
`penpot_p014a`, Valkey 9 logical database 15 and HTTP port 34530. The explicit
database and Valkey identity guards passed before runtime startup.

| Command | Result |
| --- | --- |
| Organization Project HTTP suite | 48 tests, 658 assertions, 0 failures, exit 0 |
| Governance/direct Viewer focused test | 1 test, 22 assertions, 0 failures, exit 0 |
| Permission suite | 10 tests, 51 assertions, 0 failures, exit 0 |
| Main Merge suite on disposable PostgreSQL 17 / Valkey 1 | 34 tests, 276 assertions, 0 failures, exit 0 |
| Branch Review suite on disposable PostgreSQL 17 / Valkey 1 | 43 tests, 302 assertions, 0 failures, exit 0 |

The earlier R45 Main Merge attempt ran with an unsuitable fixture probe and
produced nil review identifiers. R45B reproduced the supported PostgreSQL 17
topology and passed the suite; the earlier cascade was not a resolver failure.

Formatting, lint and `git diff --check` remain required before the R45B commit.

## Files changed by R45B

- `backend/src/app/rpc/permissions.clj`
- `backend/test/backend_tests/rpc_organization_project_http_test.clj`
- `docs/security/LOGOS_R44_PROTECTED_ROUTE_CLOSURE_MATRIX.md`
- `docs/reports/LOGOS_R45_DIRECT_VIEWER_AND_COMMENT_HTTP_CLOSURE.md`
- `docs/reports/LOGOS_R45B_AUTHORIZATION_PRECEDENCE_RECOVERY.md`

No CI workflow, migration, Team-derived runtime flag, Nitrate integration or
Issue #151 work changed.

## Remaining limits

This is local validation only and is **NOT HOSTED-QUALIFIED**. Team-derived
runtime remains disabled. Nitrate licensing and live scope verification remain
unresolved. Issue #150 remains PARTIAL / NO-GO.

**R45 status:** Superseded by R45B corrective validation; hosted verification
remains required.

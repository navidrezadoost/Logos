# LOGOS R45 — Direct Viewer and Comment HTTP Closure

**Branch:** `development`
**Starting local HEAD:** `5e2752f3a047dec4729a006f1b302d6112b57b0c`
**Fresh remote `development`:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Published hosted baseline:** `01509b333175b00b941a61abe7e55ea21baf1f72`
**Execution mode:** local isolated validation; no push

## Scope

R44 left two authorization gaps. R45 closes them with a production resolver
correction and real HTTP coverage:

1. An active Organization Owner or Admin keeps governance content access when a
   direct Project Viewer row also exists.
2. Organization Project comment reads, metadata reads and mutations are tested
   for Owner, Editor, Viewer, revoked, cross-Organization and soft-deleted
   states.

## Implementation

### Resolver precedence

`backend/src/app/rpc/permissions.clj:358-369` now applies active Organization
governance before a direct Project role in the bulk resolver used by listings
and discovery. `:410-448` applies the same order in the single Project resolver
used by Project, File and comment routes.

The change does not widen Main Merge. At
`backend/src/app/rpc/permissions.clj:484-499`, Main Merge still requires a
direct Project role with edit authority. A direct Viewer row therefore cannot
authorize Main Merge even when the profile also has Organization governance
access.

### HTTP coverage

`backend/test/backend_tests/rpc_organization_project_http_test.clj:3572-3708`
adds:

- `organization-governance-overrides-direct-viewer-grant`: Owner and Admin
  retain Project reads and file creation with direct Viewer rows; the same
  rows do not authorize Main Merge.
- `organization-project-comment-http-authorization-matrix`: Owner, Editor and
  Viewer can read comment threads, comments and commenter metadata and can use
  the active comment mutations. A revoked grant, a profile from another
  Organization and a soft-deleted Project receive not-found for protected
  comment operations.

## Isolated validation

The test ran in a newly created disposable topology:

- PostgreSQL 18, database `penpot_p014a_ci`, role `penpot_p014a`.
- Valkey 9, logical database 15, URI `redis://redis/15`.
- HTTP opt-in `PENPOT_P014A_HTTP_ENABLE=1`.
- Expected and actual database URI
  `postgresql://postgres:5432/penpot_p014a_ci`.
- HTTP port `34530`.

The existing fail-closed runtime guard accepted the target and migration set.
The historical R29 PostgreSQL 17 and Valkey containers were not used.

## Test evidence

| Command | Result |
| --- | --- |
| `clojure -M:dev:test --focus :backend-tests.rpc-organization-project-http-test --no-randomize --reporter kaocha.report/documentation` | 48 tests, 646 assertions, 0 failures, exit 0 |
| `clojure -M:dev:test --focus :backend-tests.rpc-organization-project-permissions-test --no-randomize --reporter kaocha.report/documentation` | 10 tests, 51 assertions, 0 failures, exit 0 |
| `cljfmt check --parallel=true src/ test/` | Pass, exit 0 |
| `clj-kondo --parallel --lint ../common/src/ src/` | 0 errors, 0 warnings, exit 0 |
| `git diff --check` | Pass, exit 0 |

The Main Merge namespace was also attempted in the local P014A container, but
its existing fixture setup produced nil review identifiers before execution
(34 tests, 272 assertions, 175 failures, 1 error). It is not reported as a
passing compatibility result. The new HTTP test directly verifies that the
changed governance case cannot authorize Main Merge.

## Files changed

- `backend/src/app/rpc/permissions.clj`
- `backend/test/backend_tests/rpc_organization_project_http_test.clj`
- `docs/security/LOGOS_R44_PROTECTED_ROUTE_CLOSURE_MATRIX.md`
- `docs/reports/LOGOS_R45_DIRECT_VIEWER_AND_COMMENT_HTTP_CLOSURE.md`

No CI workflow, migration, Team-derived runtime flag, Nitrate integration or
Issue #151 work changed.

## Remaining limits

- This is local validation only. The change is **NOT HOSTED-QUALIFIED** until
  the three-job Backend workflow runs on a published commit.
- Team-derived runtime remains disabled in production.
- Nitrate licensing and live scope verification remain unresolved.
- Issue #150 remains PARTIAL / NO-GO.

**R45 status:** COMPLETE — local correction and isolated HTTP closure validated;
hosted verification remains required.

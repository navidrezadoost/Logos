# LOGOS R23 — Hosted Backend CI Test Topology and P014A Isolation

**Date:** 2026-12-21
**Issue:** #150
**Branch:** `development`
**Baseline:** `ae500a7394a1e79ba92a550bd3d1d2662714b4e9`
**Hosted run:** `50722151373`, attempt `1`, job `156516658635`
**Status:** **SUPERSEDED BY R24 — topology implemented locally and validated**

## Repository state

- Local HEAD: `ae500a7394a1e79ba92a550bd3d1d2662714b4e9`
- Fresh `origin/development`: the same SHA
- Branch: `development`
- Working tree: clean before this report
- No production or test source changes were made.

## Hosted failure

The Backend workflow completed service readiness, formatting and linting, then
failed in the default `Tests` step. The retained diagnostics artifact reports:

- PostgreSQL readiness: `ready`
- Valkey readiness: `ready`
- Test step: `failure`
- Exception: `clojure.lang.ExceptionInfo`
- First authoritative message: `Set PENPOT_P014A_HTTP_ENABLE=1 for the
  isolated HTTP test`
- Call site: `backend-tests.rpc-organization-project-http-test/validate-isolated-target!`
  at `rpc_organization_project_http_test.clj:104`

The run URL is recorded by GitHub as the Backend Tests job for run
`50722151373`. The workflow's Fmt and Lint steps passed.

## Test discovery

`backend/tests.edn` defines one Kaocha suite with test paths `test` and `src`
and namespace pattern `.*-test$`. The default command is
`clojure -M:dev:test`, so every matching namespace is loaded and run. There is
no metadata or profile exclusion for the P014A HTTP namespace.

`rpc_organization_project_http_test.clj` contains 46 test vars. Its namespace
fixture is therefore discovered by the shared runner even though its first
fixture requires an explicit isolated-target opt-in. The opt-in is a runtime
guard, not a discovery rule; it fails the whole default run instead of marking
the namespace as a separately scheduled suite.

Other HTTP suites use the shared CI services and do not require PostgreSQL 18:

- P016 Branch Reviews: 5 test vars.
- P013C Main Merge: 6 test vars.
- P017A Binfile Export: 7 test vars.

`rpc_organization_project_isolated_test.clj` is a separate legacy conditional
suite. It only performs work when `LOGOS_P0011B_ISOLATED_JDBC_URL` is set and is
therefore dormant in the normal CI environment. It is not a substitute for the
P014A HTTP coverage.

## P014A isolation contract

The P014A HTTP fixture validates its target before Integrant startup and before
the per-test reset fixture:

- `PENPOT_P013BE_HTTP_ENABLE=1` or `PENPOT_P014A_HTTP_ENABLE=1` is required.
- The database URI must equal the designated expected URI.
- The Valkey URI must equal the designated expected URI.
- The HTTP port must be in `34530..34539`.
- The live database name must equal the expected database name.
- PostgreSQL `server_version_num` must be at least `180000`.
- If a migration registry exists, every registered main migration must be
  present.
- `th/database-reset` runs only after `validate-isolated-target!` and then
  clears application tables. The reset is therefore destructive and must stay
  inside the disposable database guard.

The current shared service is `postgres:17`, so it cannot satisfy the explicit
PostgreSQL 18 requirement. A dedicated job must use PostgreSQL 18 or newer,
its own database and Valkey service, and a service-network URI such as
`postgresql://postgres:5432/<dedicated-db>`. The validator compares the exact
URI values and does not require the hostname to be loopback when the explicit
environment variables are supplied.

## Additional hosted failures

The retained Kaocha reporter emitted three additional `F` markers in the same
test step. The hosted log does not include test names, assertion descriptions,
expected values or actual values for those markers, so their namespace and
assertion ownership are **NOT PROVEN**.

The PostgreSQL service log also contains these messages during container
shutdown:

- repeated `FATAL: role "root" does not exist` messages;
- `canceling statement due to lock timeout` while deleting
  `team_invitation` and while locking `project` rows;
- a foreign-key error deleting a `file` still referenced by `file_change`.

These entries are evidence of cleanup or concurrent test activity, but the
retained log does not prove that they caused the three `F` markers. The P014A
opt-in exception is the first authoritative failure. The lock and foreign-key
messages need a separate rerun with per-namespace reporting and database
diagnostics before any fixture or production code is changed.

## Safe CI topology proposal

Use two required Backend jobs on the same workflow triggers:

1. **Shared Backend Tests**
   - Keep PostgreSQL 17 and Valkey 9 for the existing P016, P013C, P017A and
     ordinary backend suites.
   - Run the default suite with P014A explicitly excluded from this job's
     command, while retaining every other discovered test.
   - Do not remove P014A from the workflow or mark it optional.

2. **P014A Organization Project HTTP**
   - Use a separate PostgreSQL 18 service and a separate Valkey 9 service.
   - Use a unique disposable database, role and logical Valkey database.
   - Set both the P013BE and P014A aliases consistently, including the explicit
     opt-in, expected database and Valkey URIs, database credentials and an HTTP
     port in `34530..34539`.
   - Run only
     `backend-tests.rpc-organization-project-http-test` with the normal
     `clojure -M:dev:test` runner and fail the job on any guard or test failure.
   - Keep the job on the same push and pull-request path filters and make its
     conclusion required for Backend CI acceptance.

This preserves coverage while preventing a PostgreSQL 18-only fixture from
connecting to the shared PostgreSQL 17 service. It also keeps P014A's explicit
opt-in and fail-closed identity checks active. The shared job's exclusion is a
scheduling boundary, not a coverage waiver, because the dedicated job runs the
namespace on every relevant workflow invocation.

## Recommended minimal implementation scope

The next approved implementation should be limited to the Backend workflow and
its CI documentation:

1. Add a dedicated PostgreSQL 18/Valkey job with isolated environment values
   and `PENPOT_P014A_HTTP_ENABLE=1`.
2. Change the shared test command so the P014A namespace is not run against
   PostgreSQL 17.
3. Keep the dedicated job required and preserve all existing negative guard
   tests.
4. Add diagnostics that print the selected namespace and Kaocha result map on
   failure, without exposing credentials or complete URIs.
5. Re-run the shared and dedicated jobs before investigating the independent
   lock/FK messages.

No production authorization code, test assertion, migration, or safety guard
should change under this scope.

## Remaining risks

- The exact three non-P014A failing assertions remain unknown from the retained
  hosted output.
- The cleanup lock and foreign-key messages may indicate shared-database
  interference, but that is not proven.
- PostgreSQL 18 compatibility must be validated by the dedicated hosted job;
  local PostgreSQL 18 evidence alone is insufficient.
- Required-job enforcement must be configured in repository branch protection;
  this audit did not modify branch protection.

Team-derived runtime remains disabled. R15 Main Merge authorization and R16
database/Valkey safety guards remain unchanged. Nitrate licensing is unresolved.
Issue #150 remains `PARTIAL / NO-GO`, and Issue #151 was not started.

## R24 implementation note

R24 applied the proposed topology in `.github/workflows/tests-backend.yml`:

- `test-backend` now skips only
  `:backend-tests.rpc-organization-project-http-test` and uses the
  documentation reporter so failing namespace names remain visible.
- `test-p014a-http` runs the namespace in a separate PostgreSQL 18 and Valkey 9
  job with a unique role, database, logical Valkey database, explicit opt-in,
  and HTTP port `34530`.
- Both jobs retain the existing workflow triggers and path filters.

The Kaocha filter was verified with the loaded test plan. The shared filter had
zero P014A testables, while the focused filter had 47 P014A vars and no other
namespace. Local PostgreSQL 18 execution passed 46 tests and 598 assertions.
The PostgreSQL 17 shared-service regression sample passed 5 tests and 80
assertions. R24 records the full evidence in
`docs/reports/LOGOS_R24_DUAL_JOB_CI_VALIDATION.md`.

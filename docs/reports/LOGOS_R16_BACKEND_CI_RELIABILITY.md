# LOGOS R16 — Backend CI Test Reliability

**Date:** 2026-12-20
**Issue context:** #150
**Branch:** `development`
**Status:** **COMPLETE — local correction, hosted publication pending**

## Git state

- Starting local SHA: `57894cae561de051f3f28f3d34e3f5fcee274947`
- Remote SHA observed: `0c3ff293cb42dc19d4700cdfc6b379f2767da6db`
- The remote fetch was attempted earlier and GitHub reset the connection. The
  cached remote ref remains the last independently verified SHA.
- Working tree was clean before the R16 edits.

## Root cause

`backend/test/backend_tests/rpc_logos_branch_reviews_http_test.clj` runs
`validate-isolated-target!` before starting the HTTP runtime. The guard requires
all of these declarations:

- explicit disposable authorization;
- an HTTP test database URI equal to `PENPOT_TEST_DATABASE_URI`;
- the expected database name and explicit PostgreSQL port;
- an expected Valkey URI equal to both the HTTP and standard test URI.

The Backend workflow supplied the standard database and Valkey variables, but it
did not supply `PENPOT_P016_HTTP_EXPECTED_DATABASE`,
`PENPOT_P016_HTTP_EXPECTED_DATABASE_PORT`, or
`PENPOT_P016_HTTP_EXPECTED_REDIS_URI`. It also used
`postgresql://postgres/penpot_ci_qa1`, whose parsed URI has no explicit port.
The guard therefore rejected the test target before migrations and fixtures.

This was a missing CI declaration, not an attempt to use a shared or production
resource.

## Correction

`.github/workflows/tests-backend.yml` now:

- names the disposable PostgreSQL endpoint as
  `postgresql://postgres:5432/penpot_ci_qa1`;
- declares the expected database name and port for the P016 HTTP guard;
- declares the expected Valkey URI;
- uses the same explicit database URI in readiness, test, and diagnostic steps.

The safety guard remains fail closed. It still checks disposable authorization,
URI equality, database identity, database port, Valkey identity, and live database
role/port through `th/assert-test-database-authorization!`.

The HTTP guard now exposes a pure configuration predicate,
`isolated-target-config-valid?`, used by `validate-isolated-target!`. This makes
missing and mismatched declarations directly testable without weakening the live
connection identity check.

## Regression evidence

All commands wrote complete output to log files before inspection and used a
known disposable PostgreSQL database `logos_i150_r6_20261220` with the isolated
Valkey logical database `redis://127.0.0.1:6389/1`.

| Command | Result | Log |
|---|---|---|
| HTTP guard tests | 6 tests, 12 assertions, 0 failures; exit 0 | `/tmp/logos-r16-guard-test.txt` |
| Branch Review HTTP suite | 5 tests, 80 assertions, 0 failures; exit 0 | `/tmp/logos-r16-http-test.txt` |
| Generic database safety guard | 5 tests, 10 assertions, 0 failures; exit 0 | `/tmp/logos-r16-db-guard.txt` |
| Clojure formatting | PASS; exit 0 | `/tmp/logos-r16-quality2.txt` |
| Clojure lint | 0 errors, 2 existing unresolved-namespace warnings; exit 0 | `/tmp/logos-r16-quality2.txt` |
| Workflow YAML parse | PASS; exit 0 | `/tmp/logos-r16-yaml.txt` |
| `git diff --check` | PASS | `/tmp/logos-r16-diff-check.txt` |

The new guard tests reject missing disposable authorization, missing identity
declarations, database URI/name/port mismatches, Valkey URI mismatches, and a
malformed database URI. Existing live identity tests continue to reject unsafe
connected database, role, and port values.

## CI limitation

The hosted Backend job was not rerun from this environment because no push is
authorized. A local green run proves the corrected configuration and affected
suite work against verified disposable services; it does not prove hosted CI is
green. The human operator must publish the commit and inspect the resulting
Backend job.

No production code, authorization rule, Team runtime flag, Nitrate behavior,
release configuration, or database configuration was changed. Issue #150 remains
`PARTIAL / NO-GO`.
